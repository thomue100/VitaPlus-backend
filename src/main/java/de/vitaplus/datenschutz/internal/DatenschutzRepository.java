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

/** Tabellen des Moduls datenschutz: {@code loeschlauf}, {@code betroffenenanfrage}, {@code datenzugriff}, {@code zugriffsmeldung}, {@code schutzvermerk}. */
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

    // ------------------------------------------------------------------ Zugriffsüberwachung

    public void zugriffSpeichern(String benutzerId, String kundenId, Instant zeitpunkt) {
        jdbc.sql("insert into datenzugriff (benutzer_id, kunden_id, zeitpunkt) values (?, ?, ?)").params(benutzerId, kundenId, Timestamp.from(zeitpunkt)).update();
    }

    /** Verschiedene Personen, die eine Person seit dem Zeitpunkt aufgerufen hat */
    public List<String> personenSeit(String benutzerId, Instant seit) {
        return jdbc.sql("select kunden_id from datenzugriff where benutzer_id = ? and zeitpunkt >= ? group by kunden_id order by min(zeitpunkt)")
                .params(benutzerId, Timestamp.from(seit)).query(String.class).list();
    }

    public long zugriffeVor(Instant grenze) {
        return jdbc.sql("select count(*) from datenzugriff where zeitpunkt < ?").param(Timestamp.from(grenze)).query(Long.class).single();
    }

    public long zugriffeVorLoeschen(Instant grenze) {
        return jdbc.sql("delete from datenzugriff where zeitpunkt < ?").param(Timestamp.from(grenze)).update();
    }

    public List<ObjectNode> meldungen(int anzahl) {
        return jdbc.sql("select daten from zugriffsmeldung order by status <> 'OFFEN', daten ->> 'erstellt' desc limit ?").param(anzahl)
                .query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public Optional<ObjectNode> meldung(String id) {
        return jdbc.sql("select daten from zugriffsmeldung where id = ?").param(id).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    /** Offene Meldung derselben Regel für Person und Tag (bei Regeln je Datensatz auch für dieselbe Kundennummer) */
    public Optional<ObjectNode> offeneMeldung(String regel, String benutzerId, String kundenId, LocalDate tag) {
        return jdbc.sql("""
                        select daten from zugriffsmeldung where regel = ? and benutzer_id = ? and tag = ? and status = 'OFFEN'
                        and coalesce(kunden_id, '') = coalesce(?, '')""")
                .params(regel, benutzerId, tag, kundenId).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public String naechsteMeldung(int jahr) {
        long n = jdbc.sql("select count(*) from zugriffsmeldung where id like ?").param("ZM-" + jahr + "-%").query(Long.class).single();
        return "ZM-" + jahr + "-" + String.format(java.util.Locale.ROOT, "%04d", n + 1);
    }

    public void meldungSpeichern(ObjectNode m) {
        String kunde = m.path("kundenId").asString("");
        String bewertet = m.path("bewertung").path("am").asString("");
        jdbc.sql("""
                        insert into zugriffsmeldung (id, regel, benutzer_id, kunden_id, tag, status, bewertet, daten) values (?, ?, ?, ?, ?, ?, ?, cast(? as jsonb))
                        on conflict (id) do update set status = excluded.status, bewertet = excluded.bewertet, daten = excluded.daten""")
                .params(m.path("id").asString(), m.path("regel").asString(), m.path("benutzerId").asString(), kunde.isEmpty() ? null : kunde,
                        LocalDate.parse(m.path("tag").asString()), m.path("status").asString(),
                        bewertet.isEmpty() ? null : LocalDate.parse(bewertet.substring(0, 10)), json.writeValueAsString(m)).update();
    }

    public long meldungenBewertetVor(String status, LocalDate grenze) {
        return jdbc.sql("select count(*) from zugriffsmeldung where status = ? and bewertet < ?").params(status, grenze).query(Long.class).single();
    }

    public long meldungenBewertetVorLoeschen(String status, LocalDate grenze) {
        return jdbc.sql("delete from zugriffsmeldung where status = ? and bewertet < ?").params(status, grenze).update();
    }

    public List<ObjectNode> schutzvermerke() {
        return jdbc.sql("select daten from schutzvermerk order by daten ->> 'name'").query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public Optional<ObjectNode> schutzvermerk(String kundenId) {
        return jdbc.sql("select daten from schutzvermerk where kunden_id = ?").param(kundenId).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public void schutzvermerkSpeichern(ObjectNode v) {
        jdbc.sql("insert into schutzvermerk (kunden_id, daten) values (?, cast(? as jsonb)) on conflict (kunden_id) do update set daten = excluded.daten")
                .params(v.path("kundenId").asString(), json.writeValueAsString(v)).update();
    }

    public boolean schutzvermerkLoeschen(String kundenId) {
        return jdbc.sql("delete from schutzvermerk where kunden_id = ?").param(kundenId).update() > 0;
    }
}
