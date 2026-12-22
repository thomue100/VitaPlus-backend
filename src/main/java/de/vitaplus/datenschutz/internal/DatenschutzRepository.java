package de.vitaplus.datenschutz.internal;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Tabellen {@code loeschlauf} (je Lauf nur Anzahlen je Regel) und {@code betroffenenanfrage} (Modul datenschutz). */
@Repository
public class DatenschutzRepository {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    DatenschutzRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public void laufSpeichern(String id, LocalDate tag, Instant zeitpunkt, ObjectNode daten) {
        jdbc.sql("insert into loeschlauf (id, tag, zeitpunkt, daten) values (?, ?, ?, cast(? as jsonb))")
                .params(id, tag, Timestamp.from(zeitpunkt), json.writeValueAsString(daten)).update();
    }

    public List<ObjectNode> laeufe(int anzahl) {
        return jdbc.sql("select daten from loeschlauf order by zeitpunkt desc limit ?").param(anzahl)
                .query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).list();
    }

    /** Gab es am Tag schon einen täglichen Lauf? */
    public boolean taeglicherLauf(LocalDate tag) {
        return jdbc.sql("select count(*) from loeschlauf where tag = ? and daten ->> 'ausloeser' = 'TAEGLICH'").param(tag).query(Long.class).single() > 0;
    }

    // ------------------------------------------------------------------ Anfragen von Betroffenen

    private ObjectNode lesen(String s) {
        return (ObjectNode) json.readTree(s);
    }

    public List<ObjectNode> anfragen() {
        return jdbc.sql("select daten from betroffenenanfrage order by abgeschlossen is not null, daten ->> 'frist', eingang desc")
                .query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public Optional<ObjectNode> anfrage(String id) {
        return jdbc.sql("select daten from betroffenenanfrage where id = ?").param(id).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public boolean anfrageZumKontakt(String kontaktId) {
        return jdbc.sql("select count(*) from betroffenenanfrage where daten -> 'quelle' ->> 'kontaktId' = ?").param(kontaktId).query(Long.class).single() > 0;
    }

    public String naechsteNummer(int jahr) {
        long n = jdbc.sql("select count(*) from betroffenenanfrage where id like ?").param("DS-" + jahr + "-%").query(Long.class).single();
        return "DS-" + jahr + "-" + String.format(java.util.Locale.ROOT, "%04d", n + 1);
    }

    public void anfrageSpeichern(ObjectNode a) {
        String ab = a.path("abgeschlossen").asString("");
        jdbc.sql("""
                        insert into betroffenenanfrage (id, kunden_id, status, eingang, abgeschlossen, daten) values (?, ?, ?, ?, ?, cast(? as jsonb))
                        on conflict (id) do update set status = excluded.status, abgeschlossen = excluded.abgeschlossen, daten = excluded.daten""")
                .params(a.path("id").asString(), a.path("kundenId").asString(), a.path("status").asString(), LocalDate.parse(a.path("eingang").asString()),
                        ab.isEmpty() ? null : LocalDate.parse(ab), json.writeValueAsString(a)).update();
    }

    /** Abgeschlossene Anfragen, deren Nachweisfrist abgelaufen ist (Abschluss vor dem Stichtag). */
    public long anfragenAbgeschlossenVor(LocalDate stichtag) {
        return jdbc.sql("select count(*) from betroffenenanfrage where abgeschlossen < ?").param(stichtag).query(Long.class).single();
    }

    public long anfragenAbgeschlossenVorLoeschen(LocalDate stichtag) {
        return jdbc.sql("delete from betroffenenanfrage where abgeschlossen < ?").param(stichtag).update();
    }
}
