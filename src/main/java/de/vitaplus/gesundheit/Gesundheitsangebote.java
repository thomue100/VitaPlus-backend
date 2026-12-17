package de.vitaplus.gesundheit;

import java.time.LocalDate;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Bonusprogramm und Termine (Tabellen {@code bonusmassnahme}, {@code termin}) für andere Module. */
@Service
public class Gesundheitsangebote {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public Gesundheitsangebote(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * Zeitgesteuert (Hintergrundverarbeitung): Bonusmaßnahmen mit Nachweis gelten nach zwei Tagen als bestätigt, vergangene
     * Termine als durchgeführt.
     *
     * @param eingereichtBis lokale Zeit vor zwei Tagen
     */
    public void zeitgesteuert(String eingereichtBis, LocalDate heute) {
        jdbc.sql("""
                        update bonusmassnahme set daten = jsonb_set(daten, '{status}', '"BESTAETIGT"')
                        where daten ->> 'status' = 'ERFASST' and daten ->> 'eingereichtAm' <= ?""")
                .param(eingereichtBis).update();
        jdbc.sql("""
                        update termin set daten = jsonb_set(daten, '{status}', '"DURCHGEFUEHRT"')
                        where daten ->> 'status' = 'GEBUCHT' and daten ->> 'datum' < ?""")
                .param(heute.toString()).update();
    }

    /** Bonuspunkte einer Person im Kalenderjahr (ohne abgelehnte Maßnahmen) */
    public int bonuspunkte(String benutzerId, int jahr) {
        return jdbc.sql("select daten from bonusmassnahme where benutzer_id = ?").param(benutzerId).query((rs, n) -> json.readTree(rs.getString(1))).list().stream()
                .filter(e -> e.path("datum").asString().startsWith(String.valueOf(jahr)) && !"ABGELEHNT".equals(e.path("status").asString()))
                .mapToInt(e -> e.path("punkte").asInt()).sum();
    }

    /** Hat die Person seit dem Tag (einschließlich) einen Kurs gebucht? (Zielaktion von Kampagnen) */
    public boolean kursGebuchtSeit(String benutzerId, LocalDate tag) {
        return jdbc.sql("select count(*) from kursbuchung where benutzer_id = ? and daten ->> 'status' = 'GEBUCHT' and daten ->> 'gebuchtAm' >= ?")
                .params(benutzerId, tag.toString()).query(Long.class).single() > 0;
    }

    /** Beratungstermine einer Person (Telefon, Geschäftsstelle), neueste zuerst. */
    public java.util.List<ObjectNode> termine(String benutzerId) {
        return jdbc.sql("select daten from termin where benutzer_id = ? order by daten ->> 'datum' desc, daten ->> 'uhrzeit' desc").param(benutzerId)
                .query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).list();
    }
}
