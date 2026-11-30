package de.vitaplus.gemeinsam;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * Datumsrechnung wie {@code util/datum.ts} der Simulation – bewusst mit den Eigenheiten von JavaScript:
 * „31.02.“ wird zum 3. März, und ein Monat nach dem 31. Januar ist der 3. März (nicht der 28. Februar).
 */
public final class Datum {

    private Datum() {
    }

    /** {@code new Date(y, m - 1, d)} mit Überlauf; die ersten 10 Zeichen zählen. */
    public static LocalDate parse(String iso) {
        String[] t = iso.substring(0, Math.min(10, iso.length())).split("-");
        return LocalDate.of(Integer.parseInt(t[0]), 1, 1).plusMonths(Integer.parseInt(t[1]) - 1).plusDays(Integer.parseInt(t[2]) - 1);
    }

    /** {@code setMonth(getMonth() + n)}: gleicher Tag im Zielmonat, Überlauf in den Folgemonat. */
    public static LocalDate plusMonate(LocalDate d, int monate) {
        return d.withDayOfMonth(1).plusMonths(monate).plusDays(d.getDayOfMonth() - 1L);
    }

    public static long tageZwischen(LocalDate von, LocalDate bis) {
        return ChronoUnit.DAYS.between(von, bis);
    }

    public static long tageZwischen(String von, String bis) {
        return tageZwischen(parse(von), parse(bis));
    }

    public static int alterAm(String geburtsdatum, LocalDate stichtag) {
        LocalDate g = parse(geburtsdatum);
        int alter = stichtag.getYear() - g.getYear();
        int m = stichtag.getMonthValue() - g.getMonthValue();
        if (m < 0 || (m == 0 && stichtag.getDayOfMonth() < g.getDayOfMonth())) alter--;
        return alter;
    }

    /** TT.MM.JJJJ aus einem ISO-Datum. */
    public static String format(String iso) {
        if (iso == null || iso.isEmpty()) return "";
        String[] t = iso.substring(0, Math.min(10, iso.length())).split("-");
        return t[2] + "." + t[1] + "." + t[0];
    }

    public static String format(LocalDate d) {
        return format(d.toString());
    }

    public static boolean istWochenende(LocalDate d) {
        return d.getDayOfWeek() == DayOfWeek.SATURDAY || d.getDayOfWeek() == DayOfWeek.SUNDAY;
    }

    /** Bundeseinheitliche Feiertage (ohne bewegliche regionale). */
    public static boolean istFeiertag(LocalDate d) {
        String md = d.getMonthValue() + "-" + d.getDayOfMonth();
        if (List.of("1-1", "5-1", "10-3", "12-25", "12-26").contains(md)) return true;
        long diff = tageZwischen(osterSonntag(d.getYear()), d);
        return diff == -2 || diff == 1 || diff == 39 || diff == 50;
    }

    static LocalDate osterSonntag(int jahr) {
        int a = jahr % 19, b = jahr / 100, c = jahr % 100;
        int d = b / 4, e = b % 4, f = (b + 8) / 25;
        int g = (b - f + 1) / 3, h = (19 * a + b - d - g + 15) % 30;
        int i = c / 4, k = c % 4, l = (32 + 2 * e + 2 * i - h - k) % 7;
        int m = (a + 11 * h + 22 * l) / 451;
        int monat = (h + l - 7 * m + 114) / 31;
        int tag = ((h + l - 7 * m + 114) % 31) + 1;
        return LocalDate.of(jahr, monat, tag);
    }
}
