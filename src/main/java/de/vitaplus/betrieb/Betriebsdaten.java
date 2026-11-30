package de.vitaplus.betrieb;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import de.vitaplus.gemeinsam.Zeit;

/**
 * Messpunkte für das Monitoring (Laufzeit und Status je Endpunkt, im Speicher wie in der Simulation die letzten 800)
 * und das Fehlerprotokoll (Backend-Fehler und gemeldete Fehler des Frontends, dauerhaft in der Datenbank).
 */
@Component
public class Betriebsdaten {

    public record Messpunkt(String pfad, String methode, int status, long dauerMs, long zeitpunkt) {
    }

    private static final int MAX_MESSPUNKTE = 800;
    private static final int MAX_FEHLER = 300;

    private final ArrayDeque<Messpunkt> messpunkte = new ArrayDeque<>();
    private final JdbcClient jdbc;
    private final Zeit zeit;

    public Betriebsdaten(JdbcClient jdbc, Zeit zeit) {
        this.jdbc = jdbc;
        this.zeit = zeit;
    }

    public synchronized void messen(Messpunkt m) {
        messpunkte.addLast(m);
        while (messpunkte.size() > MAX_MESSPUNKTE) messpunkte.removeFirst();
    }

    public synchronized List<Messpunkt> messpunkte() {
        return new ArrayList<>(messpunkte);
    }

    /** Fehler festhalten; hält höchstens die letzten 300 Einträge. Darf selbst nie scheitern. */
    public void fehler(String quelle, String meldung, String details, String pfad) {
        try {
            jdbc.sql("insert into fehlereintrag (zeitpunkt, quelle, meldung, details, pfad) values (?, ?, ?, ?, ?)")
                    .params(zeit.jetztUtc(), quelle, kuerzen(meldung, 300), kuerzen(details, 1500), pfad).update();
            jdbc.sql("delete from fehlereintrag where id <= (select max(id) - ? from fehlereintrag)").param(MAX_FEHLER).update();
        } catch (RuntimeException ignoriert) {
            // Das Fehlerprotokoll darf die eigentliche Antwort nicht verhindern
        }
    }

    private static String kuerzen(String s, int max) {
        return s == null ? null : s.length() > max ? s.substring(0, max) : s;
    }
}
