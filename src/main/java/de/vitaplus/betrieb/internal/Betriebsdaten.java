package de.vitaplus.betrieb.internal;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import de.vitaplus.gemeinsam.InternerFehler;
import de.vitaplus.gemeinsam.Mandant;
import de.vitaplus.gemeinsam.Zeit;

/**
 * Messpunkte für das Monitoring (Laufzeit und Status je Endpunkt, im Speicher wie in der Simulation die letzten 800)
 * je Testbestand und das Fehlerprotokoll (Backend-Fehler und gemeldete Fehler des Frontends, dauerhaft in der Datenbank).
 */
@Component
public class Betriebsdaten {

    public record Messpunkt(String pfad, String methode, int status, long dauerMs, long zeitpunkt) {
    }

    private static final int MAX_MESSPUNKTE = 800;
    private static final int MAX_FEHLER = 300;

    private static final int MAX_BESTAENDE = 50;

    /** Messpunkte je Testbestand (Schema); die am längsten nicht genutzten Bestände fallen zuerst heraus. */
    private final Map<String, ArrayDeque<Messpunkt>> messpunkte = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, ArrayDeque<Messpunkt>> aeltester) {
            return size() > MAX_BESTAENDE;
        }
    };
    private final JdbcClient jdbc;
    private final Zeit zeit;

    public Betriebsdaten(JdbcClient jdbc, Zeit zeit) {
        this.jdbc = jdbc;
        this.zeit = zeit;
    }

    public synchronized void messen(Messpunkt m) {
        ArrayDeque<Messpunkt> l = messpunkte.computeIfAbsent(Mandant.aktuellesSchema(), x -> new ArrayDeque<>());
        l.addLast(m);
        while (l.size() > MAX_MESSPUNKTE) l.removeFirst();
    }

    public synchronized List<Messpunkt> messpunkte() {
        ArrayDeque<Messpunkt> l = messpunkte.get(Mandant.aktuellesSchema());
        return l == null ? List.of() : new ArrayList<>(l);
    }

    /** Technischer Fehler einer Anfrage (gemeldet von den Fehlerantworten im Modul gemeinsam) */
    @EventListener
    public void internerFehler(InternerFehler f) {
        fehler(f.quelle(), f.meldung(), f.details(), f.pfad());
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
