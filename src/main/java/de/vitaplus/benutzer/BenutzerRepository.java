package de.vitaplus.benutzer;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Repository
public class BenutzerRepository {

    private static final String SPALTEN = """
            id, rolle, email, passwort_hash, versichertennummer, vorname, nachname, geburtsdatum, konto, gesperrt, fehlversuche,
            zwei_faktor_aktiv, zwei_faktor_code, aktivierungscode, letzter_login, passwort_geaendert_am, bekannte_geraete, profil,
            totp_geheimnis, totp_ausstehend, totp_letzter_schritt, wiederherstellungscodes""";

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public BenutzerRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public Optional<Benutzer> nachId(String id) {
        return jdbc.sql("select " + SPALTEN + " from benutzer where id = ?").param(id).query(this::zeile).optional();
    }

    /** Anmeldung mit E-Mail-Adresse oder Versichertennummer (ohne Beachtung der Groß-/Kleinschreibung). */
    public java.util.List<Benutzer> mitRolle(String rolle) {
        return jdbc.sql("select " + SPALTEN + " from benutzer where rolle = ? order by nr").param(rolle).query(this::zeile).list();
    }

    /** Konten mit einem bestimmten Wert im Profil, z. B. die Portalkonten eines Partners ({@code partnerId}). */
    public java.util.List<Benutzer> mitProfilwert(String feld, String wert) {
        return jdbc.sql("select " + SPALTEN + " from benutzer where profil ->> :feld = :wert order by nr").param("feld", feld).param("wert", wert)
                .query(this::zeile).list();
    }

    public Optional<Benutzer> nachKennung(String kennung) {
        String k = kennung == null ? "" : kennung.trim().toLowerCase();
        return jdbc.sql("select " + SPALTEN + " from benutzer where lower(email) = :k or lower(versichertennummer) = :k order by nr limit 1")
                .param("k", k).query(this::zeile).optional();
    }

    public Optional<Benutzer> nachVersichertennummer(String nummer) {
        return jdbc.sql("select " + SPALTEN + " from benutzer where versichertennummer = ?").param(nummer).query(this::zeile).optional();
    }

    public Optional<Benutzer> nachEmailUndGeburtsdatum(String email, LocalDate geburtsdatum) {
        return jdbc.sql("select " + SPALTEN + " from benutzer where lower(email) = lower(?) and geburtsdatum = ?")
                .params(email.trim(), geburtsdatum).query(this::zeile).optional();
    }

    public boolean emailVergeben(String email) {
        return jdbc.sql("select count(*) from benutzer where lower(email) = lower(?)").param(email.trim()).query(Long.class).single() > 0;
    }

    public boolean versichertennummerVergeben(String nummer) {
        return jdbc.sql("select count(*) from benutzer where versichertennummer = ?").param(nummer).query(Long.class).single() > 0;
    }

    /** E-Mail-Adresse je Benutzer-ID (z. B. für das Protokoll der Administration) */
    public java.util.Map<String, String> emails() {
        java.util.Map<String, String> m = new java.util.LinkedHashMap<>();
        jdbc.sql("select id, email from benutzer").query((rs, n) -> m.put(rs.getString(1), rs.getString(2))).list();
        return m;
    }

    public long anzahl() {
        return jdbc.sql("select count(*) from benutzer").query(Long.class).single();
    }

    public void anlegen(Benutzer b) {
        jdbc.sql("insert into benutzer (" + SPALTEN + ") values (:id, :rolle, :email, :passwortHash, :versichertennummer, :vorname, :nachname,"
                        + " :geburtsdatum, :konto, :gesperrt, :fehlversuche, :zweiFaktorAktiv, :zweiFaktorCode, :aktivierungscode, :letzterLogin,"
                        + " :passwortGeaendertAm, cast(:bekannteGeraete as jsonb), cast(:profil as jsonb), :totpGeheimnis, :totpAusstehend,"
                        + " :totpLetzterSchritt, cast(:wiederherstellungscodes as jsonb))")
                .params(parameter(b)).update();
    }

    public void speichern(Benutzer b) {
        jdbc.sql("""
                        update benutzer set rolle = :rolle, email = :email, passwort_hash = :passwortHash, versichertennummer = :versichertennummer,
                          vorname = :vorname, nachname = :nachname, geburtsdatum = :geburtsdatum, konto = :konto, gesperrt = :gesperrt,
                          fehlversuche = :fehlversuche, zwei_faktor_aktiv = :zweiFaktorAktiv, zwei_faktor_code = :zweiFaktorCode,
                          aktivierungscode = :aktivierungscode, letzter_login = :letzterLogin, passwort_geaendert_am = :passwortGeaendertAm,
                          bekannte_geraete = cast(:bekannteGeraete as jsonb), profil = cast(:profil as jsonb), totp_geheimnis = :totpGeheimnis,
                          totp_ausstehend = :totpAusstehend, totp_letzter_schritt = :totpLetzterSchritt,
                          wiederherstellungscodes = cast(:wiederherstellungscodes as jsonb)
                        where id = :id""")
                .params(parameter(b)).update();
    }

    private java.util.Map<String, Object> parameter(Benutzer b) {
        var p = new java.util.HashMap<String, Object>();
        p.put("id", b.id);
        p.put("rolle", b.rolle);
        p.put("email", b.email);
        p.put("passwortHash", b.passwortHash);
        p.put("versichertennummer", b.versichertennummer);
        p.put("vorname", b.vorname);
        p.put("nachname", b.nachname);
        p.put("geburtsdatum", b.geburtsdatum);
        p.put("konto", b.konto);
        p.put("gesperrt", b.gesperrt);
        p.put("fehlversuche", b.fehlversuche);
        p.put("zweiFaktorAktiv", b.zweiFaktorAktiv);
        p.put("zweiFaktorCode", b.zweiFaktorCode);
        p.put("aktivierungscode", b.aktivierungscode);
        p.put("letzterLogin", b.letzterLogin);
        p.put("passwortGeaendertAm", b.passwortGeaendertAm);
        p.put("bekannteGeraete", json.writeValueAsString(b.bekannteGeraete));
        p.put("profil", json.writeValueAsString(b.profil));
        p.put("totpGeheimnis", b.totpGeheimnis);
        p.put("totpAusstehend", b.totpAusstehend);
        p.put("totpLetzterSchritt", b.totpLetzterSchritt);
        p.put("wiederherstellungscodes", json.writeValueAsString(b.wiederherstellungscodes));
        return p;
    }

    private Benutzer zeile(ResultSet rs, int nr) throws SQLException {
        Benutzer b = new Benutzer();
        b.id = rs.getString("id");
        b.rolle = rs.getString("rolle");
        b.email = rs.getString("email");
        b.passwortHash = rs.getString("passwort_hash");
        b.versichertennummer = rs.getString("versichertennummer");
        b.vorname = rs.getString("vorname");
        b.nachname = rs.getString("nachname");
        b.geburtsdatum = rs.getObject("geburtsdatum", LocalDate.class);
        b.konto = rs.getString("konto");
        b.gesperrt = rs.getBoolean("gesperrt");
        b.fehlversuche = rs.getInt("fehlversuche");
        b.zweiFaktorAktiv = rs.getBoolean("zwei_faktor_aktiv");
        b.zweiFaktorCode = rs.getString("zwei_faktor_code");
        b.aktivierungscode = rs.getString("aktivierungscode");
        b.letzterLogin = rs.getString("letzter_login");
        b.passwortGeaendertAm = rs.getString("passwort_geaendert_am");
        b.bekannteGeraete = new ArrayList<>();
        json.readTree(rs.getString("bekannte_geraete")).forEach(n -> b.bekannteGeraete.add(n.asString()));
        b.profil = (ObjectNode) json.readTree(rs.getString("profil"));
        b.totpGeheimnis = rs.getString("totp_geheimnis");
        b.totpAusstehend = rs.getString("totp_ausstehend");
        b.totpLetzterSchritt = rs.getLong("totp_letzter_schritt");
        b.wiederherstellungscodes = new ArrayList<>();
        json.readTree(rs.getString("wiederherstellungscodes")).forEach(n -> b.wiederherstellungscodes.add(n.asString()));
        return b;
    }
}
