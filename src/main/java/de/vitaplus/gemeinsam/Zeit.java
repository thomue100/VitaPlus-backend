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

    private final Clock uhr;

    public Zeit(VitaPlusEigenschaften eigenschaften) {
        this.uhr = Clock.system(ZoneId.of(eigenschaften.zeitzone()));
    }

    public Instant jetzt() {
        return uhr.instant();
    }

    public String jetztIso() {
        return LocalDateTime.now(uhr).format(LOKAL);
    }

    /** Lokale Uhrzeit (Europe/Berlin). */
    public LocalDateTime jetztLokal() {
        return LocalDateTime.now(uhr);
    }

    /** Zeitpunkt einer lokalen ISO-Zeit (mit oder ohne Uhrzeit) in Millisekunden seit 1970. */
    public long millis(String lokal) {
        String t = lokal.length() == 10 ? lokal + "T00:00:00" : lokal.substring(0, Math.min(19, lokal.length()));
        return LocalDateTime.parse(t).atZone(uhr.getZone()).toInstant().toEpochMilli();
    }

    /** Lokale ISO-Zeit zu Millisekunden seit 1970. */
    public String lokal(long millis) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), uhr.getZone()).format(LOKAL);
    }

    public LocalDate heute() {
        return LocalDate.now(uhr);
    }

    /** Wie {@code Date.toISOString()}: UTC mit Millisekunden. */
    public String jetztUtc() {
        return uhr.instant().truncatedTo(ChronoUnit.MILLIS).toString();
    }
}
