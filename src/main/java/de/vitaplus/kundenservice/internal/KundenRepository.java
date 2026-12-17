package de.vitaplus.kundenservice.internal;

import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Tabellen {@code kundenhinweis}, {@code kundenabgleich}, {@code kundenservice_einstellung}, {@code kundenkontakt} und {@code rueckruf}. */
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
