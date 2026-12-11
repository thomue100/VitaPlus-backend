package de.vitaplus.regelwerk;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Rechengrößen und Kataloge der VitaPlus (fiktiv) – wie {@code core/konfiguration.ts} des Frontends. */
public final class Fachwerte {

    private Fachwerte() {
    }

    // Beiträge
    public static final double ALLGEMEINER_SATZ = 14.6;
    public static final double ERMAESSIGTER_SATZ = 14.0;
    /** Aktueller Satz laut Verlauf in {@link Kassenwahlfristen} */
    public static final double ZUSATZBEITRAG = Kassenwahlfristen.ZUSATZBEITRAEGE.getLast().satz();
    public static final double PFLEGE_SATZ = 3.6;
    public static final double PFLEGE_KINDERLOS_ZUSCHLAG = 0.6;
    public static final double PFLEGE_ABSCHLAG_PRO_KIND = 0.25;
    public static final int PFLEGE_ABSCHLAG_MAX_KINDER = 5;
    public static final double BEMESSUNGSGRENZE_MONAT = 5812.5;
    public static final double MINDESTBEMESSUNG_SELBSTSTAENDIG = 1318.33;
    public static final double STUDENT_BEITRAG_KV = 92.25;
    public static final double STUDENT_BEITRAG_PV = 33.9;

    // Erstattung und Anträge
    public static final double AUTO_GENEHMIGUNG_BIS = 50;
    public static final int RECHNUNG_MAX_ALTER_MONATE = 12;
    public static final double RECHNUNG_MAX_BETRAG = 10000;
    public static final int RUECKFRAGE_FRIST_TAGE = 14;
    public static final int WIDERSPRUCHSFRIST_TAGE = 31;

    // Zuzahlungen
    public static final double BELASTUNGSGRENZE_PROZENT = 2;
    public static final double BELASTUNGSGRENZE_CHRONIKER_PROZENT = 1;
    public static final double FREIBETRAG_ERSTER_ANGEHOERIGER = 7140;
    public static final double FREIBETRAG_WEITERE_ANGEHOERIGE = 4760;
    public static final double FREIBETRAG_KIND = 9600;
    public static final double MINDESTBEMESSUNG_JAHR = 6741;
    public static final double SAEUMNISZUSCHLAG_PROZENT = 1;

    // Kinderkrankengeld (§ 45 SGB V); Anspruchstage und Beitragsbemessungsgrenze stehen in der Jahrestabelle (Grenzwerte)
    /** Anspruch für Kinder unter diesem Alter (ohne Altersgrenze bei Behinderung und Hilfebedarf), § 45 Abs. 1 */
    public static final int KINDERKRANKENGELD_ALTERSGRENZE = 12;
    /** Prozent des ausgefallenen Nettoarbeitsentgelts, § 45 Abs. 2 Satz 3 */
    public static final int KINDERKRANKENGELD_PROZENT = 90;
    /** … bei beitragspflichtiger Einmalzahlung in den letzten zwölf Monaten, § 45 Abs. 2 Satz 3 */
    public static final int KINDERKRANKENGELD_PROZENT_EINMALZAHLUNG = 100;
    /** Höchstbetrag je Tag in Prozent der Beitragsbemessungsgrenze (je Kalendertag, Jahr ÷ 360), § 45 Abs. 2 Satz 5 */
    public static final int KINDERKRANKENGELD_HOECHST_PROZENT_BBG = 70;

    // Pflege
    public static final double[] PFLEGEGELD = {0, 0, 347, 599, 800, 990};
    public static final double ENTLASTUNGSBETRAG_MONAT = 131;
    public static final double GEMEINSAMER_JAHRESBETRAG = 3539;
    public static final int KURZZEITPFLEGE_MAX_TAGE = 56;
    public static final int VERHINDERUNGSPFLEGE_MAX_TAGE = 56;
    public static final double PFLEGEHILFSMITTEL_MONAT = 42;
    public static final double WOHNUMFELD_MAX = 4180;
    public static final double PFLEGEPERSON_MINDEST_STUNDEN = 10;

    public record Erstattungsregel(String code, String bezeichnung, Map<String, Integer> quote, Map<String, Integer> jahresMax,
                                   Integer maxAnzahlProJahr, Integer mindestalter) {
    }

    private static Map<String, Integer> tarife(int basis, int komfort, int premium) {
        return Map.of("BASIS", basis, "KOMFORT", komfort, "PREMIUM", premium);
    }

    public static final List<Erstattungsregel> ERSTATTUNGEN = List.of(
            new Erstattungsregel("PZR", "Professionelle Zahnreinigung", tarife(50, 80, 100), tarife(40, 80, 120), 2, null),
            new Erstattungsregel("OSTEO", "Osteopathie", tarife(0, 80, 90), tarife(0, 240, 360), 6, null),
            new Erstattungsregel("REISEIMPF", "Reiseschutzimpfung", tarife(100, 100, 100), tarife(150, 250, 400), null, null),
            new Erstattungsregel("NATUR", "Naturheilverfahren / Homöopathie", tarife(0, 50, 80), tarife(0, 200, 300), null, null),
            new Erstattungsregel("SEHHILFE", "Brille / Kontaktlinsen", tarife(0, 0, 100), tarife(0, 0, 150), 1, 18),
            new Erstattungsregel("SPORTMED", "Sportmedizinische Untersuchung", tarife(0, 80, 100), tarife(0, 100, 150), 1, null),
            new Erstattungsregel("KURS", "Zertifizierter Gesundheitskurs", tarife(80, 80, 100), tarife(150, 150, 200), 2, null),
            new Erstattungsregel("ARZNEI", "Rezeptfreie Arzneimittel (Privatrezept)", tarife(0, 50, 80), tarife(0, 100, 150), null, null));

    public static Optional<Erstattungsregel> erstattung(String code) {
        return ERSTATTUNGEN.stream().filter(r -> r.code().equals(code)).findFirst();
    }

    public record Diga(String id, String name, int dauerTage, double preis) {
    }

    public static final List<Diga> DIGA_LISTE = List.of(
            new Diga("DIGA01", "somnio", 90, 224.99), new Diga("DIGA02", "Vivira", 90, 239.96), new Diga("DIGA03", "zanadio", 90, 218.0),
            new Diga("DIGA04", "Kalmeda", 90, 203.97), new Diga("DIGA05", "HelloBetter Stress und Burnout", 90, 599.0),
            new Diga("DIGA06", "Mika", 90, 419.0), new Diga("DIGA07", "Endo-App", 90, 340.0), new Diga("DIGA08", "Kranus Edera", 90, 552.0));

    public static final Map<String, String> DMP_PROGRAMME = Map.of("DIABETES2", "Diabetes mellitus Typ 2", "DIABETES1", "Diabetes mellitus Typ 1",
            "KHK", "Koronare Herzkrankheit", "ASTHMA", "Asthma bronchiale", "COPD", "COPD", "BRUSTKREBS", "Brustkrebs",
            "RUECKEN", "Chronischer Rückenschmerz", "DEPRESSION", "Depression", "OSTEOPOROSE", "Osteoporose", "RHEUMA", "Rheumatoide Arthritis");

    public static final Map<String, String> VORGANG_TYP_TEXT = Map.ofEntries(Map.entry("KOSTENERSTATTUNG", "Kostenerstattung"),
            Map.entry("ARBEITSUNFAEHIGKEIT", "Arbeitsunfähigkeit"), Map.entry("KRANKENGELD", "Krankengeld"), Map.entry("EINKOMMENSNACHWEIS", "Einkommensnachweis"), Map.entry("FAMILIENVERSICHERUNG", "Familienversicherung"),
            Map.entry("ERSATZKARTE", "Ersatzkarte"), Map.entry("BONUS_AUSZAHLUNG", "Bonusauszahlung"), Map.entry("NAMENSAENDERUNG", "Namensänderung"),
            Map.entry("HAUSHALTSHILFE", "Haushaltshilfe"), Map.entry("ZAHNERSATZ", "Zahnersatz"), Map.entry("MUTTERSCHAFTSGELD", "Mutterschaftsgeld"),
            Map.entry("KINDERKRANKENGELD", "Kinderkrankengeld"), Map.entry("HILFSMITTEL", "Hilfsmittel"));
}
