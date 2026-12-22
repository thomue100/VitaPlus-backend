package de.vitaplus.datenschutz.internal;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Tabelle {@code loeschlauf} (Modul datenschutz): je Lauf nur Anzahlen je Regel. */
@Repository
public class DatenschutzRepository {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    DatenschutzRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public void laufSpeichern(String id, LocalDate tag, Instant zeitpunkt, ObjectNode daten) {
        jdbc.sql("insert into loeschlauf (id, tag, zeitpunkt, daten) values (?, ?, ?, cast(? as jsonb))")
                .params(id, tag, Timestamp.from(zeitpunkt), json.writeValueAsString(daten)).update();
    }

    public List<ObjectNode> laeufe(int anzahl) {
        return jdbc.sql("select daten from loeschlauf order by zeitpunkt desc limit ?").param(anzahl)
                .query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).list();
    }

    /** Gab es am Tag schon einen täglichen Lauf? */
    public boolean taeglicherLauf(LocalDate tag) {
        return jdbc.sql("select count(*) from loeschlauf where tag = ? and daten ->> 'ausloeser' = 'TAEGLICH'").param(tag).query(Long.class).single() > 0;
    }
}
