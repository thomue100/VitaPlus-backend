package de.vitaplus.reporting.internal;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Tabellen des Reportings: berichtsdashboard, berichtsabo, berichtsstand. */
@Repository
public class ReportingRepository {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public ReportingRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    private ObjectNode lesen(String s) {
        return (ObjectNode) json.readTree(s);
    }

    // ------------------------------------------------------------------ Dashboard

    public Optional<ObjectNode> dashboard(String benutzerId) {
        return jdbc.sql("select daten from berichtsdashboard where benutzer_id = ?").param(benutzerId).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public void dashboardSpeichern(String benutzerId, ObjectNode d) {
        jdbc.sql("insert into berichtsdashboard (benutzer_id, daten) values (?, cast(? as jsonb)) on conflict (benutzer_id) do update set daten = excluded.daten")
                .params(benutzerId, json.writeValueAsString(d)).update();
    }

    public void dashboardLoeschen(String benutzerId) {
        jdbc.sql("delete from berichtsdashboard where benutzer_id = ?").param(benutzerId).update();
    }

    // ------------------------------------------------------------------ Abos

    /** Fällige Läufe nur einmal ausführen: Sperre je Bestand bis zum Ende der Transaktion (gleichzeitige Anfragen warten) */
    public void laeufeSperren() {
        jdbc.sql("select 1 from (select pg_advisory_xact_lock(hashtext('berichtsabo'), hashtext(current_schema()))) s").query(Integer.class).single();
    }

    public List<ObjectNode> abos() {
        return jdbc.sql("select daten from berichtsabo order by id").query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public List<ObjectNode> abosVon(String benutzerId) {
        return jdbc.sql("select daten from berichtsabo where benutzer_id = ? order by id").param(benutzerId).query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public Optional<ObjectNode> abo(String id) {
        return jdbc.sql("select daten from berichtsabo where id = ?").param(id).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public long aboAnzahl() {
        return jdbc.sql("select count(*) from berichtsabo").query(Long.class).single();
    }

    public void aboSpeichern(ObjectNode a) {
        jdbc.sql("insert into berichtsabo (id, benutzer_id, daten) values (?, ?, cast(? as jsonb)) on conflict (id) do update set daten = excluded.daten")
                .params(a.path("id").asString(), a.path("benutzerId").asString(), json.writeValueAsString(a)).update();
    }

    public void aboLoeschen(String id) {
        jdbc.sql("delete from berichtsabo where id = ?").param(id).update();
    }

    // ------------------------------------------------------------------ Ablage

    public void standSpeichern(ObjectNode s, Instant erstellt) {
        jdbc.sql("insert into berichtsstand (id, benutzer_id, erstellt, daten) values (?, ?, ?, cast(? as jsonb))")
                .params(s.path("id").asString(), s.path("benutzerId").asString(), Timestamp.from(erstellt), json.writeValueAsString(s)).update();
    }

    /** Stände einer Person, neueste zuerst (ohne das Ergebnis) */
    public List<ObjectNode> staendeVon(String benutzerId) {
        return jdbc.sql("select daten - 'ergebnis' from berichtsstand where benutzer_id = ? order by erstellt desc, id desc").param(benutzerId)
                .query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public Optional<ObjectNode> stand(String id) {
        return jdbc.sql("select daten from berichtsstand where id = ?").param(id).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public long standAnzahl() {
        return jdbc.sql("select count(*) from berichtsstand").query(Long.class).single();
    }

    public long staendeVor(Instant stichtag) {
        return jdbc.sql("select count(*) from berichtsstand where erstellt < ?").param(Timestamp.from(stichtag)).query(Long.class).single();
    }

    public int staendeLoeschenVor(Instant stichtag) {
        return jdbc.sql("delete from berichtsstand where erstellt < ?").param(Timestamp.from(stichtag)).update();
    }
}
