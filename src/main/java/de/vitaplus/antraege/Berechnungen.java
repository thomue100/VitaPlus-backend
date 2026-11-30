package de.vitaplus.antraege;

import static de.vitaplus.antraege.Fachwerte.*;
import static de.vitaplus.gemeinsam.JsWerte.r2;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import de.vitaplus.antraege.Fachwerte.Erstattungsregel;

/** Beitrags-, Erstattungs- und Zuzahlungsrechnung wie {@code util/berechnungen.ts} und {@code backend/fachlogik.ts}. */
public final class Berechnungen {

    private Berechnungen() {
    }

    /** Anteile der versicherten Person am Monatsbeitrag (ohne Bundesland-Sonderregel). */
    public record Beitrag(double kvAnteilVersicherter, double zusatzAnteilVersicherter, double pvAnteilVersicherter, double summeVersicherter) {
    }

    public static Beitrag beitrag(String beschaeftigung, double bruttoMonat, int kinder, int alter, boolean krankengeldanspruch) {
        double ag = PFLEGE_SATZ / 2;
        double an = PFLEGE_SATZ / 2;
        if (kinder == 0 && alter >= 23) an += PFLEGE_KINDERLOS_ZUSCHLAG;
        if (kinder >= 2) an -= (Math.min(kinder, PFLEGE_ABSCHLAG_MAX_KINDER) - 1) * PFLEGE_ABSCHLAG_PRO_KIND;
        double pvSatz = r2(an);

        if ("MINIJOB".equals(beschaeftigung) || ("ANGESTELLT".equals(beschaeftigung) && bruttoMonat <= MINIJOB_GRENZE)) {
            return new Beitrag(0, 0, 0, 0);
        }
        if ("STUDENT".equals(beschaeftigung)) {
            double kv = STUDENT_BEITRAG_KV;
            double pv = kinder == 0 && alter >= 23 ? r2(STUDENT_BEITRAG_PV * 1.17) : STUDENT_BEITRAG_PV;
            return new Beitrag(kv, 0, pv, r2(kv + pv));
        }
        double grundlage = Math.min(bruttoMonat, BEMESSUNGSGRENZE_MONAT);
        if ("SELBSTSTAENDIG".equals(beschaeftigung)) {
            if (grundlage < MINDESTBEMESSUNG_SELBSTSTAENDIG) grundlage = MINDESTBEMESSUNG_SELBSTSTAENDIG;
            double kvSatz = krankengeldanspruch ? ALLGEMEINER_SATZ : ERMAESSIGTER_SATZ;
            double kv = r2(grundlage * kvSatz / 100);
            double zb = r2(grundlage * ZUSATZBEITRAG / 100);
            double pvB = r2(grundlage * (pvSatz + ag) / 100);
            return new Beitrag(kv, zb, pvB, r2(kv + zb + pvB));
        }
        double kvGesamt = r2(grundlage * ALLGEMEINER_SATZ / 100);
        double zbGesamt = r2(grundlage * ZUSATZBEITRAG / 100);
        double pvAn = "RENTNER".equals(beschaeftigung) ? r2(grundlage * (pvSatz + ag) / 100) : r2(grundlage * pvSatz / 100);
        double kvAn = r2(kvGesamt / 2);
        double zbAn = r2(zbGesamt / 2);
        return new Beitrag(kvAn, zbAn, pvAn, r2(kvAn + zbAn + pvAn));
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
