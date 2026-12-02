package de.vitaplus.krankengeld;

import java.time.LocalDate;
import java.util.List;

import org.springframework.stereotype.Service;

import de.vitaplus.antraege.AntragService;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.Postfach;
import de.vitaplus.vorgaenge.VorgangRepository;
import de.vitaplus.vorgaenge.Vorgaenge;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Arbeitsunfähigkeit erfassen – elektronisch von der Praxis (eAU) oder selbst eingereicht (Privatarzt, Ausland, Praxis
 * ohne eAU). Beide bilden dieselbe Folgekette; ab dem 43. Tag entsteht ein Krankengeldfall ({@link Krankengeldfaelle}).
 */
@Service
public class Arbeitsunfaehigkeiten {

    public static final String TYP = "ARBEITSUNFAEHIGKEIT";
    static final List<String> GRUENDE_OHNE_EAU = List.of("PRIVATARZT", "AUSLAND", "KEINE_EAU");

    private final VorgangRepository repo;
    private final Vorgaenge vorgaenge;
    private final Postfach postfach;
    private final JsonMapper json;
    private final Zeit zeit;
    private final Krankengeldfaelle faelle;

    public Arbeitsunfaehigkeiten(VorgangRepository repo, Vorgaenge vorgaenge, Postfach postfach, JsonMapper json, Zeit zeit, Krankengeldfaelle faelle) {
        this.repo = repo;
        this.vorgaenge = vorgaenge;
        this.postfach = postfach;
        this.json = json;
        this.zeit = zeit;
        this.faelle = faelle;
    }

    /** Eigene, nicht stornierte Arbeitsunfähigkeiten */
    public List<ObjectNode> eigene(String benutzerId) {
        return repo.vonBenutzerUndTyp(benutzerId, TYP).stream().filter(v -> !"STORNIERT".equals(v.path("status").asString())).toList();
    }

    /** Letzte Bescheinigung (spätestes Ende), an die eine Folgebescheinigung anschließen kann */
    public java.util.Optional<ObjectNode> letzte(String benutzerId) {
        return eigene(benutzerId).stream().max(java.util.Comparator.comparing((ObjectNode v) -> v.path("daten").path("bis").asString()));
    }

    /**
     * @param d   von, bis, arzt, erstbescheinigung, vorgaengerId, unfall, arbeitsunfall, stationaer, anhaenge, grundOhneEau
     * @param eau true: elektronisch von der Praxis übermittelt (ohne Anhänge, ohne Verspätung)
     */
    public ObjectNode erfassen(Benutzer b, JsonNode d, boolean eau) {
        String beschaeftigung = b.profilText("beschaeftigung");
        if ("RENTNER".equals(beschaeftigung)) {
            throw new ApiFehler(422, "Als Rentnerin oder Rentner müssen Sie uns keine Arbeitsunfähigkeit melden.", null, "NICHT_ERFORDERLICH");
        }
        for (String f : List.of("von", "bis", "arzt")) AntragService.pflicht(d.path(f), f);
        LocalDate heute = zeit.heute();
        String vonText = JsWerte.text(d.path("von")), bisText = JsWerte.text(d.path("bis"));
        LocalDate von = Datum.parse(vonText), bis = Datum.parse(bisText);
        if (bis.isBefore(von)) throw new ApiFehler(400, "Das Ende darf nicht vor dem Beginn liegen.", "bis");
        if (von.isAfter(heute.plusDays(3))) throw new ApiFehler(400, "Der Beginn darf höchstens 3 Tage in der Zukunft liegen.", "von");
        if (Datum.tageZwischen(von, bis) > 180) throw new ApiFehler(400, "Eine Bescheinigung darf höchstens 180 Tage umfassen.", "bis");
        String grund = d.path("grundOhneEau").isString() ? d.path("grundOhneEau").asString().strip() : "";
        if (!eau && !grund.isEmpty() && !GRUENDE_OHNE_EAU.contains(grund)) throw new ApiFehler(400, "Bitte wählen Sie einen gültigen Grund.", "grundOhneEau");
        boolean erst = JsWerte.wahr(d.path("erstbescheinigung"));
        if (!erst && !JsWerte.wahr(d.path("vorgaengerId"))) throw new ApiFehler(400, "Bitte wählen Sie die vorangegangene Bescheinigung aus.", "vorgaengerId");
        ArrayNode anhaenge = eau ? json.createArrayNode() : vorgaenge.anhaengePruefen(d.path("anhaenge"), false, 2);

        List<ObjectNode> eigene = eigene(b.id);
        eigene.stream().filter(v -> !Datum.parse(v.path("daten").path("von").asString()).isAfter(bis) && !Datum.parse(v.path("daten").path("bis").asString()).isBefore(von))
                .findFirst().ifPresent(v -> {
                    throw new ApiFehler(409, "Für diesen Zeitraum liegt bereits eine Arbeitsunfähigkeit vor (" + v.path("vorgangsnummer").asString() + ").", "von");
                });
        String vorgaengerId = JsWerte.text(d.path("vorgaengerId"));
        if (!erst) {
            ObjectNode vorg = eigene.stream().filter(v -> v.path("id").asString().equals(vorgaengerId)).findFirst()
                    .orElseThrow(() -> new ApiFehler(400, "Die vorangegangene Bescheinigung wurde nicht gefunden.", "vorgaengerId"));
            long luecke = Datum.tageZwischen(vorg.path("daten").path("bis").asString(), vonText);
            if (luecke > 1 && !(luecke <= 3 && Datum.istWochenende(Datum.parse(vorg.path("daten").path("bis").asString()).plusDays(1)))) {
                throw new ApiFehler(422, "Eine Folgebescheinigung muss sich lückenlos an die vorherige anschließen.", "von");
            }
        }
        long tage = Datum.tageZwischen(von, bis) + 1;
        long kettenTage = tage;
        String naechster = erst ? null : vorgaengerId;
        while (naechster != null && !naechster.isEmpty() && !"null".equals(naechster)) {
            String id = naechster;
            ObjectNode vg = eigene.stream().filter(v -> v.path("id").asString().equals(id)).findFirst().orElse(null);
            if (vg == null) break;
            kettenTage += Datum.tageZwischen(vg.path("daten").path("von").asString(), vg.path("daten").path("bis").asString()) + 1;
            JsonNode weiter = vg.path("daten").path("vorgaengerId");
            naechster = weiter.isMissingNode() || weiter.isNull() ? null : weiter.asString();
        }
        boolean verspaetet = !eau && Datum.tageZwischen(von, heute) > 7;
        boolean krankengeld = kettenTage > Krankengeldrechner.ENTGELTFORTZAHLUNG_TAGE && Krankengeldfaelle.anspruch(b);
        boolean arbeitsunfall = JsWerte.wahr(d.path("arbeitsunfall"));
        String arbeitgeber = b.profilText("arbeitgeber");

        ObjectNode daten = json.createObjectNode();
        daten.set("von", d.path("von"));
        daten.set("bis", d.path("bis"));
        daten.set("arzt", d.path("arzt"));
        daten.put("erstbescheinigung", erst);
        if (JsWerte.wahr(d.path("vorgaengerId"))) daten.set("vorgaengerId", d.path("vorgaengerId"));
        else daten.putNull("vorgaengerId");
        daten.put("unfall", JsWerte.wahr(d.path("unfall")));
        daten.put("arbeitsunfall", arbeitsunfall);
        if (arbeitgeber != null && !arbeitgeber.isEmpty()) daten.put("arbeitgeber", arbeitgeber);
        else daten.putNull("arbeitgeber");
        daten.put("tage", tage);
        daten.put("kettenTage", kettenTage);
        daten.put("verspaetet", verspaetet);
        daten.put("krankengeld", krankengeld);
        daten.put("stationaer", JsWerte.wahr(d.path("stationaer")));
        daten.put("quelle", eau ? "EAU" : "SELBST");
        if (!eau && !grund.isEmpty()) daten.put("grundOhneEau", grund);
        ObjectNode v = vorgaenge.neu(b, TYP, "Arbeitsunfähigkeit " + Datum.format(vonText) + "–" + Datum.format(bisText), daten, anhaenge, null);
        String praxis = JsWerte.text(d.path("arzt"));
        vorgaenge.statusSetzen(v, "EINGEREICHT", eau ? "eAU von der Praxis übermittelt (" + praxis + ")" : "Krankmeldung erfasst", eau ? praxis : b.vollerName());
        if (!verspaetet && !arbeitsunfall) {
            vorgaenge.statusSetzen(v, "GENEHMIGT", arbeitgeber != null && !arbeitgeber.isEmpty()
                    ? "Arbeitsunfähigkeit registriert, Arbeitgeber kann sie elektronisch abrufen" : "Arbeitsunfähigkeit registriert", "System");
        }
        vorgaenge.eingangErfassen(v);
        String vid = v.path("id").asString();
        if (eau) {
            postfach.nachricht(b, (erst ? "Arbeitsunfähigkeitsbescheinigung" : "Folgebescheinigung") + " eingegangen",
                    de.vitaplus.kommunikation.NachrichtController.anrede(b) + ",\n\nIhre Arztpraxis (" + praxis + ") hat uns Ihre " + (erst ? "Arbeitsunfähigkeitsbescheinigung" : "Folgebescheinigung")
                            + " elektronisch übermittelt: arbeitsunfähig vom " + Datum.format(vonText) + " bis " + Datum.format(bisText) + ". Sie müssen nichts weiter tun."
                            + (arbeitgeber != null && !arbeitgeber.isEmpty() ? " Ihr Arbeitgeber ruft die Bescheinigung bei uns elektronisch ab." : "")
                            + "\n\nGute Besserung wünscht\nIhre VitaPlus",
                    Postfach.Optionen.von("LEISTUNG", "VitaPlus Leistungsabteilung").zumVorgang(vid));
        }
        if (arbeitsunfall) {
            postfach.nachricht(b, "Arbeitsunfall – Zuständigkeit der Berufsgenossenschaft", de.vitaplus.kommunikation.NachrichtController.anrede(b)
                            + ",\n\nbei einem Arbeitsunfall ist die gesetzliche Unfallversicherung zuständig. Wir haben Ihre Meldung zur Prüfung weitergeleitet.\n\nIhre VitaPlus",
                    Postfach.Optionen.von("LEISTUNG", null).zumVorgang(vid));
        }
        if (krankengeld) faelle.nachAu(b, v);
        return v;
    }
}
