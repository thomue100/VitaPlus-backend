package de.vitaplus.antraege;

import static de.vitaplus.gemeinsam.JsWerte.euro;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.antraege.Fachwerte.Erstattungsregel;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.familie.FamilieRepository;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.Postfach;
import de.vitaplus.vorgaenge.VorgangRepository;
import de.vitaplus.vorgaenge.Vorgaenge;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.NurRolle;
import de.vitaplus.zugang.Zugang.StoerungBetroffen;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.MissingNode;
import tools.jackson.databind.node.ObjectNode;

/** Kostenerstattung (Zusatzleistungen nach Tarif) und Krankmeldung – wie {@code backend/handler-vorgaenge.ts}. */
@RestController
@RequestMapping("/api")
public class ErstattungController {

    public record Person(String id, String name, String geburtsdatum) {
    }

    private final VorgangRepository repo;
    private final Vorgaenge vorgaenge;
    private final FamilieRepository familie;
    private final Postfach postfach;
    private final JsonMapper json;
    private final Zeit zeit;

    public ErstattungController(VorgangRepository repo, Vorgaenge vorgaenge, FamilieRepository familie, Postfach postfach, JsonMapper json, Zeit zeit) {
        this.repo = repo;
        this.vorgaenge = vorgaenge;
        this.familie = familie;
        this.postfach = postfach;
        this.json = json;
        this.zeit = zeit;
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/erstattung/personen")
    public List<Person> personen(Anfragekontext k) {
        return personen(k.angemeldet());
    }

    private List<Person> personen(Benutzer b) {
        List<Person> l = new ArrayList<>();
        l.add(new Person("SELBST", b.vorname + " " + b.nachname, b.geburtsdatum.toString()));
        for (ObjectNode f : familie.aktive(b.id)) {
            l.add(new Person(f.path("id").asString(), f.path("vorname").asString() + " " + f.path("nachname").asString(), f.path("geburtsdatum").asString()));
        }
        return l;
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/erstattung/budget")
    public Map<String, Object> budget(@RequestParam(required = false) String leistung, @RequestParam(required = false) String patient,
                                      @RequestParam(required = false) String jahr, Anfragekontext k) {
        return budgetBerechnen(k.angemeldet(), leistung == null || leistung.isEmpty() ? "" : leistung, patient == null || patient.isEmpty() ? "SELBST" : patient,
                jahr == null || jahr.isEmpty() ? String.valueOf(zeit.heute().getYear()) : jahr);
    }

    private Map<String, Object> budgetBerechnen(Benutzer b, String code, String patient, String jahr) {
        String tarif = b.profilText("tarif");
        Erstattungsregel regel = Fachwerte.erstattung(code).orElse(null);
        List<ObjectNode> relevante = repo.vonBenutzerUndTyp(b.id, "KOSTENERSTATTUNG").stream()
                .filter(v -> code.equals(v.path("daten").path("leistung").asString()))
                .filter(v -> patient.equals(JsWerte.wahr(v.path("daten").path("patientId")) ? v.path("daten").path("patientId").asString() : "SELBST"))
                .filter(v -> v.path("daten").path("rechnungsdatum").asString("").startsWith(jahr))
                .filter(v -> !List.of("ABGELEHNT", "STORNIERT", "ENTWURF").contains(v.path("status").asString()))
                .toList();
        double erstattet = 0;
        double anzahl = 0;
        for (ObjectNode v : relevante) {
            if (v.has("betragErstattet") && !v.get("betragErstattet").isNull()) erstattet += v.path("betragErstattet").asDouble();
            else if (Vorgaenge.offen(v)) erstattet += vorlaeufig(v, tarif);
            double s = JsWerte.zahl(v.path("daten").path("sitzungen"));
            anzahl += Double.isNaN(s) || s == 0 ? 1 : s;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("leistung", code);
        m.put("jahr", jahr);
        m.put("bereitsErstattet", Math.floor(erstattet * 100 + 0.5) / 100);
        m.put("anzahl", anzahl);
        m.put("jahresMax", regel == null ? 0 : regel.jahresMax().getOrDefault(tarif, 0));
        m.put("quote", regel == null ? 0 : regel.quote().getOrDefault(tarif, 0));
        m.put("maxAnzahl", regel == null ? null : regel.maxAnzahlProJahr());
        return m;
    }

    private static double vorlaeufig(JsonNode v, String tarif) {
        return Fachwerte.erstattung(v.path("daten").path("leistung").asString())
                .map(r -> Math.min(v.path("betragBeantragt").asDouble(0) * r.quote().getOrDefault(tarif, 0) / 100, r.jahresMax().getOrDefault(tarif, 0)))
                .orElse(0.0);
    }

    @NurRolle("VERSICHERTER")
    @StoerungBetroffen
    @PostMapping("/erstattung")
    @Transactional
    public ObjectNode kostenerstattung(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        JsonNode d = body == null || !body.isObject() ? json.createObjectNode() : body;
        if (b.profil.path("bank").isMissingNode() || b.profil.path("bank").isNull()) {
            throw new ApiFehler(422, "Für Erstattungen benötigen wir Ihre Bankverbindung. Bitte hinterlegen Sie diese zuerst in Ihrem Profil.", null, "BANK_FEHLT");
        }
        for (String f : List.of("leistung", "rechnungsdatum", "rechnungsnummer", "leistungserbringer", "betrag")) AntragService.pflicht(d.path(f), f);
        double betrag = JsWerte.zahl(d.path("betrag"));
        if (!(betrag > 0)) throw new ApiFehler(400, "Der Rechnungsbetrag muss größer als 0 sein.", "betrag");
        if (betrag > Fachwerte.RECHNUNG_MAX_BETRAG) {
            throw new ApiFehler(400, "Rechnungen über " + euro(Fachwerte.RECHNUNG_MAX_BETRAG) + " reichen Sie bitte per Post ein.", "betrag");
        }
        LocalDate heute = zeit.heute();
        LocalDate rd = Datum.parse(JsWerte.text(d.path("rechnungsdatum")));
        if (rd.isAfter(heute)) throw new ApiFehler(400, "Das Rechnungsdatum darf nicht in der Zukunft liegen.", "rechnungsdatum");
        if (rd.isBefore(Datum.plusMonate(heute, -Fachwerte.RECHNUNG_MAX_ALTER_MONATE))) {
            throw new ApiFehler(422, "Rechnungen können nur bis " + Fachwerte.RECHNUNG_MAX_ALTER_MONATE + " Monate nach Rechnungsdatum eingereicht werden.", "rechnungsdatum");
        }
        ArrayNode anhaenge = vorgaenge.anhaengePruefen(d.path("anhaenge"), true, 5);
        String patientId = JsWerte.wahr(d.path("patientId")) ? JsWerte.text(d.path("patientId")) : "SELBST";
        Person patient = personen(b).stream().filter(p -> p.id().equals(patientId)).findFirst()
                .orElseThrow(() -> new ApiFehler(400, "Die ausgewählte Person ist bei Ihnen nicht mitversichert.", "patientId"));
        String nummer = JsWerte.text(d.path("rechnungsnummer")).strip();
        String erbringer = JsWerte.text(d.path("leistungserbringer")).strip();
        repo.vonBenutzerUndTyp(b.id, "KOSTENERSTATTUNG").stream()
                .filter(v -> !"STORNIERT".equals(v.path("status").asString())
                        && JsWerte.text(v.path("daten").path("rechnungsnummer")).strip().equalsIgnoreCase(nummer)
                        && JsWerte.text(v.path("daten").path("leistungserbringer")).strip().equalsIgnoreCase(erbringer))
                .findFirst().ifPresent(v -> {
                    throw new ApiFehler(409, "Diese Rechnung wurde bereits mit Vorgang " + v.path("vorgangsnummer").asString() + " eingereicht.", "rechnungsnummer", "DUPLIKAT");
                });

        String leistung = JsWerte.text(d.path("leistung"));
        Erstattungsregel regel = Fachwerte.erstattung(leistung).orElseThrow(() -> new ApiFehler(400, "Unbekannte Leistung", "leistung"));
        if ("OSTEO".equals(regel.code()) && !JsWerte.wahr(d.path("verordnungVorhanden"))) {
            throw new ApiFehler(400, "Für Osteopathie ist eine ärztliche Verordnung erforderlich.", "verordnungVorhanden");
        }
        if ("REISEIMPF".equals(regel.code()) && !JsWerte.wahr(d.path("reiseziel"))) throw new ApiFehler(400, "Bitte geben Sie das Reiseziel an.", "reiseziel");
        double s = JsWerte.zahl(d.path("sitzungen"));
        double sitzungen = "OSTEO".equals(regel.code()) ? Math.max(1, Double.isNaN(s) || s == 0 ? 1 : s) : 1;
        Map<String, Object> bud = budgetBerechnen(b, regel.code(), patientId, String.valueOf(rd.getYear()));
        double bisherAnzahl = (double) bud.get("anzahl");
        if (regel.maxAnzahlProJahr() != null && bisherAnzahl + sitzungen > regel.maxAnzahlProJahr()) {
            throw new ApiFehler(422, "Diese Leistung kann höchstens " + regel.maxAnzahlProJahr() + "× pro Kalenderjahr erstattet werden. Bereits eingereicht: "
                    + JsWerte.zahlText(bisherAnzahl) + ".", "leistung");
        }
        Berechnungen.Erstattungsvorschau vorschau = Berechnungen.erstattung(regel.code(), b.profilText("tarif"), betrag, (double) bud.get("bereitsErstattet"), 0,
                Datum.alterAm(patient.geburtsdatum(), rd));
        if (!vorschau.moeglich()) {
            throw new ApiFehler(422, vorschau.gruende().isEmpty() ? "Eine Erstattung ist nicht möglich." : vorschau.gruende().getFirst(), "leistung");
        }

        ObjectNode daten = json.createObjectNode();
        daten.put("leistung", regel.code());
        daten.set("rechnungsdatum", d.path("rechnungsdatum"));
        daten.put("rechnungsnummer", nummer);
        daten.put("leistungserbringer", erbringer);
        daten.put("patientId", patientId);
        daten.put("patient", patient.name());
        daten.put("sitzungen", sitzungen);
        if (d.has("reiseziel")) daten.set("reiseziel", d.get("reiseziel"));
        daten.put("verordnungVorhanden", JsWerte.wahr(d.path("verordnungVorhanden")));
        daten.put("voraussichtlich", vorschau.betrag());
        if (d.has("bemerkung")) daten.set("bemerkung", d.get("bemerkung"));
        ObjectNode v = vorgaenge.neu(b, "KOSTENERSTATTUNG", regel.bezeichnung(), daten, anhaenge, betrag);
        vorgaenge.statusSetzen(v, "EINGEREICHT", "Antrag online eingereicht", b.vollerName());
        String rechnungsdatum = Datum.format(JsWerte.text(d.path("rechnungsdatum")));
        if (vorschau.betrag() <= Fachwerte.AUTO_GENEHMIGUNG_BIS && "SELBST".equals(patientId) && betrag <= 200) {
            v.put("betragErstattet", vorschau.betrag());
            vorgaenge.statusSetzen(v, "GENEHMIGT", "Automatisch genehmigt: " + euro(vorschau.betrag()), "System");
            vorgaenge.eingangErfassen(v);
            postfach.nachricht(b, "Ihre Erstattung " + v.path("vorgangsnummer").asString() + " wurde genehmigt",
                    AntragService.anrede(b) + ",\n\nfür Ihre Rechnung vom " + rechnungsdatum + " (" + regel.bezeichnung() + ") erstatten wir " + euro(vorschau.betrag())
                            + ". Die Auszahlung erfolgt in den nächsten Tagen.\n\nMit freundlichen Grüßen\nIhre VitaPlus",
                    Postfach.Optionen.von("LEISTUNG", "VitaPlus Leistungsabteilung").zumVorgang(v.path("id").asString()));
        } else {
            vorgaenge.eingangErfassen(v);
            postfach.nachricht(b, "Eingangsbestätigung " + v.path("vorgangsnummer").asString(),
                    AntragService.anrede(b) + ",\n\nwir haben Ihren Antrag auf Kostenerstattung (" + regel.bezeichnung() + ", " + euro(betrag)
                            + ") erhalten. Die Bearbeitung dauert in der Regel 5 bis 10 Werktage.\n\nIhre VitaPlus",
                    Postfach.Optionen.von("LEISTUNG", "VitaPlus Leistungsabteilung").zumVorgang(v.path("id").asString()));
        }
        return v;
    }

    @NurRolle("VERSICHERTER")
    @StoerungBetroffen
    @PostMapping("/arbeitsunfaehigkeit")
    @Transactional
    public ObjectNode arbeitsunfaehigkeit(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        JsonNode d = body == null || !body.isObject() ? MissingNode.getInstance() : body;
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
        boolean erst = JsWerte.wahr(d.path("erstbescheinigung"));
        if (!erst && !JsWerte.wahr(d.path("vorgaengerId"))) throw new ApiFehler(400, "Bitte wählen Sie die vorangegangene Bescheinigung aus.", "vorgaengerId");
        ArrayNode anhaenge = vorgaenge.anhaengePruefen(d.path("anhaenge"), false, 2);

        List<ObjectNode> eigene = repo.vonBenutzerUndTyp(b.id, "ARBEITSUNFAEHIGKEIT").stream().filter(v -> !"STORNIERT".equals(v.path("status").asString())).toList();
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
        boolean verspaetet = Datum.tageZwischen(von, heute) > 7;
        boolean krankengeld = kettenTage > 42 && List.of("ANGESTELLT", "SELBSTSTAENDIG").contains(beschaeftigung);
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
        ObjectNode v = vorgaenge.neu(b, "ARBEITSUNFAEHIGKEIT", "Arbeitsunfähigkeit " + Datum.format(vonText) + "–" + Datum.format(bisText), daten, anhaenge, null);
        vorgaenge.statusSetzen(v, "EINGEREICHT", "Krankmeldung erfasst", b.vollerName());
        if (!verspaetet && !arbeitsunfall) {
            vorgaenge.statusSetzen(v, "GENEHMIGT", arbeitgeber != null && !arbeitgeber.isEmpty()
                    ? "Arbeitsunfähigkeit registriert, Arbeitgeber informiert" : "Arbeitsunfähigkeit registriert", "System");
        }
        vorgaenge.eingangErfassen(v);
        if (krankengeld) {
            postfach.nachricht(b, "Ihr Anspruch auf Krankengeld", AntragService.anrede(b) + ",\n\nIhre Arbeitsunfähigkeit dauert inzwischen " + kettenTage
                            + " Tage. Nach Ablauf der Entgeltfortzahlung (6 Wochen) zahlen wir Ihnen Krankengeld. Wir melden uns mit den nächsten Schritten.\n\nGute Besserung wünscht\nIhre VitaPlus",
                    Postfach.Optionen.von("LEISTUNG", "VitaPlus Krankengeld-Team").zumVorgang(v.path("id").asString()).alsWichtig());
        }
        if (arbeitsunfall) {
            postfach.nachricht(b, "Arbeitsunfall – Zuständigkeit der Berufsgenossenschaft", AntragService.anrede(b)
                            + ",\n\nbei einem Arbeitsunfall ist die gesetzliche Unfallversicherung zuständig. Wir haben Ihre Meldung zur Prüfung weitergeleitet.\n\nIhre VitaPlus",
                    Postfach.Optionen.von("LEISTUNG", null).zumVorgang(v.path("id").asString()));
        }
        return v;
    }
}
