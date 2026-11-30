package de.vitaplus.vorgaenge;

import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import de.vitaplus.gemeinsam.Zeit;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Vorgänge als JSON-Dokument in derselben Form wie im API-Vertrag. Status, Typ und Zeitpunkte stehen zusätzlich
 * in eigenen Spalten, damit Listen und Prüfungen (Duplikate, offene Anträge) in der Datenbank laufen.
 */
@Repository
public class VorgangRepository {

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;

    public VorgangRepository(JdbcClient jdbc, JsonMapper json, Zeit zeit) {
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
    }

    /** Alle Vorgänge einer Person, neueste zuerst. */
    public List<ObjectNode> vonBenutzer(String benutzerId) {
        return jdbc.sql("select daten from vorgang where benutzer_id = ? order by erstellt_am desc, vorgangsnummer desc").param(benutzerId)
                .query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).list();
    }

    public List<ObjectNode> vonBenutzerUndTyp(String benutzerId, String typ) {
        return jdbc.sql("select daten from vorgang where benutzer_id = ? and typ = ? order by erstellt_am desc").params(benutzerId, typ)
                .query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).list();
    }

    /** Alle eingereichten Vorgänge (ohne Entwürfe) – für die Sachbearbeitung. */
    public List<ObjectNode> eingereichte() {
        return jdbc.sql("select daten from vorgang where status <> 'ENTWURF' order by erstellt_am")
                .query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).list();
    }

    public Optional<ObjectNode> finden(String id) {
        return jdbc.sql("select daten from vorgang where id = ?").param(id).query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).optional();
    }

    public Optional<ObjectNode> eigener(String id, String benutzerId) {
        return jdbc.sql("select daten from vorgang where id = ? and benutzer_id = ?").params(id, benutzerId)
                .query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).optional();
    }

    public void anlegen(ObjectNode v) {
        jdbc.sql("""
                        insert into vorgang (id, vorgangsnummer, benutzer_id, typ, status, erstellt_am, geaendert_am, daten)
                        values (?, ?, ?, ?, ?, ?, ?, cast(? as jsonb))""")
                .params(v.path("id").asString(), v.path("vorgangsnummer").asString(), v.path("benutzerId").asString(), v.path("typ").asString(),
                        v.path("status").asString(), v.path("erstelltAm").asString(), v.path("geaendertAm").asString(), json.writeValueAsString(v))
                .update();
    }

    public void speichern(ObjectNode v) {
        jdbc.sql("update vorgang set status = ?, erstellt_am = ?, geaendert_am = ?, daten = cast(? as jsonb) where id = ?")
                .params(v.path("status").asString(), v.path("erstelltAm").asString(), v.path("geaendertAm").asString(), json.writeValueAsString(v),
                        v.path("id").asString())
                .update();
    }

    public void loeschen(String id) {
        jdbc.sql("delete from vorgang where id = ?").param(id).update();
    }

    /** Neue Vorgangsnummer im Format der Simulation, z. B. VP-2026-002001. */
    public String neueNummer() {
        long n = jdbc.sql("select nextval('vorgangsnummer_seq')").query(Long.class).single();
        return "VP-%d-%06d".formatted(zeit.heute().getYear(), n);
    }
}
