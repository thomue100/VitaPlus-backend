package de.vitaplus.vertrieb.internal;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Zeit;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Tabellen {@code lead} und {@code lead_ereignis}: das Lead-Dokument steht in {@code daten}, Such- und Verknüpfungsfelder zusätzlich in Spalten. */
@Repository
public class LeadRepository {

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;

    public LeadRepository(JdbcClient jdbc, JsonMapper json, Zeit zeit) {
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
    }

    private ObjectNode lesen(String s) {
        return (ObjectNode) json.readTree(s);
    }

    public List<ObjectNode> alle() {
        return jdbc.sql("select daten from lead order by erstellt desc, nummer desc").query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public List<ObjectNode> mitStatus(String status) {
        return jdbc.sql("select daten from lead where status = ? order by erstellt").param(status).query((rs, n) -> lesen(rs.getString(1))).list();
    }

    /** Offene Leads mit Wiedervorlage bis einschließlich {@code bis}. */
    public List<ObjectNode> wiedervorlagenBis(LocalDate bis) {
        return jdbc.sql("select daten from lead where wiedervorlage <= ? and status in ('NEU', 'KONTAKTIERT', 'QUALIFIZIERT', 'ANTRAG_LAEUFT') order by wiedervorlage")
                .param(bis).query((rs, n) -> lesen(rs.getString(1))).list();
    }

    /** Vermittlungen eines Partners (Leads mit Zuordnung). */
    public List<ObjectNode> fuerPartner(String partnerId) {
        return jdbc.sql("select daten from lead where partner_id = ? order by erstellt desc").param(partnerId).query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public List<ObjectNode> fuerVermittler(String vermittlerId) {
        return jdbc.sql("select daten from lead where vermittler_id = ? order by erstellt desc").param(vermittlerId).query((rs, n) -> lesen(rs.getString(1))).list();
    }

    /** Alle Leads mit Partnerzuordnung (Kennzahlen des Partnermanagements). */
    public List<ObjectNode> mitPartner() {
        return jdbc.sql("select daten from lead where partner_id is not null").query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public Optional<ObjectNode> finden(String id) {
        return jdbc.sql("select daten from lead where id = ?").param(id).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public Optional<ObjectNode> zurEinladung(String token) {
        return jdbc.sql("select daten from lead where einladung = ?").param(token).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public Optional<ObjectNode> zumVorgang(String vorgangId) {
        return jdbc.sql("select daten from lead where vorgang_id = ?").param(vorgangId).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public String neueNummer() {
        return "L-" + jdbc.sql("select nextval('lead_nummer_seq')").query(Long.class).single();
    }

    public void anlegen(ObjectNode l) {
        jdbc.sql("""
                insert into lead (id, nummer, status, zustaendig_id, gebiet, quelle, vorgang_id, einladung, wiedervorlage, partner_id, vermittler_id, erstellt, daten)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb))""")
                .params(l.path("id").asString(), l.path("nummer").asString(), l.path("status").asString(), text(l, "zustaendigId"), text(l, "gebiet"),
                        l.path("quelle").asString(), text(l, "vorgangId"), l.path("einladung").path("token").asString(null), wiedervorlage(l),
                        text(l, "partnerId"), text(l, "vermittlerId"),
                        java.sql.Timestamp.from(java.time.Instant.ofEpochMilli(zeit.millis(l.path("erstelltAm").asString()))), json.writeValueAsString(l))
                .update();
    }

    public void speichern(ObjectNode l) {
        l.put("geaendertAm", zeit.jetztIso());
        jdbc.sql("""
                update lead set status = ?, zustaendig_id = ?, gebiet = ?, quelle = ?, vorgang_id = ?, einladung = ?, wiedervorlage = ?, partner_id = ?,
                vermittler_id = ?, daten = cast(? as jsonb) where id = ?""")
                .params(l.path("status").asString(), text(l, "zustaendigId"), text(l, "gebiet"), l.path("quelle").asString(), text(l, "vorgangId"),
                        l.path("einladung").path("token").asString(null), wiedervorlage(l), text(l, "partnerId"), text(l, "vermittlerId"),
                        json.writeValueAsString(l), l.path("id").asString())
                .update();
    }

    private static String text(JsonNode l, String feld) {
        JsonNode n = l.path(feld);
        return n.isValueNode() && !n.isNull() && !n.asString("").isBlank() ? n.asString() : null;
    }

    private static LocalDate wiedervorlage(JsonNode l) {
        String d = l.path("wiedervorlage").path("datum").asString("");
        return d.isEmpty() ? null : Datum.parse(d);
    }

    // ------------------------------------------------------------------ Historie

    public void ereignis(String leadId, ObjectNode e) {
        jdbc.sql("insert into lead_ereignis (lead_id, zeitpunkt, daten) values (?, ?, cast(? as jsonb))")
                .params(leadId, java.sql.Timestamp.from(java.time.Instant.ofEpochMilli(zeit.millis(e.path("zeitpunkt").asString()))), json.writeValueAsString(e))
                .update();
    }

    public List<ObjectNode> historie(String leadId) {
        return jdbc.sql("select daten from lead_ereignis where lead_id = ? order by nr").param(leadId).query((rs, n) -> lesen(rs.getString(1))).list();
    }
}
