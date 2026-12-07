package de.vitaplus.anmeldung;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Aufräumarbeiten der Anmeldung für den Löschlauf der Administration. */
@Service
public class Kontopflege {

    private final JdbcClient jdbc;

    public Kontopflege(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Abgelaufene Links zum Zurücksetzen des Passworts entfernen; liefert die Anzahl */
    public int abgelaufeneRuecksetzLinksLoeschen() {
        return jdbc.sql("delete from passwort_reset_token where gueltig_bis <= now()").update();
    }
}
