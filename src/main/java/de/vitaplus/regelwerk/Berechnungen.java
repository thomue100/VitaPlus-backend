package de.vitaplus.regelwerk;

import static de.vitaplus.regelwerk.Fachwerte.*;
import static de.vitaplus.gemeinsam.JsWerte.r2;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import de.vitaplus.regelwerk.Fachwerte;
import de.vitaplus.regelwerk.Fachwerte.Erstattungsregel;

/** Beitrags-, Erstattungs- und Zuzahlungsrechnung wie {@code util/berechnungen.ts} im Frontend. */
public final class Berechnungen {

    private Berechnungen() {
    }

    /** Monatsbeitrag mit allen Anteilen – wie {@code BeitragsErgebnis} in {@code util/berechnungen.ts}. */
    public record Beitrag(double bemessungsgrundlage, double kvSatz, double kvGesamt, double kvAnteilVersicherter, double zusatzGesamt,
                          double zusatzAnteilVersicherter, double pvSatz, double pvGesamt, double pvAnteilVersicherter, double summeVersicherter,
                          double summeArbeitgeber, double summeGesamt, List<String> hinweise, Boolean versicherungsfrei) {
    }

    public static Beitrag beitrag(String beschaeftigung, double bruttoMonat, int kinder, int alter, boolean krankengeldanspruch, java.time.LocalDate stichtag) {
        List<String> hinweise = new ArrayList<>();
        de.vitaplus.regelwerk.Grenzwerte.Jahreswerte gw = de.vitaplus.regelwerk.Grenzwerte.fuer(stichtag);
        double ag = PFLEGE_SATZ / 2;
        double an = PFLEGE_SATZ / 2;
        if (kinder == 0 && alter >= 23) an += PFLEGE_KINDERLOS_ZUSCHLAG;
        if (kinder >= 2) an -= (Math.min(kinder, PFLEGE_ABSCHLAG_MAX_KINDER) - 1) * PFLEGE_ABSCHLAG_PRO_KIND;
        double pvSatz = r2(an);

        if ("MINIJOB".equals(beschaeftigung) || ("ANGESTELLT".equals(beschaeftigung) && bruttoMonat <= gw.minijob())) {
            return new Beitrag(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                    List.of("Bis " + de.vitaplus.gemeinsam.JsWerte.zahlText(gw.minijob()) + " € monatlich handelt es sich um einen Minijob. Es fallen für Sie keine eigenen Beiträge an."), true);
        }
        if ("STUDENT".equals(beschaeftigung)) {
            double kv = STUDENT_BEITRAG_KV;
            double pv = kinder == 0 && alter >= 23 ? r2(STUDENT_BEITRAG_PV * 1.17) : STUDENT_BEITRAG_PV;
            hinweise.add("Für Studierende gilt ein pauschaler Beitrag unabhängig vom Einkommen.");
            if (alter >= 30) hinweise.add("Ab dem 30. Lebensjahr endet die studentische Krankenversicherung in der Regel.");
            if (bruttoMonat > 0) hinweise.add("Einkünfte aus Nebenjobs bis 20 Wochenstunden bleiben in der Regel beitragsfrei.");
            return new Beitrag(0, 0, kv, kv, 0, 0, 0, pv, pv, r2(kv + pv), 0, r2(kv + pv), hinweise, null);
        }
        double grundlage = Math.min(bruttoMonat, BEMESSUNGSGRENZE_MONAT);
        if (bruttoMonat > BEMESSUNGSGRENZE_MONAT) {
            hinweise.add("Ihr Einkommen liegt über der Beitragsbemessungsgrenze. Der Beitrag wird aus der Bemessungsgrenze berechnet.");
        }
        if ("ANGESTELLT".equals(beschaeftigung) && bruttoMonat * 12 > gw.jahresarbeitsentgeltgrenze()) {
            hinweise.add("Ihr Jahreseinkommen überschreitet die Versicherungspflichtgrenze. Sie sind freiwillig versichert.");
        }
        if ("SELBSTSTAENDIG".equals(beschaeftigung)) {
            if (grundlage < MINDESTBEMESSUNG_SELBSTSTAENDIG) {
                grundlage = MINDESTBEMESSUNG_SELBSTSTAENDIG;
                hinweise.add("Für Selbstständige gilt eine Mindestbemessungsgrundlage.");
            }
            double kvSatz = krankengeldanspruch ? ALLGEMEINER_SATZ : ERMAESSIGTER_SATZ;
            if (!krankengeldanspruch) hinweise.add("Ohne Krankengeldanspruch gilt der ermäßigte Beitragssatz.");
            double kv = r2(grundlage * kvSatz / 100);
            double zb = r2(grundlage * ZUSATZBEITRAG / 100);
            double pvSatzGesamt = pvSatz + ag;
            double pvB = r2(grundlage * pvSatzGesamt / 100);
            return new Beitrag(grundlage, kvSatz, kv, kv, zb, zb, r2(pvSatzGesamt), pvB, pvB, r2(kv + zb + pvB), 0, r2(kv + zb + pvB), hinweise, null);
        }
        // Angestellte und Rentner: paritätische Finanzierung
        double kvGesamt = r2(grundlage * ALLGEMEINER_SATZ / 100);
        double zbGesamt = r2(grundlage * ZUSATZBEITRAG / 100);
        boolean rentner = "RENTNER".equals(beschaeftigung);
        double pvAn = r2(grundlage * pvSatz / 100);
        double pvAg = rentner ? 0 : r2(grundlage * ag / 100);
        double pvAnRentner = rentner ? r2(grundlage * (pvSatz + ag) / 100) : pvAn;
        if (rentner) {
            hinweise.add("Den Pflegebeitrag tragen Rentnerinnen und Rentner allein. Die Rentenversicherung übernimmt die Hälfte des Krankenversicherungsbeitrags.");
        }
        double kvAn = r2(kvGesamt / 2);
        double zbAn = r2(zbGesamt / 2);
        double summeAn = r2(kvAn + zbAn + pvAnRentner);
        double summeAg = r2(kvGesamt - kvAn + zbGesamt - zbAn + pvAg);
        return new Beitrag(grundlage, ALLGEMEINER_SATZ, kvGesamt, kvAn, zbGesamt, zbAn, r2(pvSatz + ag), r2(pvAnRentner + pvAg), pvAnRentner, summeAn, summeAg,
                r2(summeAn + summeAg), hinweise, null);
    }

    public record Erstattungsvorschau(boolean moeglich, double betrag, double restJahresbudget, List<String> gruende) {
    }

    public static Erstattungsvorschau erstattung(String code, String tarif, double rechnungsbetrag, double bereitsErstattet, int anzahlImJahr,
                                                 int alterPatient) {
        Optional<Erstattungsregel> r = Fachwerte.erstattung(code);
        if (r.isEmpty()) return new Erstattungsvorschau(false, 0, 0, List.of("Unbekannte Leistung"));
        Erstattungsregel regel = r.get();
        int quote = regel.quote().getOrDefault(tarif, 0);
        int max = regel.jahresMax().getOrDefault(tarif, 0);
        if (quote == 0 || max == 0) return new Erstattungsvorschau(false, 0, 0, List.of("Diese Leistung ist in Ihrem Tarif nicht enthalten."));
        if (regel.mindestalter() != null && alterPatient < regel.mindestalter()) {
            return new Erstattungsvorschau(false, 0, max, List.of("Die Leistung wird erst ab " + regel.mindestalter() + " Jahren erstattet."));
        }
        if (regel.maxAnzahlProJahr() != null && anzahlImJahr >= regel.maxAnzahlProJahr()) {
            return new Erstattungsvorschau(false, 0, Math.max(0, max - bereitsErstattet),
                    List.of("Die Leistung kann höchstens " + regel.maxAnzahlProJahr() + "× pro Kalenderjahr erstattet werden."));
        }
        List<String> gruende = new ArrayList<>();
        double rest = Math.max(0, r2(max - bereitsErstattet));
        if (rest == 0) gruende.add("Ihr Jahresbudget für diese Leistung ist ausgeschöpft.");
        double roh = r2(rechnungsbetrag * quote / 100);
        double betrag = Math.min(roh, rest);
        if (roh > rest && rest > 0) gruende.add("Erstattung begrenzt auf das verbleibende Jahresbudget von " + String.format(java.util.Locale.ROOT, "%.2f", rest).replace('.', ',') + " €.");
        return new Erstattungsvorschau(betrag > 0, r2(betrag), rest, gruende);
    }

    /**
     * Kinderkrankengeld nach § 45 Abs. 2 SGB V für die beantragten Arbeitstage.
     *
     * @param nettoJeTag        ausgefallenes Nettoarbeitsentgelt je Arbeitstag
     * @param prozent           Prozent des Nettoarbeitsentgelts (Fachwerte), mit beitragspflichtiger Einmalzahlung in den letzten zwölf Monaten höher
     * @param hoechstbetragTag  Höchstbetrag je Tag aus der Beitragsbemessungsgrenze der Jahrestabelle
     * @param gedeckelt         true, wenn der Höchstbetrag greift
     */
    public record Kinderkrankengeld(long tage, double nettoJeTag, int prozent, double hoechstbetragTag, double tagessatz, boolean gedeckelt, double betrag) {
    }

    public static Kinderkrankengeld kinderkrankengeld(double nettoAusfall, long tage, boolean einmalzahlung, java.time.LocalDate stichtag) {
        double nettoJeTag = r2(nettoAusfall / Math.max(1, tage));
        int prozent = einmalzahlung ? KINDERKRANKENGELD_PROZENT_EINMALZAHLUNG : KINDERKRANKENGELD_PROZENT;
        double hoechst = de.vitaplus.regelwerk.Grenzwerte.fuer(stichtag).kinderkrankengeldHoechstbetragTag();
        double ungedeckelt = r2(nettoJeTag * prozent / 100);
        double tagessatz = Math.min(ungedeckelt, hoechst);
        return new Kinderkrankengeld(tage, nettoJeTag, prozent, hoechst, tagessatz, ungedeckelt > hoechst, r2(tagessatz * tage));
    }

    public static int festzuschussProzent(double bonusheftJahre, boolean haertefall) {
        if (haertefall) return 100;
        if (bonusheftJahre >= 10) return 75;
        if (bonusheftJahre >= 5) return 70;
        return 60;
    }

    public record Belastungsgrenze(double grundlage, double prozent, double grenze, double freibetraege) {
    }

    public static Belastungsgrenze belastungsgrenze(double brutto, double angehoerige, double kinder, boolean chronisch) {
        double abzug = 0;
        if (angehoerige >= 1) abzug += FREIBETRAG_ERSTER_ANGEHOERIGER + (angehoerige - 1) * FREIBETRAG_WEITERE_ANGEHOERIGE;
        abzug += kinder * FREIBETRAG_KIND;
        double grundlage = Math.max(brutto - abzug, MINDESTBEMESSUNG_JAHR);
        double prozent = chronisch ? BELASTUNGSGRENZE_CHRONIKER_PROZENT : BELASTUNGSGRENZE_PROZENT;
        return new Belastungsgrenze(r2(grundlage), prozent, r2(grundlage * prozent / 100), abzug);
    }
}
