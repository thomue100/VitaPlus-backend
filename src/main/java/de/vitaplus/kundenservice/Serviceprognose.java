package de.vitaplus.kundenservice;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import de.vitaplus.assistenz.Aufkommensprognose;
import de.vitaplus.assistenz.KiProtokoll;
import de.vitaplus.assistenz.KiVerzeichnis;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Kalender;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kundenservice.internal.KundenRepository;
import de.vitaplus.vertrieb.Partnerverwaltung;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * VitaSale Modul 8: Prognose des Serviceaufkommens. Kontakte je Arbeitstag und Kanal für die nächsten vier Wochen mit Spanne
 * (siehe {@link Aufkommensprognose}) und daraus der Personalbedarf je Tag: Plätze für die Telefonie in der Spitzenstunde nach Erlang C
 * (Service-Level-Ziel des Servicecenters) und Arbeitsstunden für alle Kanäle nach den Planungsannahmen. Nur Gesamtwerte des
 * Kundenservice, keine Werte je Person. Die Prognose ist ein KI-Vorschlag: Die Teamleitung übernimmt sie als Planung, ändert den
 * Bedarf einzelner Tage (mit Begründung) oder lehnt sie ab – jede Entscheidung steht im KI-Protokoll.
 */
@Service
public class Serviceprognose {

    public static final String OBJEKT = "SERVICEPROGNOSE";
    private static final String EINSTELLUNG = "prognose";
    public static final int HORIZONT_TAGE = 28;
    private static final int VERLAUF_TAGE = 730;

    /** Bearbeitungszeit je schriftlichem oder persönlichem Kontakt in Minuten (Standard der Planungsannahmen). */
    static final Map<String, Integer> BEARBEITUNG_MIN = bearbeitung();

    private static Map<String, Integer> bearbeitung() {
        Map<String, Integer> m = new LinkedHashMap<>();
        m.put("EMAIL", 8);
        m.put("WEBSITE", 8);
        m.put("LIVECHAT", 6);
        m.put("CHATBOT", 6);
        m.put("APP", 8);
        m.put("BRIEF", 10);
        m.put("DIGITALER_POSTEINGANG", 6);
        m.put("GESCHAEFTSSTELLE", 15);
        m.put("VIDEO", 12);
        m.put("SMS", 3);
        return java.util.Collections.unmodifiableMap(m);
    }

    /** Planungsannahmen mit Grenzen (Standard, kleinster, größter Wert). */
    record Grenze(double standard, double min, double max, String text) {
    }

    static final Map<String, Grenze> ANNAHMEN = Map.of(
            "nachbearbeitungSek", new Grenze(60, 0, 900, "Die Nachbearbeitung je Anruf"),
            "spitzenstundeProzent", new Grenze(14, 5, 40, "Der Anteil der Spitzenstunde"),
            "produktiveStunden", new Grenze(6, 1, 10, "Die produktiven Stunden je Person und Tag"),
            "abwesenheitProzent", new Grenze(12, 0, 50, "Die Abwesenheitsquote"),
            "auslastungProzent", new Grenze(85, 50, 100, "Die Auslastung am Telefon"));
    static final double BEARBEITUNG_STANDARD_MIN = 8;

    private final Servicecenter servicecenter;
    private final KundenRepository repo;
    private final KiProtokoll kiProtokoll;
    private final Partnerverwaltung revision;
    private final JsonMapper json;
    private final Zeit zeit;

    public Serviceprognose(Servicecenter servicecenter, KundenRepository repo, KiProtokoll kiProtokoll, Partnerverwaltung revision, JsonMapper json, Zeit zeit) {
        this.servicecenter = servicecenter;
        this.repo = repo;
        this.kiProtokoll = kiProtokoll;
        this.revision = revision;
        this.json = json;
        this.zeit = zeit;
    }

    private static String t(JsonNode n, String feld) {
        JsonNode x = n.path(feld);
        return x.isString() ? x.asString().strip() : "";
    }

    private static boolean teamleitung(Benutzer b) {
        return Benutzer.TEAMLEITER.equals(b.rolle);
    }

    // ------------------------------------------------------------------ Planungsannahmen

    private ObjectNode annahmen() {
        JsonNode e = repo.einstellung(EINSTELLUNG).orElse(null);
        ObjectNode a = json.createObjectNode();
        ANNAHMEN.forEach((k, g) -> a.put(k, e != null && e.path(k).isNumber() ? e.path(k).asDouble() : g.standard()));
        ObjectNode bm = a.putObject("bearbeitungMin");
        BEARBEITUNG_MIN.forEach((k, v) -> bm.put(k, e != null && e.path("bearbeitungMin").path(k).isNumber() ? e.path("bearbeitungMin").path(k).asInt() : v));
        if (e != null && e.has("geaendert")) a.set("geaendert", e.path("geaendert").deepCopy());
        return a;
    }

    /** Planungsannahmen ändern (Teamleitung, CRM-Administration); jede Änderung im Revisionsprotokoll. */
    @Transactional
    public ObjectNode annahmenSetzen(JsonNode d, Benutzer b) {
        if (d == null) throw new ApiFehler(400, "Die Anfrage ist unvollständig.");
        ObjectNode a = annahmen();
        a.remove("geaendert");
        for (var e : ANNAHMEN.entrySet()) {
            JsonNode x = d.path(e.getKey());
            if (x.isMissingNode() || x.isNull()) continue;
            Grenze g = e.getValue();
            if (!x.isNumber() || x.asDouble() < g.min() || x.asDouble() > g.max()) {
                throw new ApiFehler(400, g.text() + " liegt zwischen " + zahl(g.min()) + " und " + zahl(g.max()) + ".", e.getKey());
            }
            a.put(e.getKey(), Math.round(x.asDouble() * 10) / 10.0);
        }
        for (var e : d.path("bearbeitungMin").properties()) {
            if (!BEARBEITUNG_MIN.containsKey(e.getKey())) throw new ApiFehler(400, "Unbekannter Kanal.", "bearbeitungMin");
            JsonNode x = e.getValue();
            if (!x.isIntegralNumber() || x.asInt() < 1 || x.asInt() > 120) {
                throw new ApiFehler(400, "Die Bearbeitungszeit beträgt 1 bis 120 Minuten.", "bearbeitungMin." + e.getKey());
            }
            ((ObjectNode) a.path("bearbeitungMin")).put(e.getKey(), x.asInt());
        }
        a.putObject("geaendert").put("am", zeit.jetztIso()).put("von", b.vollerName());
        repo.einstellungSetzen(EINSTELLUNG, a);
        revision.revisionEintragen("SERVICECENTER", EINSTELLUNG, "PLANUNGSANNAHMEN_GEAENDERT", b,
                "Nachbearbeitung " + zahl(a.path("nachbearbeitungSek").asDouble()) + " s, Spitzenstunde " + zahl(a.path("spitzenstundeProzent").asDouble())
                        + " %, produktiv " + zahl(a.path("produktiveStunden").asDouble()) + " h, Abwesenheit " + zahl(a.path("abwesenheitProzent").asDouble())
                        + " %, Auslastung " + zahl(a.path("auslastungProzent").asDouble()) + " %", null);
        return prognose(b);
    }

    private static String zahl(double x) {
        return x == Math.rint(x) ? String.valueOf((long) x) : String.format(Locale.ROOT, "%.1f", x).replace('.', ',');
    }

    // ------------------------------------------------------------------ Prognose

    private record Rechnung(ObjectNode ausgabe, List<String> begruendung, ObjectNode personen, LocalDate von, LocalDate bis) {
    }

    // feste Namen statt Locale (im Native Image fehlen Ländereinstellungen)
    private static final String[] WT_KURZ = {"Mo.", "Di.", "Mi.", "Do.", "Fr.", "Sa.", "So."};
    private static final String[] WT_LANG = {"Montag", "Dienstag", "Mittwoch", "Donnerstag", "Freitag", "Samstag", "Sonntag"};
    private static final String[] MONATE = {"Januar", "Februar", "März", "April", "Mai", "Juni", "Juli", "August", "September", "Oktober", "November", "Dezember"};

    private static String prozent(double faktor) {
        long p = Math.round((faktor - 1) * 100);
        return (p > 0 ? "+" : p < 0 ? "−" : "±") + Math.abs(p) + " %";
    }

    private Rechnung rechnen() {
        LocalDate heute = zeit.heute(), stichtag = heute.minusDays(1);
        Map<LocalDate, ObjectNode> werte = servicecenter.gesamtwerte(heute.minusDays(VERLAUF_TAGE), stichtag);
        Map<LocalDate, ObjectNode> verlauf = new TreeMap<>();
        werte.forEach((d, w) -> { if (Kalender.istArbeitstag(d, Kalender.STANDARD)) verlauf.put(d, w); });
        List<LocalDate> zieltage = new ArrayList<>();
        for (LocalDate d = heute; d.isBefore(heute.plusDays(HORIZONT_TAGE)); d = d.plusDays(1)) if (Kalender.istArbeitstag(d, Kalender.STANDARD)) zieltage.add(d);
        ObjectNode a = annahmen();
        Servicecenterregeln.Ziele ziele = servicecenter.ziele();

        // Kanäle mit nennenswertem Aufkommen im letzten halben Jahr, Telefon zuerst
        Map<String, Double> summe = new LinkedHashMap<>();
        verlauf.forEach((d, w) -> {
            if (d.isAfter(stichtag.minusWeeks(26))) for (var e : w.path("kanaele").properties()) summe.merge(e.getKey(), e.getValue().asDouble(), Double::sum);
        });
        long halbjahr = verlauf.keySet().stream().filter(d -> d.isAfter(stichtag.minusWeeks(26))).count();
        List<String> kanaele = new ArrayList<>(summe.entrySet().stream().filter(e -> halbjahr > 0 && e.getValue() / halbjahr >= 1)
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed()).map(Map.Entry::getKey).toList());
        if (kanaele.remove("TELEFON")) kanaele.addFirst("TELEFON");

        Map<String, Aufkommensprognose.Ergebnis> je = new LinkedHashMap<>();
        for (String k : kanaele) {
            Map<LocalDate, Double> reihe = new TreeMap<>();
            verlauf.forEach((d, w) -> reihe.put(d, w.path("kanaele").path(k).asDouble(0)));
            je.put(k, Aufkommensprognose.prognostizieren(reihe, zieltage, stichtag));
        }
        Map<LocalDate, Double> gesamtReihe = new TreeMap<>();
        verlauf.forEach((d, w) -> {
            double s = 0;
            for (String k : kanaele) s += w.path("kanaele").path(k).asDouble(0);
            gesamtReihe.put(d, s);
        });
        Aufkommensprognose.Ergebnis gesamt = Aufkommensprognose.prognostizieren(gesamtReihe, zieltage, stichtag);

        // Bearbeitungszeit am Telefon aus den letzten 8 Wochen
        long gz = 0, gs = 0;
        for (var e : verlauf.entrySet()) {
            if (!e.getKey().isAfter(stichtag.minusWeeks(8))) continue;
            gz += e.getValue().path("gespraechszeitSek").asLong(0);
            gs += e.getValue().path("gespraeche").asLong(0);
        }
        double gespraechSek = gs > 0 ? (double) gz / gs : 300;
        double aht = gespraechSek + a.path("nachbearbeitungSek").asDouble();
        double spitze = a.path("spitzenstundeProzent").asDouble() / 100, produktiv = a.path("produktiveStunden").asDouble();
        double abwesenheit = a.path("abwesenheitProzent").asDouble() / 100, auslastung = a.path("auslastungProzent").asDouble() / 100;
        int besetzung = servicecenter.mitarbeitende().size();

        ObjectNode o = json.createObjectNode();
        o.put("stand", zeit.jetztIso()).put("stichtag", stichtag.toString()).put("von", heute.toString())
                .put("bis", heute.plusDays(HORIZONT_TAGE - 1).toString()).put("horizontTage", HORIZONT_TAGE).put("modell", Aufkommensprognose.VERFAHREN)
                .put("besetzung", besetzung).put("verlaufTage", verlauf.size());
        ArrayNode tage = o.putArray("tage");
        ObjectNode personen = json.createObjectNode();
        int ueber = 0;
        for (int i = 0; i < zieltage.size(); i++) {
            LocalDate d = zieltage.get(i);
            ObjectNode t = tage.addObject().put("tag", d.toString()).put("wochentag", WT_KURZ[d.getDayOfWeek().getValue() - 1]);
            ObjectNode kn = t.putObject("kanaele");
            double summeTag = 0, schriftlichStunden = 0, anrufe = 0;
            for (String k : kanaele) {
                double w = je.get(k).tage().get(i).wert();
                kn.put(k, Math.round(w));
                summeTag += w;
                if ("TELEFON".equals(k)) anrufe = w;
                else schriftlichStunden += w * a.path("bearbeitungMin").path(k).asDouble(BEARBEITUNG_STANDARD_MIN) / 60.0;
            }
            double unten = summeTag * gesamt.faktorUnten(), oben = summeTag * gesamt.faktorOben();
            int plaetze = Aufkommensprognose.plaetze(anrufe * spitze, aht, ziele.slProzent(), ziele.slSekunden());
            double telefonStunden = anrufe * aht / 3600.0 / auslastung;
            double stunden = telefonStunden + schriftlichStunden;
            int bedarf = (int) Math.ceil(Math.max(plaetze, stunden / produktiv) / (1 - abwesenheit));
            t.put("gesamt", Math.round(summeTag)).put("unten", Math.round(unten)).put("oben", Math.round(oben)).put("anrufe", Math.round(anrufe))
                    .put("plaetzeSpitze", plaetze).put("stunden", Math.round(stunden * 10) / 10.0).put("personen", bedarf).put("ueberBesetzung", bedarf > besetzung);
            personen.put(d.toString(), bedarf);
            if (bedarf > besetzung) ueber++;
        }

        // Erklärung je Kanal
        ArrayNode kl = o.putArray("kanaele");
        for (String k : kanaele) {
            Aufkommensprognose.Ergebnis r = je.get(k);
            kl.add(erklaerung(k, Kontaktregeln.KANAELE.getOrDefault(k, k), r));
        }
        o.set("gesamtErklaerung", erklaerung("GESAMT", "Alle Kanäle", gesamt));
        ArrayNode rb = o.putArray("rueckblick");
        for (Aufkommensprognose.Rueckblick x : gesamt.rueckblick()) rb.addObject().put("tag", x.tag().toString()).put("prognose", Math.round(x.prognose())).put("ist", Math.round(x.ist()));
        if (gesamt.abweichungProzent() != null) o.put("abweichungProzent", gesamt.abweichungProzent());
        o.put("spanneUnten", Math.round((gesamt.faktorUnten() - 1) * 100)).put("spanneOben", Math.round((gesamt.faktorOben() - 1) * 100));
        o.put("tageUeberBesetzung", ueber);
        o.put("bearbeitungszeitTelefonSek", Math.round(aht)).put("gespraechszeitSek", Math.round(gespraechSek));
        o.set("annahmen", a);
        o.putObject("ziele").put("slProzent", ziele.slProzent()).put("slSekunden", ziele.slSekunden());

        List<String> begruendung = new ArrayList<>();
        Aufkommensprognose.Erklaerung g = gesamt.erklaerung();
        begruendung.add("Grundniveau " + Math.round(g.niveau()) + " Kontakte je Arbeitstag (letzte 4 Wochen, bereinigt um Wochentag und Monat)");
        begruendung.add(g.mitEntwicklung() ? "Entwicklung zum Vorjahr " + prozent(1 + g.entwicklungProJahr()) + " im Jahr" : "Ohne Vorjahresvergleich (Verlauf kürzer als ein Jahr)");
        DayOfWeek staerkster = g.wochentag().entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(DayOfWeek.MONDAY);
        DayOfWeek schwaechster = g.wochentag().entrySet().stream().min(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(DayOfWeek.FRIDAY);
        begruendung.add("Wochentag: " + WT_LANG[staerkster.getValue() - 1] + " " + prozent(g.wochentag().getOrDefault(staerkster, 1.0)) + ", "
                + WT_LANG[schwaechster.getValue() - 1] + " " + prozent(g.wochentag().getOrDefault(schwaechster, 1.0)));
        if (g.mitSaison()) {
            java.util.Set<Integer> monate = new java.util.TreeSet<>();
            for (LocalDate d : zieltage) monate.add(d.getMonthValue());
            List<String> ms = new ArrayList<>();
            for (int m : monate) ms.add(MONATE[m - 1] + " " + prozent(g.monat().getOrDefault(m, 1.0)));
            begruendung.add("Jahreszeit (aus den letzten 12 Monaten): " + String.join(", ", ms));
        } else {
            begruendung.add("Ohne Jahreszeit (Verlauf kürzer als " + Aufkommensprognose.MIN_TAGE_SAISON + " Tage)");
        }
        begruendung.add(gesamt.abweichungProzent() == null ? "Güte noch nicht messbar (zu kurzer Verlauf)"
                : "Rückblick: mittlere Abweichung " + zahl(gesamt.abweichungProzent()) + " %; Spanne " + prozent(gesamt.faktorUnten()) + " bis " + prozent(gesamt.faktorOben()));
        begruendung.add("Personalbedarf: Telefon nach Erlang C (Spitzenstunde " + zahl(spitze * 100) + " % der Anrufe, " + Math.round(aht) + " s je Anruf, Ziel "
                + ziele.slProzent() + " % in " + ziele.slSekunden() + " s), schriftliche Kanäle nach Bearbeitungszeit, " + zahl(produktiv) + " produktive Stunden, "
                + zahl(abwesenheit * 100) + " % Abwesenheit");
        o.set("begruendung", json.valueToTree(begruendung));
        return new Rechnung(o, begruendung, personen, heute, heute.plusDays(HORIZONT_TAGE - 1));
    }

    private ObjectNode erklaerung(String code, String name, Aufkommensprognose.Ergebnis r) {
        Aufkommensprognose.Erklaerung e = r.erklaerung();
        ObjectNode x = json.createObjectNode().put("code", code).put("name", name).put("niveau", Math.round(e.niveau() * 10) / 10.0)
                .put("entwicklungProzent", Math.round(e.entwicklungProJahr() * 1000) / 10.0).put("mitEntwicklung", e.mitEntwicklung()).put("mitSaison", e.mitSaison());
        ObjectNode wt = x.putObject("wochentag");
        e.wochentag().forEach((d, f) -> wt.put(WT_KURZ[d.getValue() - 1], Math.round(f * 100) / 100.0));
        ObjectNode mo = x.putObject("monat");
        e.monat().forEach((m, f) -> mo.put(String.valueOf(m), Math.round(f * 100) / 100.0));
        if (r.abweichungProzent() != null) x.put("abweichungProzent", r.abweichungProzent());
        return x;
    }

    /** Laufende Planung: die letzte Entscheidung der Teamleitung zu einem Zeitraum, der noch nicht vorbei ist. */
    private ObjectNode planung() {
        LocalDate heute = zeit.heute();
        for (ObjectNode v : kiProtokoll.neueste(KiVerzeichnis.PROGNOSE, 20)) {
            if (KiProtokoll.OFFEN.equals(t(v, "status"))) continue;
            if (LocalDate.parse(t(v.path("vorschlag"), "bis")).isBefore(heute)) continue;
            ObjectNode p = json.createObjectNode().put("kiId", t(v, "id")).put("status", t(v, "status"))
                    .put("statusText", KiProtokoll.STATUS.getOrDefault(t(v, "status"), t(v, "status")))
                    .put("am", t(v.path("entscheidung"), "am")).put("von", t(v.path("entscheidung"), "von")).put("grund", t(v.path("entscheidung"), "grund"))
                    .put("vonTag", t(v.path("vorschlag"), "von")).put("bisTag", t(v.path("vorschlag"), "bis"));
            if (!KiProtokoll.ABGELEHNT.equals(t(v, "status"))) {
                ObjectNode tage = v.path("vorschlag").path("personen").isObject() ? (ObjectNode) v.path("vorschlag").path("personen").deepCopy() : json.createObjectNode();
                JsonNode geaendert = v.path("entscheidung").path("wert").path("tage");
                for (var e : geaendert.properties()) tage.put(e.getKey(), e.getValue().asInt());
                p.set("personen", tage);
                p.set("geaendert", geaendert.isObject() ? geaendert.deepCopy() : json.createObjectNode());
            }
            return p;
        }
        return null;
    }

    /** Prognose mit Erklärung, Rückblick, Planungsannahmen und laufender Planung. */
    @Transactional
    public ObjectNode prognose(Benutzer b) {
        ObjectNode o = rechnen().ausgabe();
        ObjectNode p = planung();
        if (p != null) o.set("planung", p);
        o.putObject("rechte").put("entscheiden", teamleitung(b)).put("annahmen", teamleitung(b) || Benutzer.CRM_ADMINISTRATOR.equals(b.rolle));
        o.set("bearbeitungKanaele", json.valueToTree(BEARBEITUNG_MIN.keySet().stream().collect(java.util.stream.Collectors.toMap(k -> k,
                k -> Kontaktregeln.KANAELE.getOrDefault(k, k), (x, y) -> x, LinkedHashMap::new))));
        return o;
    }

    /**
     * Entscheidung der Teamleitung über die aktuelle Prognose: übernehmen, mit geändertem Bedarf einzelner Tage übernehmen (mit
     * Begründung) oder ablehnen (mit Begründung). Vorschlag und Entscheidung stehen im KI-Protokoll – ohne Personenbezug.
     */
    @Transactional
    public ObjectNode entscheiden(JsonNode d, Benutzer b) {
        if (!teamleitung(b)) throw new ApiFehler(403, "Über die Personalplanung entscheidet die Teamleitung.", null, "KEINE_BERECHTIGUNG");
        if (d == null) throw new ApiFehler(400, "Die Anfrage ist unvollständig.");
        String entscheidung = t(d, "entscheidung"), grund = t(d, "grund");
        Rechnung r = rechnen();
        ObjectNode wert = null;
        if (KiProtokoll.GEAENDERT.equals(entscheidung)) {
            JsonNode tage = d.path("tage");
            if (!tage.isObject() || tage.isEmpty()) throw new ApiFehler(400, "Bitte ändern Sie den Bedarf mindestens eines Tages.", "tage");
            wert = json.createObjectNode();
            ObjectNode w = wert.putObject("tage");
            for (var e : tage.properties()) {
                if (!r.personen().has(e.getKey())) throw new ApiFehler(400, "Der " + e.getKey() + " liegt nicht im Planungszeitraum.", "tage");
                JsonNode x = e.getValue();
                if (!x.isIntegralNumber() || x.asInt() < 0 || x.asInt() > 500) throw new ApiFehler(400, "Bitte geben Sie den Bedarf als ganze Zahl an.", "tage." + e.getKey());
                if (x.asInt() != r.personen().path(e.getKey()).asInt()) w.put(e.getKey(), x.asInt());
            }
            if (w.isEmpty()) throw new ApiFehler(400, "Der Bedarf entspricht der Prognose – bitte übernehmen Sie sie unverändert.", "tage");
            if (grund.isEmpty()) throw new ApiFehler(400, "Bitte begründen Sie die Änderung (z. B. Schulung, Werbeaktion, Systemumstellung).", "grund");
        } else if (KiProtokoll.ABGELEHNT.equals(entscheidung)) {
            if (grund.isEmpty()) throw new ApiFehler(400, "Bitte begründen Sie die Ablehnung.", "grund");
        } else if (!KiProtokoll.UEBERNOMMEN.equals(entscheidung)) {
            throw new ApiFehler(400, "Bitte übernehmen, ändern oder lehnen Sie die Prognose ab.", "entscheidung");
        }
        ObjectNode vorschlag = json.createObjectNode().put("von", r.von().toString()).put("bis", r.bis().toString());
        vorschlag.set("personen", r.personen());
        vorschlag.put("kontakte", r.ausgabe().path("tage").valueStream().mapToLong(x -> x.path("gesamt").asLong()).sum());
        int hoechst = r.ausgabe().path("tage").valueStream().mapToInt(x -> x.path("personen").asInt()).max().orElse(0);
        vorschlag.put("text", "Personalplanung " + Datum.format(r.von().toString()) + " – " + Datum.format(r.bis().toString()) + ": "
                + vorschlag.path("kontakte").asLong() + " Kontakte, höchster Bedarf " + hoechst + " Personen");
        ObjectNode p = kiProtokoll.erfassen(KiVerzeichnis.PROGNOSE, OBJEKT, r.von().toString(), vorschlag, r.begruendung(), Aufkommensprognose.VERFAHREN);
        kiProtokoll.entscheiden(t(p, "id"), entscheidung, wert, grund.isEmpty() ? null : grund, b);
        revision.revisionEintragen("SERVICECENTER", "prognose", "PROGNOSE_" + entscheidung, b,
                "Personalplanung " + Datum.format(r.von().toString()) + " bis " + Datum.format(r.bis().toString()) + ": " + KiProtokoll.STATUS.get(entscheidung), null);
        return prognose(b);
    }
}
