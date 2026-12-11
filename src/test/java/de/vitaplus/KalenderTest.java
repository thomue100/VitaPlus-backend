package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalDateTime;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import de.vitaplus.gemeinsam.Kalender;

class KalenderTest {

    @Test
    @DisplayName("Feiertage je Bundesland, Bundesland aus der PLZ")
    void feiertage() {
        assertThat(Kalender.feiertag(LocalDate.of(2026, 4, 3), "DE")).contains("Karfreitag");
        assertThat(Kalender.feiertag(LocalDate.of(2026, 6, 4), "BY")).contains("Fronleichnam");
        assertThat(Kalender.feiertag(LocalDate.of(2026, 6, 4), "BE")).isEmpty();
        assertThat(Kalender.feiertag(LocalDate.of(2026, 3, 8), "BE")).contains("Internationaler Frauentag");
        assertThat(Kalender.feiertag(LocalDate.of(2026, 10, 31), "NI")).contains("Reformationstag");
        assertThat(Kalender.feiertag(LocalDate.of(2026, 10, 31), "NW")).isEmpty();
        assertThat(Kalender.feiertag(LocalDate.of(2026, 11, 18), "SN")).contains("Buß- und Bettag");
        assertThat(Kalender.feiertag(LocalDate.of(2027, 11, 17), "SN")).contains("Buß- und Bettag");
        assertThat(Kalender.feiertag(LocalDate.of(2026, 9, 20), "TH")).contains("Weltkindertag");
        assertThat(Kalender.feiertag(LocalDate.of(2026, 4, 5), "BB")).contains("Ostersonntag");
        assertThat(Kalender.feiertag(LocalDate.of(2026, 5, 24), "BB")).contains("Pfingstsonntag");
        assertThat(Kalender.feiertag(LocalDate.of(2026, 4, 5), "BE")).isEmpty();
        assertThat(Kalender.ausPlz("80331")).contains("BY");
        assertThat(Kalender.ausPlz("10405")).contains("BE");
        assertThat(Kalender.ausPlz("28195")).contains("HB");
        assertThat(Kalender.ausPlz("21029")).contains("HH");
        assertThat(Kalender.ausPlz("60313")).contains("HE");
        assertThat(Kalender.kuerzel("Nordrhein-Westfalen")).contains("NW");
    }

    @Test
    @DisplayName("Arbeitstage, Werktage, Fristende nach § 26 SGB X, Servicezeit")
    void fristen() {
        // Freitag, 02.04.2027? Karfreitag 2027 ist der 26.03.; Ostermontag 29.03.
        assertThat(Kalender.plusArbeitstage(LocalDate.of(2027, 3, 25), 1, "DE")).isEqualTo(LocalDate.of(2027, 3, 30));
        assertThat(Kalender.plusWerktage(LocalDate.of(2026, 12, 4), 2, "DE")).isEqualTo(LocalDate.of(2026, 12, 7));
        assertThat(Kalender.fristende(LocalDate.of(2026, 12, 26), "DE")).isEqualTo(LocalDate.of(2026, 12, 28));
        assertThat(Kalender.fristende(LocalDate.of(2026, 10, 31), "NI")).isEqualTo(LocalDate.of(2026, 11, 2));
        assertThat(Kalender.istServicezeit(LocalDateTime.of(2026, 12, 2, 8, 0), "BE")).isTrue();
        assertThat(Kalender.istServicezeit(LocalDateTime.of(2026, 12, 2, 20, 0), "BE")).isFalse();
        assertThat(Kalender.naechsteServicezeit(LocalDateTime.of(2026, 12, 4, 21, 0), "BE")).isEqualTo(LocalDateTime.of(2026, 12, 7, 8, 0));
        assertThat(Kalender.naechsteServicezeit(LocalDateTime.of(2026, 12, 24, 22, 0), "BE")).isEqualTo(LocalDateTime.of(2026, 12, 28, 8, 0));
        assertThat(Kalender.naechsteServicezeit(LocalDateTime.of(2026, 12, 2, 6, 30), "BE")).isEqualTo(LocalDateTime.of(2026, 12, 2, 8, 0));
    }
}
