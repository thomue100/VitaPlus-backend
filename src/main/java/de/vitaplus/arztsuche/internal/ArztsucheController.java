package de.vitaplus.arztsuche.internal;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.Oeffentlich;

/**
 * Arzt- und Praxissuche mit Daten aus OpenStreetMap (© OpenStreetMap-Mitwirkende, ODbL). Die Daten liegen im gemeinsamen
 * Schema {@code osm} (für alle Testbestände gleich) und kommen einmal im Monat per GitHub Actions aus dem Geofabrik-Auszug
 * (werkzeuge/osm). Keine Live-Abfragen an OSM-Dienste. Merkliste je Testbestand in {@code arztfavorit}.
 */
@RestController
@RequestMapping("/api/aerzte")
public class ArztsucheController {

    static final List<Integer> UMKREISE = List.of(2, 5, 10, 25, 50);
    static final int PRO_SEITE = 20;
    static final int MAX_FAVORITEN = 10;

    /** Fachrichtungen der Suche; Arten (Apotheke usw.) werden über die Art gefiltert, Fachrichtungen über die Liste. */
    static final Map<String, String> ART_JE_AUSWAHL = Map.of("Apotheke", "APOTHEKE", "Zahnmedizin", "ZAHNARZT", "Physiotherapie", "PHYSIOTHERAPIE");

    /** Umgangssprachliche Suchbegriffe → Fachrichtung bzw. Art */
    static final Map<String, String> SYNONYME = Map.ofEntries(
            Map.entry("hausarzt", "Allgemeinmedizin"), Map.entry("hausärztin", "Allgemeinmedizin"), Map.entry("allgemeinarzt", "Allgemeinmedizin"),
            Map.entry("kinderarzt", "Kinder- und Jugendmedizin"), Map.entry("kinderärztin", "Kinder- und Jugendmedizin"),
            Map.entry("frauenarzt", "Frauenheilkunde"), Map.entry("frauenärztin", "Frauenheilkunde"), Map.entry("gynäkologe", "Frauenheilkunde"),
            Map.entry("augenarzt", "Augenheilkunde"), Map.entry("hautarzt", "Haut- und Geschlechtskrankheiten"),
            Map.entry("hno", "Hals-Nasen-Ohren-Heilkunde"), Map.entry("internist", "Innere Medizin"), Map.entry("orthopäde", "Orthopädie"),
            Map.entry("zahnarzt", "Zahnmedizin"), Map.entry("zahnärztin", "Zahnmedizin"), Map.entry("apotheke", "Apotheke"),
            Map.entry("physiotherapeut", "Physiotherapie"), Map.entry("krankengymnastik", "Physiotherapie"), Map.entry("psychotherapeut", "Psychotherapie"));

    private final JdbcClient jdbc;

    public ArztsucheController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    record Mittelpunkt(String plz, String ort, double lat, double lon) {
    }

    private boolean datenVorhanden() {
        return jdbc.sql("select to_regclass('osm.praxis') is not null and to_regclass('osm.plz') is not null").query(Boolean.class).single();
    }

    private Map<String, Object> stand() {
        if (jdbc.sql("select to_regclass('osm.stand') is not null").query(Boolean.class).single()) {
            return jdbc.sql("select geladen_am, praxen from osm.stand where id = 1").query((rs, i) -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("geladenAm", rs.getObject("geladen_am", java.time.OffsetDateTime.class).toLocalDate().toString());
                m.put("praxen", rs.getInt("praxen"));
                return m;
            }).optional().orElse(null);
        }
        return null;
    }

    /** PLZ (fünfstellig oder Anfang) oder Ort zum Mittelpunkt der Suche */
    Optional<Mittelpunkt> mittelpunkt(String eingabe) {
        String e = eingabe.strip();
        if (e.matches("\\d{5}")) {
            return jdbc.sql("select plz, ort, lat, lon from osm.plz where plz = ?").param(e)
                    .query((rs, i) -> new Mittelpunkt(rs.getString(1), rs.getString(2), rs.getDouble(3), rs.getDouble(4))).optional();
        }
        String sql = e.matches("\\d{2,4}")
                ? "select min(plz), min(ort), avg(lat), avg(lon), count(*) from osm.plz where plz like ? || '%'"
                : "select null, min(ort), avg(lat), avg(lon), count(*) from osm.plz where lower(ort) = lower(?)";
        Optional<Mittelpunkt> m = jdbc.sql(sql).param(e).query((rs, i) -> rs.getInt(5) == 0 ? null
                : new Mittelpunkt(rs.getString(1), rs.getString(2), rs.getDouble(3), rs.getDouble(4))).optional();
        if (m.isPresent() || e.matches("\\d+") || e.length() < 3) return m;
        // Ortsanfang („Frankf“): der häufigste passende Ort
        return jdbc.sql("""
                select null, ort, avg(lat), avg(lon) from osm.plz where lower(ort) like lower(?) || '%'
                group by ort order by count(*) desc, ort limit 1""").param(e)
                .query((rs, i) -> new Mittelpunkt(null, rs.getString(2), rs.getDouble(3), rs.getDouble(4))).optional();
    }

    private static List<String> liste(Array a) throws SQLException {
        return a == null ? List.of() : List.of((String[]) a.getArray());
    }

    private static Map<String, Object> praxis(ResultSet rs, boolean mitEntfernung) throws SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        for (String s : List.of("id", "art", "name")) m.put(s, rs.getString(s));
        m.put("fachrichtungen", liste(rs.getArray("fachrichtungen")));
        for (String s : List.of("strasse", "hausnummer", "plz", "ort", "telefon", "webseite", "oeffnungszeiten", "rollstuhl")) m.put(s, rs.getString(s));
        m.put("lat", rs.getDouble("lat"));
        m.put("lon", rs.getDouble("lon"));
        if (mitEntfernung) m.put("entfernungKm", Math.round(rs.getDouble("entfernung") * 10) / 10.0);
        return m;
    }

    private List<String> favoriten(String benutzerId) {
        return jdbc.sql("select arzt_id from arztfavorit where benutzer_id = ? and arzt_id ~ '^[nwr][0-9]+$' order by position").param(benutzerId).query(String.class).list();
    }

    @Oeffentlich
    @GetMapping
    public Map<String, Object> suchen(@RequestParam Map<String, String> q, Anfragekontext k) {
        Map<String, Object> antwort = new LinkedHashMap<>();
        antwort.put("verfuegbar", false);
        antwort.put("treffer", 0);
        antwort.put("seite", 1);
        antwort.put("seiten", 1);
        antwort.put("ergebnisse", List.of());
        if (!datenVorhanden()) return antwort;
        antwort.put("verfuegbar", true);
        antwort.put("stand", stand());

        String ort = q.getOrDefault("ort", "").strip();
        if (ort.isEmpty()) ort = k.benutzer().map(b -> b.profil == null ? "" : b.profil.path("adresse").path("plz").asString("")).orElse("");
        if (ort.isEmpty()) throw new ApiFehler(400, "Bitte geben Sie eine Postleitzahl oder einen Ort an.", "ort");
        if (ort.length() > 60) throw new ApiFehler(400, "Die Ortsangabe ist zu lang.", "ort");
        Mittelpunkt m = mittelpunkt(ort).orElseThrow(() -> new ApiFehler(404, "Diese Postleitzahl bzw. diesen Ort kennen wir nicht. Bitte prüfen Sie die Eingabe.", "ort"));
        antwort.put("mittelpunkt", m);

        int umkreis = 10;
        try {
            umkreis = Integer.parseInt(q.getOrDefault("umkreis", "10"));
        } catch (NumberFormatException e) {
            // Standard
        }
        if (!UMKREISE.contains(umkreis)) throw new ApiFehler(400, "Bitte wählen Sie einen Umkreis von 2, 5, 10, 25 oder 50 km.", "umkreis");
        int seite = 1;
        try {
            seite = Math.max(1, Math.min(500, Integer.parseInt(q.getOrDefault("seite", "1"))));
        } catch (NumberFormatException e) {
            // Standard
        }

        List<String> bedingungen = new ArrayList<>();
        List<Object> werte = new ArrayList<>();
        String fach = q.getOrDefault("fachrichtung", "").strip();
        if (!fach.isEmpty()) {
            if (fach.length() > 80) throw new ApiFehler(400, "Unbekannte Fachrichtung.", "fachrichtung");
            if (ART_JE_AUSWAHL.containsKey(fach)) {
                bedingungen.add("art = ?");
                werte.add(ART_JE_AUSWAHL.get(fach));
            } else {
                bedingungen.add("? = any(fachrichtungen)");
                werte.add(fach);
            }
        }
        String text = q.getOrDefault("q", "").strip();
        if (text.length() > 80) throw new ApiFehler(400, "Der Suchbegriff ist zu lang.", "q");
        if (!text.isEmpty()) {
            String muster = "%" + text.toLowerCase(Locale.GERMAN).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            String synonym = SYNONYME.get(text.toLowerCase(Locale.GERMAN));
            StringBuilder b = new StringBuilder("(lower(name) like ? or lower(array_to_string(fachrichtungen, ' ')) like ?");
            werte.add(muster);
            werte.add(muster);
            if (synonym != null) {
                if (ART_JE_AUSWAHL.containsKey(synonym)) {
                    b.append(" or art = ?");
                    werte.add(ART_JE_AUSWAHL.get(synonym));
                } else {
                    b.append(" or ? = any(fachrichtungen)");
                    werte.add(synonym);
                }
            }
            bedingungen.add(b.append(")").toString());
        }
        if ("true".equals(q.get("rollstuhl"))) bedingungen.add("rollstuhl in ('yes', 'limited')");

        // Vorauswahl über das umschließende Rechteck (Index auf lat, lon), danach genaue Entfernung (Haversine)
        double dLat = umkreis / 111.0, dLon = umkreis / (111.32 * Math.cos(Math.toRadians(m.lat())));
        List<Object> alle = new ArrayList<>(List.of(m.lat(), m.lat(), m.lon(), m.lat() - dLat, m.lat() + dLat, m.lon() - dLon, m.lon() + dLon));
        alle.addAll(werte);
        alle.add(umkreis);
        alle.add(PRO_SEITE);
        alle.add((seite - 1) * PRO_SEITE);
        String sql = """
                select * , count(*) over () as gesamt from (
                  select p.*, 6371 * 2 * asin(sqrt(power(sin(radians(lat - ?) / 2), 2)
                         + cos(radians(?)) * cos(radians(lat)) * power(sin(radians(lon - ?) / 2), 2))) as entfernung
                  from osm.praxis p
                  where lat between ? and ? and lon between ? and ?""" + bedingungen.stream().map(b -> " and " + b).reduce("", String::concat) + """
                ) t where entfernung <= ? order by entfernung, name limit ? offset ?""";
        List<String> fav = k.benutzer().map(b -> favoriten(b.id)).orElse(List.of());
        long[] gesamt = {0};
        List<Map<String, Object>> ergebnisse = jdbc.sql(sql).params(alle).query((rs, i) -> {
            gesamt[0] = rs.getLong("gesamt");
            Map<String, Object> p = praxis(rs, true);
            p.put("favorit", fav.contains(rs.getString("id")));
            return p;
        }).list();
        if (ergebnisse.isEmpty() && seite > 1) {
            // Seite hinter dem Ende: Anzahl trotzdem ermitteln
            alle.set(alle.size() - 1, 0);
            gesamt[0] = jdbc.sql(sql).params(alle).query((rs, i) -> rs.getLong("gesamt")).optional().orElse(0L);
        }
        antwort.put("umkreis", umkreis);
        antwort.put("treffer", gesamt[0]);
        antwort.put("seite", seite);
        antwort.put("seiten", Math.max(1, (int) Math.ceil(gesamt[0] / (double) PRO_SEITE)));
        antwort.put("ergebnisse", ergebnisse);
        return antwort;
    }

    @GetMapping("/favoriten")
    public List<Map<String, Object>> favoriten(Anfragekontext k) {
        List<String> ids = favoriten(k.angemeldet().id);
        if (ids.isEmpty() || !datenVorhanden()) return List.of();
        List<Map<String, Object>> l = new ArrayList<>(jdbc.sql("select * from osm.praxis where id = any(?)").param(ids.toArray(String[]::new))
                .query((rs, i) -> {
                    Map<String, Object> p = praxis(rs, false);
                    p.put("favorit", true);
                    return p;
                }).list());
        l.sort(java.util.Comparator.comparingInt(p -> ids.indexOf((String) p.get("id"))));
        return l;
    }

    private void pruefen(String id) {
        if (!id.matches("[nwr]\\d{1,15}") || !datenVorhanden()
                || !jdbc.sql("select exists (select 1 from osm.praxis where id = ?)").param(id).query(Boolean.class).single()) {
            throw new ApiFehler(404, "Praxis nicht gefunden.");
        }
    }

    @PostMapping("/{id}/favorit")
    @Transactional
    public Map<String, Boolean> favoritSetzen(@PathVariable String id, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        pruefen(id);
        List<String> l = favoriten(b.id);
        if (!l.contains(id)) {
            if (l.size() >= MAX_FAVORITEN) throw new ApiFehler(409, "Sie können höchstens " + MAX_FAVORITEN + " Praxen merken.");
            jdbc.sql("insert into arztfavorit (benutzer_id, arzt_id, position) values (?, ?, ?)").params(b.id, id, l.size()).update();
        }
        return Map.of("ok", true);
    }

    @DeleteMapping("/{id}/favorit")
    @Transactional
    public Map<String, Boolean> favoritEntfernen(@PathVariable String id, Anfragekontext k) {
        jdbc.sql("delete from arztfavorit where benutzer_id = ? and arzt_id = ?").params(k.angemeldet().id, id).update();
        return Map.of("ok", true);
    }
}
