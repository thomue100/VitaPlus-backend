package de.vitaplus.vertrieb.internal;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.vertrieb.Partnerregeln;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Tabellen des Partnermanagements: {@code partnertyp}, {@code partner}, {@code vermittler}, {@code partner_betreuung} und
 * {@code partner_protokoll}. Die Dokumente stehen in {@code daten}, Such- und Verknüpfungsfelder zusätzlich in Spalten.
 */
@Repository
public class PartnerRepository {

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;

    public PartnerRepository(JdbcClient jdbc, JsonMapper json, Zeit zeit) {
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
    }

    private ObjectNode lesen(String s) {
        return (ObjectNode) json.readTree(s);
    }

    private java.sql.Timestamp zeitpunkt(String lokal) {
        return java.sql.Timestamp.from(java.time.Instant.ofEpochMilli(zeit.millis(lokal)));
    }

    private static String text(JsonNode d, String feld) {
        JsonNode n = d.path(feld);
        return n.isValueNode() && !n.isNull() && !n.asString("").isBlank() ? n.asString() : null;
    }

    // ------------------------------------------------------------------ Partnertypen

    public List<ObjectNode> typen() {
        return jdbc.sql("select daten from partnertyp order by reihenfolge").query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public Optional<ObjectNode> typ(String schluessel) {
        return jdbc.sql("select daten from partnertyp where schluessel = ?").param(schluessel).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public void typSpeichern(ObjectNode t) {
        jdbc.sql("""
                insert into partnertyp (schluessel, reihenfolge, daten) values (?, coalesce((select max(reihenfolge) + 1 from partnertyp), 1), cast(? as jsonb))
                on conflict (schluessel) do update set daten = excluded.daten""")
                .params(t.path("schluessel").asString(), json.writeValueAsString(t)).update();
    }

    // ------------------------------------------------------------------ Partner

    public List<ObjectNode> partner() {
        return jdbc.sql("select daten from partner order by id").query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public Optional<ObjectNode> partner(String id) {
        return jdbc.sql("select daten from partner where id = ?").param(id).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public String neuePartnernummer() {
        return "P-" + jdbc.sql("select nextval('partner_nummer_seq')").query(Long.class).single();
    }

    public void partnerAnlegen(ObjectNode p) {
        jdbc.sql("insert into partner (id, status, typ, region, betreuer_id, vertragsende, erstellt, daten) values (?, ?, ?, ?, ?, ?, ?, cast(? as jsonb))")
                .params(p.path("id").asString(), p.path("status").asString(), p.path("typ").asString(), text(p, "region"), text(p, "betreuerId"),
                        datum(p, "vertragsende"), zeitpunkt(p.path("erstelltAm").asString()), json.writeValueAsString(p))
                .update();
    }

    public void partnerSpeichern(ObjectNode p) {
        p.put("geaendertAm", zeit.jetztIso());
        jdbc.sql("update partner set status = ?, typ = ?, region = ?, betreuer_id = ?, vertragsende = ?, daten = cast(? as jsonb) where id = ?")
                .params(p.path("status").asString(), p.path("typ").asString(), text(p, "region"), text(p, "betreuerId"), datum(p, "vertragsende"),
                        json.writeValueAsString(p), p.path("id").asString())
                .update();
    }

    private static LocalDate datum(JsonNode d, String feld) {
        String s = text(d, feld);
        return s == null ? null : Datum.parse(s);
    }

    // ------------------------------------------------------------------ Vermittler

    public List<ObjectNode> vermittler() {
        return jdbc.sql("select daten from vermittler order by id").query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public List<ObjectNode> vermittlerVon(String partnerId) {
        return jdbc.sql("select daten from vermittler where partner_id = ? order by id").param(partnerId).query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public Optional<ObjectNode> vermittler(String id) {
        return jdbc.sql("select daten from vermittler where id = ?").param(id).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public String neueVermittlernummer() {
        return "VM-" + jdbc.sql("select nextval('vermittler_nummer_seq')").query(Long.class).single();
    }

    public void vermittlerAnlegen(ObjectNode v) {
        jdbc.sql("insert into vermittler (id, partner_id, status, erstellt, daten) values (?, ?, ?, ?, cast(? as jsonb))")
                .params(v.path("id").asString(), v.path("partnerId").asString(), v.path("status").asString(), zeitpunkt(v.path("erstelltAm").asString()),
                        json.writeValueAsString(v))
                .update();
    }

    public void vermittlerSpeichern(ObjectNode v) {
        v.put("geaendertAm", zeit.jetztIso());
        jdbc.sql("update vermittler set status = ?, daten = cast(? as jsonb) where id = ?")
                .params(v.path("status").asString(), json.writeValueAsString(v), v.path("id").asString()).update();
    }

    // ------------------------------------------------------------------ Betreuung

    public List<ObjectNode> betreuung(String partnerId) {
        return jdbc.sql("select nr, erledigt, daten from partner_betreuung where partner_id = ? order by zeitpunkt desc, nr desc").param(partnerId)
                .query((rs, n) -> eintrag(rs.getLong(1), rs.getBoolean(2), rs.getString(3))).list();
    }

    /** Offene Aufgaben, Wiedervorlagen und Termine aller Partner bis einschließlich {@code bis}. */
    public List<ObjectNode> offeneBis(LocalDate bis) {
        return jdbc.sql("select nr, erledigt, daten, partner_id from partner_betreuung where not erledigt and faellig <= ? order by faellig").param(bis)
                .query((rs, n) -> eintrag(rs.getLong(1), rs.getBoolean(2), rs.getString(3)).put("partnerId", rs.getString(4))).list();
    }

    private ObjectNode eintrag(long nr, boolean erledigt, String daten) {
        ObjectNode o = lesen(daten);
        o.put("nr", nr);
        o.put("erledigt", erledigt);
        return o;
    }

    public long betreuungErfassen(String partnerId, ObjectNode e) {
        return jdbc.sql("insert into partner_betreuung (partner_id, zeitpunkt, faellig, daten) values (?, ?, ?, cast(? as jsonb)) returning nr")
                .params(partnerId, zeitpunkt(e.path("zeitpunkt").asString()), datum(e, "faellig"), json.writeValueAsString(e)).query(Long.class).single();
    }

    public Optional<ObjectNode> betreuungseintrag(String partnerId, long nr) {
        return jdbc.sql("select nr, erledigt, daten from partner_betreuung where partner_id = ? and nr = ?").params(partnerId, nr)
                .query((rs, n) -> eintrag(rs.getLong(1), rs.getBoolean(2), rs.getString(3))).optional();
    }

    public void erledigt(long nr, ObjectNode e) {
        e.remove("nr");
        e.remove("erledigt");
        jdbc.sql("update partner_betreuung set erledigt = true, daten = cast(? as jsonb) where nr = ?").params(json.writeValueAsString(e), nr).update();
    }

    public long beschwerden(String partnerId) {
        return jdbc.sql("select count(*) from partner_betreuung where partner_id = ? and daten->>'art' = 'BESCHWERDE'").param(partnerId).query(Long.class).single();
    }

    // ------------------------------------------------------------------ Protokoll

    /**
     * Hängt einen Eintrag an das Protokoll an. Die Tabelle wird dafür gesperrt, damit die Kette auch bei gleichzeitigen Änderungen
     * lückenlos bleibt; Änderungen und Löschungen verhindert ein Trigger in der Datenbank.
     */
    public void protokollieren(ObjectNode e) {
        jdbc.sql("lock table partner_protokoll in exclusive mode").update();
        String vorher = jdbc.sql("select hash from partner_protokoll order by nr desc limit 1").query(String.class).optional().orElse(Partnerregeln.KETTENANFANG);
        String daten = json.writeValueAsString(e);
        jdbc.sql("""
                insert into partner_protokoll (zeitpunkt, partner_id, objekt, objekt_id, aktion, wer_id, daten, vorheriger_hash, hash)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(zeitpunkt(e.path("zeitpunkt").asString()), text(e, "partnerId"), e.path("objekt").asString(), text(e, "objektId"),
                        e.path("aktion").asString(), text(e, "werId"), daten, vorher, Partnerregeln.protokollHash(vorher, daten))
                .update();
    }

    /** Ein Protokolleintrag mit Nummer und Hashes, wie gespeichert. */
    public record Protokollzeile(long nr, String daten, String vorherigerHash, String hash) {
    }

    /** Einträge mit Filtern, neueste zuerst; {@code partnerId} leer = alle. */
    public List<ObjectNode> protokoll(String partnerId, String objekt, String aktion, LocalDate von, LocalDate bis, int grenze) {
        StringBuilder sql = new StringBuilder("select nr, daten, hash from partner_protokoll where true");
        List<Object> p = new java.util.ArrayList<>();
        if (partnerId != null) { sql.append(" and partner_id = ?"); p.add(partnerId); }
        if (objekt != null) { sql.append(" and objekt = ?"); p.add(objekt); }
        if (aktion != null) { sql.append(" and aktion = ?"); p.add(aktion); }
        if (von != null) { sql.append(" and zeitpunkt >= ?"); p.add(java.sql.Timestamp.valueOf(von.atStartOfDay())); }
        if (bis != null) { sql.append(" and zeitpunkt < ?"); p.add(java.sql.Timestamp.valueOf(bis.plusDays(1).atStartOfDay())); }
        sql.append(" order by nr desc limit ").append(Math.max(1, Math.min(grenze, 2000)));
        return jdbc.sql(sql.toString()).params(p).query((rs, n) -> {
            ObjectNode o = lesen(rs.getString(2));
            o.put("nr", rs.getLong(1));
            o.put("hash", rs.getString(3));
            return o;
        }).list();
    }

    /** Alle Zeilen in Reihenfolge – für die Prüfung der Kette. */
    public List<Protokollzeile> kette() {
        return jdbc.sql("select nr, daten, vorheriger_hash, hash from partner_protokoll order by nr")
                .query((rs, n) -> new Protokollzeile(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4))).list();
    }

    public long abgelehnteVermittlungenSeit(LocalDate seit) {
        return jdbc.sql("select count(*) from partner_protokoll where aktion = 'VERMITTLUNG_ABGELEHNT' and zeitpunkt >= ?")
                .param(java.sql.Timestamp.valueOf(seit.atStartOfDay())).query(Long.class).single();
    }
}
