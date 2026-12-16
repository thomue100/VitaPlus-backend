package de.vitaplus.vertrieb.internal;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import de.vitaplus.gemeinsam.Hash;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.Zeit;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Tabellen des Partnerportals. {@code portal_token}: Einmal-Links (gespeichert wird nur der SHA-256-Hash); dazu Dokumentbibliothek,
 * Kenntnisnahmen, Nachrichten und Benachrichtigungen.
 */
@Repository
public class PortalRepository {

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;

    public PortalRepository(JdbcClient jdbc, JsonMapper json, Zeit zeit) {
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
    }

    private ObjectNode lesen(String s) {
        return (ObjectNode) json.readTree(s);
    }

    private Timestamp jetzt() {
        return Timestamp.from(zeit.jetzt());
    }

    private static String text(JsonNode d, String feld) {
        JsonNode n = d.path(feld);
        return n.isValueNode() && !n.isNull() && !n.asString("").isBlank() ? n.asString() : null;
    }

    // ------------------------------------------------------------------ Einmal-Links

    /** Neuer Einmal-Link; ein früherer derselben Art für dasselbe Konto wird ungültig. Liefert den Token im Klartext (nur für den Link). */
    public String tokenAnlegen(String art, String benutzerId, Instant gueltigBis) {
        jdbc.sql("delete from portal_token where benutzer_id = ? and art = ?").params(benutzerId, art).update();
        String roh = Ids.zufall(32);
        jdbc.sql("insert into portal_token (token_hash, art, benutzer_id, gueltig_bis) values (?, ?, ?, ?)")
                .params(Hash.sha256(roh), art, benutzerId, Timestamp.from(gueltigBis)).update();
        return roh;
    }

    /** Konto zu einem gültigen Einmal-Link der Art, ohne ihn zu verbrauchen. */
    public Optional<String> tokenKonto(String art, String roh, Instant jetzt) {
        if (roh == null || roh.isBlank()) return Optional.empty();
        return jdbc.sql("select benutzer_id from portal_token where token_hash = ? and art = ? and gueltig_bis >= ?")
                .params(Hash.sha256(roh), art, Timestamp.from(jetzt)).query(String.class).optional();
    }

    public void tokenVerbrauchen(String roh) {
        jdbc.sql("delete from portal_token where token_hash = ?").param(Hash.sha256(roh == null ? "" : roh)).update();
    }

    public boolean offeneEinladung(String benutzerId, Instant jetzt) {
        return jdbc.sql("select count(*) from portal_token where benutzer_id = ? and art in ('EINLADUNG', 'AKTIVIERUNG') and gueltig_bis >= ?")
                .params(benutzerId, Timestamp.from(jetzt)).query(Long.class).single() > 0;
    }

    // ------------------------------------------------------------------ Dokumente

    public List<ObjectNode> dokumente() {
        return jdbc.sql("select daten from portal_dokument order by erstellt desc, id desc").query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public Optional<ObjectNode> dokument(String id) {
        return jdbc.sql("select daten from portal_dokument where id = ?").param(id).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public String neueDokumentnummer() {
        return "PD-" + jdbc.sql("select nextval('portal_dokument_nummer_seq')").query(Long.class).single();
    }

    public void dokumentSpeichern(ObjectNode d) {
        jdbc.sql("""
                insert into portal_dokument (id, partner_id, kategorie, status, erstellt, daten) values (?, ?, ?, ?, ?, cast(? as jsonb))
                on conflict (id) do update set status = excluded.status, daten = excluded.daten""")
                .params(d.path("id").asString(), text(d, "partnerId"), d.path("kategorie").asString(), d.path("status").asString(), jetzt(), json.writeValueAsString(d))
                .update();
    }

    /** Kenntnisnahme vermerken (einmal je Konto); liefert, ob sie neu ist. */
    public boolean kenntnisnehmen(String dokumentId, String benutzerId) {
        return jdbc.sql("insert into portal_kenntnisnahme (dokument_id, benutzer_id, zeitpunkt) values (?, ?, ?) on conflict do nothing")
                .params(dokumentId, benutzerId, jetzt()).update() > 0;
    }

    /** Kenntnisnahmen eines Kontos: Dokument → Zeitpunkt. */
    public Map<String, String> kenntnisnahmenVon(String benutzerId) {
        Map<String, String> m = new java.util.HashMap<>();
        jdbc.sql("select dokument_id, zeitpunkt from portal_kenntnisnahme where benutzer_id = ?").param(benutzerId)
                .query((rs, n) -> Map.entry(rs.getString(1), zeit.lokal(rs.getTimestamp(2).getTime()))).list().forEach(e -> m.put(e.getKey(), e.getValue()));
        return m;
    }

    /** Kenntnisnahmen eines Dokuments: Konto → Zeitpunkt. */
    public Map<String, String> kenntnisnahmenZu(String dokumentId) {
        Map<String, String> m = new java.util.LinkedHashMap<>();
        jdbc.sql("select benutzer_id, zeitpunkt from portal_kenntnisnahme where dokument_id = ? order by zeitpunkt").param(dokumentId)
                .query((rs, n) -> Map.entry(rs.getString(1), zeit.lokal(rs.getTimestamp(2).getTime()))).list().forEach(e -> m.put(e.getKey(), e.getValue()));
        return m;
    }

    // ------------------------------------------------------------------ Nachrichten

    public List<ObjectNode> nachrichten() {
        return jdbc.sql("select daten from portal_nachricht order by geaendert desc").query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public List<ObjectNode> nachrichtenVon(String partnerId) {
        return jdbc.sql("select daten from portal_nachricht where partner_id = ? order by geaendert desc").param(partnerId).query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public Optional<ObjectNode> nachricht(String id) {
        return jdbc.sql("select daten from portal_nachricht where id = ?").param(id).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public String neueNachrichtennummer() {
        return "PN-" + jdbc.sql("select nextval('portal_nachricht_nummer_seq')").query(Long.class).single();
    }

    public void nachrichtSpeichern(ObjectNode d) {
        jdbc.sql("""
                insert into portal_nachricht (id, partner_id, vermittler_id, thema, status, erstellt, geaendert, daten) values (?, ?, ?, ?, ?, ?, ?, cast(? as jsonb))
                on conflict (id) do update set status = excluded.status, geaendert = excluded.geaendert, daten = excluded.daten""")
                .params(d.path("id").asString(), d.path("partnerId").asString(), text(d, "vermittlerId"), d.path("thema").asString(), d.path("status").asString(),
                        jetzt(), jetzt(), json.writeValueAsString(d))
                .update();
    }

    // ------------------------------------------------------------------ Benachrichtigungen

    public void benachrichtigen(String benutzerId, String titel, String text, String link) {
        jdbc.sql("insert into portal_benachrichtigung (id, benutzer_id, zeitpunkt, titel, text, link) values (?, ?, ?, ?, ?, ?)")
                .params(Ids.neu("pb"), benutzerId, jetzt(), titel, text, link).update();
    }

    public List<ObjectNode> benachrichtigungen(String benutzerId) {
        return jdbc.sql("select id, zeitpunkt, titel, text, link, gelesen from portal_benachrichtigung where benutzer_id = ? order by zeitpunkt desc limit 100")
                .param(benutzerId).query((rs, n) -> {
                    ObjectNode o = json.createObjectNode().put("id", rs.getString("id")).put("zeitpunkt", zeit.lokal(rs.getTimestamp("zeitpunkt").getTime()))
                            .put("titel", rs.getString("titel")).put("text", rs.getString("text")).put("gelesen", rs.getBoolean("gelesen"));
                    if (rs.getString("link") != null) o.put("link", rs.getString("link"));
                    return o;
                }).list();
    }

    public void gelesen(String benutzerId, String id) {
        if ("alle".equals(id)) jdbc.sql("update portal_benachrichtigung set gelesen = true where benutzer_id = ?").param(benutzerId).update();
        else jdbc.sql("update portal_benachrichtigung set gelesen = true where benutzer_id = ? and id = ?").params(benutzerId, id).update();
    }
}
