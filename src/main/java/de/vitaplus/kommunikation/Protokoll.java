package de.vitaplus.kommunikation;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.Zeit;

/** Sicherheitsprotokoll (Anmeldungen, Sperren, Passwortänderungen …). */
@Service
public class Protokoll {

    public enum Stufe { INFO, WARNUNG, KRITISCH }

    /** Ein Protokolleintrag, wie er gespeichert ist (leere Angaben sind {@code null}) */
    public record Eintrag(String id, String benutzerId, String akteurId, String zeitpunkt, String ereignis, String details, String geraet, String stufe) {
    }

    private static final String SPALTEN = "id, benutzer_id, akteur_id, zeitpunkt, ereignis, details, geraet, stufe";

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

    public long anzahl() {
        return jdbc.sql("select count(*) from protokolleintrag").query(Long.class).single();
    }

    /** Alle Einträge, neueste zuerst (Administration) */
    public java.util.List<Eintrag> alle() {
        return jdbc.sql("select " + SPALTEN + " from protokolleintrag order by zeitpunkt desc, id desc").query(Protokoll::eintrag).list();
    }

    /** Einträge einer Person, neueste zuerst; auf Wunsch nur Zugriffe durch andere (DATENZUGRIFF) */
    public java.util.List<Eintrag> vonBenutzer(String benutzerId, boolean nurZugriffe, int hoechstens) {
        return jdbc.sql("select " + SPALTEN + " from protokolleintrag where benutzer_id = ? and (not ? or ereignis = 'DATENZUGRIFF') "
                        + "order by zeitpunkt desc, id desc limit ?")
                .params(benutzerId, nurZugriffe, hoechstens).query(Protokoll::eintrag).list();
    }

    /** Alle Einträge einer Person, älteste zuerst (Datenauskunft) */
    public java.util.List<Eintrag> vonBenutzerChronologisch(String benutzerId) {
        return jdbc.sql("select " + SPALTEN + " from protokolleintrag where benutzer_id = ? order by zeitpunkt").param(benutzerId).query(Protokoll::eintrag).list();
    }

    private static Eintrag eintrag(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new Eintrag(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8));
    }
}
