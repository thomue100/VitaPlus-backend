package de.vitaplus.kommunikation;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.Zeit;

/** Sicherheitsprotokoll (Anmeldungen, Sperren, Passwortänderungen …). */
@Service
public class Protokoll {

    public enum Stufe { INFO, WARNUNG, KRITISCH }

    private final JdbcClient jdbc;
    private final Zeit zeit;

    public Protokoll(JdbcClient jdbc, Zeit zeit) {
        this.jdbc = jdbc;
        this.zeit = zeit;
    }

    public void eintragen(String benutzerId, String akteurId, String ereignis, String details, String geraet, Stufe stufe) {
        jdbc.sql("""
                        insert into protokolleintrag (id, benutzer_id, akteur_id, zeitpunkt, ereignis, details, geraet, stufe)
                        values (?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(Ids.neu("pr"), benutzerId, akteurId, zeit.jetztIso(), ereignis, details, geraet, stufe.name())
                .update();
    }
}
