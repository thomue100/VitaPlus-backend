package de.vitaplus.reporting;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.time.temporal.IsoFields;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Berichtsquelle;
import de.vitaplus.gemeinsam.Berichtsquelle.Fakt;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.Versand;
import de.vitaplus.reporting.Berichtsregeln.Art;
import de.vitaplus.reporting.Berichtsregeln.Bericht;
import de.vitaplus.reporting.Berichtsregeln.Kennzahl;
import de.vitaplus.reporting.Berichtsregeln.Zeitraum;
import de.vitaplus.reporting.internal.ReportingRepository;
import de.vitaplus.vertrieb.Partnerverwaltung;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Reporting (VitaSale Modul 9): rechnet die Standardberichte aus den anonymen Fakten der Fachmodule – Kennzahlen mit Vergleich zum
 * Vorzeitraum, Zeitreihe, Aufschlüsselung mit Drill-down bis zum Aggregat, Filter und CSV-Export; dazu persönliche Dashboards und
 * Berichtsabos, deren Stände in VitaSale abgelegt werden (ohne Zeitplaner: fällige Läufe beim nächsten Aufruf des Reportings).
 */
@Service
public class Reporting {

    private static final String OHNE = "Ohne Angabe";
    private static final LocalDate ANFANG = LocalDate.of(1900, 1, 1);
    private static final String[] MONATE = { "Jan.", "Feb.", "März", "Apr.", "Mai", "Juni", "Juli", "Aug.", "Sept.", "Okt.", "Nov.", "Dez." };
    private static final DateTimeFormatter TAG = DateTimeFormatter.ofPattern("dd.MM.yyyy");

    private final List<Berichtsquelle> quellen;
    private final ReportingRepository repo;
    private final BenutzerRepository benutzer;
    private final Partnerverwaltung revision;
    private final Versand versand;
    private final JsonMapper json;
    private final Zeit zeit;

    public Reporting(List<Berichtsquelle> quellen, ReportingRepository repo, BenutzerRepository benutzer, Partnerverwaltung revision, Versand versand,
                     JsonMapper json, Zeit zeit) {
        this.quellen = quellen;
        this.repo = repo;
        this.benutzer = benutzer;
        this.revision = revision;
        this.versand = versand;
        this.json = json;
        this.zeit = zeit;
    }

    // ------------------------------------------------------------------ Hilfen

    private static String t(JsonNode n, String feld) {
        JsonNode x = n.path(feld);
        return x.isMissingNode() || x.isNull() ? "" : x.asString("");
    }

    private static String datum(LocalDate d) {
        return d.format(TAG);
    }

    static String zeitraumText(Zeitraum z) {
        return datum(z.von()) + " – " + datum(z.bis());
    }

    private Bericht erlaubterBericht(String code, Benutzer b) {
        Bericht r = Berichtsregeln.bericht(code);
        if (r == null) throw new ApiFehler(404, "Diesen Bericht gibt es nicht.");
        if (!r.erlaubt(b)) throw new ApiFehler(403, "Dieser Bericht steht Ihrer Rolle nicht zur Verfügung.", null, "BERICHT_GESPERRT");
        return r;
    }

    private List<Bericht> erlaubte(Benutzer b) {
        return Berichtsregeln.BERICHTE.stream().filter(r -> r.erlaubt(b)).toList();
    }

    // ------------------------------------------------------------------ Katalog

    @Transactional
    public ObjectNode katalog(Benutzer b) {
        ausfuehren();
        ObjectNode o = json.createObjectNode();
        ArrayNode a = o.putArray("berichte");
        for (Bericht r : erlaubte(b)) a.add(berichtAnsicht(r));
        ObjectNode z = o.putObject("zeitraeume");
        Berichtsregeln.ZEITRAEUME.forEach(z::put);
        ObjectNode rh = o.putObject("rhythmen");
        Berichtsregeln.RHYTHMEN.forEach(rh::put);
        o.put("kleinzahl", Berichtsregeln.KLEINZAHL).put("maxTage", Berichtsregeln.MAX_TAGE).put("maxKacheln", Berichtsregeln.MAX_KACHELN)
                .put("heute", zeit.heute().toString()).put("alle", Benutzer.VERTRIEBSCONTROLLING.equals(b.rolle));
        return o;
    }

    private ObjectNode berichtAnsicht(Bericht r) {
        ObjectNode o = json.createObjectNode();
        o.put("code", r.code()).put("titel", r.titel()).put("bereich", r.bereich()).put("beschreibung", r.beschreibung());
        if (r.hinweis() != null) o.put("hinweis", r.hinweis());
        if (r.maxTage() > 0) o.put("maxTage", r.maxTage());
        ArrayNode k = o.putArray("kennzahlen");
        for (Kennzahl x : r.kennzahlen()) {
            ObjectNode e = k.addObject().put("code", x.code()).put("titel", x.titel()).put("einheit", x.einheit());
            if (x.mindestText() != null) e.put("mindest", x.mindestText());
        }
        ArrayNode m = o.putArray("merkmale");
        for (String x : r.merkmale()) m.addObject().put("code", x).put("titel", Berichtsregeln.MERKMALE.get(x)).put("organisation", Berichtsregeln.ORGANISATION.contains(x));
        return o;
    }

    // ------------------------------------------------------------------ Zeitraum

    public Zeitraum zeitraum(String code, String von, String bis) {
        LocalDate heute = zeit.heute();
        String c = code == null || code.isBlank() ? (von != null && !von.isBlank() ? "FREI" : "LETZTE_30") : code;
        if (!Berichtsregeln.ZEITRAEUME.containsKey(c)) throw new ApiFehler(400, "Bitte wählen Sie einen Zeitraum.", "zeitraum");
        if (!"FREI".equals(c)) return Berichtsregeln.zeitraum(c, heute);
        LocalDate a = tag(von, "von"), e = tag(bis, "bis");
        if (e.isAfter(heute)) throw new ApiFehler(400, "Das Ende des Zeitraums darf nicht in der Zukunft liegen.", "bis");
        if (a.isAfter(e)) throw new ApiFehler(400, "Der Beginn muss vor dem Ende liegen.", "von");
        Zeitraum z = new Zeitraum("FREI", a, e);
        if (z.tage() > Berichtsregeln.MAX_TAGE) throw new ApiFehler(400, "Ein Bericht umfasst höchstens 24 Monate.", "von");
        return z;
    }

    private static LocalDate tag(String s, String feld) {
        try {
            return LocalDate.parse(s == null ? "" : s.strip());
        } catch (RuntimeException e) {
            throw new ApiFehler(400, "Bitte geben Sie ein gültiges Datum an.", feld);
        }
    }

    /** Berichte mit kürzerer Datenhaltung (Produktivität: 90 Tage) auf das Fenster begrenzen */
    private Zeitraum begrenzt(Bericht r, Zeitraum z, List<String> hinweise) {
        if (r.maxTage() <= 0) return z;
        LocalDate fruehest = zeit.heute().minusDays(r.maxTage() - 1L);
        if (!z.von().isBefore(fruehest)) return z;
        if (z.bis().isBefore(fruehest)) {
            hinweise.add("Für diesen Zeitraum gibt es keine Werte mehr: Tageswerte je Person werden nach " + r.maxTage() + " Tagen gelöscht.");
            return z;
        }
        hinweise.add("Auf die letzten " + r.maxTage() + " Tage begrenzt (ab " + datum(fruehest) + "): Tageswerte je Person werden danach gelöscht.");
        return new Zeitraum(z.code(), fruehest, z.bis());
    }

    // ------------------------------------------------------------------ Fakten und Kennzahlen

    /** Fakten je Thema für den Bericht (mit Vorzeitraum; kumulierte Kennzahlen ab Anfang) */
    private Map<String, List<Fakt>> fakten(Bericht r, LocalDate von, LocalDate bis) {
        boolean kumuliert = r.kennzahlen().stream().anyMatch(k -> k.art() == Art.KUMULIERT);
        Map<String, List<Fakt>> m = new LinkedHashMap<>();
        for (String thema : r.themen()) {
            List<Fakt> l = new ArrayList<>();
            for (Berichtsquelle q : quellen) if (q.themen().contains(thema)) l.addAll(q.fakten(thema, kumuliert ? ANFANG : von, bis));
            m.put(thema, l);
        }
        return m;
    }

    private static String merkmal(Fakt f, String m) {
        String v = f.merkmale().get(m);
        return v == null || v.isEmpty() ? OHNE : v;
    }

    /** Filter anwenden: Fakten eines Themas mit dem Merkmal müssen passen; Themen ohne das Merkmal bleiben (ihre Kennzahlen sind dann nicht aufschlüsselbar) */
    private static Map<String, List<Fakt>> gefiltert(Map<String, List<Fakt>> alle, Map<String, String> filter) {
        if (filter.isEmpty()) return alle;
        Map<String, List<Fakt>> m = new LinkedHashMap<>();
        alle.forEach((thema, l) -> {
            Set<String> eigene = Berichtsregeln.THEMEN_MERKMALE.getOrDefault(thema, Set.of());
            m.put(thema, l.stream().filter(f -> filter.entrySet().stream().allMatch(e -> !eigene.contains(e.getKey()) || e.getValue().equals(merkmal(f, e.getKey())))).toList());
        });
        return m;
    }

    /** Ergebnis einer Kennzahl in einer Zelle: Wert oder Grund, warum keiner angezeigt wird */
    record Wert(Double wert, String grund, String text) {
        static final Wert NICHT_ANWENDBAR = new Wert(null, "NICHT_ANWENDBAR", "–");
    }

    private static double summe(Map<String, List<Fakt>> d, String schluessel, LocalDate von, LocalDate bis) {
        int i = schluessel.indexOf('.');
        String thema = schluessel.substring(0, i), wert = schluessel.substring(i + 1);
        double s = 0;
        for (Fakt f : d.getOrDefault(thema, List.of())) {
            if ((von != null && f.tag().isBefore(von)) || f.tag().isAfter(bis)) continue;
            Double x = f.werte().get(wert);
            if (x != null) s += x;
        }
        return s;
    }

    private static long tageMitWerten(Map<String, List<Fakt>> d, String thema, LocalDate von, LocalDate bis) {
        Set<LocalDate> s = new HashSet<>();
        for (Fakt f : d.getOrDefault(thema, List.of())) if (!f.tag().isBefore(von) && !f.tag().isAfter(bis)) s.add(f.tag());
        return s.size();
    }

    private static double runden(double x, String einheit) {
        double f = switch (einheit) {
            case "ANZAHL", "SEKUNDEN" -> 1;
            case "EURO" -> 100;
            default -> 10;
        };
        return Math.round(x * f) / f;
    }

    /**
     * Kennzahl rechnen. {@code zelle}: Aufschlüsselung oder gefilterter Wert – dann werden 1 bis 4 Fälle ausgeblendet.
     * {@code merkmale}: Merkmale, nach denen gefiltert bzw. aufgeschlüsselt ist (die Themen der Kennzahl müssen sie tragen).
     */
    static Wert rechnen(Kennzahl k, Map<String, List<Fakt>> d, LocalDate von, LocalDate bis, boolean zelle, Set<String> merkmale) {
        for (String thema : k.themen()) {
            if (!Berichtsregeln.THEMEN_MERKMALE.getOrDefault(thema, Set.of()).containsAll(merkmale)) return Wert.NICHT_ANWENDBAR;
        }
        if (k.mindestWert() != null && summe(d, k.mindestWert(), von, bis) < k.mindest()) return new Wert(null, "MINDEST", k.mindestText());
        Double w;
        switch (k.art()) {
            case SUMME -> w = summe(d, k.zaehler(), von, bis);
            case KUMULIERT -> w = summe(d, k.zaehler(), null, bis);
            case DIFFERENZ -> w = summe(d, k.zaehler(), von, bis) - summe(d, k.nenner(), von, bis);
            case TAGESMITTEL -> {
                long tage = tageMitWerten(d, k.fallthema(), von, bis);
                w = tage == 0 ? null : summe(d, k.zaehler(), von, bis) / tage;
            }
            default -> {
                double n = summe(d, k.nenner(), von, bis);
                w = n == 0 ? null : summe(d, k.zaehler(), von, bis) / n * k.faktor();
            }
        }
        if (zelle) {
            double faelle = k.art() == Art.KUMULIERT ? (w == null ? 0 : w) : summe(d, k.fallthema() + ".faelle", von, bis);
            if (faelle >= 1 && faelle < Berichtsregeln.KLEINZAHL) return new Wert(null, "KLEINZAHL", "< " + Berichtsregeln.KLEINZAHL);
        }
        if (w == null) return new Wert(null, "KEINE_DATEN", "–");
        return new Wert(runden(w, k.einheit()), null, null);
    }

    private ObjectNode wertJson(Wert w) {
        ObjectNode o = json.createObjectNode();
        if (w.wert() == null) o.putNull("wert");
        else o.put("wert", w.wert());
        if (w.grund() != null) o.put("grund", w.grund()).put("text", w.text());
        return o;
    }

    // ------------------------------------------------------------------ Auswertung

    /** Filter aus Parametern der Form {@code merkmal:wert} */
    public Map<String, String> filter(Bericht r, List<String> parameter) {
        Map<String, String> m = new LinkedHashMap<>();
        if (parameter == null) return m;
        for (String p : parameter) {
            if (p == null || p.isBlank()) continue;
            int i = p.indexOf(':');
            String merkmal = i < 0 ? p : p.substring(0, i), wert = i < 0 ? "" : p.substring(i + 1);
            if (!r.merkmale().contains(merkmal) || wert.isBlank()) throw new ApiFehler(400, "Nach diesem Merkmal lässt sich der Bericht nicht filtern.", "filter");
            m.put(merkmal, wert);
        }
        return m;
    }

    @Transactional
    public ObjectNode auswertung(String code, Zeitraum z, List<String> filterParameter, String nach, Benutzer b) {
        ausfuehren();
        Bericht r = erlaubterBericht(code, b);
        return auswerten(r, z, filter(r, filterParameter), nach);
    }

    ObjectNode auswerten(Bericht r, Zeitraum gewaehlt, Map<String, String> filter, String nach) {
        List<String> hinweise = new ArrayList<>();
        Zeitraum z = begrenzt(r, gewaehlt, hinweise);
        Zeitraum vorher = z.vorher();
        if (nach != null && !nach.isBlank() && (!r.merkmale().contains(nach) || filter.containsKey(nach))) {
            throw new ApiFehler(400, "Nach diesem Merkmal lässt sich nicht weiter aufschlüsseln.", "nach");
        }
        Map<String, List<Fakt>> alle = fakten(r, vorher.von(), z.bis());
        Map<String, List<Fakt>> d = gefiltert(alle, filter);
        boolean gefiltert = !filter.isEmpty();
        Set<String> fm = filter.keySet();

        ObjectNode o = json.createObjectNode();
        o.set("bericht", berichtAnsicht(r));
        ObjectNode zr = o.putObject("zeitraum");
        zr.put("code", gewaehlt.code()).put("titel", Berichtsregeln.ZEITRAEUME.get(gewaehlt.code())).put("von", z.von().toString()).put("bis", z.bis().toString())
                .put("text", zeitraumText(z)).put("vorherVon", vorher.von().toString()).put("vorherBis", vorher.bis().toString()).put("vorherText", zeitraumText(vorher));
        o.put("stand", zeit.jetztIso());
        ObjectNode fo = o.putObject("filter");
        filter.forEach(fo::put);

        // Filterwerte: vorkommende Ausprägungen je Merkmal im Zeitraum (ohne Filter)
        ObjectNode fw = o.putObject("filterwerte");
        for (String m : r.merkmale()) {
            TreeSet<String> s = new TreeSet<>(java.text.Collator.getInstance(Locale.GERMAN));
            alle.forEach((thema, l) -> {
                if (!Berichtsregeln.THEMEN_MERKMALE.getOrDefault(thema, Set.of()).contains(m)) return;
                for (Fakt f : l) if (!f.tag().isBefore(ab(r, z)) && !f.tag().isAfter(z.bis())) s.add(merkmal(f, m));
            });
            ArrayNode a = fw.putArray(m);
            s.forEach(a::add);
        }

        // Kennzahlen mit Vorzeitraum
        ArrayNode kz = o.putArray("kennzahlen");
        for (Kennzahl k : r.kennzahlen()) {
            ObjectNode e = kz.addObject().put("code", k.code()).put("titel", k.titel()).put("einheit", k.einheit()).put("art", k.art().name());
            e.setAll(wertJson(rechnen(k, d, z.von(), z.bis(), gefiltert, fm)));
            Wert v = rechnen(k, d, vorher.von(), vorher.bis(), gefiltert, fm);
            if (v.wert() == null) e.putNull("vorher");
            else e.put("vorher", v.wert());
        }

        // Zeitreihe der Hauptkennzahl
        Kennzahl h = r.haupt();
        String raster = Berichtsregeln.raster(z.tage());
        ObjectNode zs = o.putObject("zeitreihe");
        zs.put("kennzahl", h.code()).put("titel", h.titel()).put("einheit", h.einheit()).put("raster", raster);
        ArrayNode pk = zs.putArray("punkte");
        for (LocalDate[] ab : abschnitte(z, raster)) {
            ObjectNode p = pk.addObject().put("von", ab[0].toString()).put("bis", ab[1].toString()).put("label", abschnittText(ab, raster));
            p.setAll(wertJson(rechnen(h, d, ab[0], ab[1], gefiltert, fm)));
        }

        // Aufschlüsselung (Drill-down bis zum Aggregat)
        String offen = r.merkmale().stream().filter(m -> !filter.containsKey(m)).findFirst().orElse(null);
        String n = nach == null || nach.isBlank() ? offen : nach;
        if (n != null) o.set("aufschluesselung", aufschluesselung(r, d, z, filter, n));
        if (r.merkmale().isEmpty()) hinweise.add("Dieser Bericht hat keine Aufschlüsselung (Gesamtwerte ohne Organisationsbezug).");
        if (r.hinweis() != null) hinweise.add(r.hinweis());
        ArrayNode hw = o.putArray("hinweise");
        hinweise.forEach(hw::add);
        return o;
    }

    private ObjectNode aufschluesselung(Bericht r, Map<String, List<Fakt>> d, Zeitraum z, Map<String, String> filter, String nach) {
        ObjectNode o = json.createObjectNode();
        o.put("merkmal", nach).put("titel", Berichtsregeln.MERKMALE.get(nach));
        Set<String> rest = new LinkedHashSet<>(r.merkmale());
        rest.removeAll(filter.keySet());
        rest.remove(nach);
        if (!rest.isEmpty()) o.put("weiter", rest.iterator().next());
        Set<String> dims = new HashSet<>(filter.keySet());
        dims.add(nach);
        Set<String> werte = new TreeSet<>(java.text.Collator.getInstance(Locale.GERMAN));
        d.forEach((thema, l) -> {
            if (!Berichtsregeln.THEMEN_MERKMALE.getOrDefault(thema, Set.of()).contains(nach)) return;
            for (Fakt f : l) if (!f.tag().isBefore(ab(r, z)) && !f.tag().isAfter(z.bis())) werte.add(merkmal(f, nach));
        });
        // Anteil an der ersten aufschlüsselbaren Summe
        Kennzahl anteilVon = r.kennzahlen().stream().filter(k -> (k.art() == Art.SUMME || k.art() == Art.KUMULIERT)
                        && rechnen(k, d, z.von(), z.bis(), false, dims) != Wert.NICHT_ANWENDBAR).findFirst().orElse(null);
        Double g = anteilVon == null ? null : rechnen(anteilVon, d, z.von(), z.bis(), false, dims).wert();
        double gesamt = g == null ? 0 : g;
        if (anteilVon != null) o.put("anteilVon", anteilVon.code());
        List<ObjectNode> zeilen = new ArrayList<>();
        Map<ObjectNode, Double> sortierung = new HashMap<>();
        for (String wert : werte) {
            Map<String, List<Fakt>> zelle = gefiltert(d, Map.of(nach, wert));
            ObjectNode zeile = json.createObjectNode().put("wert", wert);
            ObjectNode kw = zeile.putObject("werte");
            boolean alleAus = true;
            for (Kennzahl k : r.kennzahlen()) {
                Wert w = rechnen(k, zelle, z.von(), z.bis(), true, dims);
                kw.set(k.code(), wertJson(w));
                if (w.wert() != null) alleAus = false;
            }
            if (anteilVon != null) {
                Wert w = rechnen(anteilVon, zelle, z.von(), z.bis(), true, dims);
                if (w.wert() != null && gesamt > 0) zeile.put("anteil", Math.round(1000.0 * w.wert() / gesamt) / 10.0);
            }
            zeile.put("ausgeblendet", alleAus);
            zeilen.add(zeile);
            sortierung.put(zeile, summe(zelle, r.haupt().fallthema() + ".faelle", ab(r, z), z.bis()));
        }
        zeilen.sort(Comparator.comparing((ObjectNode x) -> -sortierung.get(x)).thenComparing(x -> t(x, "wert")));
        ArrayNode a = o.putArray("zeilen");
        zeilen.forEach(a::add);
        return o;
    }

    /** Ab wann Fakten für Ausprägungen zählen: bei Beständen (kumuliert) alle bis zum Ende des Zeitraums */
    private static LocalDate ab(Bericht r, Zeitraum z) {
        return r.kennzahlen().stream().anyMatch(k -> k.art() == Art.KUMULIERT) ? ANFANG : z.von();
    }

    /** Abschnitte der Zeitreihe: Tage, Wochen (ab Montag) oder Monate, am Zeitraum abgeschnitten */
    private static List<LocalDate[]> abschnitte(Zeitraum z, String raster) {
        List<LocalDate[]> l = new ArrayList<>();
        LocalDate a = z.von();
        while (!a.isAfter(z.bis())) {
            LocalDate e = switch (raster) {
                case "TAG" -> a;
                case "WOCHE" -> a.with(TemporalAdjusters.nextOrSame(java.time.DayOfWeek.SUNDAY));
                default -> a.with(TemporalAdjusters.lastDayOfMonth());
            };
            if (e.isAfter(z.bis())) e = z.bis();
            l.add(new LocalDate[] { a, e });
            a = e.plusDays(1);
        }
        return l;
    }

    private static String abschnittText(LocalDate[] ab, String raster) {
        return switch (raster) {
            case "TAG" -> String.format("%02d.%02d.", ab[0].getDayOfMonth(), ab[0].getMonthValue());
            case "WOCHE" -> "KW " + ab[0].get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
            default -> MONATE[ab[0].getMonthValue() - 1] + " " + ab[0].getYear();
        };
    }

    // ------------------------------------------------------------------ Export

    private static String zahl(JsonNode w, String einheit) {
        if (w.path("wert").isNull() || w.path("wert").isMissingNode()) return w.path("text").asString("–");
        double x = w.path("wert").asDouble();
        String s = "ANZAHL".equals(einheit) || "SEKUNDEN".equals(einheit) ? String.valueOf(Math.round(x))
                : String.format(Locale.GERMANY, "EURO".equals(einheit) ? "%.2f" : "%.1f", x);
        return s;
    }

    private static String einheitText(String e) {
        return switch (e) {
            case "PROZENT" -> " (%)";
            case "EURO" -> " (EUR)";
            case "TAGE" -> " (Tage)";
            case "SEKUNDEN" -> " (Sekunden)";
            case "STERNE" -> " (Sterne)";
            default -> "";
        };
    }

    private static String feld(String s) {
        String x = s == null ? "" : s;
        // Formelinjektion in Tabellenkalkulationen verhindern
        if (!x.isEmpty() && "=+-@".indexOf(x.charAt(0)) >= 0 && !x.matches("-?[0-9.,]+")) x = "'" + x;
        return x.contains(";") || x.contains("\"") || x.contains("\n") ? "\"" + x.replace("\"", "\"\"") + "\"" : x;
    }

    /** CSV (Semikolon, UTF-8 mit BOM) aus einer Auswertung – kleine Zahlen bleiben ausgeblendet */
    static String csv(ObjectNode a) {
        StringBuilder s = new StringBuilder("\uFEFF");
        JsonNode r = a.path("bericht");
        s.append("Bericht;").append(feld(t(r, "titel"))).append("\n");
        s.append("Zeitraum;").append(feld(t(a.path("zeitraum"), "text"))).append("\n");
        StringBuilder f = new StringBuilder();
        for (var e : a.path("filter").properties()) f.append(f.isEmpty() ? "" : ", ").append(Berichtsregeln.MERKMALE.getOrDefault(e.getKey(), e.getKey())).append(": ").append(e.getValue().asString());
        s.append("Filter;").append(feld(f.isEmpty() ? "keiner" : f.toString())).append("\n");
        s.append("Stand;").append(feld(t(a, "stand"))).append("\n");
        s.append("Hinweis;").append(feld("Werte mit 1 bis 4 Fällen erscheinen als „< 5“; ohne Personenbezug.")).append("\n\n");
        s.append("Kennzahl;Wert;Vorzeitraum\n");
        for (JsonNode k : a.path("kennzahlen")) {
            String e = t(k, "einheit");
            String vorher = k.path("vorher").isNull() ? "–" : zahl(alsWert(k.path("vorher")), e);
            s.append(feld(t(k, "titel") + einheitText(e))).append(';').append(feld(zahl(k, e))).append(';').append(feld(vorher)).append("\n");
        }
        JsonNode zs = a.path("zeitreihe");
        s.append("\n").append(feld("Zeitreihe: " + t(zs, "titel") + einheitText(t(zs, "einheit")))).append("\nAbschnitt;Von;Bis;Wert\n");
        for (JsonNode p : zs.path("punkte")) {
            s.append(feld(t(p, "label"))).append(';').append(t(p, "von")).append(';').append(t(p, "bis")).append(';').append(feld(zahl(p, t(zs, "einheit")))).append("\n");
        }
        JsonNode au = a.path("aufschluesselung");
        if (au.isObject()) {
            s.append("\n").append(feld("Aufschlüsselung nach " + t(au, "titel"))).append("\n").append(feld(t(au, "titel")));
            for (JsonNode k : a.path("kennzahlen")) s.append(';').append(feld(t(k, "titel") + einheitText(t(k, "einheit"))));
            s.append(";Anteil (%)\n");
            for (JsonNode z : au.path("zeilen")) {
                s.append(feld(t(z, "wert")));
                for (JsonNode k : a.path("kennzahlen")) s.append(';').append(feld(zahl(z.path("werte").path(t(k, "code")), t(k, "einheit"))));
                s.append(';').append(z.has("anteil") ? String.format(Locale.GERMANY, "%.1f", z.path("anteil").asDouble()) : "–").append("\n");
            }
        }
        for (JsonNode h : a.path("hinweise")) s.append("\n").append("Hinweis;").append(feld(h.asString()));
        return s.append("\n").toString();
    }

    private static JsonNode alsWert(JsonNode wert) {
        return tools.jackson.databind.node.JsonNodeFactory.instance.objectNode().set("wert", wert);
    }

    @Transactional
    public String export(String code, Zeitraum z, List<String> filterParameter, String nach, Benutzer b) {
        Bericht r = erlaubterBericht(code, b);
        Map<String, String> filter = filter(r, filterParameter);
        ObjectNode a = auswerten(r, z, filter, nach);
        revision.revisionEintragen("BERICHT", r.code(), "EXPORT", b, "Bericht „" + r.titel() + "“ exportiert (" + zeitraumText(z)
                + (filter.isEmpty() ? "" : ", gefiltert") + ")", null);
        return csv(a);
    }

    // ------------------------------------------------------------------ Dashboard

    private ArrayNode standardKacheln(Benutzer b) {
        ArrayNode a = json.createArrayNode();
        for (Bericht r : erlaubte(b)) {
            if (a.size() >= 6) break;
            a.addObject().put("bericht", r.code()).put("kennzahl", r.haupt().code());
        }
        return a;
    }

    @Transactional
    public ObjectNode dashboard(Benutzer b) {
        ausfuehren();
        Optional<ObjectNode> gespeichert = repo.dashboard(b.id);
        ObjectNode d = gespeichert.orElseGet(() -> {
            ObjectNode x = json.createObjectNode().put("zeitraum", "LETZTE_30");
            x.set("kacheln", standardKacheln(b));
            return x;
        });
        Zeitraum z = Berichtsregeln.zeitraum(t(d, "zeitraum").isEmpty() ? "LETZTE_30" : t(d, "zeitraum"), zeit.heute());
        ObjectNode o = json.createObjectNode();
        o.put("zeitraum", z.code()).put("zeitraumTitel", Berichtsregeln.ZEITRAEUME.get(z.code())).put("zeitraumText", zeitraumText(z))
                .put("vorherText", zeitraumText(z.vorher())).put("standard", gespeichert.isEmpty());
        Map<String, ObjectNode> jeBericht = new HashMap<>();
        ArrayNode k = o.putArray("kacheln");
        for (JsonNode x : d.path("kacheln")) {
            Bericht r = Berichtsregeln.bericht(t(x, "bericht"));
            if (r == null || !r.erlaubt(b) || r.kennzahl(t(x, "kennzahl")) == null) continue;
            ObjectNode a = jeBericht.computeIfAbsent(r.code(), c -> auswerten(r, z, Map.of(), null));
            for (JsonNode e : a.path("kennzahlen")) {
                if (!t(e, "code").equals(t(x, "kennzahl"))) continue;
                ObjectNode kachel = ((ObjectNode) e).deepCopy();
                kachel.put("bericht", r.code()).put("berichtTitel", r.titel()).put("kennzahl", t(e, "code"));
                kachel.set("punkte", a.path("zeitreihe").path("kennzahl").asString().equals(t(e, "code")) ? a.path("zeitreihe").path("punkte") : json.createArrayNode());
                k.add(kachel);
            }
        }
        ArrayNode aus = o.putArray("auswahl");
        for (Bericht r : erlaubte(b)) {
            ObjectNode e = aus.addObject().put("bericht", r.code()).put("titel", r.titel());
            ArrayNode kk = e.putArray("kennzahlen");
            for (Kennzahl x : r.kennzahlen()) kk.addObject().put("code", x.code()).put("titel", x.titel());
        }
        return o;
    }

    @Transactional
    public ObjectNode dashboardSpeichern(JsonNode eingabe, Benutzer b) {
        String zr = t(eingabe, "zeitraum").isEmpty() ? "LETZTE_30" : t(eingabe, "zeitraum");
        if (!Berichtsregeln.ZEITRAEUME.containsKey(zr) || "FREI".equals(zr)) throw new ApiFehler(400, "Bitte wählen Sie einen Zeitraum.", "zeitraum");
        JsonNode k = eingabe.path("kacheln");
        if (!k.isArray() || k.isEmpty()) throw new ApiFehler(400, "Bitte wählen Sie mindestens eine Kennzahl.", "kacheln");
        if (k.size() > Berichtsregeln.MAX_KACHELN) throw new ApiFehler(400, "Höchstens " + Berichtsregeln.MAX_KACHELN + " Kennzahlen auf dem Dashboard.", "kacheln");
        Set<String> schon = new HashSet<>();
        ArrayNode a = json.createArrayNode();
        for (JsonNode x : k) {
            Bericht r = Berichtsregeln.bericht(t(x, "bericht"));
            if (r == null || r.kennzahl(t(x, "kennzahl")) == null) throw new ApiFehler(400, "Diese Kennzahl gibt es nicht.", "kacheln");
            if (!r.erlaubt(b)) throw new ApiFehler(403, "Dieser Bericht steht Ihrer Rolle nicht zur Verfügung.", null, "BERICHT_GESPERRT");
            if (!schon.add(r.code() + "/" + t(x, "kennzahl"))) continue;
            a.addObject().put("bericht", r.code()).put("kennzahl", t(x, "kennzahl"));
        }
        ObjectNode d = json.createObjectNode().put("zeitraum", zr);
        d.set("kacheln", a);
        repo.dashboardSpeichern(b.id, d);
        return dashboard(b);
    }

    @Transactional
    public ObjectNode dashboardZuruecksetzen(Benutzer b) {
        repo.dashboardLoeschen(b.id);
        return dashboard(b);
    }

    // ------------------------------------------------------------------ Berichtsabos und Ablage

    private ObjectNode aboAnsicht(ObjectNode a) {
        ObjectNode o = a.deepCopy();
        Bericht r = Berichtsregeln.bericht(t(a, "bericht"));
        o.put("berichtTitel", r == null ? t(a, "bericht") : r.titel()).put("rhythmusText", Berichtsregeln.RHYTHMEN.getOrDefault(t(a, "rhythmus"), ""));
        return o;
    }

    @Transactional
    public List<ObjectNode> abos(Benutzer b) {
        ausfuehren();
        return repo.abosVon(b.id).stream().map(this::aboAnsicht).toList();
    }

    @Transactional
    public ObjectNode aboAnlegen(JsonNode e, Benutzer b) {
        Bericht r = erlaubterBericht(t(e, "bericht"), b);
        String rh = t(e, "rhythmus");
        if (!Berichtsregeln.RHYTHMEN.containsKey(rh)) throw new ApiFehler(400, "Bitte wählen Sie, wie oft der Bericht erstellt wird.", "rhythmus");
        List<String> fp = new ArrayList<>();
        for (var x : e.path("filter").properties()) fp.add(x.getKey() + ":" + x.getValue().asString(""));
        Map<String, String> filter = filter(r, fp);
        List<ObjectNode> eigene = repo.abosVon(b.id);
        if (eigene.size() >= Berichtsregeln.MAX_ABOS) throw new ApiFehler(409, "Sie haben bereits " + Berichtsregeln.MAX_ABOS + " Berichtsabos.", null, "ZU_VIELE_ABOS");
        ObjectNode fo = json.createObjectNode();
        filter.forEach(fo::put);
        for (ObjectNode x : eigene) {
            if (t(x, "bericht").equals(r.code()) && t(x, "rhythmus").equals(rh) && x.path("filter").equals(fo)) {
                throw new ApiFehler(409, "Dieses Berichtsabo gibt es schon.", null, "ABO_VORHANDEN");
            }
        }
        ObjectNode a = json.createObjectNode();
        a.put("id", Ids.neu("ba")).put("benutzerId", b.id).put("bericht", r.code()).put("rhythmus", rh);
        a.set("filter", fo);
        a.put("angelegt", zeit.jetztIso()).put("naechsterLauf", Berichtsregeln.naechsterLauf(rh, zeit.heute()).toString()).put("aktiv", true);
        repo.aboSpeichern(a);
        revision.revisionEintragen("BERICHTSABO", t(a, "id"), "ANGELEGT", b, "Berichtsabo „" + r.titel() + "“ (" + Berichtsregeln.RHYTHMEN.get(rh) + ") angelegt", null);
        return aboAnsicht(a);
    }

    private ObjectNode eigenesAbo(String id, Benutzer b) {
        return repo.abo(id).filter(a -> t(a, "benutzerId").equals(b.id)).orElseThrow(() -> new ApiFehler(404, "Dieses Berichtsabo gibt es nicht."));
    }

    @Transactional
    public void aboLoeschen(String id, Benutzer b) {
        ObjectNode a = eigenesAbo(id, b);
        repo.aboLoeschen(id);
        Bericht r = Berichtsregeln.bericht(t(a, "bericht"));
        revision.revisionEintragen("BERICHTSABO", id, "GELOESCHT", b, "Berichtsabo „" + (r == null ? t(a, "bericht") : r.titel()) + "“ beendet", null);
    }

    /** Sofort einen Stand für den letzten vollständigen Zeitraum ablegen (ohne den Zeitplan zu ändern) */
    @Transactional
    public ObjectNode aboJetzt(String id, Benutzer b) {
        ObjectNode a = eigenesAbo(id, b);
        Bericht r = erlaubterBericht(t(a, "bericht"), b);
        ObjectNode s = standAnlegen(a, r, Berichtsregeln.laufzeitraum(t(a, "rhythmus"), zeit.heute()));
        s.remove("ergebnis");
        return s;
    }

    private ObjectNode standAnlegen(ObjectNode abo, Bericht r, Zeitraum z) {
        Map<String, String> filter = new LinkedHashMap<>();
        for (var e : abo.path("filter").properties()) filter.put(e.getKey(), e.getValue().asString(""));
        ObjectNode s = json.createObjectNode();
        s.put("id", Ids.neu("bs")).put("benutzerId", t(abo, "benutzerId")).put("aboId", t(abo, "id")).put("bericht", r.code()).put("berichtTitel", r.titel())
                .put("rhythmus", t(abo, "rhythmus")).put("rhythmusText", Berichtsregeln.RHYTHMEN.getOrDefault(t(abo, "rhythmus"), ""))
                .put("von", z.von().toString()).put("bis", z.bis().toString()).put("zeitraumText", zeitraumText(z)).put("erstellt", zeit.jetztIso());
        s.set("filter", abo.path("filter").deepCopy());
        s.set("ergebnis", auswerten(r, z, filter, null));
        repo.standSpeichern(s, zeit.jetzt());
        return s;
    }

    /**
     * Fällige Abo-Läufe ausführen (kein Zeitplaner: beim nächsten Aufruf des Reportings). Je Lauf ein Stand in der Ablage; die
     * Benachrichtigung per E-Mail enthält keine Zahlen. Abos ohne Zugang zum Bericht werden angehalten. Alte Stände werden gelöscht.
     */
    @Transactional
    public void ausfuehren() {
        LocalDate heute = zeit.heute();
        repo.laeufeSperren();
        repo.staendeLoeschenVor(zeit.jetzt().minus(Berichtsregeln.ABLAGE_MONATE * 31L, ChronoUnit.DAYS));
        for (ObjectNode a : repo.abos()) {
            if (!a.path("aktiv").asBoolean(true)) continue;
            LocalDate lauf = LocalDate.parse(t(a, "naechsterLauf"));
            if (lauf.isAfter(heute)) continue;
            Optional<Benutzer> wer = benutzer.nachId(t(a, "benutzerId"));
            Bericht r = Berichtsregeln.bericht(t(a, "bericht"));
            if (wer.isEmpty() || wer.get().gesperrt || r == null || !r.erlaubt(wer.get())) {
                a.put("aktiv", false).put("angehalten", "Kein Zugang mehr zu diesem Bericht");
                repo.aboSpeichern(a);
                continue;
            }
            int n = 0;
            String rh = t(a, "rhythmus");
            while (!lauf.isAfter(heute) && n < Berichtsregeln.MAX_NACHHOLEN) {
                standAnlegen(a, r, Berichtsregeln.laufzeitraum(rh, lauf));
                lauf = Berichtsregeln.naechsterLauf(rh, lauf);
                n++;
            }
            if (!lauf.isAfter(heute)) lauf = Berichtsregeln.naechsterLauf(rh, heute);
            a.put("naechsterLauf", lauf.toString()).put("letzterLauf", zeit.jetztIso());
            repo.aboSpeichern(a);
            Benutzer x = wer.get();
            if (x.email != null && !x.email.isBlank()) {
                versand.versenden(Versand.Kanal.EMAIL, x.email, "Neuer Bericht in VitaSale",
                        "Guten Tag " + x.vollerName() + ",\n\nfür Ihr Berichtsabo „" + r.titel() + "“ liegt ein neuer Stand in VitaSale bereit (Reporting, Ablage).\n"
                                + "Aus Datenschutzgründen enthält diese E-Mail keine Zahlen und keinen Anhang.\n\nIhr VitaSale-Reporting",
                        new Versand.Link("Zur Ablage", "/vertrieb/berichte?ansicht=ABLAGE"), x.id, false);
            }
        }
    }

    @Transactional
    public List<ObjectNode> ablage(Benutzer b) {
        ausfuehren();
        return repo.staendeVon(b.id);
    }

    @Transactional
    public ObjectNode stand(String id, Benutzer b) {
        return repo.stand(id).filter(s -> t(s, "benutzerId").equals(b.id)).orElseThrow(() -> new ApiFehler(404, "Diesen Berichtsstand gibt es nicht."));
    }

    @Transactional
    public String standExport(String id, Benutzer b) {
        ObjectNode s = stand(id, b);
        revision.revisionEintragen("BERICHT", t(s, "bericht"), "EXPORT", b, "Abgelegter Bericht „" + t(s, "berichtTitel") + "“ exportiert (" + t(s, "zeitraumText") + ")", null);
        return csv((ObjectNode) s.path("ergebnis"));
    }
}
