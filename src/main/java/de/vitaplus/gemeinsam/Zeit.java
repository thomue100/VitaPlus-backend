package de.vitaplus.gemeinsam;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;

import org.springframework.stereotype.Component;

/** Zeitquelle; angezeigte Zeitpunkte sind lokale ISO-Zeiten ohne Zone, wie in der Simulation. */
@Component
public class Zeit {

    private static final DateTimeFormatter LOKAL = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    private final Clock echteUhr;
    private final org.springframework.beans.factory.ObjectProvider<org.springframework.jdbc.core.simple.JdbcClient> jdbc;
    /** Demo-Zeit: Versatz in Tagen je Bestand (Schema), aus der Tabelle demo_zeit */
    private final java.util.Map<String, Integer> versatz = new java.util.concurrent.ConcurrentHashMap<>();

    public Zeit(VitaPlusEigenschaften eigenschaften, org.springframework.beans.factory.ObjectProvider<org.springframework.jdbc.core.simple.JdbcClient> jdbc) {
        this.echteUhr = Clock.system(ZoneId.of(eigenschaften.zeitzone()));
        this.jdbc = jdbc;
    }

    /** Versatz der Demo-Zeit im aktuellen Bestand (0 = heute) */
    public int versatzTage() {
        return versatz.computeIfAbsent(de.vitaplus.gemeinsam.Mandant.aktuellesSchema(), s -> {
            try {
                return jdbc.getObject().sql("select versatz_tage from demo_zeit where id = 1").query(Integer.class).optional().orElse(0);
            } catch (RuntimeException e) {
                return 0;
            }
        });
    }

    /** Demo-Zeit des aktuellen Bestands verschieben (Tage ab dem echten Datum) */
    public void versatzSetzen(int tage) {
        jdbc.getObject().sql("update demo_zeit set versatz_tage = ? where id = 1").param(tage).update();
        versatz.put(de.vitaplus.gemeinsam.Mandant.aktuellesSchema(), tage);
    }

    /** Nach dem Entfernen eines Bestands: gemerkten Versatz vergessen */
    public void vergessen(String schema) {
        versatz.remove(schema);
    }

    /** Fachliche Uhr: echte Zeit plus Versatz der Demo-Zeit */
    private Clock uhr() {
        int v = versatzTage();
        return v == 0 ? echteUhr : Clock.offset(echteUhr, java.time.Duration.ofDays(v));
    }

    /** Echte Zeit für Technisches: Sitzungen, Zwei-Faktor-Codes, Drosselung */
    public Instant echt() {
        return echteUhr.instant();
    }

    public Instant jetzt() {
        return uhr().instant();
    }

    public String jetztIso() {
        return LocalDateTime.now(uhr()).format(LOKAL);
    }

    /** Lokale Uhrzeit (Europe/Berlin). */
    public LocalDateTime jetztLokal() {
        return LocalDateTime.now(uhr());
    }

    /** Zeitpunkt einer lokalen ISO-Zeit (mit oder ohne Uhrzeit) in Millisekunden seit 1970. */
    public long millis(String lokal) {
        String t = lokal.length() == 10 ? lokal + "T00:00:00" : lokal.substring(0, Math.min(19, lokal.length()));
        return LocalDateTime.parse(t).atZone(echteUhr.getZone()).toInstant().toEpochMilli();
    }

    /** Lokale ISO-Zeit zu Millisekunden seit 1970. */
    public String lokal(long millis) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), echteUhr.getZone()).format(LOKAL);
    }

    public LocalDate heute() {
        return LocalDate.now(uhr());
    }

    /** Wie {@code Date.toISOString()}: UTC mit Millisekunden. */
    public String jetztUtc() {
        return uhr().instant().truncatedTo(ChronoUnit.MILLIS).toString();
    }
}
