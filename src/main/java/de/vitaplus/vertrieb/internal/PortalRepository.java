package de.vitaplus.vertrieb.internal;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import de.vitaplus.gemeinsam.Hash;
import de.vitaplus.gemeinsam.Ids;

/** Tabellen des Partnerportals. {@code portal_token}: Einmal-Links (gespeichert wird nur der SHA-256-Hash). */
@Repository
public class PortalRepository {

    private final JdbcClient jdbc;

    public PortalRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Neuer Einmal-Link; ein früherer derselben Art für dasselbe Konto wird ungültig. Liefert den Token im Klartext (nur für den Link). */
    public String tokenAnlegen(String art, String benutzerId, Instant gueltigBis) {
        jdbc.sql("delete from portal_token where benutzer_id = ? and art = ?").params(benutzerId, art).update();
        String roh = Ids.zufall(32);
        jdbc.sql("insert into portal_token (token_hash, art, benutzer_id, gueltig_bis) values (?, ?, ?, ?)")
                .params(Hash.sha256(roh), art, benutzerId, Timestamp.from(gueltigBis)).update();
        return roh;
    }

    /** Konto zu einem gültigen Einmal-Link der Art, ohne ihn zu verbrauchen. */
    public Optional<String> tokenKonto(String art, String roh, Instant jetzt) {
        if (roh == null || roh.isBlank()) return Optional.empty();
        return jdbc.sql("select benutzer_id from portal_token where token_hash = ? and art = ? and gueltig_bis >= ?")
                .params(Hash.sha256(roh), art, Timestamp.from(jetzt)).query(String.class).optional();
    }

    public void tokenVerbrauchen(String roh) {
        jdbc.sql("delete from portal_token where token_hash = ?").param(Hash.sha256(roh == null ? "" : roh)).update();
    }

    public boolean offeneEinladung(String benutzerId, Instant jetzt) {
        return jdbc.sql("select count(*) from portal_token where benutzer_id = ? and art in ('EINLADUNG', 'AKTIVIERUNG') and gueltig_bis >= ?")
                .params(benutzerId, Timestamp.from(jetzt)).query(Long.class).single() > 0;
    }
}
