package de.vitaplus.konto.internal;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import de.vitaplus.anmeldung.GesundheitsIdPruefung;

/** Die GesundheitsID steht bei der elektronischen Patientenakte (Erweiterungspunkt des Moduls anmeldung). */
@Component
class GesundheitsIdAusAkte implements GesundheitsIdPruefung {

    private final JdbcClient jdbc;

    GesundheitsIdAusAkte(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean aktiv(String benutzerId) {
        return "AKTIV".equals(jdbc.sql("select gesundheits_id from epa_akte where benutzer_id = ?").param(benutzerId).query(String.class).optional().orElse(null));
    }
}
