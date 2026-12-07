package de.vitaplus.zugang;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import de.vitaplus.gemeinsam.Zeit;

/** Sitzungen; die Tabelle enthält nur Hashes der Tokens (siehe {@link Sitzung}). */
@Repository
public class SitzungRepository {

    private static final SecureRandom ZUFALL = new SecureRandom();

    private final JdbcClient jdbc;
    private final Zeit zeit;

    public SitzungRepository(JdbcClient jdbc, Zeit zeit) {
        this.jdbc = jdbc;
        this.zeit = zeit;
    }

    public Sitzung erstellen(String benutzerId, boolean vorlaeufig, int minuten, String geraet) {
        Instant jetzt = zeit.echt();
        Sitzung s = new Sitzung();
        byte[] zufall = new byte[32];
        ZUFALL.nextBytes(zufall);
        s.roh = Base64.getUrlEncoder().withoutPadding().encodeToString(zufall);
        s.token = schluessel(s.roh);
        s.benutzerId = benutzerId;
        s.ablauf = jetzt.plus(Duration.ofMinutes(minuten));
        s.vorlaeufig = vorlaeufig;
        s.geraet = geraet;
        s.erstellt = jetzt;
        s.letzteAktivitaet = jetzt;
        jdbc.sql("delete from sitzung where ablauf < ?").param(Timestamp.from(jetzt)).update();
        jdbc.sql("""
                        insert into sitzung (token, benutzer_id, ablauf, vorlaeufig, code_fehlversuche, geraet, erstellt, letzte_aktivitaet)
                        values (?, ?, ?, ?, 0, ?, ?, ?)""")
                .params(s.token, s.benutzerId, Timestamp.from(s.ablauf), s.vorlaeufig, s.geraet, Timestamp.from(s.erstellt),
                        Timestamp.from(s.letzteAktivitaet))
                .update();
        return s;
    }

    /** Datenbankschlüssel zu einem Token des Clients (SHA-256, hexadezimal); {@code null} bleibt {@code null}. */
    public static String schluessel(String token) {
        if (token == null) return null;
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Gültige (nicht abgelaufene) Sitzung zum Token des Clients. */
    public Optional<Sitzung> finden(String token) {
        if (token == null || token.isBlank() || token.length() > 200) return Optional.empty();
        return jdbc.sql("select * from sitzung where token = ? and ablauf > ?").params(schluessel(token), Timestamp.from(zeit.echt()))
                .query(this::zeile).optional();
    }

    public void aktualisieren(Sitzung s) {
        jdbc.sql("update sitzung set ablauf = ?, code_fehlversuche = ?, letzte_aktivitaet = ? where token = ?")
                .params(Timestamp.from(s.ablauf), s.codeFehlversuche, Timestamp.from(s.letzteAktivitaet), s.token).update();
    }

    public void verlaengern(Sitzung s, int minuten) {
        s.ablauf = zeit.echt().plus(Duration.ofMinutes(minuten));
        s.letzteAktivitaet = zeit.echt();
        aktualisieren(s);
    }

    /** Sitzung mit dem Datenbankschlüssel ({@link Sitzung#token}, nicht das Token des Clients) beenden. */
    public void entfernen(String schluessel) {
        jdbc.sql("delete from sitzung where token = ?").param(schluessel).update();
    }

    /** Gültige, endgültige Sitzungen einer Person (für „Angemeldete Geräte“). */
    public java.util.List<Sitzung> fuer(String benutzerId) {
        return jdbc.sql("select * from sitzung where benutzer_id = ? and not vorlaeufig and ablauf > ? order by erstellt")
                .params(benutzerId, Timestamp.from(zeit.echt())).query(this::zeile).list();
    }

    /** Alle Sitzungen einer Person beenden, außer der angegebenen. */
    public void alleEntfernenFuerAusser(String benutzerId, String ausser) {
        jdbc.sql("delete from sitzung where benutzer_id = ? and token <> ?").params(benutzerId, ausser == null ? "" : ausser).update();
    }

    public void alleEntfernenFuer(String benutzerId) {
        jdbc.sql("delete from sitzung where benutzer_id = ?").param(benutzerId).update();
    }

    /** Sitzungen mehrerer Personen beenden (z. B. aller Versicherten im Wartungsmodus) */
    public void alleEntfernenFuer(java.util.Collection<String> benutzerIds) {
        if (!benutzerIds.isEmpty()) jdbc.sql("delete from sitzung where benutzer_id in (:ids)").param("ids", benutzerIds).update();
    }

    /** Anzahl der gültigen, vollständigen Sitzungen (Kennzahlen) */
    public long aktiveAnzahl() {
        return jdbc.sql("select count(*) from sitzung where not vorlaeufig and ablauf > now()").query(Long.class).single();
    }

    private Sitzung zeile(ResultSet rs, int nr) throws SQLException {
        Sitzung s = new Sitzung();
        s.token = rs.getString("token");
        s.benutzerId = rs.getString("benutzer_id");
        s.ablauf = rs.getTimestamp("ablauf").toInstant();
        s.vorlaeufig = rs.getBoolean("vorlaeufig");
        s.codeFehlversuche = rs.getInt("code_fehlversuche");
        s.geraet = rs.getString("geraet");
        s.erstellt = rs.getTimestamp("erstellt").toInstant();
        s.letzteAktivitaet = rs.getTimestamp("letzte_aktivitaet").toInstant();
        return s;
    }
}
