package de.vitaplus.konto;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.Zeit;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Einwilligungen (Tabelle {@code einwilligung}) mit Verlauf; andere Module fragen und erteilen sie nur hierüber. */
@Service
public class Einwilligungen {

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;

    public Einwilligungen(JdbcClient jdbc, JsonMapper json, Zeit zeit) {
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
    }

    public boolean erteilt(String benutzerId, String code) {
        return jdbc.sql("select coalesce(cast(daten ->> 'erteilt' as boolean), false) from einwilligung where benutzer_id = ? and code = ?")
                .params(benutzerId, code).query(Boolean.class).optional().orElse(false);
    }

    /**
     * Einwilligung erteilen oder widerrufen; der Verlauf bleibt erhalten.
     *
     * @param kanal z. B. {@code Online}, {@code Chat}
     */
    public void setzen(String benutzerId, String code, boolean erteilt, String kanal) {
        String jetzt = zeit.jetztIso();
        ObjectNode e = jdbc.sql("select daten from einwilligung where benutzer_id = ? and code = ?").params(benutzerId, code)
                .query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).optional()
                .orElseGet(() -> {
                    ObjectNode n = json.createObjectNode().put("id", Ids.neu("ew")).put("benutzerId", benutzerId).put("code", code);
                    n.putArray("historie");
                    return n;
                });
        e.put("erteilt", erteilt);
        e.put("zeitpunkt", jetzt);
        ((ArrayNode) e.path("historie")).addObject().put("zeitpunkt", jetzt).put("erteilt", erteilt).put("kanal", kanal);
        jdbc.sql("""
                        insert into einwilligung (id, benutzer_id, code, daten) values (?, ?, ?, cast(? as jsonb))
                        on conflict (benutzer_id, code) do update set daten = excluded.daten""")
                .params(e.path("id").asString(), benutzerId, code, json.writeValueAsString(e)).update();
    }
}
