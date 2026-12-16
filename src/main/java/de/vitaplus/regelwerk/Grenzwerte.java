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
     * @param beitragsbemessungsgrenze   Beitragsbemessungsgrenze der Krankenversicherung im Jahr (§ 223 Abs. 3 SGB V)
     * @param kinderkrankengeld          Anspruchstage beim Kinderkrankengeld (§ 45 Abs. 2 bzw. 2a SGB V)
     * @param endgueltig                 false, solange die Werte noch nicht amtlich bekannt gemacht sind
     */
    public record Jahreswerte(int jahr, double gesamteinkommen, double minijob, double jahresarbeitsentgeltgrenze, double beitragsbemessungsgrenze,
                              Kinderkrankengeld kinderkrankengeld, boolean endgueltig) {

        /**
         * Monatliche Bezugsgröße nach § 18 Abs. 1 SGB IV. Die Grenze für das Gesamteinkommen ist genau ein Siebtel davon (die jährliche
         * Bezugsgröße ist durch 420 teilbar, die monatliche durch 35), deshalb lässt sie sich ohne Rundungsverlust zurückrechnen: 2025 3 745 €, 2026 3 955 €, 2027 4 130 €.
         */
        public double bezugsgroesse() {
            return gesamteinkommen * 7;
        }

        /** Ein Zwölftel der Jahresarbeitsentgeltgrenze */
        public double jahresarbeitsentgeltgrenzeMonat() {
            return Math.round(jahresarbeitsentgeltgrenze / 12 * 100) / 100.0;
        }

        /** Höchstbetrag des Kinderkrankengeldes je Tag: Anteil der Beitragsbemessungsgrenze (Fachwerte), umgerechnet auf den Kalendertag (÷ 360) */
        public double kinderkrankengeldHoechstbetragTag() {
            // erst multiplizieren, dann teilen: 0,7 × 69 750 / 360 ergäbe in Gleitkomma 135,62 statt 135,63
            return java.math.BigDecimal.valueOf(beitragsbemessungsgrenze * Fachwerte.KINDERKRANKENGELD_HOECHST_PROZENT_BBG / 36000).setScale(2, java.math.RoundingMode.HALF_UP).doubleValue();
        }
    }

    /**
     * Längste Bezugsdauer des Kinderkrankengeldes in Arbeitstagen je Kalenderjahr und Elternteil: je Kind sowie insgesamt über
     * alle Kinder, jeweils für Alleinerziehende doppelt.
     */
    public record Kinderkrankengeld(int tageJeKind, int tageJeKindAlleinerziehend, int tageGesamt, int tageGesamtAlleinerziehend) {

        public int jeKind(boolean alleinerziehend) {
            return alleinerziehend ? tageJeKindAlleinerziehend : tageJeKind;
        }

        public int gesamt(boolean alleinerziehend) {
            return alleinerziehend ? tageGesamtAlleinerziehend : tageGesamt;
        }
    }

    /**
     * Befristete Sonderregel § 45 Abs. 2a SGB V: 2024 und 2025 in der Fassung des Pflegestudiumstärkungsgesetzes (Dezember 2023),
     * 2026 in der geltenden Fassung („in dem Kalenderjahr 2026“). Eine Verlängerung über 2026 hinaus ist nicht beschlossen
     * (Stand 16.12.2026; der Vorschlag des Bundesrats vom 20.11.2026, die 15 Tage dauerhaft zu sichern, wurde nicht übernommen).
     */
    private static final Kinderkrankengeld KINDERKRANKENGELD_ABS_2A_BEFRISTET = new Kinderkrankengeld(15, 30, 35, 70);
    /** Dauerhafte Regel § 45 Abs. 2 Satz 1 und 2 SGB V – gilt nach geltendem Recht wieder ab 2027. */
    private static final Kinderkrankengeld KINDERKRANKENGELD_ABS_2 = new Kinderkrankengeld(10, 20, 25, 50);

    /**
     * Quellen: Sozialversicherungs-Rechengrößenverordnungen 2025, 2026 und 2027 (Bezugsgröße, Jahresarbeitsentgeltgrenze,
     * Beitragsbemessungsgrenze; 2027 vom Bundesrat am 20.11.2026 gebilligt), § 8 Abs. 1a SGB IV (Geringfügigkeitsgrenze aus dem
     * Mindestlohn), § 45 SGB V (Kinderkrankengeld).
     */
    private static final List<Jahreswerte> TABELLE = List.of(
            new Jahreswerte(2025, 535, 556, 73_800, 66_150, KINDERKRANKENGELD_ABS_2A_BEFRISTET, true),
            new Jahreswerte(2026, 565, 603, 77_400, 69_750, KINDERKRANKENGELD_ABS_2A_BEFRISTET, true),
            new Jahreswerte(2027, 590, 633, 84_150, 76_500, KINDERKRANKENGELD_ABS_2, false));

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
