package de.vitaplus.vertrieb.internal;

import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Zeit;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Tabellen der Vergütung: {@code verguetungsmodell}, {@code vermittlung}, {@code verguetungsbuchung}, {@code abrechnung} und
 * {@code verguetung_einstellung}. Die Dokumente stehen in {@code daten}, Such- und Verknüpfungsfelder zusätzlich in Spalten.
 */
@Repository
public class VerguetungRepository {

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;

    public VerguetungRepository(JdbcClient jdbc, JsonMapper json, Zeit zeit) {
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
    }

    private ObjectNode lesen(String s) {
        return (ObjectNode) json.readTree(s);
    }

    private java.sql.Timestamp jetzt() {
        return java.sql.Timestamp.from(zeit.jetzt());
    }

    private static String text(JsonNode d, String feld) {
        JsonNode n = d.path(feld);
        return n.isValueNode() && !n.isNull() && !n.asString("").isBlank() ? n.asString() : null;
    }

    // ------------------------------------------------------------------ Vergütungsmodelle

    public List<ObjectNode> modelle() {
        return jdbc.sql("select daten from verguetungsmodell order by typ, gueltig_ab, id").query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public Optional<ObjectNode> modell(String id) {
        return jdbc.sql("select daten from verguetungsmodell where id = ?").param(id).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public String neueModellnummer() {
        return "MD-" + jdbc.sql("select nextval('verguetungsmodell_nummer_seq')").query(Long.class).single();
    }

    public void modellSpeichern(ObjectNode m) {
        jdbc.sql("""
                insert into verguetungsmodell (id, typ, gueltig_ab, status, erstellt, daten) values (?, ?, ?, ?, ?, cast(? as jsonb))
                on conflict (id) do update set status = excluded.status, daten = excluded.daten""")
                .params(m.path("id").asString(), m.path("typ").asString(), Datum.parse(m.path("gueltigAb").asString()), m.path("status").asString(), jetzt(),
                        json.writeValueAsString(m))
                .update();
    }

    // ------------------------------------------------------------------ Vermittlungen

    public List<ObjectNode> vermittlungen() {
        return jdbc.sql("select daten from vermittlung order by erstellt desc, id desc").query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public List<ObjectNode> vermittlungenMitStatus(List<String> status) {
        return jdbc.sql("select daten from vermittlung where status in (:s) order by erstellt, id").param("s", status).query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public List<ObjectNode> vermittlungenVon(String partnerId) {
        return jdbc.sql("select daten from vermittlung where partner_id = ? order by erstellt desc, id desc").param(partnerId).query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public Optional<ObjectNode> vermittlung(String id) {
        return jdbc.sql("select daten from vermittlung where id = ?").param(id).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public Optional<ObjectNode> vermittlungZumLead(String leadId) {
        return jdbc.sql("select daten from vermittlung where lead_id = ?").param(leadId).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public List<ObjectNode> vermittlungenFuerVersicherten(String versichertennummer) {
        return jdbc.sql("select daten from vermittlung where versichertennummer = ? order by erstellt").param(versichertennummer)
                .query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public String neueVermittlungsnummer() {
        return "VN-" + jdbc.sql("select nextval('vermittlung_nummer_seq')").query(Long.class).single();
    }

    public void vermittlungAnlegen(ObjectNode v, java.sql.Timestamp erstellt) {
        jdbc.sql("insert into vermittlung (id, lead_id, partner_id, vermittler_id, status, versichertennummer, erstellt, daten) values (?, ?, ?, ?, ?, ?, ?, cast(? as jsonb))")
                .params(v.path("id").asString(), v.path("leadId").asString(), v.path("partnerId").asString(), v.path("vermittlerId").asString(), v.path("status").asString(),
                        text(v, "versichertennummer"), erstellt == null ? jetzt() : erstellt, json.writeValueAsString(v))
                .update();
    }

    public void vermittlungSpeichern(ObjectNode v) {
        jdbc.sql("update vermittlung set partner_id = ?, vermittler_id = ?, status = ?, versichertennummer = ?, daten = cast(? as jsonb) where id = ?")
                .params(v.path("partnerId").asString(), v.path("vermittlerId").asString(), v.path("status").asString(), text(v, "versichertennummer"),
                        json.writeValueAsString(v), v.path("id").asString())
                .update();
    }

    // ------------------------------------------------------------------ Buchungen

    private ObjectNode buchung(java.sql.ResultSet rs) throws java.sql.SQLException {
        ObjectNode b = lesen(rs.getString("daten"));
        b.put("nr", rs.getLong("nr")).put("partnerId", rs.getString("partner_id")).put("art", rs.getString("art")).put("status", rs.getString("status"))
                .put("betragCent", rs.getLong("betrag_cent"));
        if (rs.getString("vermittlung_id") != null) b.put("vermittlungId", rs.getString("vermittlung_id"));
        if (rs.getString("abrechnung_id") != null) b.put("abrechnungId", rs.getString("abrechnung_id"));
        b.put("erstellt", zeit.lokal(rs.getTimestamp("erstellt").getTime()));
        return b;
    }

    private static final String BUCHUNG = "select nr, partner_id, vermittlung_id, art, status, betrag_cent, abrechnung_id, erstellt, daten from verguetungsbuchung ";

    public long buchen(String partnerId, String vermittlungId, String art, String status, long betragCent, ObjectNode daten) {
        return jdbc.sql("insert into verguetungsbuchung (partner_id, vermittlung_id, art, status, betrag_cent, erstellt, daten) values (?, ?, ?, ?, ?, ?, cast(? as jsonb)) returning nr")
                .params(partnerId, vermittlungId, art, status, betragCent, jetzt(), json.writeValueAsString(daten)).query(Long.class).single();
    }

    public Optional<ObjectNode> buchung(long nr) {
        return jdbc.sql(BUCHUNG + "where nr = ?").param(nr).query((rs, n) -> buchung(rs)).optional();
    }

    public void buchungSpeichern(long nr, String status, String abrechnungId, ObjectNode daten) {
        ObjectNode d = daten.deepCopy();
        for (String f : List.of("nr", "partnerId", "art", "status", "betragCent", "vermittlungId", "abrechnungId", "erstellt")) d.remove(f);
        jdbc.sql("update verguetungsbuchung set status = ?, abrechnung_id = ?, daten = cast(? as jsonb) where nr = ?")
                .params(status, abrechnungId, json.writeValueAsString(d), nr).update();
    }

    public List<ObjectNode> buchungen() {
        return jdbc.sql(BUCHUNG + "order by nr desc").query((rs, n) -> buchung(rs)).list();
    }

    public List<ObjectNode> buchungenVon(String partnerId) {
        return jdbc.sql(BUCHUNG + "where partner_id = ? order by nr desc").param(partnerId).query((rs, n) -> buchung(rs)).list();
    }

    public List<ObjectNode> buchungenZurVermittlung(String vermittlungId) {
        return jdbc.sql(BUCHUNG + "where vermittlung_id = ? order by nr").param(vermittlungId).query((rs, n) -> buchung(rs)).list();
    }

    public List<ObjectNode> buchungenDerAbrechnung(String abrechnungId) {
        return jdbc.sql(BUCHUNG + "where abrechnung_id = ? order by nr").param(abrechnungId).query((rs, n) -> buchung(rs)).list();
    }

    public List<ObjectNode> offeneBuchungen() {
        return jdbc.sql(BUCHUNG + "where status = 'OFFEN' and abrechnung_id is null order by partner_id, nr").query((rs, n) -> buchung(rs)).list();
    }

    // ------------------------------------------------------------------ Abrechnungen

    public List<ObjectNode> abrechnungen() {
        return jdbc.sql("select daten from abrechnung order by periode desc, id desc").query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public List<ObjectNode> abrechnungenVon(String partnerId) {
        return jdbc.sql("select daten from abrechnung where partner_id = ? order by periode desc").param(partnerId).query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public Optional<ObjectNode> abrechnung(String id) {
        return jdbc.sql("select daten from abrechnung where id = ?").param(id).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public boolean abrechnungVorhanden(String partnerId, String periode) {
        return jdbc.sql("select count(*) from abrechnung where partner_id = ? and periode = ?").params(partnerId, periode).query(Long.class).single() > 0;
    }

    public String neueAbrechnungsnummer(String periode) {
        return "AB-" + periode.replace("-", "") + "-" + jdbc.sql("select nextval('abrechnung_nummer_seq')").query(Long.class).single();
    }

    public void abrechnungSpeichern(ObjectNode a) {
        jdbc.sql("""
                insert into abrechnung (id, partner_id, periode, status, erstellt, daten) values (?, ?, ?, ?, ?, cast(? as jsonb))
                on conflict (id) do update set status = excluded.status, daten = excluded.daten""")
                .params(a.path("id").asString(), a.path("partnerId").asString(), a.path("periode").asString(), a.path("status").asString(), jetzt(),
                        json.writeValueAsString(a))
                .update();
    }

    // ------------------------------------------------------------------ Einstellungen

    public Optional<ObjectNode> einstellung(String schluessel) {
        return jdbc.sql("select daten from verguetung_einstellung where schluessel = ?").param(schluessel).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public void einstellungSpeichern(String schluessel, ObjectNode daten) {
        jdbc.sql("insert into verguetung_einstellung (schluessel, daten) values (?, cast(? as jsonb)) on conflict (schluessel) do update set daten = excluded.daten")
                .params(schluessel, json.writeValueAsString(daten)).update();
    }
}
