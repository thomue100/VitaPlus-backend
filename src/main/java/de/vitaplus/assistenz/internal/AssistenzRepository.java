package de.vitaplus.assistenz.internal;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Tabellen der KI-Assistenz: ki_vorschlag, ki_modell, ki_beispiel. */
@Repository
public class AssistenzRepository {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public AssistenzRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    private ObjectNode lesen(String s) {
        return (ObjectNode) json.readTree(s);
    }

    public String schema() {
        return jdbc.sql("select current_schema()").query(String.class).single();
    }

    // ------------------------------------------------------------------ Vorschläge

    public void vorschlagSpeichern(ObjectNode v, Instant erstellt) {
        jdbc.sql("""
                insert into ki_vorschlag (id, komponente, objekt_art, objekt_id, erstellt, status, daten) values (?, ?, ?, ?, ?, ?, cast(? as jsonb))
                on conflict (id) do update set status = excluded.status, daten = excluded.daten""")
                .params(v.path("id").asString(), v.path("komponente").asString(), v.path("objektArt").asString(), v.path("objektId").asString(),
                        Timestamp.from(erstellt), v.path("status").asString(), json.writeValueAsString(v)).update();
    }

    public Optional<ObjectNode> vorschlag(String id) {
        return jdbc.sql("select daten from ki_vorschlag where id = ?").param(id).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public List<ObjectNode> vorschlaegeZu(String objektArt, String objektId) {
        return jdbc.sql("select daten from ki_vorschlag where objekt_art = ? and objekt_id = ? order by erstellt, id").params(objektArt, objektId)
                .query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public List<ObjectNode> vorschlaegeSeit(Instant ab, String komponente, int max) {
        return jdbc.sql("select daten from ki_vorschlag where erstellt >= ? and (cast(? as text) is null or komponente = ?) order by erstellt desc, id desc limit ?")
                .params(Timestamp.from(ab), komponente, komponente, max).query((rs, n) -> lesen(rs.getString(1))).list();
    }

    /** Anzahl je Komponente und Status seit dem Stichtag */
    public List<Object[]> zaehlen(Instant ab) {
        return jdbc.sql("select komponente, status, count(*) from ki_vorschlag where erstellt >= ? group by komponente, status")
                .param(Timestamp.from(ab)).query((rs, n) -> new Object[]{rs.getString(1), rs.getString(2), rs.getLong(3)}).list();
    }

    public long vorschlagAnzahl() {
        return jdbc.sql("select count(*) from ki_vorschlag").query(Long.class).single();
    }

    public long vorschlaegeVor(Instant stichtag) {
        return jdbc.sql("select count(*) from ki_vorschlag where erstellt < ?").param(Timestamp.from(stichtag)).query(Long.class).single();
    }

    public int vorschlaegeLoeschenVor(Instant stichtag) {
        return jdbc.sql("delete from ki_vorschlag where erstellt < ?").param(Timestamp.from(stichtag)).update();
    }

    // ------------------------------------------------------------------ Modelle

    public Optional<Integer> aktuelleVersion(String komponente) {
        return jdbc.sql("select max(version) from ki_modell where komponente = ?").param(komponente).query(Integer.class).optional();
    }

    public Optional<ObjectNode> modell(String komponente, int version) {
        return jdbc.sql("select daten from ki_modell where komponente = ? and version = ?").params(komponente, version)
                .query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    /** Versionen ohne die Wortzählungen, neueste zuerst */
    public List<ObjectNode> versionen(String komponente) {
        return jdbc.sql("select daten - 'modell' from ki_modell where komponente = ? order by version desc").param(komponente)
                .query((rs, n) -> lesen(rs.getString(1))).list();
    }

    /** Legt die Version an; gibt false zurück, wenn es sie schon gibt (gleichzeitiges Anlegen). */
    public boolean modellAnlegen(String komponente, int version, Instant erstellt, ObjectNode d) {
        return jdbc.sql("insert into ki_modell (komponente, version, erstellt, daten) values (?, ?, ?, cast(? as jsonb)) on conflict do nothing")
                .params(komponente, version, Timestamp.from(erstellt), json.writeValueAsString(d)).update() == 1;
    }

    // ------------------------------------------------------------------ Trainingsbeispiele

    public void beispielSpeichern(ObjectNode b, Instant erstellt) {
        jdbc.sql("""
                insert into ki_beispiel (id, komponente, status, erstellt, daten) values (?, ?, ?, ?, cast(? as jsonb))
                on conflict (id) do update set status = excluded.status, daten = excluded.daten""")
                .params(b.path("id").asString(), b.path("komponente").asString(), b.path("status").asString(), Timestamp.from(erstellt),
                        json.writeValueAsString(b)).update();
    }

    public Optional<ObjectNode> beispiel(String id) {
        return jdbc.sql("select daten from ki_beispiel where id = ?").param(id).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public List<ObjectNode> beispiele(String komponente, String status) {
        return jdbc.sql("select daten from ki_beispiel where komponente = ? and (cast(? as text) is null or status = ?) order by erstellt, id")
                .params(komponente, status, status).query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public long beispielAnzahl() {
        return jdbc.sql("select count(*) from ki_beispiel").query(Long.class).single();
    }
}
