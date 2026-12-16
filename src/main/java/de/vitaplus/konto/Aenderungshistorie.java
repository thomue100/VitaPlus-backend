package de.vitaplus.konto;

import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.Zeit;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Änderungshistorie der persönlichen Angaben (Tabelle {@code aenderungshistorie}); die versicherte Person sieht sie im Profil. */
@Service
public class Aenderungshistorie {

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;

    public Aenderungshistorie(JdbcClient jdbc, JsonMapper json, Zeit zeit) {
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
    }

    /** @param von wer geändert hat, wie die versicherte Person es lesen soll (z. B. „Kundenservice VitaPlus“) */
    public void eintragen(String benutzerId, String bereich, String alt, String neu, String von) {
        ObjectNode h = json.createObjectNode().put("id", Ids.neu("ah")).put("benutzerId", benutzerId).put("zeitpunkt", zeit.jetztIso())
                .put("bereich", bereich).put("alt", alt).put("neu", neu).put("von", von);
        jdbc.sql("insert into aenderungshistorie (id, benutzer_id, zeitpunkt, daten) values (?, ?, ?, cast(? as jsonb))")
                .params(h.path("id").asString(), benutzerId, h.path("zeitpunkt").asString(), json.writeValueAsString(h)).update();
    }

    public List<ObjectNode> liste(String benutzerId) {
        return jdbc.sql("select daten from aenderungshistorie where benutzer_id = ? order by zeitpunkt desc").param(benutzerId)
                .query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).list();
    }
}
