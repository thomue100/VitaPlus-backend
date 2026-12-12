package de.vitaplus.gesundheit.internal;

import static de.vitaplus.gemeinsam.JsWerte.euro;
import static de.vitaplus.gemeinsam.JsWerte.r2;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.Postfach;
import de.vitaplus.vorgaenge.Vorgaenge;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.NurRolle;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Bonusprogramm, Teilnahme und Vorsorge-Übersicht. */
@RestController
@RequestMapping("/api")
public class BonusController {

    public record Massnahme(String code, String bezeichnung, String kategorie, int punkte, int maxProJahr, boolean nachweisErforderlich, Integer mindestalter) {
    }

    public static final List<Massnahme> KATALOG = List.of(
            new Massnahme("CHECKUP", "Gesundheits-Check-up", "VORSORGE", 300, 1, true, 18),
            new Massnahme("ZAHN", "Zahnärztliche Vorsorgeuntersuchung", "VORSORGE", 150, 2, true, null),
            new Massnahme("KREBS", "Krebsfrüherkennung", "VORSORGE", 200, 1, true, 20),
            new Massnahme("HAUT", "Hautkrebs-Screening", "VORSORGE", 150, 1, true, 35),
            new Massnahme("IMPFUNG", "Schutzimpfung (STIKO-empfohlen)", "IMPFUNG", 100, 3, true, null),
            new Massnahme("VEREIN", "Mitgliedschaft im Sportverein", "BEWEGUNG", 200, 1, true, null),
            new Massnahme("FITNESS", "Mitgliedschaft im zertifizierten Fitnessstudio", "BEWEGUNG", 200, 1, true, null),
            new Massnahme("SPORTABZ", "Deutsches Sportabzeichen", "BEWEGUNG", 250, 1, true, null),
            new Massnahme("KURS", "Zertifizierter Präventionskurs", "ERNAEHRUNG", 250, 2, true, null),
            new Massnahme("NICHTRAUCHER", "Nichtraucher-Erklärung", "LEBENSSTIL", 150, 1, false, null),
            new Massnahme("BMI", "BMI im Normalbereich (ärztlich bestätigt)", "LEBENSSTIL", 100, 1, true, null),
            new Massnahme("BLUTSPENDE", "Blutspende", "LEBENSSTIL", 50, 4, true, null));

    static final double EURO_PRO_PUNKT = 0.1;
    static final int MINDESTPUNKTE = 500;
    static final int MAX_PUNKTE = 2500;
    static final int BUDGET_AUFSCHLAG = 20;

    private record Vorsorge(String code, String titel, int ab, int bis, String intervall, String bonus, String geschlecht) {
    }

    private static final List<Vorsorge> VORSORGE = List.of(
            new Vorsorge("U", "Kinder-Untersuchungen U1–U9, J1", 0, 17, "nach Plan", null, null),
            new Vorsorge("ZAHN", "Zahnärztliche Kontrolle", 6, 120, "halbjährlich", "ZAHN", null),
            new Vorsorge("CHECKUP1", "Gesundheits-Check-up (einmalig)", 18, 34, "einmalig", "CHECKUP", null),
            new Vorsorge("CHECKUP", "Gesundheits-Check-up", 35, 120, "alle 3 Jahre", "CHECKUP", null),
            new Vorsorge("GEBAERMUTTER", "Gebärmutterhalskrebs-Früherkennung", 20, 120, "jährlich", "KREBS", "FRAU"),
            new Vorsorge("HAUT", "Hautkrebs-Screening", 35, 120, "alle 2 Jahre", "HAUT", null),
            new Vorsorge("BRUST", "Mammographie-Screening", 50, 75, "alle 2 Jahre", "KREBS", "FRAU"),
            new Vorsorge("DARM", "Darmkrebs-Früherkennung", 50, 120, "nach Plan", "KREBS", null),
            new Vorsorge("PROSTATA", "Prostatakrebs-Früherkennung", 45, 120, "jährlich", "KREBS", "HERR"),
            new Vorsorge("AORTA", "Ultraschall Bauchaorta", 65, 120, "einmalig", null, "HERR"),
            new Vorsorge("GRIPPE", "Grippeschutzimpfung", 60, 120, "jährlich im Herbst", "IMPFUNG", null));

    /** Standardimpfungen nach dem Impfkalender der STIKO (Auswahl nach Alter; Indikations- und Reiseimpfungen nicht einzeln) */
    private static final List<Vorsorge> IMPFUNGEN = List.of(
            new Vorsorge("IMPF_KIND", "Grundimmunisierung und Auffrischungen nach dem Impfkalender", 0, 17, "nach Impfkalender", "IMPFUNG", null),
            new Vorsorge("IMPF_HPV", "HPV-Impfung (Humane Papillomviren)", 9, 17, "2 Impfungen, Nachholen bis 17 Jahre", "IMPFUNG", null),
            new Vorsorge("IMPF_TDAP", "Tetanus, Diphtherie, Keuchhusten (Auffrischung)", 18, 120, "alle 10 Jahre", "IMPFUNG", null),
            new Vorsorge("IMPF_MASERN", "Masern (bei unklarem Impfstatus, nach 1970 geboren)", 18, 120, "einmalig", "IMPFUNG", null),
            new Vorsorge("IMPF_ZOSTER", "Gürtelrose (Herpes zoster)", 60, 120, "2 Impfungen im Abstand von 2–6 Monaten", "IMPFUNG", null),
            new Vorsorge("IMPF_PNEUMO", "Pneumokokken", 60, 120, "einmalig", "IMPFUNG", null),
            new Vorsorge("IMPF_COVID", "COVID-19 (Auffrischung)", 60, 120, "jährlich im Herbst", "IMPFUNG", null),
            new Vorsorge("IMPF_RSV", "RSV (Respiratorisches Synzytial-Virus)", 75, 120, "einmalig", "IMPFUNG", null));

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;
    private final BenutzerRepository benutzer;
    private final Vorgaenge vorgaenge;
    private final Postfach postfach;

    private final de.vitaplus.konto.Einwilligungen einwilligungen;

    public BonusController(JdbcClient jdbc, JsonMapper json, Zeit zeit, BenutzerRepository benutzer, Vorgaenge vorgaenge, Postfach postfach,
                           de.vitaplus.konto.Einwilligungen einwilligungen) {
        this.einwilligungen = einwilligungen;
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
        this.benutzer = benutzer;
        this.vorgaenge = vorgaenge;
        this.postfach = postfach;
    }

    private List<ObjectNode> eintraege(String benutzerId) {
        return jdbc.sql("select daten from bonusmassnahme where benutzer_id = ?").param(benutzerId)
                .query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).list().stream()
                .sorted(Comparator.comparing((ObjectNode e) -> e.path("datum").asString()).reversed()).toList();
    }

    private void speichern(ObjectNode e) {
        jdbc.sql("insert into bonusmassnahme (id, benutzer_id, daten) values (?, ?, cast(? as jsonb)) on conflict (id) do update set daten = excluded.daten")
                .params(e.path("id").asString(), e.path("benutzerId").asString(), json.writeValueAsString(e)).update();
    }

    /** Auszahlung für das laufende Jahr ab 1. November, für das Vorjahr bis 31. März. */
    private boolean fensterOffen(String jahr) {
        LocalDate h = zeit.heute();
        double j = JsWerte.zahl(jahr);
        if (j == h.getYear()) return h.getMonthValue() - 1 >= 10;
        if (j == h.getYear() - 1) return h.getMonthValue() - 1 <= 2;
        return false;
    }

    private static Map<String, Object> regeln() {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("euroProPunkt", EURO_PRO_PUNKT);
        r.put("mindestpunkteAuszahlung", MINDESTPUNKTE);
        r.put("maxPunkteProJahr", MAX_PUNKTE);
        r.put("gesundheitsbudgetAufschlagProzent", BUDGET_AUFSCHLAG);
        return r;
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/bonus")
    public Map<String, Object> uebersicht(Anfragekontext k) {
        List<ObjectNode> eintraege = eintraege(k.angemeldet().id);
        TreeSet<String> jahre = new TreeSet<>(Comparator.reverseOrder());
        jahre.add(String.valueOf(zeit.heute().getYear()));
        eintraege.forEach(e -> jahre.add(e.path("datum").asString().substring(0, 4)));
        List<Map<String, Object>> proJahr = new ArrayList<>();
        for (String j : jahre) {
            List<ObjectNode> im = eintraege.stream().filter(e -> e.path("datum").asString().startsWith(j)).toList();
            int bestaetigt = im.stream().filter(e -> "BESTAETIGT".equals(e.path("status").asString())).mapToInt(e -> e.path("punkte").asInt()).sum();
            int offen = im.stream().filter(e -> "ERFASST".equals(e.path("status").asString())).mapToInt(e -> e.path("punkte").asInt()).sum();
            boolean eingeloest = !im.isEmpty() && im.stream().filter(e -> "BESTAETIGT".equals(e.path("status").asString()))
                    .allMatch(e -> e.path("eingeloest").asBoolean(false)) && bestaetigt > 0;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("jahr", j);
            m.put("bestaetigt", bestaetigt);
            m.put("offen", offen);
            m.put("eingeloest", eingeloest);
            m.put("anrechenbar", Math.min(bestaetigt, MAX_PUNKTE));
            m.put("auszahlbar", !eingeloest && bestaetigt >= MINDESTPUNKTE && fensterOffen(j));
            proJahr.add(m);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("katalog", KATALOG);
        m.put("eintraege", eintraege);
        m.put("jahre", proJahr);
        m.put("regeln", regeln());
        return m;
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/bonus")
    @Transactional
    public ObjectNode erfassen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        JsonNode d = body == null ? json.createObjectNode() : body;
        String code = d.path("code").asString("");
        Massnahme def = KATALOG.stream().filter(x -> x.code().equals(code)).findFirst().orElseThrow(() -> new ApiFehler(400, "Bitte wählen Sie eine Maßnahme.", "code"));
        JsonNode dn = d.path("datum");
        if (dn.isMissingNode() || dn.isNull() || (dn.isString() && dn.stringValue().isBlank())) throw new ApiFehler(400, "Pflichtfeld", "datum", "PFLICHTFELD");
        String datum = JsWerte.text(dn);
        LocalDate t = Datum.parse(datum);
        LocalDate h = zeit.heute();
        if (t.isAfter(h)) throw new ApiFehler(400, "Das Datum darf nicht in der Zukunft liegen.", "datum");
        int jahr = t.getYear();
        if (jahr < h.getYear() - 1 || (jahr == h.getYear() - 1 && h.getMonthValue() - 1 > 2)) {
            throw new ApiFehler(422, "Maßnahmen aus " + jahr + " können nicht mehr eingereicht werden (Frist: 31.03." + (jahr + 1) + ").", "datum");
        }
        if (def.mindestalter() != null && Datum.alterAm(b.geburtsdatum.toString(), t) < def.mindestalter()) {
            throw new ApiFehler(422, "Diese Maßnahme wird ab " + def.mindestalter() + " Jahren anerkannt.", "code");
        }
        List<ObjectNode> alle = eintraege(b.id);
        List<ObjectNode> gleiche = alle.stream().filter(e -> code.equals(e.path("code").asString()) && e.path("datum").asString().startsWith(String.valueOf(jahr))
                && !"ABGELEHNT".equals(e.path("status").asString())).toList();
        if (gleiche.size() >= def.maxProJahr()) {
            throw new ApiFehler(422, "„" + def.bezeichnung() + "“ kann höchstens " + def.maxProJahr() + "× pro Jahr angerechnet werden.", "code");
        }
        if (gleiche.stream().anyMatch(e -> datum.equals(e.path("datum").asString()))) throw new ApiFehler(409, "Diese Maßnahme wurde für dieses Datum bereits erfasst.", "datum");
        JsonNode nachweis = d.path("nachweis");
        if (def.nachweisErforderlich() && !JsWerte.wahr(nachweis)) throw new ApiFehler(400, "Bitte laden Sie einen Nachweis hoch.", "nachweis");
        ObjectNode geprueft = null;
        if (JsWerte.wahr(nachweis)) {
            ArrayNode l = json.createArrayNode();
            l.add(nachweis.deepCopy());
            geprueft = (ObjectNode) vorgaenge.anhaengePruefen(l, true, 1).get(0);
        }
        if (alle.stream().anyMatch(e -> e.path("datum").asString().startsWith(String.valueOf(jahr)) && e.path("eingeloest").asBoolean(false))) {
            throw new ApiFehler(409, "Für " + jahr + " wurde Ihr Bonus bereits ausgezahlt.");
        }
        ObjectNode e = json.createObjectNode();
        e.put("id", Ids.neu("b"));
        e.put("benutzerId", b.id);
        e.put("code", code);
        e.put("datum", datum);
        e.put("punkte", def.punkte());
        e.put("status", def.nachweisErforderlich() ? "ERFASST" : "BESTAETIGT");
        if (geprueft != null) e.set("nachweis", geprueft);
        e.put("eingeloest", false);
        e.put("eingereichtAm", zeit.jetztIso());
        speichern(e);
        return e;
    }

    @NurRolle("VERSICHERTER")
    @DeleteMapping("/bonus/{id}")
    @Transactional
    public Map<String, Boolean> loeschen(@PathVariable String id, Anfragekontext k) {
        ObjectNode e = eintraege(k.angemeldet().id).stream().filter(x -> id.equals(x.path("id").asString())).findFirst()
                .orElseThrow(() -> new ApiFehler(404, "Eintrag nicht gefunden."));
        if (!"ERFASST".equals(e.path("status").asString())) throw new ApiFehler(409, "Bestätigte Maßnahmen können nicht mehr gelöscht werden.");
        jdbc.sql("delete from bonusmassnahme where id = ?").param(id).update();
        return Map.of("ok", true);
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/bonus/praemie")
    @Transactional
    public ObjectNode praemie(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        JsonNode d = body == null ? json.createObjectNode() : body;
        String art = d.path("art").asString("");
        if (!List.of("AUSZAHLUNG", "GESUNDHEITSBUDGET").contains(art)) throw new ApiFehler(400, "Bitte wählen Sie die Art der Prämie.", "art");
        String jahr = JsWerte.text(d.path("jahr"));
        if (!fensterOffen(jahr)) {
            throw new ApiFehler(422, JsWerte.zahl(jahr) == zeit.heute().getYear() ? "Die Prämie für das laufende Jahr kann ab dem 1. November angefordert werden."
                    : "Die Frist zur Anforderung der Prämie ist abgelaufen.");
        }
        List<ObjectNode> bestaetigt = eintraege(b.id).stream().filter(e -> e.path("datum").asString().startsWith(jahr) && "BESTAETIGT".equals(e.path("status").asString())).toList();
        if (bestaetigt.stream().anyMatch(e -> e.path("eingeloest").asBoolean(false))) throw new ApiFehler(409, "Die Prämie für " + jahr + " wurde bereits angefordert.");
        int punkte = Math.min(bestaetigt.stream().mapToInt(e -> e.path("punkte").asInt()).sum(), MAX_PUNKTE);
        if (punkte < MINDESTPUNKTE) throw new ApiFehler(422, "Für eine Prämie benötigen Sie mindestens " + MINDESTPUNKTE + " bestätigte Punkte.");
        if ("AUSZAHLUNG".equals(art) && !b.profil.path("bank").isObject()) {
            throw new ApiFehler(422, "Für eine Auszahlung hinterlegen Sie bitte Ihre Bankverbindung.", null, "BANK_FEHLT");
        }
        double basis = punkte * EURO_PRO_PUNKT;
        double betrag = r2("GESUNDHEITSBUDGET".equals(art) ? basis * (1 + BUDGET_AUFSCHLAG / 100.0) : basis);
        bestaetigt.forEach(e -> {
            e.put("eingeloest", true);
            speichern(e);
        });
        ObjectNode daten = json.createObjectNode().put("punkte", punkte).put("jahr", (int) JsWerte.zahl(jahr)).put("art", art);
        ObjectNode v = vorgaenge.neu(b, "BONUS_AUSZAHLUNG", "Bonus" + ("AUSZAHLUNG".equals(art) ? "auszahlung" : " als Gesundheitsbudget") + " " + jahr, daten, null, betrag);
        v.put("zustaendig", "Leistungen");
        v.put("betragErstattet", betrag);
        vorgaenge.statusSetzen(v, "EINGEREICHT", "Prämie für " + punkte + " Punkte angefordert", b.vollerName());
        vorgaenge.statusSetzen(v, "GENEHMIGT", "Prämie über " + euro(betrag) + " freigegeben", "System");
        vorgaenge.eingangErfassen(v);
        postfach.nachricht(b, "Ihre Bonusprämie " + jahr, Postfach.anrede(b) + ",\n\nherzlichen Glückwunsch! Für " + punkte + " Punkte erhalten Sie " + euro(betrag)
                        + ("GESUNDHEITSBUDGET".equals(art) ? " als Gesundheitsbudget, das Sie für zusätzliche Gesundheitsleistungen einsetzen können."
                        : ". Der Betrag wird in den nächsten Tagen überwiesen.") + "\n\nIhr VitaPlus Bonusteam",
                Postfach.Optionen.von("BONUS", "VitaPlus Bonusprogramm").zumVorgang(v.path("id").asString()));
        return v;
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/bonus/teilnahme")
    @Transactional
    public Map<String, Object> teilnahme(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        JsonNode d = body == null ? json.createObjectNode() : body;
        boolean teilnehmend = JsWerte.wahr(b.profil.path("bonusTeilnahmeSeit"));
        if (JsWerte.wahr(d.path("teilnehmen"))) {
            if (teilnehmend) throw new ApiFehler(409, "Sie nehmen bereits am Bonusprogramm teil.");
            if (!JsWerte.wahr(d.path("einwilligung"))) throw new ApiFehler(400, "Bitte willigen Sie in die Verarbeitung Ihrer Bonusdaten ein.", "einwilligung");
            b.profil.put("bonusTeilnahmeSeit", zeit.heute().toString());
            einwilligungen.setzen(b.id, "BONUS_DATEN", true, "Online");
        } else {
            if (!teilnehmend) throw new ApiFehler(409, "Sie nehmen nicht am Bonusprogramm teil.");
            b.profil.remove("bonusTeilnahmeSeit");
        }
        benutzer.speichern(b);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("teilnahmeSeit", b.profilText("bonusTeilnahmeSeit"));
        return m;
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/vorsorge")
    public List<Map<String, Object>> vorsorge(Anfragekontext k) {
        Benutzer b = k.angemeldet();
        int alter = Datum.alterAm(b.geburtsdatum.toString(), zeit.heute());
        String jahr = String.valueOf(zeit.heute().getYear());
        List<ObjectNode> eintraege = eintraege(b.id);
        List<Map<String, Object>> l = new ArrayList<>();
        List<Vorsorge> alle = new ArrayList<>(VORSORGE);
        alle.addAll(IMPFUNGEN);
        for (Vorsorge v : alle) {
            if (alter < v.ab() || alter > v.bis() || (v.geschlecht() != null && !v.geschlecht().equals(b.profilText("anrede")))) continue;
            if ("IMPF_MASERN".equals(v.code()) && b.geburtsdatum.getYear() <= 1970) continue;
            boolean impfung = "IMPFUNG".equals(v.bonus());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", v.code());
            m.put("art", impfung ? "IMPFUNG" : "UNTERSUCHUNG");
            m.put("titel", v.titel());
            m.put("ab", v.ab());
            m.put("bis", v.bis());
            m.put("intervall", v.intervall());
            m.put("bonus", v.bonus());
            if (v.geschlecht() != null) m.put("geschlecht", v.geschlecht());
            // Impfungen mit mehrjährigem Abstand lassen sich nicht aus Bonuseinträgen ablesen: Impfstatus prüfen (erledigt nur jährliche Impfungen)
            boolean jaehrlich = !impfung || v.intervall().startsWith("jährlich");
            m.put("erledigtImJahr", jaehrlich && v.bonus() != null && eintraege.stream().anyMatch(e -> v.bonus().equals(e.path("code").asString()) && e.path("datum").asString().startsWith(jahr)));
            Optional<Massnahme> mass = v.bonus() == null ? Optional.empty() : KATALOG.stream().filter(x -> x.code().equals(v.bonus())).findFirst();
            m.put("bonuspunkte", mass.map(Massnahme::punkte).orElse(null));
            l.add(m);
        }
        return l;
    }
}
