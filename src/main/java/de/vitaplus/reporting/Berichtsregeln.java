package de.vitaplus.reporting;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import de.vitaplus.benutzer.Benutzer;

/**
 * Regeln des Reportings (VitaSale Modul 9): Standardberichte mit Kennzahlen, Merkmale je Thema, Zeiträume, Zugang je Rolle und die
 * Grenzen zum Schutz von Versicherten und Beschäftigten.
 *
 * <p>Entscheidungen (2026-12-17): Produktivität nur je Team (Teams ab 3 Personen, Werte je Person nie); Vertriebscontrolling sieht
 * alle Berichte, Fachrollen ihre; Berichtsabos legen den Stand in VitaSale ab, die E-Mail enthält keine Zahlen; Zellen mit 1–4 Fällen
 * erscheinen in Aufschlüsselungen und gefilterten Werten als „&lt; 5“, Gesamtsummen bleiben genau; Drill-down endet beim Aggregat.
 */
public final class Berichtsregeln {

    private Berichtsregeln() {
    }

    /** Zellen mit 1 bis {@value #KLEINZAHL} - 1 Fällen werden in Aufschlüsselungen ausgeblendet */
    public static final int KLEINZAHL = 5;
    /** Längster Zeitraum eines Berichts in Tagen (24 Monate) */
    public static final int MAX_TAGE = 731;
    public static final int MAX_KACHELN = 12;
    public static final int MAX_ABOS = 10;
    /** Abgelegte Berichtsstände werden nach so vielen Monaten gelöscht */
    public static final int ABLAGE_MONATE = 13;
    /** Nachholen verpasster Abo-Läufe: höchstens so viele Stände auf einmal */
    public static final int MAX_NACHHOLEN = 12;
    /** Werte je Person (Servicecenter) gibt es nur so lange – Produktivität deshalb höchstens für diesen Zeitraum */
    public static final int PRODUKTIVITAET_MAX_TAGE = 90;

    /**
     * Art der Berechnung: SUMME (Zähler), QUOTE (Zähler / Nenner × Faktor), DIFFERENZ (Zähler − Nenner), KUMULIERT (Summe aller Fakten
     * bis zum Ende des Zeitraums, z. B. Bestand), TAGESMITTEL (Zähler / Tage mit Werten).
     */
    public enum Art { SUMME, QUOTE, DIFFERENZ, KUMULIERT, TAGESMITTEL }

    /**
     * Eine Kennzahl. Zähler und Nenner als {@code THEMA.wert}; {@code mindestWert}/{@code mindest}: erst ab dieser Summe anzeigen
     * (z. B. Klickquote erst ab 10 Empfänger/innen), sonst {@code mindestText}.
     */
    public record Kennzahl(String code, String titel, String einheit, Art art, String zaehler, String nenner, double faktor, String mindestWert,
                           int mindest, String mindestText) {
        Kennzahl(String code, String titel, String einheit, Art art, String zaehler) {
            this(code, titel, einheit, art, zaehler, null, 1, null, 0, null);
        }

        Kennzahl(String code, String titel, String einheit, Art art, String zaehler, String nenner, double faktor) {
            this(code, titel, einheit, art, zaehler, nenner, faktor, null, 0, null);
        }

        Kennzahl mitMindest(String wert, int n, String text) {
            return new Kennzahl(code, titel, einheit, art, zaehler, nenner, faktor, wert, n, text);
        }

        /** Themen, aus denen die Kennzahl rechnet */
        Set<String> themen() {
            java.util.Set<String> s = new java.util.LinkedHashSet<>();
            for (String x : new String[] { zaehler, nenner, mindestWert }) if (x != null) s.add(x.substring(0, x.indexOf('.')));
            return s;
        }

        /** Thema, dessen Fälle über das Ausblenden kleiner Zahlen entscheiden */
        String fallthema() {
            return zaehler.substring(0, zaehler.indexOf('.'));
        }
    }

    /** Ein Standardbericht (Pflichtenheft 11.2) */
    public record Bericht(String code, String titel, String bereich, String beschreibung, List<String> themen, List<Kennzahl> kennzahlen,
                          List<String> merkmale, Set<String> rollen, String hinweis, int maxTage) {
        Kennzahl haupt() {
            return kennzahlen.get(0);
        }

        Kennzahl kennzahl(String code) {
            return kennzahlen.stream().filter(k -> k.code().equals(code)).findFirst().orElse(null);
        }

        boolean erlaubt(Benutzer b) {
            return b != null && (Benutzer.VERTRIEBSCONTROLLING.equals(b.rolle) || rollen.contains(b.rolle));
        }
    }

    // ------------------------------------------------------------------ Merkmale

    /** Merkmale mit Anzeigenamen; Organisationsmerkmale stehen im Organisationsfilter */
    public static final Map<String, String> MERKMALE = geordnet("organisation", "Geschäftsstelle", "team", "Team", "abteilung", "Abteilung",
            "region", "Region", "versicherungsart", "Versicherungsart", "kanal", "Kanal", "kanalgruppe", "Kanalgruppe", "quelle", "Quelle", "art", "Art",
            "kategorie", "Kategorie", "kampagne", "Kampagne bzw. Strecke", "zweck", "Zweck", "partner", "Partner", "partnertyp", "Partnertyp",
            "status", "Status", "bereich", "Bereich", "verfahren", "Verfahren");
    public static final Set<String> ORGANISATION = Set.of("organisation", "team", "abteilung", "region");

    /** Merkmale, die die Fakten eines Themas tragen (ein Bericht über mehrere Themen schlüsselt eine Kennzahl nur danach auf) */
    public static final Map<String, Set<String>> THEMEN_MERKMALE = Map.ofEntries(
            Map.entry("VERSICHERTE", Set.of("organisation", "versicherungsart")),
            Map.entry("KONTAKTE", Set.of("kanal", "kanalgruppe")),
            Map.entry("SERVICE", Set.of()), Map.entry("ZUFRIEDENHEIT", Set.of()),
            Map.entry("PRODUKTIVITAET", Set.of("team")),
            Map.entry("VORGAENGE", Set.of("quelle", "art", "abteilung", "kanal")),
            Map.entry("BESCHWERDEN", Set.of("kategorie", "kanal")),
            Map.entry("KAMPAGNEN", Set.of("kampagne", "art", "zweck", "kanal")),
            Map.entry("LEADS", Set.of("quelle", "region", "partner", "partnertyp", "status")),
            Map.entry("VERMITTLUNGEN", Set.of("partner", "partnertyp", "status")),
            Map.entry("VERGUETUNG", Set.of("partner", "partnertyp", "art", "status")),
            Map.entry("AUTOMATISIERUNG", Set.of("bereich", "verfahren", "art")));

    // ------------------------------------------------------------------ Berichte

    private static final Set<String> TL = Set.of(Benutzer.TEAMLEITER), MK = Set.of(Benutzer.MARKETING), VL = Set.of(Benutzer.VERTRIEBSLEITUNG),
            BM = Set.of(Benutzer.BESCHWERDEMANAGEMENT), NUR_CONTROLLING = Set.of();

    private static Kennzahl summe(String code, String titel, String einheit, String zaehler) {
        return new Kennzahl(code, titel, einheit, Art.SUMME, zaehler);
    }

    private static Kennzahl quote(String code, String titel, String zaehler, String nenner) {
        return new Kennzahl(code, titel, "PROZENT", Art.QUOTE, zaehler, nenner, 100);
    }

    private static Kennzahl mittel(String code, String titel, String einheit, String zaehler, String nenner) {
        return new Kennzahl(code, titel, einheit, Art.QUOTE, zaehler, nenner, 1);
    }

    public static final List<Bericht> BERICHTE = List.of(
            new Bericht("VERSICHERTENENTWICKLUNG", "Versichertenentwicklung", "Versicherte",
                    "Bestand am Ende des Zeitraums, Zugänge und Abgänge – Mitglieder und Familienversicherte.", List.of("VERSICHERTE"),
                    List.of(new Kennzahl("bestand", "Versicherte (Stichtag)", "ANZAHL", Art.KUMULIERT, "VERSICHERTE.bestand"),
                            summe("zugaenge", "Zugänge", "ANZAHL", "VERSICHERTE.zugaenge"), summe("abgaenge", "Abgänge", "ANZAHL", "VERSICHERTE.abgaenge"),
                            new Kennzahl("saldo", "Saldo", "ANZAHL", Art.DIFFERENZ, "VERSICHERTE.zugaenge", "VERSICHERTE.abgaenge", 1)),
                    List.of("organisation", "versicherungsart"), NUR_CONTROLLING, "Abgang am letzten Tag der Mitgliedschaft (Kündigung, Ende der Familienversicherung).", 0),
            new Bericht("KONTAKTVOLUMEN", "Kontaktvolumen", "Kundenservice", "Eingehende Kontakte über alle Kanäle.", List.of("KONTAKTE"),
                    List.of(summe("kontakte", "Eingehende Kontakte", "ANZAHL", "KONTAKTE.kontakte"),
                            new Kennzahl("jeTag", "Ø je Arbeitstag", "DEZIMAL", Art.TAGESMITTEL, "KONTAKTE.kontakte")),
                    List.of("kanal", "kanalgruppe"), TL, "Gesamtwerte des Servicecenters je Tag, 24 Monate aufbewahrt.", 0),
            new Bericht("KANALVERTEILUNG", "Kontaktkanalverteilung", "Kundenservice", "Anteil der Kanäle an den eingehenden Kontakten.", List.of("KONTAKTE"),
                    List.of(quote("digital", "Anteil digitaler Kanäle", "KONTAKTE.digital", "KONTAKTE.kontakte"),
                            summe("kontakte", "Eingehende Kontakte", "ANZAHL", "KONTAKTE.kontakte")),
                    List.of("kanalgruppe", "kanal"), TL, "Digital: E-Mail, Website, Live-Chat, Chatbot, App, digitaler Posteingang.", 0),
            new Bericht("VORGANGSVOLUMEN", "Vorgangsvolumen", "Vorgänge", "Eingegangene und abgeschlossene CRM-Vorgänge und Online-Anträge.",
                    List.of("VORGAENGE"),
                    List.of(summe("eingang", "Eingegangen", "ANZAHL", "VORGAENGE.eingang"), summe("abgeschlossen", "Abgeschlossen", "ANZAHL", "VORGAENGE.abgeschlossen"),
                            new Kennzahl("saldo", "Saldo (Eingang − Abschluss)", "ANZAHL", Art.DIFFERENZ, "VORGAENGE.eingang", "VORGAENGE.abgeschlossen", 1)),
                    List.of("abteilung", "quelle", "art", "kanal"), TL, null, 0),
            new Bericht("BEARBEITUNGSZEITEN", "Bearbeitungszeiten", "Vorgänge", "Dauer vom Eingang bis zum Abschluss und Einhaltung der Fristen.",
                    List.of("VORGAENGE"),
                    List.of(mittel("dauer", "Ø Bearbeitungsdauer", "TAGE", "VORGAENGE.dauerTage", "VORGAENGE.abgeschlossen"),
                            quote("frist", "Abgeschlossen in Frist", "VORGAENGE.inFrist", "VORGAENGE.fristBewertet"),
                            summe("abgeschlossen", "Abgeschlossen", "ANZAHL", "VORGAENGE.abgeschlossen")),
                    List.of("abteilung", "quelle", "art"), TL, "Frist: Bearbeitungsfrist der CRM-Vorgänge (Online-Anträge ohne eigene Frist).", 0),
            new Bericht("BESCHWERDEQUOTEN", "Beschwerdequoten", "Beschwerden", "Beschwerden im Verhältnis zu den Kontakten, Ergebnis und Wiederholungen.",
                    List.of("BESCHWERDEN", "KONTAKTE"),
                    List.of(summe("beschwerden", "Beschwerden", "ANZAHL", "BESCHWERDEN.beschwerden"),
                            new Kennzahl("quote", "Je 1.000 Kontakte", "DEZIMAL", Art.QUOTE, "BESCHWERDEN.beschwerden", "KONTAKTE.kontakte", 1000)
                                    .mitMindest("KONTAKTE.kontakte", 100, "erst ab 100 Kontakten"),
                            quote("berechtigt", "Berechtigt (ganz oder teilweise)", "BESCHWERDEN.berechtigt", "BESCHWERDEN.geprueft"),
                            quote("wiederholung", "Wiederholungsbeschwerden", "BESCHWERDEN.wiederholung", "BESCHWERDEN.beschwerden"),
                            summe("aufsicht", "Über die Aufsicht", "ANZAHL", "BESCHWERDEN.aufsicht")),
                    List.of("kategorie", "kanal"), BM, null, 0),
            new Bericht("SERVICEQUALITAET", "Servicequalität", "Kundenservice", "Erreichbarkeit, Service-Level, Wartezeit, Erstlösung, Wiederkontakte und Zufriedenheit.",
                    List.of("SERVICE", "ZUFRIEDENHEIT"),
                    List.of(quote("servicelevel", "Service-Level", "SERVICE.imServicelevel", "SERVICE.angenommen"),
                            quote("erreichbarkeit", "Erreichbarkeit", "SERVICE.angenommen", "SERVICE.angeboten"),
                            mittel("wartezeit", "Ø Wartezeit", "SEKUNDEN", "SERVICE.wartezeitSek", "SERVICE.angenommen"),
                            quote("erstloesung", "Erstlösungsquote", "SERVICE.erstloesung", "SERVICE.kategorisiert"),
                            quote("wiederkontakt", "Wiederkontaktquote", "SERVICE.wiederkontakt", "SERVICE.mitPerson"),
                            mittel("zufriedenheit", "Zufriedenheit (Beschwerden)", "STERNE", "ZUFRIEDENHEIT.sterne", "ZUFRIEDENHEIT.antworten")
                                    .mitMindest("ZUFRIEDENHEIT.antworten", 5, "erst ab 5 Antworten")),
                    List.of(), TL, "Gesamtwerte des Servicecenters; Zufriedenheit aus den freiwilligen Befragungen nach Beschwerden.", 0),
            new Bericht("KAMPAGNENERFOLG", "Kampagnenerfolg", "Marketing", "Reaktionen auf Kampagnen und Kommunikationsstrecken – ohne Öffnungspixel.",
                    List.of("KAMPAGNEN"),
                    List.of(quote("klickquote", "Klickquote", "KAMPAGNEN.geklickt", "KAMPAGNEN.empfaenger").mitMindest("KAMPAGNEN.empfaenger", 10, "erst ab 10 Empfänger/innen"),
                            summe("empfaenger", "Empfänger/innen", "ANZAHL", "KAMPAGNEN.empfaenger"),
                            quote("zielquote", "Zielaktion", "KAMPAGNEN.zielaktionen", "KAMPAGNEN.empfaenger").mitMindest("KAMPAGNEN.empfaenger", 10, "erst ab 10 Empfänger/innen"),
                            quote("abmeldequote", "Abmeldungen", "KAMPAGNEN.abmeldungen", "KAMPAGNEN.empfaenger").mitMindest("KAMPAGNEN.empfaenger", 10, "erst ab 10 Empfänger/innen")),
                    List.of("kampagne", "art", "zweck", "kanal"), MK, "Quoten wie im Marketing erst ab 10 Empfängerinnen und Empfängern.", 0),
            new Bericht("PARTNERPERFORMANCE", "Partnerperformance", "Vertrieb", "Leads, Vermittlungen und Vergütung je Partner (Unternehmen) – ohne vermittelnde Personen.",
                    List.of("VERMITTLUNGEN", "VERGUETUNG", "LEADS"),
                    List.of(summe("vermittlungen", "Vermittlungen", "ANZAHL", "VERMITTLUNGEN.vermittlungen"),
                            quote("verguetungsfaehig", "Vergütungsfähig", "VERMITTLUNGEN.verguetungsfaehig", "VERMITTLUNGEN.abgeschlossen"),
                            summe("verguetung", "Vergütung", "EURO", "VERGUETUNG.betrag"),
                            mittel("jeVermittlung", "Vergütung je vergütungsfähiger Vermittlung", "EURO", "VERGUETUNG.betrag", "VERMITTLUNGEN.verguetungsfaehig"),
                            summe("leads", "Leads", "ANZAHL", "LEADS.leads")),
                    List.of("partner", "partnertyp"), VL, null, 0),
            new Bericht("VERMITTLUNGSZAHLEN", "Vermittlungszahlen", "Vertrieb", "Leads nach Quelle und Region, gewonnene Mitglieder und Vermittlungen durch Partner.",
                    List.of("LEADS", "VERMITTLUNGEN"),
                    List.of(summe("leads", "Leads", "ANZAHL", "LEADS.leads"), summe("gewonnen", "Gewonnen", "ANZAHL", "LEADS.gewonnen"),
                            quote("gewinnquote", "Gewinnquote (entschiedene Leads)", "LEADS.gewonnen", "LEADS.entschieden"),
                            summe("vermittlungen", "Vermittlungen", "ANZAHL", "VERMITTLUNGEN.vermittlungen")),
                    List.of("region", "quelle", "partnertyp"), VL, null, 0),
            new Bericht("VERGUETUNGSVOLUMEN", "Vergütungsvolumen", "Vertrieb", "Vergütungsbuchungen (ohne abgelehnte und entfallene) nach Art, Stand und Partner.",
                    List.of("VERGUETUNG"),
                    List.of(summe("betrag", "Vergütungsvolumen", "EURO", "VERGUETUNG.betrag"), summe("abgerechnet", "Davon abgerechnet", "EURO", "VERGUETUNG.abgerechnet"),
                            summe("buchungen", "Buchungen", "ANZAHL", "VERGUETUNG.buchungen"),
                            mittel("jeBuchung", "Ø je Buchung", "EURO", "VERGUETUNG.betrag", "VERGUETUNG.buchungen")),
                    List.of("art", "status", "partnertyp", "partner"), VL, "Stornos und Korrekturen mindern das Volumen.", 0),
            new Bericht("PRODUKTIVITAET", "Mitarbeiterproduktivität (Teams)", "Kundenservice",
                    "Kontakte und erledigte Kontakte je Personentag sowie abgeschlossene Vorgänge – nur je Team.", List.of("PRODUKTIVITAET"),
                    List.of(mittel("kontakteJeTag", "Kontakte je Personentag", "DEZIMAL", "PRODUKTIVITAET.kontakte", "PRODUKTIVITAET.personentage"),
                            mittel("erledigtJeTag", "Erledigt je Personentag", "DEZIMAL", "PRODUKTIVITAET.erledigt", "PRODUKTIVITAET.personentage"),
                            summe("vorgaenge", "Abgeschlossene Vorgänge", "ANZAHL", "PRODUKTIVITAET.vorgaenge"),
                            summe("personentage", "Personentage", "ANZAHL", "PRODUKTIVITAET.personentage")),
                    List.of("team"), TL, "Nur Team-Ebene, Teams ab 3 Personen; keine Werte je Person. Tageswerte je Person gibt es nur 90 Tage.",
                    PRODUKTIVITAET_MAX_TAGE),
            new Bericht("AUTOMATISIERUNG", "Automatisierungsquoten", "Steuerung",
                    "Anteil maschinell erledigter Fälle: Dunkelverarbeitung der Online-Anträge und automatische Zuordnung eingehender Kontakte.",
                    List.of("AUTOMATISIERUNG"),
                    List.of(quote("quote", "Automatisierungsquote", "AUTOMATISIERUNG.automatisch", "AUTOMATISIERUNG.gesamt"),
                            summe("automatisch", "Maschinell erledigt", "ANZAHL", "AUTOMATISIERUNG.automatisch"),
                            summe("gesamt", "Fälle gesamt", "ANZAHL", "AUTOMATISIERUNG.gesamt")),
                    List.of("bereich", "verfahren", "art"), NUR_CONTROLLING, null, 0));

    public static Bericht bericht(String code) {
        return BERICHTE.stream().filter(r -> r.code().equals(code)).findFirst().orElse(null);
    }

    // ------------------------------------------------------------------ Zeiträume

    public static final Map<String, String> ZEITRAEUME = geordnet("LETZTE_30", "Letzte 30 Tage", "MONAT", "Laufender Monat", "VORMONAT", "Vormonat",
            "LETZTE_3M", "Letzte 3 Monate", "JAHR", "Laufendes Jahr", "LETZTE_12M", "Letzte 12 Monate", "FREI", "Frei wählen");

    public record Zeitraum(String code, LocalDate von, LocalDate bis) {
        long tage() {
            return bis.toEpochDay() - von.toEpochDay() + 1;
        }

        /** Gleich langer Zeitraum unmittelbar davor (Vergleich) */
        Zeitraum vorher() {
            if ("VORMONAT".equals(code) || "MONAT".equals(code)) {
                LocalDate a = von.minusMonths(1);
                return new Zeitraum(code, a, "MONAT".equals(code) ? bis.minusMonths(1) : a.with(TemporalAdjusters.lastDayOfMonth()));
            }
            return new Zeitraum(code, von.minusDays(tage()), von.minusDays(1));
        }
    }

    public static Zeitraum zeitraum(String code, LocalDate heute) {
        return switch (code) {
            case "MONAT" -> new Zeitraum(code, heute.withDayOfMonth(1), heute);
            case "VORMONAT" -> new Zeitraum(code, heute.withDayOfMonth(1).minusMonths(1), heute.withDayOfMonth(1).minusDays(1));
            case "LETZTE_3M" -> new Zeitraum(code, heute.minusMonths(3).plusDays(1), heute);
            case "JAHR" -> new Zeitraum(code, heute.withDayOfYear(1), heute);
            case "LETZTE_12M" -> new Zeitraum(code, heute.minusMonths(12).plusDays(1), heute);
            default -> new Zeitraum("LETZTE_30", heute.minusDays(29), heute);
        };
    }

    /** Raster der Zeitreihe: Tag bis 31 Tage, Woche bis 92 Tage, sonst Monat */
    public static String raster(long tage) {
        return tage <= 31 ? "TAG" : tage <= 92 ? "WOCHE" : "MONAT";
    }

    // ------------------------------------------------------------------ Berichtsabos

    public static final Map<String, String> RHYTHMEN = geordnet("WOECHENTLICH", "Wöchentlich (Montag, Vorwoche)", "MONATLICH", "Monatlich (am 1., Vormonat)");

    /** Nächster Lauf nach einem Tag: nächster Montag bzw. nächster Monatserster */
    public static LocalDate naechsterLauf(String rhythmus, LocalDate nach) {
        return "WOECHENTLICH".equals(rhythmus) ? nach.with(TemporalAdjusters.next(DayOfWeek.MONDAY)) : nach.withDayOfMonth(1).plusMonths(1);
    }

    /** Berichtszeitraum eines Laufs: Vorwoche (Montag bis Sonntag) bzw. Vormonat */
    public static Zeitraum laufzeitraum(String rhythmus, LocalDate lauf) {
        if ("WOECHENTLICH".equals(rhythmus)) {
            LocalDate montag = lauf.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(1);
            return new Zeitraum("FREI", montag, montag.plusDays(6));
        }
        LocalDate erster = lauf.withDayOfMonth(1).minusMonths(1);
        return new Zeitraum("FREI", erster, erster.with(TemporalAdjusters.lastDayOfMonth()));
    }

    private static Map<String, String> geordnet(String... paare) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < paare.length; i += 2) m.put(paare[i], paare[i + 1]);
        return java.util.Collections.unmodifiableMap(m);
    }
}
