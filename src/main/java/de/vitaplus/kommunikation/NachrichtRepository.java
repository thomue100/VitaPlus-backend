package de.vitaplus.kommunikation;

import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Nachrichten im Postfach als JSON-Dokument in derselben Form wie im API-Vertrag. */
@Repository
public class NachrichtRepository {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public NachrichtRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public List<ObjectNode> vonBenutzer(String benutzerId) {
        return jdbc.sql("select daten from nachricht where benutzer_id = ? order by datum desc, id").param(benutzerId)
                .query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).list();
    }

    /** Gesendete Nachrichten aller Versicherten, die das Service-Team noch nicht beantwortet hat. */
    public List<ObjectNode> unbeantwortet() {
        return jdbc.sql("select daten from nachricht where daten ->> 'ordner' = 'GESENDET' and daten -> 'beantwortetAm' is null order by datum")
                .query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).list();
    }

    public Optional<ObjectNode> finden(String id) {
        return jdbc.sql("select daten from nachricht where id = ?").param(id).query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).optional();
    }

    public Optional<ObjectNode> eigene(String id, String benutzerId) {
        return jdbc.sql("select daten from nachricht where id = ? and benutzer_id = ?").params(id, benutzerId)
                .query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).optional();
    }

    public void anlegen(ObjectNode n) {
        jdbc.sql("insert into nachricht (id, benutzer_id, datum, daten) values (?, ?, ?, cast(? as jsonb))")
                .params(n.path("id").asString(), n.path("benutzerId").asString(), n.path("datum").asString(), json.writeValueAsString(n)).update();
    }

    public void speichern(ObjectNode n) {
        jdbc.sql("update nachricht set datum = ?, daten = cast(? as jsonb) where id = ?")
                .params(n.path("datum").asString(), json.writeValueAsString(n), n.path("id").asString()).update();
    }

    public void loeschen(String id) {
        jdbc.sql("delete from nachricht where id = ?").param(id).update();
    }

    /** Löschkonzept: Nachrichten im Papierkorb nach 30 Tagen endgültig entfernen (Beitragsbescheide ausgenommen). */
    public void papierkorbAufraeumen(String grenze) {
        jdbc.sql("delete from nachricht where daten ->> 'ordner' = 'PAPIERKORB' and datum <= ? and daten ->> 'kategorie' <> 'BEITRAG'").param(grenze).update();
    }
}
