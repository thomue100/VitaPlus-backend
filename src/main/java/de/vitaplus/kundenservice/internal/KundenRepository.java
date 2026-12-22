package de.vitaplus.kundenservice.internal;

import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Tabellen des Moduls kundenservice: Hinweise, Abgleich, Einstellungen, Kontakte, Rückrufe, CRM-Vorgänge mit Konfiguration,
 * Wissensartikel, Servicecenter (Teams, Mitarbeiterprofile, Tageswerte, Gesprächsbewertungen) und Zufriedenheitsbefragungen.
 */
@Repository
public class KundenRepository {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public KundenRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    private ObjectNode lesen(String s) {
        return (ObjectNode) json.readTree(s);
    }

    public List<ObjectNode> hinweise(String kundenId) {
        return jdbc.sql("select daten from kundenhinweis where kunden_id = ? order by erstellt desc").param(kundenId)
                .query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public Optional<ObjectNode> hinweis(String id) {
        return jdbc.sql("select daten from kundenhinweis where id = ?").param(id).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    /** Offene Wiedervorlagen einer zuständigen Person über alle Kunden. */
    public List<ObjectNode> offeneWiedervorlagen(String zustaendigId) {
        return jdbc.sql("""
                        select daten from kundenhinweis where daten ->> 'zustaendigId' = ? and coalesce(daten ->> 'wiedervorlage', '') <> ''
                        and coalesce(cast(daten ->> 'erledigt' as boolean), false) = false order by daten ->> 'wiedervorlage'""")
                .param(zustaendigId).query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public void hinweisAnlegen(ObjectNode h) {
        jdbc.sql("insert into kundenhinweis (id, kunden_id, sichtbarkeit, erstellt, daten) values (?, ?, ?, ?, cast(? as jsonb))")
                .params(h.path("id").asString(), h.path("kundenId").asString(), h.path("sichtbarkeit").asString(), h.path("erstellt").asString(),
                        json.writeValueAsString(h)).update();
    }

    /** Löschen auf Verlangen (Art. 17 DSGVO): Hinweise ohne offene Wiedervorlage und ohne Einschränkungsvermerk des Datenschutzes. */
    public int hinweiseOhneWiedervorlageLoeschen(String kundenId) {
        return jdbc.sql("""
                        delete from kundenhinweis where kunden_id = ? and coalesce(daten ->> 'datenschutz', '') = ''
                        and (coalesce(daten ->> 'wiedervorlage', '') = '' or coalesce(cast(daten ->> 'erledigt' as boolean), false))""").param(kundenId).update();
    }

    /** Nur der Erledigt-Vermerk ändert sich; Text, Verfasser und Zeitpunkt bleiben unverändert. */
    public void hinweisSpeichern(ObjectNode h) {
        jdbc.sql("update kundenhinweis set daten = cast(? as jsonb) where id = ?").params(json.writeValueAsString(h), h.path("id").asString()).update();
    }

    public Optional<Abgleich> abgleich(String kundenId) {
        return jdbc.sql("select stand, daten from kundenabgleich where kunden_id = ?").param(kundenId)
                .query((rs, n) -> new Abgleich(rs.getString(1), lesen(rs.getString(2)))).optional();
    }

    public void abgleichSpeichern(String kundenId, String standIso, ObjectNode daten) {
        jdbc.sql("""
                        insert into kundenabgleich (kunden_id, stand, daten) values (?, ?, cast(? as jsonb))
                        on conflict (kunden_id) do update set stand = excluded.stand, daten = excluded.daten""")
                .params(kundenId, standIso, json.writeValueAsString(daten)).update();
    }

    public Optional<ObjectNode> einstellung(String schluessel) {
        return jdbc.sql("select daten from kundenservice_einstellung where schluessel = ?").param(schluessel).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public void einstellungSetzen(String schluessel, ObjectNode daten) {
        jdbc.sql("""
                        insert into kundenservice_einstellung (schluessel, daten) values (?, cast(? as jsonb))
                        on conflict (schluessel) do update set daten = excluded.daten""")
                .params(schluessel, json.writeValueAsString(daten)).update();
    }

    public record Abgleich(String stand, ObjectNode daten) {
    }

    // ------------------------------------------------------------------ Kontakte (Kontaktcenter)

    private List<ObjectNode> liste(String sql, Object... parameter) {
        return jdbc.sql(sql).params(parameter).query((rs, n) -> lesen(rs.getString(1))).list();
    }

    /** Nächste fortlaufende Nummer mit Präfix, z. B. KT-001234. */
    public String naechsteNummer(String tabelle, String praefix) {
        long n = jdbc.sql("select count(*) from " + ("rueckruf".equals(tabelle) ? "rueckruf" : "kundenkontakt")).query(Long.class).single();
        return praefix + "%06d".formatted(1001 + n);
    }

    public Optional<ObjectNode> kontakt(String id) {
        return jdbc.sql("select daten from kundenkontakt where id = ?").param(id).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    /** Alle Kontakte, neueste zuerst. */
    public List<ObjectNode> kontakte() {
        return liste("select daten from kundenkontakt order by eingang desc");
    }

    public List<ObjectNode> kontakteVon(String kundenId) {
        return liste("select daten from kundenkontakt where kunden_id = ? order by eingang desc", kundenId);
    }

    public List<ObjectNode> kontakteZumVorgang(String vorgangId) {
        return liste("select daten from kundenkontakt where daten ->> 'vorgangId' = ? order by eingang desc", vorgangId);
    }

    /** Wartende Anrufe, älteste zuerst. */
    public List<ObjectNode> wartendeAnrufe() {
        return liste("select daten from kundenkontakt where status = 'WARTEND' order by eingang");
    }

    public void kontaktSpeichern(ObjectNode k) {
        jdbc.sql("""
                        insert into kundenkontakt (id, kunden_id, status, eingang, daten) values (?, ?, ?, ?, cast(? as jsonb))
                        on conflict (id) do update set kunden_id = excluded.kunden_id, status = excluded.status, daten = excluded.daten""")
                .params(k.path("id").asString(), k.path("kundenId").isString() ? k.path("kundenId").asString() : null, k.path("status").asString(),
                        k.path("eingang").asString(), json.writeValueAsString(k)).update();
    }

    // ------------------------------------------------------------------ Dokumente an Kontakten

    public List<ObjectNode> dokumenteZu(String kontaktId) {
        return jdbc.sql("select daten from kontakt_dokument where kontakt_id = ? order by erstellt, id").param(kontaktId)
                .query((rs, n) -> lesen(rs.getString(1))).list();
    }

    public Optional<ObjectNode> dokument(String id) {
        return jdbc.sql("select daten from kontakt_dokument where id = ?").param(id).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public Optional<byte[]> dokumentInhalt(String id) {
        return jdbc.sql("select inhalt from kontakt_dokument where id = ?").param(id).query((rs, n) -> rs.getBytes(1)).optional();
    }

    public void dokumentAnlegen(ObjectNode d, java.time.Instant erstellt, byte[] inhalt) {
        jdbc.sql("insert into kontakt_dokument (id, kontakt_id, erstellt, inhalt, daten) values (?, ?, ?, ?, cast(? as jsonb))")
                .params(d.path("id").asString(), d.path("kontaktId").asString(), java.sql.Timestamp.from(erstellt), inhalt, json.writeValueAsString(d)).update();
    }

    public void dokumentSpeichern(ObjectNode d) {
        jdbc.sql("update kontakt_dokument set daten = cast(? as jsonb) where id = ?").params(json.writeValueAsString(d), d.path("id").asString()).update();
    }

    // ------------------------------------------------------------------ Rückrufe

    public Optional<ObjectNode> rueckruf(String id) {
        return jdbc.sql("select daten from rueckruf where id = ?").param(id).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public List<ObjectNode> rueckrufe() {
        return liste("select daten from rueckruf order by faellig");
    }

    public List<ObjectNode> rueckrufeVon(String kundenId) {
        return liste("select daten from rueckruf where kunden_id = ? order by faellig", kundenId);
    }

    public void rueckrufSpeichern(ObjectNode r) {
        jdbc.sql("""
                        insert into rueckruf (id, kunden_id, status, faellig, daten) values (?, ?, ?, ?, cast(? as jsonb))
                        on conflict (id) do update set status = excluded.status, faellig = excluded.faellig, daten = excluded.daten""")
                .params(r.path("id").asString(), r.path("kundenId").asString(), r.path("status").asString(),
                        r.path("datum").asString() + "T" + r.path("von").asString(), json.writeValueAsString(r)).update();
    }

    // ------------------------------------------------------------------ CRM-Vorgänge (Modul 3)

    /** Nächste Vorgangsnummer VG-<Jahr>-<laufende Nummer> im Testbestand. */
    public String naechsteVorgangsnummer(int jahr) {
        long n = jdbc.sql("select count(*) from servicevorgang where nummer like ?").param("VG-" + jahr + "-%").query(Long.class).single();
        return "VG-" + jahr + "-%06d".formatted(1001 + n);
    }

    public Optional<ObjectNode> servicevorgang(String id) {
        return jdbc.sql("select daten from servicevorgang where id = ? or nummer = ?").params(id, id).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public List<ObjectNode> servicevorgaenge() {
        return liste("select daten from servicevorgang order by nummer desc");
    }

    public List<ObjectNode> servicevorgaengeVon(String kundenId) {
        return liste("select daten from servicevorgang where kunden_id = ? order by nummer desc", kundenId);
    }

    public void servicevorgangSpeichern(ObjectNode v) {
        jdbc.sql("""
                        insert into servicevorgang (id, nummer, kunden_id, status, frist, daten) values (?, ?, ?, ?, ?, cast(? as jsonb))
                        on conflict (id) do update set kunden_id = excluded.kunden_id, status = excluded.status, frist = excluded.frist, daten = excluded.daten""")
                .params(v.path("id").asString(), v.path("nummer").asString(), v.path("kundenId").asString(), v.path("status").asString(),
                        v.path("frist").asString(""), json.writeValueAsString(v)).update();
    }

    // ------------------------------------------------------------------ Wissensartikel (Modul 7)

    /** Nächste Artikelnummer WA-<laufende Nummer> im Testbestand. */
    public String naechsteArtikelnummer() {
        long n = jdbc.sql("select coalesce(max(substring(id from 4)::int), 1000) from wissensartikel where id ~ '^WA-[0-9]+$'").query(Long.class).single();
        return "WA-" + (n + 1);
    }

    public Optional<ObjectNode> wissensartikel(String id) {
        return jdbc.sql("select daten from wissensartikel where id = ?").param(id).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public List<ObjectNode> wissensartikel() {
        return liste("select daten from wissensartikel order by id");
    }

    public void wissensartikelSpeichern(ObjectNode a) {
        jdbc.sql("insert into wissensartikel (id, art, daten) values (?, ?, cast(? as jsonb)) on conflict (id) do update set art = excluded.art, daten = excluded.daten")
                .params(a.path("id").asString(), a.path("art").asString(), json.writeValueAsString(a)).update();
    }

    public void wissensartikelLoeschen(String id) {
        jdbc.sql("delete from wissensartikel where id = ?").param(id).update();
    }

    /** Nächste Nummer WL-<laufende Nummer> für gemeldete Wissenslücken. */
    public String naechsteLueckennummer() {
        long n = jdbc.sql("select coalesce(max(substring(id from 4)::int), 100) from wissensluecke where id ~ '^WL-[0-9]+$'").query(Long.class).single();
        return "WL-" + (n + 1);
    }

    public Optional<ObjectNode> wissensluecke(String id) {
        return jdbc.sql("select daten from wissensluecke where id = ?").param(id).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    /** Offene Lücken (älteste zuerst), danach die zuletzt erledigten. */
    public List<ObjectNode> wissensluecken(int erledigte) {
        List<ObjectNode> l = new java.util.ArrayList<>(liste("select daten from wissensluecke where offen order by erstellt"));
        l.addAll(jdbc.sql("select daten from wissensluecke where not offen order by erstellt desc limit ?").param(erledigte).query((rs, n) -> lesen(rs.getString(1))).list());
        return l;
    }

    public long offeneWissensluecken() {
        return jdbc.sql("select count(*) from wissensluecke where offen").query(Long.class).single();
    }

    public void wissenslueckeSpeichern(ObjectNode l, java.time.Instant erstellt) {
        jdbc.sql("insert into wissensluecke (id, erstellt, offen, daten) values (?, ?, ?, cast(? as jsonb)) on conflict (id) do update set offen = excluded.offen, daten = excluded.daten")
                .params(l.path("id").asString(), java.sql.Timestamp.from(erstellt), l.path("offen").asBoolean(true), json.writeValueAsString(l)).update();
    }

    // ------------------------------------------------------------------ Servicecenter (Modul 4)

    public List<ObjectNode> serviceteams() {
        return liste("select daten from serviceteam order by id");
    }

    public Optional<ObjectNode> serviceteam(String id) {
        return jdbc.sql("select daten from serviceteam where id = ?").param(id).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    /** Nächste Teamnummer T-<laufende Nummer>. */
    public String naechsteTeamnummer() {
        long n = jdbc.sql("select coalesce(max(substring(id from 3)::int), 0) from serviceteam where id ~ '^T-[0-9]+$'").query(Long.class).single();
        return "T-" + (n + 1);
    }

    public void serviceteamSpeichern(ObjectNode t) {
        jdbc.sql("insert into serviceteam (id, daten) values (?, cast(? as jsonb)) on conflict (id) do update set daten = excluded.daten")
                .params(t.path("id").asString(), json.writeValueAsString(t)).update();
    }

    public List<ObjectNode> mitarbeiterprofile() {
        return liste("select daten from mitarbeiterprofil order by benutzer_id");
    }

    public Optional<ObjectNode> mitarbeiterprofil(String benutzerId) {
        return jdbc.sql("select daten from mitarbeiterprofil where benutzer_id = ?").param(benutzerId).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public void mitarbeiterprofilSpeichern(String benutzerId, ObjectNode p) {
        p.put("benutzerId", benutzerId);
        jdbc.sql("insert into mitarbeiterprofil (benutzer_id, daten) values (?, cast(? as jsonb)) on conflict (benutzer_id) do update set daten = excluded.daten")
                .params(benutzerId, json.writeValueAsString(p)).update();
    }

    /** Festgeschriebene Tageswerte im Zeitraum (einschließlich), nach Tag geordnet. */
    public List<Tageswert> kennzahlen(java.time.LocalDate von, java.time.LocalDate bis) {
        return jdbc.sql("select tag, schluessel, daten from servicekennzahl where tag between ? and ? order by tag, schluessel").params(von, bis)
                .query((rs, n) -> new Tageswert(rs.getObject(1, java.time.LocalDate.class), rs.getString(2), lesen(rs.getString(3)))).list();
    }

    public void kennzahlSpeichern(java.time.LocalDate tag, String schluessel, ObjectNode daten) {
        jdbc.sql("insert into servicekennzahl (tag, schluessel, daten) values (?, ?, cast(? as jsonb)) on conflict (tag, schluessel) do update set daten = excluded.daten")
                .params(tag, schluessel, json.writeValueAsString(daten)).update();
    }

    /**
     * Löscht Tageswerte je Person vor dem Stichtag (Aufbewahrungsfrist) und Gesamtwerte (ohne Personenbezug, fürs Reporting) vor dem
     * zweiten Stichtag; liefert die Anzahl.
     */
    public int kennzahlenVorLoeschen(java.time.LocalDate stichtag, java.time.LocalDate stichtagGesamt) {
        return jdbc.sql("delete from servicekennzahl where (tag < ? and schluessel <> 'GESAMT') or tag < ?").params(stichtag, stichtagGesamt).update();
    }

    /** Anzahl der Tageswerte je Person vor dem Stichtag (Löschkonzept, Vorschau). */
    public long kennzahlenPersonVor(java.time.LocalDate stichtag) {
        return jdbc.sql("select count(*) from servicekennzahl where tag < ? and schluessel <> 'GESAMT'").param(stichtag).query(Long.class).single();
    }

    /** Anzahl der Gesamtwerte (ohne Personenbezug) vor dem Stichtag (Löschkonzept, Vorschau). */
    public long kennzahlenGesamtVor(java.time.LocalDate stichtag) {
        return jdbc.sql("select count(*) from servicekennzahl where tag < ? and schluessel = 'GESAMT'").param(stichtag).query(Long.class).single();
    }

    /** Löscht nur Tageswerte je Person vor dem Stichtag. */
    public int kennzahlenPersonLoeschen(java.time.LocalDate stichtag) {
        return jdbc.sql("delete from servicekennzahl where tag < ? and schluessel <> 'GESAMT'").param(stichtag).update();
    }

    /** Löscht nur Gesamtwerte vor dem Stichtag. */
    public int kennzahlenGesamtLoeschen(java.time.LocalDate stichtag) {
        return jdbc.sql("delete from servicekennzahl where tag < ? and schluessel = 'GESAMT'").param(stichtag).update();
    }

    /** Anzahl der Bewertungen, deren Löschdatum am Stichtag erreicht ist. */
    public long bewertungenFaellig(java.time.LocalDate stichtag) {
        return jdbc.sql("select count(*) from gespraechsbewertung where (daten ->> 'loeschenAm')::date <= ?").param(stichtag).query(Long.class).single();
    }

    /** Anzahl der Befragungen, deren Löschdatum am Stichtag erreicht ist. */
    public long befragungenFaellig(java.time.LocalDate stichtag) {
        return jdbc.sql("select count(*) from zufriedenheitsbefragung where (daten ->> 'loeschenAm')::date <= ?").param(stichtag).query(Long.class).single();
    }

    /** Anzahl der Befragungen, deren Personenbezug am Stichtag zu entfernen ist. */
    public long befragungenZuAnonymisieren(java.time.LocalDate stichtag) {
        return jdbc.sql("select count(*) from zufriedenheitsbefragung where daten ->> 'benutzerId' is not null and (daten ->> 'antwortBis')::date < ?")
                .param(stichtag).query(Long.class).single();
    }

    public record Tageswert(java.time.LocalDate tag, String schluessel, ObjectNode daten) {
    }

    public List<ObjectNode> gespraechsbewertungen() {
        return liste("select daten from gespraechsbewertung order by daten ->> 'am' desc");
    }

    public Optional<ObjectNode> gespraechsbewertung(String id) {
        return jdbc.sql("select daten from gespraechsbewertung where id = ?").param(id).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public String naechsteBewertungsnummer() {
        long n = jdbc.sql("select coalesce(max(substring(id from 4)::int), 1000) from gespraechsbewertung where id ~ '^QB-[0-9]+$'").query(Long.class).single();
        return "QB-" + (n + 1);
    }

    public void gespraechsbewertungSpeichern(ObjectNode b) {
        jdbc.sql("insert into gespraechsbewertung (id, daten) values (?, cast(? as jsonb)) on conflict (id) do update set daten = excluded.daten")
                .params(b.path("id").asString(), json.writeValueAsString(b)).update();
    }

    /** Löscht Bewertungen, deren Löschdatum erreicht ist; liefert die Anzahl. */
    public int abgelaufeneBewertungenLoeschen(java.time.LocalDate heute) {
        return jdbc.sql("delete from gespraechsbewertung where (daten ->> 'loeschenAm')::date <= ?").param(heute).update();
    }

    // ------------------------------------------------------------------ Zufriedenheitsbefragungen (Beschwerdemanagement)

    public List<ObjectNode> befragungen() {
        return liste("select daten from zufriedenheitsbefragung order by daten ->> 'eingeladen' desc, id");
    }

    public Optional<ObjectNode> befragung(String id) {
        return jdbc.sql("select daten from zufriedenheitsbefragung where id = ?").param(id).query((rs, n) -> lesen(rs.getString(1))).optional();
    }

    public void befragungSpeichern(ObjectNode b) {
        jdbc.sql("insert into zufriedenheitsbefragung (id, daten) values (?, cast(? as jsonb)) on conflict (id) do update set daten = excluded.daten")
                .params(b.path("id").asString(), json.writeValueAsString(b)).update();
    }

    /** Löscht Befragungen, deren Löschdatum erreicht ist; liefert die Anzahl. */
    public int abgelaufeneBefragungenLoeschen(java.time.LocalDate heute) {
        return jdbc.sql("delete from zufriedenheitsbefragung where (daten ->> 'loeschenAm')::date <= ?").param(heute).update();
    }

    /** Nach Fristablauf ohne Antwort: Bezug zur Person entfernen. */
    public int befragungenAnonymisieren(java.time.LocalDate heute) {
        return jdbc.sql("update zufriedenheitsbefragung set daten = daten - 'benutzerId' where daten ->> 'benutzerId' is not null and (daten ->> 'antwortBis')::date < ?")
                .param(heute).update();
    }

    /** Konfiguration: Tabelle vorgangsart, vorgangsworkflow oder eskalationsregel. */
    public List<ObjectNode> konfiguration(String tabelle) {
        return liste("select daten from " + konfigTabelle(tabelle) + " order by (daten ->> 'reihenfolge')::int nulls last, " + ("eskalationsregel".equals(tabelle) ? "id" : "code"));
    }

    public void konfigurationSpeichern(String tabelle, String schluessel, ObjectNode daten) {
        String t = konfigTabelle(tabelle), spalte = "eskalationsregel".equals(t) ? "id" : "code";
        jdbc.sql("insert into " + t + " (" + spalte + ", daten) values (?, cast(? as jsonb)) on conflict (" + spalte + ") do update set daten = excluded.daten")
                .params(schluessel, json.writeValueAsString(daten)).update();
    }

    public void konfigurationLoeschen(String tabelle, String schluessel) {
        String t = konfigTabelle(tabelle);
        jdbc.sql("delete from " + t + " where " + ("eskalationsregel".equals(t) ? "id" : "code") + " = ?").param(schluessel).update();
    }

    private static String konfigTabelle(String t) {
        return switch (t) {
            case "vorgangsart", "vorgangsworkflow", "eskalationsregel" -> t;
            default -> throw new IllegalArgumentException(t);
        };
    }
}
