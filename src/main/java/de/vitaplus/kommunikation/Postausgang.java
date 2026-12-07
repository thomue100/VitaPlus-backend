package de.vitaplus.kommunikation;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Lesender Zugriff auf alles, was die Kasse verschickt hat (Tabelle {@code ausgehende_nachricht}) – für den Demo-Postausgang. */
@Service
public class Postausgang {

    public record AusgehendeNachricht(String id, String kanal, String an, String betreff, String text, String zeitpunkt, JsonNode link,
                                      boolean gelesen, String empfaengerId, Boolean ohneAnmeldung) {
    }

    private static final String BASIS = "select * from ausgehende_nachricht where ";

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public Postausgang(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** Nachrichten an eine angemeldete Person, neueste zuerst */
    public List<AusgehendeNachricht> an(String benutzerId, int hoechstens) {
        return jdbc.sql(BASIS + "empfaenger_id = ?" + sortierung(hoechstens)).param(benutzerId).query(this::zeile).list();
    }

    /**
     * Nachrichten ohne bekannte Empfängerin bzw. ohne Anmeldung (SMS-Codes der letzten 10 Minuten, sonst der letzten Stunde),
     * neueste zuerst. Nur im eigenen Testbestand sinnvoll – das prüft der Aufrufer.
     */
    public List<AusgehendeNachricht> ohneAnmeldung(Instant jetzt, int hoechstens) {
        return jdbc.sql(BASIS + "(empfaenger_id is null or ohne_anmeldung) and erstellt >= case when kanal = 'SMS' then cast(? as timestamptz) else cast(? as timestamptz) end"
                        + sortierung(hoechstens))
                .params(Timestamp.from(jetzt.minus(Duration.ofMinutes(10))), Timestamp.from(jetzt.minus(Duration.ofMinutes(60))))
                .query(this::zeile).list();
    }

    public void gelesen(List<String> ids) {
        if (!ids.isEmpty()) jdbc.sql("update ausgehende_nachricht set gelesen = true where id in (:ids)").param("ids", ids).update();
    }

    private static String sortierung(int hoechstens) {
        return " order by erstellt desc, id desc limit " + hoechstens;
    }

    private AusgehendeNachricht zeile(ResultSet rs, int nr) throws SQLException {
        String link = rs.getString("link");
        boolean ohneAnmeldung = rs.getBoolean("ohne_anmeldung");
        return new AusgehendeNachricht(rs.getString("id"), rs.getString("kanal"), rs.getString("an"), rs.getString("betreff"), rs.getString("text"),
                rs.getString("zeitpunkt"), link == null ? null : json.readTree(link), rs.getBoolean("gelesen"), rs.getString("empfaenger_id"),
                ohneAnmeldung ? Boolean.TRUE : null);
    }
}
