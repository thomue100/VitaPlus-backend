package de.vitaplus.versicherung;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Angeforderte Dokumente und Bescheinigungen (Tabelle {@code dokument}), z. B. eine Leistungsauskunft aus einem Antrag. */
@Service
public class Dokumente {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public Dokumente(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** Dokument anlegen; {@code id} und {@code benutzerId} stehen im Dokument */
    public void anlegen(ObjectNode dokument) {
        jdbc.sql("insert into dokument (id, benutzer_id, daten) values (?, ?, cast(? as jsonb))")
                .params(dokument.path("id").asString(), dokument.path("benutzerId").asString(), json.writeValueAsString(dokument)).update();
    }

    /** Dokumente einer Person, neueste zuerst. */
    public java.util.List<ObjectNode> vonBenutzer(String benutzerId) {
        return jdbc.sql("select daten from dokument where benutzer_id = ? order by coalesce(daten ->> 'angefordertAm', daten ->> 'erstelltAm', daten ->> 'datum', '') desc").param(benutzerId)
                .query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).list();
    }
}
