package de.vitaplus.mandant.internal;

import de.vitaplus.gemeinsam.Mandant;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

import javax.sql.DataSource;

import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.stereotype.Component;

/**
 * Setzt beim Ausleihen jeder Verbindung den {@code search_path} auf das Schema des aktuellen Mandanten. So laufen alle
 * Abfragen ohne Schemaangabe automatisch im richtigen Bestand – auch Transaktionen und die Hintergrundverarbeitung.
 */
public class MandantDataSource extends DelegatingDataSource {

    public MandantDataSource(DataSource ziel) {
        super(ziel);
    }

    @Override
    public Connection getConnection() throws SQLException {
        return einstellen(super.getConnection());
    }

    @Override
    public Connection getConnection(String benutzer, String passwort) throws SQLException {
        return einstellen(super.getConnection(benutzer, passwort));
    }

    private static Connection einstellen(Connection c) throws SQLException {
        // Der Schemaname stammt aus Mandant.schema() und besteht nur aus [a-z0-9_]
        try (Statement s = c.createStatement()) {
            s.execute("set search_path to " + Mandant.aktuellesSchema());
        } catch (SQLException e) {
            c.close();
            throw e;
        }
        return c;
    }

    /** Ummantelt die automatisch konfigurierte DataSource. */
    @Component
    static class Ummantelung implements BeanPostProcessor {
        @Override
        public Object postProcessAfterInitialization(Object bean, String name) {
            return bean instanceof DataSource ds && !(bean instanceof MandantDataSource) && "dataSource".equals(name) ? new MandantDataSource(ds) : bean;
        }
    }
}
