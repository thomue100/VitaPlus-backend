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

    public LocalDate heute() {
        return LocalDate.now(uhr);
    }

    /** Wie {@code Date.toISOString()}: UTC mit Millisekunden. */
    public String jetztUtc() {
        return uhr.instant().truncatedTo(ChronoUnit.MILLIS).toString();
    }
}
