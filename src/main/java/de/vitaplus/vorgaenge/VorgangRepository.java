package de.vitaplus.vorgaenge;

import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import de.vitaplus.gemeinsam.Zeit;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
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

    /** Alle Vorgänge einer Person, älteste zuerst. */
    public List<ObjectNode> vonBenutzerChronologisch(String benutzerId) {
        return liste("select daten from vorgang where benutzer_id = ? order by erstellt_am", benutzerId);
    }

    /** Eingereichte Vorgänge einer Person (ohne Entwürfe), neueste zuerst – z. B. für Bevollmächtigte. */
    public List<ObjectNode> eingereichteVon(String benutzerId) {
        return liste("select daten from vorgang where benutzer_id = ? and status <> 'ENTWURF' order by erstellt_am desc", benutzerId);
    }

    /** Offene Vorgänge einer Person (eingereicht, in Bearbeitung, Rückfrage), neueste zuerst. */
    public List<ObjectNode> offeneVon(String benutzerId) {
        return liste("select daten from vorgang where benutzer_id = ? and status in ('EINGEREICHT', 'IN_BEARBEITUNG', 'RUECKFRAGE') order by erstellt_am desc",
                benutzerId);
    }

    /** Alle Vorgänge aller Personen, älteste zuerst (Kennzahlen der Administration). */
    public List<ObjectNode> alle() {
        return liste("select daten from vorgang order by erstellt_am");
    }

    /** Alle Vorgänge mit diesem Status (z. B. RUECKFRAGE für Fristerinnerungen). */
    public List<ObjectNode> mitStatus(String status) {
        return liste("select daten from vorgang where status = ?", status);
    }

    /** Vorgänge, deren maschinelle Weiterverarbeitung noch läuft, älteste zuerst. */
    public List<ObjectNode> inVerarbeitung() {
        return liste("select daten from vorgang where daten -> 'verarbeitung' is not null order by erstellt_am");
    }

    /** Genehmigte Vorgänge mit Erstattungsbetrag (Kandidaten für den Zahllauf). */
    public List<ObjectNode> genehmigtMitErstattung() {
        return liste("""
                select daten from vorgang where status in ('GENEHMIGT', 'TEILWEISE_GENEHMIGT')
                and coalesce(cast(daten ->> 'betragErstattet' as numeric), 0) > 0""");
    }

    public long anzahl() {
        return jdbc.sql("select count(*) from vorgang").query(Long.class).single();
    }

    /** Fingerabdruck aller Status (id:status), um Änderungen durch die Hintergrundverarbeitung zu erkennen. */
    public String statusStand() {
        return String.join(",", jdbc.sql("select id || ':' || status from vorgang order by nr").query(String.class).list());
    }

    /** Gibt es gegen diesen Vorgang schon einen (nicht zurückgezogenen) Widerspruch? */
    public boolean widerspruchGegen(String bezugVorgangId) {
        return jdbc.sql("select count(*) from vorgang where typ = 'WIDERSPRUCH' and status <> 'STORNIERT' and daten ->> 'bezugVorgangId' = ?")
                .param(bezugVorgangId).query(Long.class).single() > 0;
    }

    private List<ObjectNode> liste(String sql, Object... parameter) {
        return jdbc.sql(sql).params(parameter).query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).list();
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

    /** Interne Notizen der Sachbearbeitung (nicht Teil des Vorgangsdokuments, das auch die versicherte Person erhält) */
    public ArrayNode notizen(String id) {
        return jdbc.sql("select notizen from vorgang where id = ?").param(id).query((rs, n) -> (ArrayNode) json.readTree(rs.getString(1)))
                .optional().orElseGet(json::createArrayNode);
    }

    /** Vorgänge eines Typs über alle Versicherten (ohne Entwürfe) */
    public List<ObjectNode> vomTyp(String typ) {
        return liste("select daten from vorgang where typ = ? and status <> 'ENTWURF' order by erstellt_am", typ);
    }

    public void notizHinzufuegen(String id, ObjectNode notiz) {
        jdbc.sql("update vorgang set notizen = notizen || cast(? as jsonb) where id = ?")
                .params(json.writeValueAsString(json.createArrayNode().add(notiz)), id).update();
    }

    public void loeschen(String id) {
        jdbc.sql("delete from vorgang where id = ?").param(id).update();
    }

    /** Neue Vorgangsnummer, z. B. VP-2026-002001. */
    public String neueNummer() {
        long n = jdbc.sql("select nextval('vorgangsnummer_seq')").query(Long.class).single();
        return "VP-%d-%06d".formatted(zeit.heute().getYear(), n);
    }
}
