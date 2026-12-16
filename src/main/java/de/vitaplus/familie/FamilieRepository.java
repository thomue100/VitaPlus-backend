package de.vitaplus.familie;

import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Familienversicherte Angehörige; Anträge brauchen sie für die Auswahl „für wen?“. */
@Repository
public class FamilieRepository {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public FamilieRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public List<ObjectNode> alle(String hauptversicherterId) {
        return jdbc.sql("select daten from familienmitglied where hauptversicherter_id = ? order by nr").param(hauptversicherterId)
                .query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).list();
    }

    public List<ObjectNode> aktive(String hauptversicherterId) {
        return alle(hauptversicherterId).stream().filter(f -> "AKTIV".equals(f.path("status").asString())).toList();
    }

    /** Alle Familienangehörigen mit eigener Versichertennummer (für die Suche im Kundenservice). */
    public List<ObjectNode> mitVersichertennummer() {
        return jdbc.sql("select daten from familienmitglied where coalesce(daten ->> 'versichertennummer', '') <> '' order by nr")
                .query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).list();
    }

    public java.util.Optional<ObjectNode> finden(String id) {
        return jdbc.sql("select daten from familienmitglied where id = ?").param(id).query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).optional();
    }

    public void speichern(ObjectNode f) {
        jdbc.sql("update familienmitglied set daten = cast(? as jsonb) where id = ?").params(json.writeValueAsString(f), f.path("id").asString()).update();
    }

    public void anlegen(ObjectNode f) {
        jdbc.sql("insert into familienmitglied (id, hauptversicherter_id, daten) values (?, ?, cast(? as jsonb))")
                .params(f.path("id").asString(), f.path("hauptversicherterId").asString(), json.writeValueAsString(f)).update();
    }
}
