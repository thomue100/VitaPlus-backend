package de.vitaplus.konto;

import java.util.Locale;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Vollmachten (Tabelle {@code vollmacht}) für Prüfungen anderer Module. */
@Service
public class Vollmachten {

    private final JdbcClient jdbc;

    public Vollmachten(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Hat {@code vollmachtgeberId} der Person mit diesem Namen eine aktive Vollmacht für Pflegeangelegenheiten erteilt? */
    public boolean fuerPflege(String vollmachtgeberId, String vorUndNachname) {
        return jdbc.sql("""
                        select count(*) from vollmacht where benutzer_id = ? and status = 'AKTIV' and daten -> 'umfang' @> cast('["PFLEGE"]' as jsonb)
                        and lower((daten ->> 'vorname') || ' ' || (daten ->> 'nachname')) = ?""")
                .params(vollmachtgeberId, vorUndNachname.toLowerCase(Locale.ROOT)).query(Long.class).single() > 0;
    }
}
