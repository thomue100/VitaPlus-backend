package de.vitaplus.krankengeld.internal;

import de.vitaplus.regelwerk.Fachwerte;

/**
 * Krankengeld nach § 47 SGB V je Kalendertag: 70 % des Regelentgelts (Brutto bis zur Beitragsbemessungsgrenze, ÷ 30),
 * höchstens 90 % des Nettoentgelts. Davon tragen Versicherte ihren Anteil an Renten-, Arbeitslosen- und
 * Pflegeversicherung; Bemessungsgrundlage sind 80 % des Regelentgelts (§ 166 SGB VI, § 345 SGB III, § 57 SGB XI).
 * Krankenversicherungsbeiträge fallen auf Krankengeld nicht an.
 */
public final class Krankengeldrechner {

    public static final double RV_ANTEIL = 9.3;
    public static final double AV_ANTEIL = 1.3;
    public static final int ENTGELTFORTZAHLUNG_TAGE = 42;
    public static final int HOECHSTDAUER_WOCHEN = 78;
    public static final int ZAHLUNG_ALLE_TAGE = 14;

    private Krankengeldrechner() {
    }

    public record Berechnung(double regelentgeltTag, double nettoentgeltTag, double bruttoTag, String begrenzung, double rentenversicherungTag,
                             double arbeitslosenversicherungTag, double pflegeversicherungTag, double pflegeSatz, double auszahlungTag) {
        public double abzuegeTag() {
            return runden(rentenversicherungTag + arbeitslosenversicherungTag + pflegeversicherungTag);
        }
    }

    public static double runden(double x) {
        return Math.round(x * 100) / 100.0;
    }

    /** Anteil der Versicherten an der Pflegeversicherung in Prozent (Kinderlosenzuschlag ab 23, Abschlag ab dem zweiten Kind). */
    static double pflegeSatz(int kinder, int alter) {
        double an = Fachwerte.PFLEGE_SATZ / 2;
        if (kinder == 0 && alter >= 23) return an + Fachwerte.PFLEGE_KINDERLOS_ZUSCHLAG;
        if (kinder >= 2) an -= Fachwerte.PFLEGE_ABSCHLAG_PRO_KIND * (Math.min(kinder, Fachwerte.PFLEGE_ABSCHLAG_MAX_KINDER) - 1);
        return an;
    }

    /**
     * @param bruttoMonat Arbeitsentgelt des letzten abgerechneten Monats (bei Selbstständigen: Arbeitseinkommen)
     * @param nettoMonat  Nettoarbeitsentgelt desselben Monats; bei Selbstständigen gleich dem Brutto (keine Netto-Grenze)
     */
    public static Berechnung berechnen(double bruttoMonat, double nettoMonat, int kinder, int alter) {
        double regel = runden(Math.min(bruttoMonat, Fachwerte.BEMESSUNGSGRENZE_MONAT) / 30);
        double netto = runden(nettoMonat / 30);
        double ausBrutto = runden(regel * 0.7), ausNetto = runden(netto * 0.9);
        double brutto = Math.min(ausBrutto, ausNetto);
        String begrenzung = ausNetto < ausBrutto ? "90 % des Nettoentgelts" : "70 % des Regelentgelts";
        double basis = regel * 0.8;
        double pv = pflegeSatz(kinder, alter);
        double rvTag = runden(basis * RV_ANTEIL / 100), avTag = runden(basis * AV_ANTEIL / 100), pvTag = runden(basis * pv / 100);
        double auszahlung = runden(brutto - rvTag - avTag - pvTag);
        return new Berechnung(regel, netto, brutto, begrenzung, rvTag, avTag, pvTag, pv, Math.max(0, auszahlung));
    }
}
