package de.vitaplus.kundenservice.internal;

import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Tabellen {@code kundenhinweis}, {@code kundenabgleich} und {@code kundenservice_einstellung}. */
@Repository
public class KundenRepository {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public KundenRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    private ObjectNode lesen(String s) {
        return (ObjectNode) json.readTree(s);
    }

    public List<ObjectNode> hinweise(String kundenId) {
        return jdbc.sql("select daten from kundenhinweis where kunden_id = ? order by erstellt desc").param(kundenId)
                .query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public Optional<ObjectNode> hinweis(String id) {
        return jdbc.sql("select daten from kundenhinweis where id = ?").param(id).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    /** Offene Wiedervorlagen einer zuständigen Person über alle Kunden. */
    public List<ObjectNode> offeneWiedervorlagen(String zustaendigId) {
        return jdbc.sql("""
                        select daten from kundenhinweis where daten ->> 'zustaendigId' = ? and coalesce(daten ->> 'wiedervorlage', '') <> ''
                        and coalesce(cast(daten ->> 'erledigt' as boolean), false) = false order by daten ->> 'wiedervorlage'""")
                .param(zustaendigId).query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public void hinweisAnlegen(ObjectNode h) {
        jdbc.sql("insert into kundenhinweis (id, kunden_id, sichtbarkeit, erstellt, daten) values (?, ?, ?, ?, cast(? as jsonb))")
                .params(h.path("id").asString(), h.path("kundenId").asString(), h.path("sichtbarkeit").asString(), h.path("erstellt").asString(),
                        json.writeValueAsString(h)).update();
    }

    /** Nur der Erledigt-Vermerk ändert sich; Text, Verfasser und Zeitpunkt bleiben unverändert. */
    public void hinweisSpeichern(ObjectNode h) {
        jdbc.sql("update kundenhinweis set daten = cast(? as jsonb) where id = ?").params(json.writeValueAsString(h), h.path("id").asString()).update();
    }

    public Optional<Abgleich> abgleich(String kundenId) {
        return jdbc.sql("select stand, daten from kundenabgleich where kunden_id = ?").param(kundenId)
                .query((rs, n) -> new Abgleich(rs.getString(1), lesen(rs.getString(2)))).optional();
    }

    public void abgleichSpeichern(String kundenId, String standIso, ObjectNode daten) {
        jdbc.sql("""
                        insert into kundenabgleich (kunden_id, stand, daten) values (?, ?, cast(? as jsonb))
                        on conflict (kunden_id) do update set stand = excluded.stand, daten = excluded.daten""")
                .params(kundenId, standIso, json.writeValueAsString(daten)).update();
    }

    public Optional<ObjectNode> einstellung(String schluessel) {
        return jdbc.sql("select daten from kundenservice_einstellung where schluessel = ?").param(schluessel).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public void einstellungSetzen(String schluessel, ObjectNode daten) {
        jdbc.sql("""
                        insert into kundenservice_einstellung (schluessel, daten) values (?, cast(? as jsonb))
                        on conflict (schluessel) do update set daten = excluded.daten""")
                .params(schluessel, json.writeValueAsString(daten)).update();
    }

    public record Abgleich(String stand, ObjectNode daten) {
    }
}
