package de.vitaplus.regelwerk;

import java.time.LocalDate;
import java.util.List;

/**
 * Jährlich festgelegte Grenzwerte der Sozialversicherung. Maßgeblich ist immer das Kalenderjahr des jeweiligen Stichtags
 * (z. B. Beginn der Familienversicherung), nicht das heutige Datum.
 */
public final class Grenzwerte {

    private Grenzwerte() {
    }

    /**
     * Werte eines Kalenderjahres.
     *
     * @param gesamteinkommen            Grenze für das regelmäßige monatliche Gesamteinkommen (ein Siebtel der monatlichen Bezugsgröße)
     * @param minijob                    Geringfügigkeitsgrenze im Monat
     * @param jahresarbeitsentgeltgrenze allgemeine Jahresarbeitsentgeltgrenze (Versicherungspflichtgrenze)
     * @param endgueltig                 false, solange die Werte noch nicht amtlich bekannt gemacht sind
     */
    public record Jahreswerte(int jahr, double gesamteinkommen, double minijob, double jahresarbeitsentgeltgrenze, boolean endgueltig) {

        /** Ein Zwölftel der Jahresarbeitsentgeltgrenze */
        public double jahresarbeitsentgeltgrenzeMonat() {
            return Math.round(jahresarbeitsentgeltgrenze / 12 * 100) / 100.0;
        }
    }

    private static final List<Jahreswerte> TABELLE = List.of(
            new Jahreswerte(2025, 535, 556, 73_800, true),
            new Jahreswerte(2026, 565, 603, 77_400, true),
            new Jahreswerte(2027, 590, 633, 84_150, false));

    public static List<Jahreswerte> tabelle() {
        return TABELLE;
    }

    /** Werte für das Jahr des Stichtags; vor bzw. nach der Tabelle gelten die Werte des ersten bzw. letzten Jahres. */
    public static Jahreswerte fuer(LocalDate stichtag) {
        int jahr = stichtag.getYear();
        Jahreswerte gefunden = TABELLE.getFirst();
        for (Jahreswerte w : TABELLE) if (w.jahr() <= jahr) gefunden = w;
        return gefunden;
    }

    /** true, wenn für das Jahr des Stichtags noch keine Werte vorliegen und die des letzten bekannten Jahres gelten. */
    public static boolean fortgeschrieben(LocalDate stichtag) {
        return stichtag.getYear() > TABELLE.getLast().jahr();
    }
}
