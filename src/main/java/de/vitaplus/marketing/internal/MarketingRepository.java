package de.vitaplus.marketing.internal;

import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Tabellen des Marketings: kampagne, kommunikationsvorlage, kommunikationsstrecke, kampagnenversand, werbewiderspruch. */
@Repository
public class MarketingRepository {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public MarketingRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    private ObjectNode lesen(String s) {
        return (ObjectNode) json.readTree(s);
    }

    private List<ObjectNode> liste(String tabelle) {
        return jdbc.sql("select daten from " + tabelle + " order by id").query((rs, n) -> lesen(rs.getString(1))).list();
    }

    private Optional<ObjectNode> eins(String tabelle, String id) {
        return jdbc.sql("select daten from " + tabelle + " where id = ?").param(id).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    private void speichern(String tabelle, ObjectNode d) {
        jdbc.sql("insert into " + tabelle + " (id, daten) values (?, cast(? as jsonb)) on conflict (id) do update set daten = excluded.daten")
                .params(d.path("id").asString(), json.writeValueAsString(d)).update();
    }

    // ------------------------------------------------------------------ Kampagnen, Vorlagen, Strecken

    public List<ObjectNode> kampagnen() {
        return liste("kampagne");
    }

    public Optional<ObjectNode> kampagne(String id) {
        return eins("kampagne", id);
    }

    public void kampagneSpeichern(ObjectNode k) {
        speichern("kampagne", k);
    }

    public long kampagnenImJahr(int jahr) {
        return jdbc.sql("select count(*) from kampagne where id like ?").param("KA-" + jahr + "-%").query(Long.class).single();
    }

    public List<ObjectNode> vorlagen() {
        return liste("kommunikationsvorlage");
    }

    public Optional<ObjectNode> vorlage(String id) {
        return eins("kommunikationsvorlage", id);
    }

    public void vorlageSpeichern(ObjectNode v) {
        speichern("kommunikationsvorlage", v);
    }

    public long anzahlVorlagen() {
        return jdbc.sql("select count(*) from kommunikationsvorlage").query(Long.class).single();
    }

    public List<ObjectNode> strecken() {
        return liste("kommunikationsstrecke");
    }

    public Optional<ObjectNode> strecke(String id) {
        return eins("kommunikationsstrecke", id);
    }

    public void streckeSpeichern(ObjectNode s) {
        speichern("kommunikationsstrecke", s);
    }

    public long anzahlStrecken() {
        return jdbc.sql("select count(*) from kommunikationsstrecke").query(Long.class).single();
    }

    // ------------------------------------------------------------------ Versandprotokoll

    public void versandSpeichern(ObjectNode v) {
        jdbc.sql("""
                        insert into kampagnenversand (id, quelle_id, kunden_id, token, daten) values (?, ?, ?, ?, cast(? as jsonb))
                        on conflict (id) do update set daten = excluded.daten""")
                .params(v.path("id").asString(), v.path("quelleId").asString(), v.path("kundenId").asString(), v.path("token").asString(),
                        json.writeValueAsString(v)).update();
    }

    public List<ObjectNode> versandZu(String quelleId) {
        return jdbc.sql("select daten from kampagnenversand where quelle_id = ? order by id").param(quelleId).query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public List<ObjectNode> versandAn(String kundenId) {
        return jdbc.sql("select daten from kampagnenversand where kunden_id = ? order by daten ->> 'am' desc").param(kundenId)
                .query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public List<ObjectNode> versandAlle() {
        return jdbc.sql("select daten from kampagnenversand order by id").query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public Optional<ObjectNode> versandMitToken(String token) {
        return jdbc.sql("select daten from kampagnenversand where token = ?").param(token).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    /** Löschfrist: Versandeinträge vor dem Stichtag (ISO-Zeitpunkt) */
    public long versandVor(String stichtag) {
        return jdbc.sql("select count(*) from kampagnenversand where daten ->> 'am' < ?").param(stichtag).query(Long.class).single();
    }

    public int versandLoeschenVor(String stichtag) {
        return jdbc.sql("delete from kampagnenversand where daten ->> 'am' < ?").param(stichtag).update();
    }

    // ------------------------------------------------------------------ Widersprüche

    public Optional<ObjectNode> widerspruch(String kundenId) {
        return jdbc.sql("select daten from werbewiderspruch where kunden_id = ?").param(kundenId).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public List<ObjectNode> widersprueche() {
        return jdbc.sql("select daten from werbewiderspruch order by kunden_id").query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public void widerspruchSpeichern(ObjectNode w) {
        jdbc.sql("insert into werbewiderspruch (kunden_id, daten) values (?, cast(? as jsonb)) on conflict (kunden_id) do update set daten = excluded.daten")
                .params(w.path("kundenId").asString(), json.writeValueAsString(w)).update();
    }
}
