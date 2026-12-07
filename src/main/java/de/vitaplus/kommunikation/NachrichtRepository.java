package de.vitaplus.kommunikation;

import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Nachrichten im Postfach als JSON-Dokument in derselben Form wie im API-Vertrag. */
@Repository
public class NachrichtRepository {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public NachrichtRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public List<ObjectNode> vonBenutzer(String benutzerId) {
        return jdbc.sql("select daten from nachricht where benutzer_id = ? order by datum desc, id").param(benutzerId)
                .query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).list();
    }

    /** Gesendete Nachrichten aller Versicherten, die das Service-Team noch nicht beantwortet hat. */
    public List<ObjectNode> unbeantwortet() {
        return jdbc.sql("select daten from nachricht where daten ->> 'ordner' = 'GESENDET' and daten -> 'beantwortetAm' is null order by datum")
                .query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).list();
    }

    public Optional<ObjectNode> finden(String id) {
        return jdbc.sql("select daten from nachricht where id = ?").param(id).query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).optional();
    }

    public Optional<ObjectNode> eigene(String id, String benutzerId) {
        return jdbc.sql("select daten from nachricht where id = ? and benutzer_id = ?").params(id, benutzerId)
                .query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).optional();
    }

    public void anlegen(ObjectNode n) {
        jdbc.sql("insert into nachricht (id, benutzer_id, datum, daten) values (?, ?, ?, cast(? as jsonb))")
                .params(n.path("id").asString(), n.path("benutzerId").asString(), n.path("datum").asString(), json.writeValueAsString(n)).update();
    }

    public void speichern(ObjectNode n) {
        jdbc.sql("update nachricht set datum = ?, daten = cast(? as jsonb) where id = ?")
                .params(n.path("datum").asString(), json.writeValueAsString(n), n.path("id").asString()).update();
    }

    public void loeschen(String id) {
        jdbc.sql("delete from nachricht where id = ?").param(id).update();
    }

    /**
     * Löschkonzept: Nachrichten im Papierkorb nach 30 Tagen endgültig entfernen (Beitragsbescheide ausgenommen).
     *
     * @return Anzahl der entfernten Nachrichten
     */
    public int papierkorbAufraeumen(String grenze) {
        return jdbc.sql("delete from nachricht where daten ->> 'ordner' = 'PAPIERKORB' and datum <= ? and coalesce(daten ->> 'kategorie', '') <> 'BEITRAG'")
                .param(grenze).update();
    }

    /** Nach dem Löschen des Online-Kontos: alle Nachrichten außer Beitragsbescheiden (Aufbewahrungspflicht) entfernen */
    public void kontoGeloescht(String benutzerId) {
        jdbc.sql("delete from nachricht where benutzer_id = ? and coalesce(daten ->> 'kategorie', '') <> 'BEITRAG'").param(benutzerId).update();
    }

    public long anzahl() {
        return jdbc.sql("select count(*) from nachricht").query(Long.class).single();
    }

    /** Nachrichten einer Person, älteste zuerst */
    public List<ObjectNode> vonBenutzerChronologisch(String benutzerId) {
        return liste("select daten from nachricht where benutzer_id = ? order by datum", benutzerId);
    }

    /** Nachrichten einer Person außerhalb des Papierkorbs, älteste zuerst (Suche) */
    public List<ObjectNode> ohnePapierkorb(String benutzerId) {
        return liste("select daten from nachricht where benutzer_id = ? and daten ->> 'ordner' <> 'PAPIERKORB' order by datum", benutzerId);
    }

    /** Die neuesten Nachrichten im Posteingang einer Person (z. B. für Bevollmächtigte) */
    public List<ObjectNode> posteingang(String benutzerId, int hoechstens) {
        return liste("select daten from nachricht where benutzer_id = ? and daten ->> 'ordner' = 'EINGANG' order by datum desc limit ?", benutzerId, hoechstens);
    }

    /** Nachrichten zu einem Vorgang außerhalb des Papierkorbs, älteste zuerst */
    public List<ObjectNode> zumVorgang(String benutzerId, String vorgangId) {
        return liste("""
                select daten from nachricht
                where benutzer_id = ? and daten ->> 'vorgangId' = ? and daten ->> 'ordner' <> 'PAPIERKORB'
                order by datum""", benutzerId, vorgangId);
    }

    /** Nachrichten, deren Betreff den Text enthält, älteste zuerst (z. B. Pflegegrad-Bescheide) */
    public List<ObjectNode> mitBetreff(String benutzerId, String teil) {
        return liste("select daten from nachricht where benutzer_id = ? and daten ->> 'betreff' like ? order by datum", benutzerId, "%" + teil + "%");
    }

    private List<ObjectNode> liste(String sql, Object... parameter) {
        return jdbc.sql(sql).params(parameter).query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).list();
    }
}
