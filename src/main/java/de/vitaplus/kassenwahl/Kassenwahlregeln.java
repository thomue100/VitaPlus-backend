package de.vitaplus.kassenwahl;

import static de.vitaplus.regelwerk.Kassenwahlfristen.*;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.Kalender;
import de.vitaplus.regelwerk.Grenzwerte;
import de.vitaplus.regelwerk.Kassenwahlfristen.Zusatzbeitrag;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Krankenkassenwahl (§§ 173–175 SGB V): Mitgliedsbescheinigung, Beitritt bzw. Wechsel zur VitaPlus und Kündigung bzw.
 * Wechsel weg von der VitaPlus. Rein rechnerisch – alles aus Konto und Datenbank kommt über den {@link Kontext}. Gleichlautend
 * in {@code core/backend/kassenwahlregeln.ts} der Simulation.
 */
public final class Kassenwahlregeln {

    private Kassenwahlregeln() {
    }

    /** Status, mit denen eine eigene Mitgliedschaft in der gesetzlichen Krankenversicherung besteht */
    public static final List<String> MITGLIED_GKV = List.of("PFLICHT_ARBEITGEBER", "FREIWILLIG", "ALG", "BUERGERGELD", "RENTNER", "STUDENT", "SELBSTSTAENDIG");
    /** Künftige Status ohne Versicherungspflicht (Beitritt nach § 9) */
    public static final List<String> FREIWILLIG_KUENFTIG = List.of("FREIWILLIG", "SELBSTSTAENDIG");

    public enum Einstufung { MOEGLICH, SPAETER, PRUEFUNG, NICHT_MOEGLICH }

    /** Wie der Wechsel zustande kommt */
    public enum Art {
        /** Wahl im Kündigungsverfahren mit Bindungsfrist */
        ORDENTLICH,
        /** Sonderkündigungsrecht wegen des Zusatzbeitrags */
        SONDERKUENDIGUNG,
        /** sofortiges Wahlrecht, weil die bisherige Mitgliedschaft kraft Gesetzes endet */
        SOFORT,
        /** Kündigung ohne neue gesetzliche Mitgliedschaft: wirksam nur mit Nachweis */
        OHNE_NEUE_MITGLIEDSCHAFT,
        /** Kündigungsverfahren ohne Bindungsfrist (Wahlfrist versäumt, keine aktive Wahl vorher) */
        ORDENTLICH_OHNE_BINDUNG,
        BESCHEINIGUNG
    }

    public record Grund(Einstufung art, String text, String feld) {
    }

    /**
     * @param heute            aktuelles Datum (Zeitraffer)
     * @param bundesland       für das Fristende nach § 26 Abs. 3 SGB X
     * @param geburtsdatum     des Mitglieds (Kündigung, Bescheinigung); beim Beitritt aus den Angaben
     * @param versicherungsart PFLICHT, FREIWILLIG, KVDR, STUDENT, FAMILIENVERSICHERT …
     * @param freiwillig       freiwilliges Mitglied (auch versicherungsfreie Beschäftigte und Selbstständige)
     * @param mitgliedSeit     Beginn der Mitgliedschaft bei der abzuwählenden Kasse (bzw. der letzten Wahl)
     * @param mitgliedBis      bereits feststehendes Ende der Mitgliedschaft, sonst null
     * @param zusatzbeitraege  Verlauf des Zusatzbeitrags der abzuwählenden Kasse
     */
    public record Kontext(LocalDate heute, String bundesland, LocalDate geburtsdatum, String versicherungsart, boolean freiwillig,
                          LocalDate mitgliedSeit, LocalDate mitgliedBis, List<Zusatzbeitrag> zusatzbeitraege) {

        boolean familienversichert() {
            return "FAMILIENVERSICHERT".equals(versicherungsart);
        }
    }

    /**
     * @param eingang             Eingang der Wahl- bzw. Kündigungserklärung (Beginn der Kündigungsfrist)
     * @param kuendigungstermin   Ablauf des übernächsten Kalendermonats nach dem Eingang
     * @param bindungsfristEnde   letzter Tag der Bindungsfrist, wenn sie den Termin bestimmt hat
     * @param endeBisher          letzter Tag der bisherigen Mitgliedschaft
     * @param beginnNeu           erster Tag der neuen Mitgliedschaft bzw. Absicherung
     * @param nachweisBis         Frist für den Nachweis der anderweitigen Absicherung
     * @param rueckmeldungBis     Frist der bisherigen Kasse für ihre Bestätigung
     * @param sonderkuendigungBis Ende des Sonderkündigungsfensters (offen oder genutzt)
     * @param meldung             Wechsel läuft über das elektronische Meldeverfahren zwischen den Kassen
     */
    public record Ergebnis(Einstufung einstufung, Art art, List<Grund> gruende, List<String> hinweise, String ergebnisText, LocalDate eingang,
                           LocalDate kuendigungstermin, LocalDate bindungsfristEnde, LocalDate endeBisher, LocalDate beginnNeu,
                           LocalDate nachweisBis, LocalDate rueckmeldungBis, LocalDate sonderkuendigungBis, boolean meldung, List<String> nachweise) {

        /**
         * Vorprüfung in Klartext für die Zusammenfassung eines Formulars: Ergebnis, Gründe zur persönlichen Prüfung, Hinweise
         * und einzureichende Nachweise. Bei „nicht möglich“ nur das Ergebnis (das Formular meldet den Grund am Feld).
         */
        public List<String> klartext() {
            List<String> l = new java.util.ArrayList<>();
            if (ergebnisText != null && !ergebnisText.isEmpty()) l.add(ergebnisText);
            if (einstufung == Einstufung.NICHT_MOEGLICH) return l;
            for (Grund g : gruende) if (g.art() == Einstufung.PRUEFUNG && !l.contains(g.text())) l.add(g.text());
            for (String h : hinweise) if (!l.contains(h)) l.add(h);
            if (!nachweise.isEmpty()) {
                l.add("Bitte reichen Sie ein: " + String.join(", ", nachweise) + (nachweisBis == null ? "." : " – spätestens bis " + d(nachweisBis) + "."));
            }
            return l;
        }

        /** Erster Grund, der den Antrag ausschließt */
        public java.util.Optional<Grund> ausschluss() {
            return gruende.stream().filter(g -> g.art() == Einstufung.NICHT_MOEGLICH).findFirst();
        }

        public ObjectNode alsJson(JsonMapper json) {
            ObjectNode o = json.createObjectNode();
            o.put("einstufung", einstufung.name());
            o.put("art", art == null ? null : art.name());
            ArrayNode g = o.putArray("gruende");
            for (Grund x : gruende) g.addObject().put("art", x.art().name()).put("text", x.text()).put("feld", x.feld());
            ArrayNode h = o.putArray("hinweise");
            hinweise.forEach(h::add);
            o.put("ergebnisText", ergebnisText);
            datum(o, "eingang", eingang);
            datum(o, "kuendigungstermin", kuendigungstermin);
            datum(o, "bindungsfristEnde", bindungsfristEnde);
            datum(o, "endeBisher", endeBisher);
            datum(o, "beginnNeu", beginnNeu);
            datum(o, "nachweisBis", nachweisBis);
            datum(o, "rueckmeldungBis", rueckmeldungBis);
            datum(o, "sonderkuendigungBis", sonderkuendigungBis);
            o.put("meldung", meldung);
            ArrayNode n = o.putArray("nachweise");
            nachweise.forEach(n::add);
            return o;
        }

        private static void datum(ObjectNode o, String feld, LocalDate d) {
            o.put(feld, d == null ? null : d.toString());
        }
    }

    /**
     * Fenster des Sonderkündigungsrechts für eine Erhöhung.
     *
     * @param ab                 Stichtag des erhöhten bzw. erstmals erhobenen Zusatzbeitrags
     * @param satzAlt            bisheriger Satz
     * @param satzNeu            neuer Satz
     * @param beginn             Bekanntgabe – ab hier kann gekündigt werden
     * @param ende               Ablauf des Monats, für den erstmals erhöht wird (verschoben nach § 26 Abs. 3 SGB X)
     * @param kuendigungsmonat   Tag, nach dem sich die Kündigungsfrist richtet (Verschiebung ändert den Termin nicht)
     */
    public record Fenster(LocalDate ab, double satzAlt, double satzNeu, LocalDate beginn, LocalDate ende, LocalDate kuendigungsmonat) {
    }

    // ---------------------------------------------------------------- Hilfen

    private static String text(JsonNode p, String feld) {
        JsonNode n = p.path(feld);
        return n.isMissingNode() || n.isNull() ? "" : n.asString("").strip();
    }

    private static boolean ja(JsonNode p, String feld) {
        JsonNode n = p.path(feld);
        return n.isBoolean() ? n.booleanValue() : "JA".equals(n.asString(""));
    }

    private static double betrag(JsonNode p, String feld) {
        double d = p.path(feld).asDouble(0);
        return Double.isNaN(d) || d < 0 ? 0 : d;
    }

    private static LocalDate datum(JsonNode p, String feld) {
        String s = text(p, feld);
        if (!s.matches("\\d{4}-\\d{2}-\\d{2}.*")) return null;
        return LocalDate.parse(s.substring(0, 10));
    }

    private static String d(LocalDate x) {
        return Datum.format(x);
    }

    private static String prozent(double satz) {
        return (JsWerte.deutschFormat(satz, 2, 2) + " %").replace(",00 %", " %");
    }

    static LocalDate monatsende(LocalDate x) {
        return x.withDayOfMonth(x.lengthOfMonth());
    }

    private static LocalDate spaeter(LocalDate a, LocalDate b) {
        return a.isAfter(b) ? a : b;
    }

    private static int alterAm(LocalDate geburt, LocalDate stichtag) {
        return geburt == null ? 99 : Datum.alterAm(geburt.toString(), stichtag);
    }

    /** Letzter Tag der Bindungsfrist: zwölf zusammenhängende Monate ab Beginn der Mitgliedschaft */
    public static LocalDate bindungsfristEnde(LocalDate mitgliedSeit) {
        return mitgliedSeit.plusMonths(BINDUNG_MONATE).minusDays(1);
    }

    /** Ablauf des übernächsten Kalendermonats nach dem Monat der Erklärung */
    public static LocalDate kuendigungstermin(LocalDate erklaerung) {
        return monatsende(erklaerung.withDayOfMonth(1).plusMonths(KUENDIGUNG_MONATE));
    }

    // ---------------------------------------------------------------- Sonderkündigungsrecht

    /** Alle Fenster: erstmalige Erhebung (Satz > 0 nach 0) oder Erhöhung gegenüber dem vorherigen Satz */
    public static List<Fenster> fenster(Kontext k) {
        List<Fenster> l = new ArrayList<>();
        double vorher = 0;
        for (Zusatzbeitrag z : k.zusatzbeitraege()) {
            if (z.satz() > vorher) {
                LocalDate beginn = z.bekanntgabe() == null ? z.ab().minusMonths(1) : z.bekanntgabe();
                LocalDate monatsende = monatsende(z.ab());
                l.add(new Fenster(z.ab(), vorher, z.satz(), beginn, Kalender.fristende(monatsende, k.bundesland()), monatsende));
            }
            vorher = z.satz();
        }
        return l;
    }

    /**
     * Fenster, in das der Eingang fällt. Wer erst nach der Erhöhung (bzw. nach ihrer späteren Bekanntgabe) Mitglied wurde,
     * hat kein Sonderkündigungsrecht.
     */
    public static Fenster sonderkuendigung(Kontext k, LocalDate seit, LocalDate eingang) {
        Fenster treffer = null;
        for (Fenster f : fenster(k)) {
            LocalDate stichtag = spaeter(f.ab(), f.beginn());
            boolean berechtigt = seit == null || !seit.isAfter(stichtag);
            if (berechtigt && !eingang.isBefore(f.beginn()) && !eingang.isAfter(f.ende())) treffer = f;
        }
        if (treffer == null) return null;
        LocalDate monat = eingang.isAfter(treffer.kuendigungsmonat()) ? treffer.kuendigungsmonat() : eingang;
        return new Fenster(treffer.ab(), treffer.satzAlt(), treffer.satzNeu(), treffer.beginn(), treffer.ende(), monat);
    }

    /** Zuletzt abgelaufenes Fenster (für den Hinweis „knapp abgelaufen“) */
    static Fenster abgelaufen(Kontext k, LocalDate seit, LocalDate eingang) {
        Fenster letztes = null;
        for (Fenster f : fenster(k)) {
            boolean berechtigt = seit == null || !seit.isAfter(spaeter(f.ab(), f.beginn()));
            if (berechtigt && eingang.isAfter(f.ende())) letztes = f;
        }
        return letztes;
    }

    // ---------------------------------------------------------------- gemeinsamer Ablauf

    /** Sammelt Gründe, Hinweise und Termine und bildet daraus das Ergebnis */
    private static final class Pruefung {
        final List<Grund> gruende = new ArrayList<>();
        final List<String> hinweise = new ArrayList<>();
        final Set<String> nachweise = new LinkedHashSet<>();
        Art art;
        LocalDate eingang, kuendigungstermin, bindungsfristEnde, endeBisher, beginnNeu, nachweisBis, rueckmeldungBis, sonderkuendigungBis;
        boolean meldung, spaeter;
        String text;

        void nicht(String t, String feld) {
            gruende.add(new Grund(Einstufung.NICHT_MOEGLICH, t, feld));
        }

        void pruefung(String t, String feld) {
            gruende.add(new Grund(Einstufung.PRUEFUNG, t, feld));
        }

        Ergebnis ergebnis() {
            Einstufung e = gruende.stream().anyMatch(g -> g.art() == Einstufung.NICHT_MOEGLICH) ? Einstufung.NICHT_MOEGLICH
                    : gruende.stream().anyMatch(g -> g.art() == Einstufung.PRUEFUNG) ? Einstufung.PRUEFUNG
                    : spaeter ? Einstufung.SPAETER : Einstufung.MOEGLICH;
            String t = e == Einstufung.NICHT_MOEGLICH
                    ? "Nicht möglich: " + gruende.stream().filter(g -> g.art() == Einstufung.NICHT_MOEGLICH).findFirst().orElseThrow().text()
                    : e == Einstufung.PRUEFUNG ? text + " Einzelheiten prüfen wir persönlich." : text;
            return new Ergebnis(e, art, List.copyOf(gruende), List.copyOf(hinweise), t, eingang, kuendigungstermin, bindungsfristEnde, endeBisher,
                    beginnNeu, nachweisBis, rueckmeldungBis, sonderkuendigungBis, meldung, List.copyOf(nachweise));
        }
    }

    /**
     * Wechsel im Kündigungsverfahren: frühestens zum Kündigungstermin, bei laufender Bindungsfrist zum Ende des Monats, in
     * dem sie abläuft; mit offenem Sonderkündigungsfenster ohne Bindungsfrist.
     */
    private static void kuendigungsverfahren(Pruefung r, Kontext k, LocalDate seit, boolean mitBindung, boolean sonder, JsonNode a, String neueKasseFeld) {
        r.kuendigungstermin = kuendigungstermin(r.eingang);
        LocalDate ende = r.kuendigungstermin;
        Fenster f = seit == null ? null : sonderkuendigung(k, seit, r.eingang);
        if (sonder) {
            if (f == null) {
                Fenster alt = abgelaufen(k, seit, r.eingang);
                r.nicht(alt == null ? "Ein Sonderkündigungsrecht besteht nicht: Der Zusatzbeitrag wurde nicht erstmals erhoben oder erhöht."
                        : "Das Sonderkündigungsrecht wegen der Erhöhung zum " + d(alt.ab()) + " bestand nur bis " + d(alt.ende()) + ".", "grund");
            } else {
                r.art = Art.SONDERKUENDIGUNG;
                r.sonderkuendigungBis = f.ende();
                r.kuendigungstermin = kuendigungstermin(f.kuendigungsmonat());
                ende = r.kuendigungstermin;
                r.hinweise.add("Bis zum Ende der Mitgliedschaft gilt der Zusatzbeitrag von " + prozent(f.satzNeu()) + ".");
            }
        } else {
            r.art = mitBindung ? Art.ORDENTLICH : Art.ORDENTLICH_OHNE_BINDUNG;
            if (mitBindung && seit != null) {
                LocalDate bindung = bindungsfristEnde(seit);
                if (bindung.isAfter(ende)) {
                    r.bindungsfristEnde = bindung;
                    ende = monatsende(bindung);
                }
            }
        }
        // Wunschtermin: immer zum Monatsersten; früher als möglich wird zum nächstmöglichen Termin umgedeutet
        LocalDate wunsch = datum(a, "wunschBeginn");
        LocalDate moeglich = ende.plusDays(1);
        if (wunsch != null) {
            if (wunsch.getDayOfMonth() != 1) {
                wunsch = wunsch.withDayOfMonth(1).plusMonths(1);
                r.hinweise.add("Ein Wechsel ist nur zum Monatsersten möglich – gewünscht ist damit der " + d(wunsch) + ".");
            }
            if (wunsch.isAfter(k.heute().plusMonths(VORAUS_MONATE))) {
                r.nicht("Der Wechsel kann höchstens " + VORAUS_MONATE + " Monate im Voraus beantragt werden.", "wunschBeginn");
            }
            if (wunsch.isBefore(moeglich)) {
                r.spaeter = true;
                r.hinweise.add("Zum gewünschten " + d(wunsch) + " ist der Wechsel nicht möglich, frühestens zum " + d(moeglich) + ".");
            } else {
                ende = wunsch.minusDays(1);
            }
        }
        if (r.bindungsfristEnde != null && r.bindungsfristEnde.isAfter(ende)) r.bindungsfristEnde = null;
        if (r.bindungsfristEnde != null) r.spaeter = true;
        r.endeBisher = ende;
        r.beginnNeu = ende.plusDays(1);
        r.meldung = true;
        r.rueckmeldungBis = r.eingang.plusDays(RUECKMELDUNG_TAGE);
        if (r.art == Art.SONDERKUENDIGUNG) {
            r.text = "Wechsel mit Sonderkündigungsrecht zum " + d(r.beginnNeu) + " möglich (Kündigung bis " + d(r.sonderkuendigungBis) + ").";
        } else if (r.bindungsfristEnde != null) {
            r.text = "Wechsel erst zum " + d(r.beginnNeu) + " möglich (Bindungsfrist bis " + d(r.bindungsfristEnde) + ").";
            if (f != null) {
                LocalDate mitSonder = kuendigungstermin(f.kuendigungsmonat()).plusDays(1);
                r.hinweise.add("Mit dem Sonderkündigungsrecht wegen der Erhöhung des Zusatzbeitrags wäre der Wechsel schon zum " + d(mitSonder)
                        + " möglich – nur mit Sonderkündigungsrecht bis " + d(f.ende()) + ".");
            } else {
                Fenster alt = seit == null ? null : abgelaufen(k, seit, r.eingang);
                if (alt != null && !alt.ende().isBefore(r.eingang.minusMonths(SONDER_HINWEIS_MONATE))) {
                    r.hinweise.add("Das Sonderkündigungsrecht wegen der Erhöhung des Zusatzbeitrags zum " + d(alt.ab()) + " bestand nur bis " + d(alt.ende()) + ".");
                }
            }
        } else {
            r.text = r.spaeter ? "Wechsel erst zum " + d(r.beginnNeu) + " möglich (Kündigungsfrist bis " + d(r.kuendigungstermin) + ")."
                    : "Wechsel zum " + d(r.beginnNeu) + " möglich.";
        }
        if (text(a, neueKasseFeld).isEmpty()) r.nicht("Bitte geben Sie die Krankenkasse an.", neueKasseFeld);
    }

    // ---------------------------------------------------------------- (C) Kündigung bzw. Wechsel weg

    /** Kündigung oder Wechsel eines Mitglieds weg von der VitaPlus */
    public static Ergebnis kuendigung(JsonNode a, Kontext k) {
        Pruefung r = new Pruefung();
        String grund = text(a, "grund");
        LocalDate erklaerung = datum(a, "wahlerklaerungAm");
        r.eingang = erklaerung == null || !List.of("GKV_WECHSEL", "SONDERKUENDIGUNG", "BESCHAEFTIGUNG").contains(grund) ? k.heute() : erklaerung;
        if (erklaerung != null && erklaerung.isAfter(k.heute())) {
            r.nicht("Die Wahlerklärung bei der neuen Kasse kann nicht in der Zukunft liegen.", "wahlerklaerungAm");
            r.eingang = k.heute();
        }
        if (k.familienversichert()) {
            r.nicht("Sie sind familienversichert und haben keine eigene Mitgliedschaft. Ihre Krankenkasse richtet sich nach dem Mitglied, über das Sie versichert sind.", "grund");
        } else if (k.mitgliedBis() != null) {
            r.nicht("Ihre Mitgliedschaft endet bereits am " + d(k.mitgliedBis()) + ".", "grund");
        }
        if (alterAm(k.geburtsdatum(), k.heute()) < WAHLRECHT_AB_JAHRE) {
            r.nicht("Das Wahlrecht besteht ab dem " + WAHLRECHT_AB_JAHRE + ". Geburtstag.", "grund");
        }
        switch (grund) {
            case "GKV_WECHSEL" -> kuendigungsverfahren(r, k, k.mitgliedSeit(), true, false, a, "neueKasse");
            case "SONDERKUENDIGUNG" -> kuendigungsverfahren(r, k, k.mitgliedSeit(), false, true, a, "neueKasse");
            case "BESCHAEFTIGUNG" -> sofort(r, k, a);
            case "FAMILIENVERSICHERUNG", "PKV", "AUSLAND" -> ohneNeueMitgliedschaft(r, k, grund);
            default -> {
                r.nicht("Bitte wählen Sie einen Grund.", "grund");
                r.text = "";
            }
        }
        return r.ergebnis();
    }

    /** Beginn einer versicherungspflichtigen Beschäftigung bzw. Eintritt der Versicherungspflicht: sofortiges Wahlrecht */
    private static void sofort(Pruefung r, Kontext k, JsonNode a) {
        LocalDate ereignis = datum(a, "ereignisAm");
        if (ereignis == null) {
            r.nicht("Bitte geben Sie an, wann die neue Beschäftigung bzw. Versicherungspflicht beginnt.", "ereignisAm");
            r.eingang = k.heute();
            kuendigungsverfahren(r, k, k.mitgliedSeit(), true, false, a, "neueKasse");
            return;
        }
        if (!ja(a, "bisherigeEndet") || ja(a, "mehrfachbeschaeftigung")) {
            r.hinweise.add(ja(a, "mehrfachbeschaeftigung")
                    ? "Bei einer weiteren Beschäftigung neben der bisherigen besteht kein sofortiges Wahlrecht."
                    : "Ein sofortiges Wahlrecht besteht nur, wenn die bisherige Mitgliedschaft kraft Gesetzes endet (z. B. Ende der bisherigen Beschäftigung).");
            kuendigungsverfahren(r, k, k.mitgliedSeit(), true, false, a, "neueKasse");
            return;
        }
        LocalDate frist = Kalender.fristende(ereignis.plusDays(WAHL_PFLICHT_TAGE), k.bundesland());
        if (r.eingang.isAfter(frist)) {
            r.hinweise.add("Die Frist für das sofortige Wahlrecht endete am " + d(frist) + ". Ein Wechsel ist im Kündigungsverfahren ohne Bindungsfrist möglich.");
            kuendigungsverfahren(r, k, null, false, false, a, "neueKasse");
            return;
        }
        r.art = Art.SOFORT;
        r.endeBisher = ereignis.minusDays(1);
        r.beginnNeu = ereignis;
        r.meldung = true;
        r.rueckmeldungBis = r.eingang.plusDays(RUECKMELDUNG_TAGE);
        LocalDate wunsch = datum(a, "wunschBeginn");
        if (wunsch != null && !wunsch.equals(ereignis)) r.hinweise.add("Die neue Mitgliedschaft beginnt kraft Gesetzes mit der Versicherungspflicht am " + d(ereignis) + ".");
        r.hinweise.add("Teilen Sie Ihrem Arbeitgeber die neue Krankenkasse bis " + d(frist) + " mit.");
        r.text = "Wechsel zum " + d(r.beginnNeu) + " möglich (sofortiges Wahlrecht ohne Bindungsfrist).";
        if (text(a, "neueKasse").isEmpty()) r.nicht("Bitte geben Sie die Krankenkasse an.", "neueKasse");
    }

    /** Kündigung, weil keine neue gesetzliche Mitgliedschaft begründet werden soll: keine Bindungsfrist, wirksam nur mit Nachweis */
    private static void ohneNeueMitgliedschaft(Pruefung r, Kontext k, String grund) {
        r.art = Art.OHNE_NEUE_MITGLIEDSCHAFT;
        r.kuendigungstermin = kuendigungstermin(r.eingang);
        r.endeBisher = r.kuendigungstermin;
        r.beginnNeu = r.endeBisher.plusDays(1);
        r.nachweisBis = r.endeBisher;
        r.rueckmeldungBis = r.eingang.plusDays(RUECKMELDUNG_TAGE);
        switch (grund) {
            case "FAMILIENVERSICHERUNG" -> {
                if (!k.freiwillig()) r.nicht("Als versicherungspflichtiges Mitglied können Sie nicht familienversichert werden (§ 10 Abs. 1 S. 1 Nr. 2 SGB V).", "grund");
                r.nachweise.add("Bestätigung der Familienversicherung");
            }
            case "PKV" -> {
                if (!k.freiwillig()) r.nicht("Sie sind versicherungspflichtig. Ein Wechsel in die private Krankenversicherung ist nicht möglich.", "grund");
                r.nachweise.add("Versicherungsbescheinigung der privaten Krankenversicherung");
            }
            default -> {
                if (!k.freiwillig()) r.pruefung("Ob Ihre Versicherungspflicht mit dem Wegzug endet (z. B. bei einer Entsendung), klären wir mit Ihnen.", "grund");
                r.nachweise.add("Nachweis über den Wegzug und die Absicherung im Krankheitsfall");
            }
        }
        r.hinweise.add("Wir bestätigen die Kündigung spätestens bis " + d(r.rueckmeldungBis) + ".");
        r.hinweise.add("Die Kündigung wird nur wirksam, wenn Sie uns bis " + d(r.nachweisBis) + " die anderweitige Absicherung nachweisen. Sonst bleibt die Mitgliedschaft bestehen.");
        r.text = "Kündigung zum " + d(r.endeBisher) + " möglich – wirksam nur mit Nachweis bis " + d(r.nachweisBis) + ".";
    }

    // ---------------------------------------------------------------- (B) Beitritt bzw. Wechsel zur VitaPlus

    /** Beitritt bzw. Wechsel zur VitaPlus; der Kontext beschreibt die bisherige Kasse (Zusatzbeitrag) und heute */
    public static Ergebnis beitritt(JsonNode a, Kontext k) {
        Pruefung r = new Pruefung();
        r.eingang = k.heute();
        String bisher = text(a, "statusBisher"), wechselart = text(a, "wechselart");
        LocalDate geburt = datum(a, "geburtsdatum");
        if (geburt == null) r.nicht("Bitte geben Sie Ihr Geburtsdatum an.", "geburtsdatum");
        else if (alterAm(geburt, k.heute()) < WAHLRECHT_AB_JAHRE) r.nicht("Das Wahlrecht besteht ab dem " + WAHLRECHT_AB_JAHRE + ". Geburtstag.", "geburtsdatum");
        if (bisher.isEmpty()) r.nicht("Bitte geben Sie an, wie Sie bisher versichert sind.", "statusBisher");
        if ("KASSENWECHSEL".equals(wechselart)) {
            if ("FAMILIENVERSICHERT".equals(bisher)) {
                r.nicht("Familienversicherte haben kein eigenes Wahlrecht; die Kasse richtet sich nach dem Mitglied (§ 173 Abs. 6 SGB V). Werden Sie selbst versicherungspflichtig, wählen Sie „Neue Versicherung“.", "wechselart");
            } else if (List.of("PRIVAT", "KEINE").contains(bisher)) {
                r.nicht("Ohne bisherige gesetzliche Mitgliedschaft ist ein Beitritt nur mit Beginn einer Versicherungspflicht oder -berechtigung möglich.", "wechselart");
            }
            LocalDate seit = datum(a, "bisherigeKasseSeit");
            if (MITGLIED_GKV.contains(bisher) && seit == null) r.nicht("Bitte geben Sie an, seit wann Sie bei Ihrer bisherigen Kasse versichert sind.", "bisherigeKasseSeit");
            kuendigungsverfahren(r, k, seit, true, false, a, "bisherigeKasse");
            if (seit != null && sonderkuendigung(k, seit, r.eingang) != null && r.bindungsfristEnde != null) {
                // Bei Erhöhung durch die bisherige Kasse: sofort mit Sonderkündigungsrecht statt erst nach der Bindungsfrist
                Pruefung s = new Pruefung();
                s.eingang = r.eingang;
                kuendigungsverfahren(s, k, seit, false, true, a, "bisherigeKasse");
                s.gruende.addAll(r.gruende.stream().filter(g -> !g.feld().equals("bisherigeKasse")).toList());
                return s.ergebnis();
            }
            return r.ergebnis();
        }
        if (!"NEUER_STATUS".equals(wechselart)) {
            r.nicht("Bitte wählen Sie, ob Sie die Kasse wechseln oder neu versichert werden.", "wechselart");
            r.text = "";
            return r.ergebnis();
        }
        neuerStatus(r, k, a, bisher, geburt);
        return r.ergebnis();
    }

    /** Eintritt einer Versicherungspflicht oder -berechtigung: sofortiges Wahlrecht, Beginn kraft Gesetzes */
    private static void neuerStatus(Pruefung r, Kontext k, JsonNode a, String bisher, LocalDate geburt) {
        String kuenftig = text(a, "statusKuenftig");
        LocalDate ereignis = datum(a, "ereignisAm");
        if (kuenftig.isEmpty()) r.nicht("Bitte geben Sie an, wie Sie künftig versichert sein werden.", "statusKuenftig");
        if (ereignis == null) {
            r.nicht("Bitte geben Sie an, ab wann die neue Versicherung beginnt.", "ereignisAm");
            r.text = "";
            return;
        }
        Grenzwerte.Jahreswerte gw = Grenzwerte.fuer(ereignis);
        boolean ueberJaeg = "BESCHAEFTIGT".equals(kuenftig) && betrag(a, "bruttoMonat") * 12 > gw.jahresarbeitsentgeltgrenze();
        boolean freiwillig = FREIWILLIG_KUENFTIG.contains(kuenftig) || ueberJaeg;
        int alter = alterAm(geburt, ereignis);
        boolean gkvBisher = MITGLIED_GKV.contains(bisher) || "FAMILIENVERSICHERT".equals(bisher);
        if (ueberJaeg) r.hinweise.add("Mit einem Entgelt über der Jahresarbeitsentgeltgrenze (" + gw.jahr()
                + ": " + JsWerte.deutschFormat(gw.jahresarbeitsentgeltgrenze(), 0, 0) + " €" + ") sind Sie versicherungsfrei und können freiwillig Mitglied werden.");

        // Zugang zur gesetzlichen Krankenversicherung
        if (freiwillig) {
            if (!gkvBisher) {
                r.nicht("Eine freiwillige Versicherung setzt eine Vorversicherungszeit in der gesetzlichen Krankenversicherung voraus (§ 9 Abs. 1 S. 1 Nr. 1 SGB V).", "statusBisher");
            } else if (!ja(a, "vorversicherung12") && !ja(a, "vorversicherung24")) {
                r.nicht("Die Vorversicherungszeit ist nicht erfüllt: " + VORVERSICHERUNG_UNMITTELBAR_MONATE + " Monate unmittelbar vorher oder "
                        + VORVERSICHERUNG_FUENF_JAHRE_MONATE + " Monate in den letzten fünf Jahren.", "vorversicherung12");
            }
        } else if ("PRIVAT".equals(bisher) && alter >= PRIVAT_ALTERSGRENZE && !ja(a, "gkvLetzteFuenfJahre")) {
            r.nicht("Wer ab " + PRIVAT_ALTERSGRENZE + " Jahren bisher privat versichert war und in den letzten fünf Jahren nicht gesetzlich versichert war, bleibt versicherungsfrei (§ 6 Abs. 3a SGB V).", "gkvLetzteFuenfJahre");
        }
        if ("STUDENT".equals(kuenftig) && alter >= STUDENT_ALTERSGRENZE) {
            r.pruefung("Als Student sind Sie nach dem " + STUDENT_ALTERSGRENZE + ". Geburtstag nur in Ausnahmefällen versicherungspflichtig.", "geburtsdatum");
        }
        if ("RENTNER".equals(kuenftig) && !gkvBisher) {
            r.pruefung("Ob die Vorversicherungszeit für die Krankenversicherung der Rentner erfüllt ist, prüfen wir anhand Ihres Versicherungsverlaufs.", "statusBisher");
        }

        // Frist für die Wahl
        LocalDate frist = freiwillig ? Kalender.fristende(ereignis.plusMonths(BEITRITT_MONATE), k.bundesland())
                : Kalender.fristende(ereignis.plusDays(WAHL_PFLICHT_TAGE), k.bundesland());
        if (r.eingang.isAfter(frist)) {
            if (freiwillig) {
                r.nicht("Der Beitritt ist nur innerhalb von " + BEITRITT_MONATE + " Monaten möglich; die Frist endete am " + d(frist) + " (§ 9 Abs. 2 SGB V).", "ereignisAm");
                r.text = "";
                return;
            }
            r.hinweise.add("Die Frist für die Wahl endete am " + d(frist) + ". Ihr Arbeitgeber bzw. die Meldestelle hat Sie bei der bisherigen bzw. einer gewählten Kasse angemeldet; ein Wechsel ist im Kündigungsverfahren ohne Bindungsfrist möglich.");
            kuendigungsverfahren(r, k, null, false, false, a, "bisherigeKasse");
            return;
        }
        r.art = Art.SOFORT;
        r.beginnNeu = ereignis;
        r.endeBisher = gkvBisher ? ereignis.minusDays(1) : null;
        r.meldung = gkvBisher;
        if (gkvBisher) {
            r.rueckmeldungBis = r.eingang.plusDays(RUECKMELDUNG_TAGE);
            if (text(a, "bisherigeKasse").isEmpty()) r.nicht("Bitte geben Sie Ihre bisherige Krankenkasse an.", "bisherigeKasse");
        }
        LocalDate wunsch = datum(a, "wunschBeginn");
        if (wunsch != null && !wunsch.equals(ereignis)) r.hinweise.add("Die Mitgliedschaft beginnt kraft Gesetzes am " + d(ereignis) + " – lückenlos an die bisherige Versicherung.");
        if (!freiwillig) r.hinweise.add("Teilen Sie Ihrem Arbeitgeber bzw. der Meldestelle die VitaPlus bis " + d(frist) + " mit.");

        switch (kuenftig) {
            case "BESCHAEFTIGT" -> r.nachweise.add("Bescheinigung des Arbeitgebers über den Beginn der Beschäftigung");
            case "RENTNER" -> r.nachweise.add("Rentenbescheid oder Rentenantrag");
            case "STUDENT" -> r.nachweise.add("Immatrikulationsbescheinigung");
            case "ALG" -> r.nachweise.add("Bewilligungsbescheid der Agentur für Arbeit");
            case "BUERGERGELD" -> r.nachweise.add("Bewilligungsbescheid des Jobcenters");
            case "SELBSTSTAENDIG" -> r.nachweise.add("Gewerbeanmeldung oder Nachweis der selbstständigen Tätigkeit");
            default -> {
            }
        }
        if (freiwillig && gkvBisher) r.nachweise.add("Vorversicherungsnachweis der bisherigen Krankenkasse");
        if ("PRIVAT".equals(bisher) && !freiwillig) r.nachweise.add("Bescheinigung über das Ende der privaten Krankenversicherung");
        r.text = (freiwillig ? "Freiwillige Mitgliedschaft" : "Mitgliedschaft") + " ab " + d(ereignis) + " möglich"
                + (gkvBisher ? " (sofortiges Wahlrecht, nahtlos an die bisherige Versicherung)." : ".");
    }

    // ---------------------------------------------------------------- (A) Mitgliedsbescheinigung

    /** Mitgliedsbescheinigung für ein bestehendes Mitglied */
    public static Ergebnis bescheinigung(JsonNode a, Kontext k) {
        Pruefung r = new Pruefung();
        r.art = Art.BESCHEINIGUNG;
        r.eingang = k.heute();
        String zweck = text(a, "zweck");
        if (k.familienversichert()) {
            r.nicht("Sie sind familienversichert und haben keine eigene Mitgliedschaft. Den Nachweis Ihrer Familienversicherung finden Sie unter Dokumente.", "zweck");
        }
        if (zweck.isEmpty()) r.nicht("Bitte wählen Sie, wofür Sie die Bescheinigung benötigen.", "zweck");
        if ("ARBEITGEBER".equals(zweck)) {
            r.hinweise.add("Ihr Arbeitgeber erhält die Mitgliedsbescheinigung elektronisch, sobald er Sie bei uns anmeldet. Eine Bescheinigung auf Papier braucht er nicht.");
        }
        r.beginnNeu = k.mitgliedSeit();
        r.endeBisher = k.mitgliedBis();
        r.text = "Mitglied der VitaPlus seit " + (k.mitgliedSeit() == null ? "–" : d(k.mitgliedSeit()))
                + (k.mitgliedBis() == null ? "." : ", Mitgliedschaft endet am " + d(k.mitgliedBis()) + ".");
        return r.ergebnis();
    }
}
