package de.vitaplus.antraege.internal;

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

import de.vitaplus.antraege.internal.AntragService;
import de.vitaplus.regelwerk.Berechnungen;
import de.vitaplus.regelwerk.Fachwerte;
import de.vitaplus.regelwerk.Fachwerte.Erstattungsregel;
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
    private final de.vitaplus.krankengeld.Arbeitsunfaehigkeiten arbeitsunfaehigkeiten;
    private final de.vitaplus.erstattung.Belegpruefung belege;

    public ErstattungController(VorgangRepository repo, Vorgaenge vorgaenge, FamilieRepository familie, Postfach postfach, JsonMapper json, Zeit zeit,
                               de.vitaplus.krankengeld.Arbeitsunfaehigkeiten arbeitsunfaehigkeiten, de.vitaplus.erstattung.Belegpruefung belege) {
        this.arbeitsunfaehigkeiten = arbeitsunfaehigkeiten;
        this.belege = belege;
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

    /** Hochgeladenen Beleg lesen: Vorschlag für Betrag, Datum, Nummer und Rechnungssteller, Hinweis und Duplikatwarnung */
    @NurRolle("VERSICHERTER")
    @PostMapping("/erstattung/beleg")
    @Transactional
    public Map<String, Object> beleg(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        String id = body == null ? "" : body.path("dateiId").asString("");
        if (id.isEmpty()) throw new ApiFehler(400, "Bitte geben Sie die Datei an.", "dateiId");
        return belege.vorschlag(id, k.angemeldet().id);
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
        for (String f : List.of("leistung", "rechnungsdatum", "rechnungsnummer", "leistungserbringer", "betrag")) JsWerte.pflicht(d.path(f), f);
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
        // Belege: Duplikate (409), Lesbarkeit, Vollständigkeit und Abweichungen zu den Angaben
        List<String> dateiIds = new ArrayList<>();
        anhaenge.forEach(a -> dateiIds.add(a.path("id").asString()));
        String rdText = JsWerte.text(d.path("rechnungsdatum"));
        String rdIso = rdText.substring(0, Math.min(10, rdText.length()));
        de.vitaplus.erstattung.Belegpruefung.Pruefung pruefung = belege.pruefen(b.id, dateiIds, erbringer, rdIso, betrag, json.createObjectNode());
        daten.set("belegpruefung", pruefung.protokoll());
        boolean abweichung = pruefung.protokoll().toString().contains("abweichung");
        ObjectNode v = vorgaenge.neu(b, "KOSTENERSTATTUNG", regel.bezeichnung(), daten, anhaenge, betrag);
        vorgaenge.statusSetzen(v, "EINGEREICHT", "Antrag online eingereicht", b.vollerName());
        String rechnungsdatum = Datum.format(JsWerte.text(d.path("rechnungsdatum")));
        if (!pruefung.rueckfrageGruende().isEmpty()) {
            // Unleserlicher oder unvollständiger Beleg: Rückfrage statt Bearbeitung
            String text = String.join(" ", pruefung.rueckfrageGruende())
                    + " Bitte reichen Sie eine vollständige, gut lesbare Rechnung mit Rechnungssteller, Rechnungsdatum und Betrag über diesen Vorgang nach.";
            v.put("rueckfrage", text);
            v.put("rueckfrageFrist", vorgaenge.rueckfrageFrist(v));
            vorgaenge.statusSetzen(v, "RUECKFRAGE", "Rückfrage: Beleg unleserlich oder unvollständig", "Automatische Belegprüfung");
            vorgaenge.eingangErfassen(v);
            ((ObjectNode) v.path("verarbeitung")).put("rueckfrageGestellt", true);
            repo.speichern(v);
            postfach.nachricht(b, "Rückfrage zu Ihrer Erstattung " + v.path("vorgangsnummer").asString(),
                    AntragService.anrede(b) + ",\n\nwir haben Ihren Antrag auf Kostenerstattung (" + regel.bezeichnung() + ", " + euro(betrag) + ") erhalten. " + text
                            + "\n\nIhre VitaPlus",
                    Postfach.Optionen.von("LEISTUNG", "VitaPlus Leistungsabteilung").zumVorgang(v.path("id").asString()).alsWichtig());
        } else if (!abweichung && vorschau.betrag() <= Fachwerte.AUTO_GENEHMIGUNG_BIS && "SELBST".equals(patientId) && betrag <= 200) {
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
        JsonNode d = body == null || !body.isObject() ? MissingNode.getInstance() : body;
        return arbeitsunfaehigkeiten.erfassen(k.angemeldet(), d, false);
    }
}
