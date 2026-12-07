package de.vitaplus.zugang;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Betriebszustand: Wartungsmodus und simulierte Störung der Antragsannahme. */
@Repository
public class Systemzustand {

    public record Zustand(boolean wartungsmodus, String wartungstext, String version, boolean stoerung) {
    }

    private final JdbcClient jdbc;

    public Systemzustand(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Zustand lesen() {
        return jdbc.sql("select wartungsmodus, wartungstext, version, stoerung from systemzustand where id = 1")
                .query((rs, n) -> new Zustand(rs.getBoolean(1), rs.getString(2), rs.getString(3), rs.getBoolean(4)))
                .optional().orElse(new Zustand(false, "", "", false));
    }

    /** Störung der Antragsannahme simulieren bzw. beenden */
    public void stoerungSetzen(boolean aktiv) {
        jdbc.sql("update systemzustand set stoerung = ? where id = 1").param(aktiv).update();
    }

    /** Wartungsmodus ein- oder ausschalten; ein neuer Hinweistext ersetzt den bisherigen ({@code null}: unverändert) */
    public void wartungsmodusSetzen(boolean an, String text) {
        jdbc.sql("update systemzustand set wartungsmodus = ? where id = 1").param(an).update();
        if (text != null) jdbc.sql("update systemzustand set wartungstext = ? where id = 1").param(text).update();
    }
}
