package de.vitaplus.regelwerk;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Fristen und Grenzen des Krankenkassenwahlrechts (§§ 173–175 SGB V, § 9 SGB V) und der Verlauf des kassenindividuellen
 * Zusatzbeitrags der VitaPlus. Einzige Stelle für diese Werte – wie {@code core/kassenwahlfristen.ts} des Frontends.
 */
public final class Kassenwahlfristen {

    private Kassenwahlfristen() {
    }

    /** Bindung an die gewählte Kasse ab Beginn der Mitgliedschaft (§ 175 Abs. 4 S. 1) */
    public static final int BINDUNG_MONATE = 12;
    /** Kündigung zum Ablauf des übernächsten Kalendermonats nach dem Monat der Erklärung (§ 175 Abs. 4 S. 3) */
    public static final int KUENDIGUNG_MONATE = 2;
    /** Bestätigung der bisherigen Kasse bzw. Kündigungsbestätigung spätestens nach zwei Wochen (§ 175 Abs. 2 S. 2, Abs. 4 S. 5) */
    public static final int RUECKMELDUNG_TAGE = 14;
    /** Wahl bei Eintritt der Versicherungspflicht spätestens zwei Wochen danach (§ 175 Abs. 3 S. 2) */
    public static final int WAHL_PFLICHT_TAGE = 14;
    /** Beitritt zur freiwilligen Versicherung binnen drei Monaten (§ 9 Abs. 2) */
    public static final int BEITRITT_MONATE = 3;
    /** Vorversicherungszeit: zwölf Monate unmittelbar vorher oder 24 Monate in den letzten fünf Jahren (§ 9 Abs. 1 S. 1 Nr. 1) */
    public static final int VORVERSICHERUNG_UNMITTELBAR_MONATE = 12;
    public static final int VORVERSICHERUNG_FUENF_JAHRE_MONATE = 24;
    /** Wahlrecht ab Vollendung des 15. Lebensjahres (§ 175 Abs. 1 S. 3) */
    public static final int WAHLRECHT_AB_JAHRE = 15;
    /** Bisher privat Versicherte ab 55 bleiben versicherungsfrei (§ 6 Abs. 3a, vereinfacht) */
    public static final int PRIVAT_ALTERSGRENZE = 55;
    /** Versicherungspflicht als Student bis zum 30. Lebensjahr (§ 5 Abs. 1 Nr. 9, vereinfacht) */
    public static final int STUDENT_ALTERSGRENZE = 30;
    /** Wunschbeginn online höchstens so weit im Voraus */
    public static final int VORAUS_MONATE = 6;
    /** Auf ein abgelaufenes Sonderkündigungsrecht wird so lange danach noch hingewiesen */
    public static final int SONDER_HINWEIS_MONATE = 3;

    /**
     * Ein Zusatzbeitragssatz ab einem Stichtag.
     *
     * @param ab          erster Tag, für den der Satz gilt
     * @param satz        Satz in Prozent
     * @param bekanntgabe Tag der Bekanntgabe; ab ihm kann das Sonderkündigungsrecht ausgeübt werden
     */
    public record Zusatzbeitrag(LocalDate ab, double satz, LocalDate bekanntgabe) {
    }

    /** Verlauf des Zusatzbeitrags der VitaPlus (fiktiv) */
    public static final List<Zusatzbeitrag> ZUSATZBEITRAEGE = List.of(
            new Zusatzbeitrag(LocalDate.of(2022, 1, 1), 1.3, LocalDate.of(2021, 11, 15)),
            new Zusatzbeitrag(LocalDate.of(2023, 1, 1), 1.6, LocalDate.of(2022, 11, 15)),
            new Zusatzbeitrag(LocalDate.of(2024, 1, 1), 1.7, LocalDate.of(2023, 11, 15)),
            new Zusatzbeitrag(LocalDate.of(2025, 1, 1), 2.29, LocalDate.of(2024, 11, 15)),
            new Zusatzbeitrag(LocalDate.of(2026, 1, 1), 2.49, LocalDate.of(2025, 11, 14)));

    /** Verlauf mit zusätzlichen Änderungen (z. B. einer Erhöhung im Testbestand), nach Stichtag sortiert; spätere Angabe gewinnt */
    public static List<Zusatzbeitrag> verlauf(List<Zusatzbeitrag> zusaetzlich) {
        List<Zusatzbeitrag> alle = new ArrayList<>(ZUSATZBEITRAEGE);
        for (Zusatzbeitrag z : zusaetzlich) {
            alle.removeIf(x -> x.ab().equals(z.ab()));
            alle.add(z);
        }
        alle.sort(Comparator.comparing(Zusatzbeitrag::ab));
        return List.copyOf(alle);
    }

    /** Satz am Stichtag; vor dem ersten Eintrag 0 */
    public static double zusatzbeitrag(List<Zusatzbeitrag> verlauf, LocalDate stichtag) {
        double satz = 0;
        for (Zusatzbeitrag z : verlauf) if (!z.ab().isAfter(stichtag)) satz = z.satz();
        return satz;
    }

    /** Satz der VitaPlus im Kalenderjahr (zum 1. Januar) */
    public static double zusatzbeitrag(int jahr) {
        return zusatzbeitrag(ZUSATZBEITRAEGE, LocalDate.of(jahr, 1, 1));
    }
}
