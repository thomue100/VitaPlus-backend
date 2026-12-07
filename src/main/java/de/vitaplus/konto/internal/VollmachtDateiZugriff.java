package de.vitaplus.konto.internal;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.dateien.DateiZugriff;

/** Bevollmächtigte mit Online-Zugriff dürfen die Dateien der vertretenen Person abrufen (Erweiterungspunkt des Moduls dateien). */
@Component
class VollmachtDateiZugriff implements DateiZugriff {

    private final JdbcClient jdbc;

    VollmachtDateiZugriff(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean erlaubt(String eigentuemerId, Benutzer anfragend) {
        return jdbc.sql("select count(*) from vollmacht where benutzer_id = ? and status = 'AKTIV' and online_zugriff and email = ?")
                .params(eigentuemerId, anfragend.email).query(Long.class).single() > 0;
    }
}
