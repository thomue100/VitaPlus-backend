package de.vitaplus.kundenservice;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import de.vitaplus.benutzer.Benutzer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Fachliche Regeln des Beschwerde- und Qualitätsmanagements (VitaSale Modul 6, Pflichtenheft Abschnitt 8). Eine Beschwerde ist ein
 * CRM-Vorgang der Art {@link #ART} (eindeutige Vorgangsnummer, Zuständigkeit, Bearbeitungsstatus aus Modul 3) mit zusätzlichen
 * Angaben in {@code daten.beschwerde}: Kategorie, Eingangskanal, Aufsichtsbeschwerde, Eingangsbestätigung, Wiederholung, Ursache,
 * Lösung und – nur für das Beschwerdemanagement – die betroffene Person.
 *
 * Personenbezug (Nutzerentscheidung 2026-12-17, wie Modul 4): Berichte enthalten keine Werte je Bearbeiterin oder Bearbeiter; eine
 * Beschwerde über Mitarbeitende zählt dort nur als Ursache „Verhalten“. Den Namen sieht nur das Beschwerdemanagement und – nach
 * ausdrücklicher Weitergabe – die zuständige Teamleitung.
 *
 * Zufriedenheitsbefragung (Nutzerentscheidung): nach dem Abschluss eine Einladung ins Postfach der Online-Geschäftsstelle, freiwillig,
 * 1–5 Sterne und ein Satz, 30 Tage beantwortbar; Antworten ohne Bezug zur Person und zum Vorgang, Auswertung nur zusammengefasst ab
 * fünf Antworten, Löschung nach zwölf Monaten.
 */
public final class Beschwerderegeln {

    private Beschwerderegeln() {
    }

    /** Vorgangsart der Beschwerden (Modul 3). */
    public static final String ART = "BESCHWERDE";

    public static final Map<String, String> KATEGORIEN = geordnet(
            "LEISTUNGSENTSCHEIDUNG", "Leistungsentscheidung",
            "BEARBEITUNGSDAUER", "Bearbeitungsdauer",
            "ERREICHBARKEIT", "Erreichbarkeit",
            "VERHALTEN", "Verhalten von Mitarbeitenden",
            "BEITRAG", "Beiträge & Mitgliedschaft",
            "KOMMUNIKATION", "Schreiben & Auskünfte",
            "DIGITAL", "App & Online-Geschäftsstelle",
            "DATENSCHUTZ", "Datenschutz",
            "VERTRIEB", "Werbung & Vertrieb",
            "SONSTIGES", "Sonstiges");

    /** Ursachen der Ursachenanalyse – Grundlage der Qualitätsberichte. */
    public static final Map<String, String> URSACHEN = geordnet(
            "PROZESS", "Prozess oder Ablauf",
            "BEARBEITUNGSFEHLER", "Fehler in der Bearbeitung",
            "KOMMUNIKATION", "Kommunikation unklar oder fehlend",
            "TECHNIK", "Technik oder IT-Störung",
            "VERHALTEN", "Verhalten von Mitarbeitenden",
            "RECHTSLAGE", "Gesetzliche Vorgabe (kein Fehler der Kasse)",
            "DRITTE", "Dritte (z. B. Leistungserbringer, Partner)",
            "ERWARTUNG", "Missverständnis oder andere Erwartung");

    /** Ergebnis der Prüfung. */
    public static final Map<String, String> ERGEBNISSE = geordnet("BERECHTIGT", "Berechtigt", "TEILWEISE", "Teilweise berechtigt",
            "UNBERECHTIGT", "Nicht berechtigt");

    /** Wege der Eingangsbestätigung; nur das Postfach versendet selbst, die anderen werden dokumentiert. */
    public static final Map<String, String> BESTAETIGUNGSWEGE = geordnet("POSTFACH", "Postfach (Online-Geschäftsstelle)", "TELEFON", "Telefonisch",
            "BRIEF", "Brief", "EMAIL", "E-Mail");

    /** Eingangsbestätigung binnen zwei Arbeitstagen (so im Postfach zugesagt). */
    public static final int BESTAETIGUNG_ARBEITSTAGE = 2;
    /** Frühere Beschwerden derselben Person in diesem Zeitraum machen eine Wiederholungsbeschwerde. */
    public static final int WIEDERHOLUNG_MONATE = 12;
    /** Antwortfrist läuft ab: höchstens so viele Arbeitstage vor dem Fristende. */
    public static final int LAEUFT_AB_ARBEITSTAGE = 2;

    public static final int BEFRAGUNG_ANTWORT_TAGE = 30;
    public static final int BEFRAGUNG_AUFBEWAHRUNG_MONATE = 12;
    public static final int MIN_ANTWORTEN = 5;
    /** Beschwerdequote je 1.000 Kontakte erst ab so vielen Kontakten im Zeitraum (sonst nicht aussagekräftig) */
    public static final int MIN_KONTAKTE_QUOTE = 100;
    public static final int MAX_BEFRAGUNGSTEXT = 500;
    public static final int MAX_BERICHT_MONATE = 24;
    public static final int MAX_TEXT = 2000;

    public static final List<String> STERNE = List.of("sehr unzufrieden", "unzufrieden", "teils, teils", "zufrieden", "sehr zufrieden");

    public static boolean istBeschwerde(JsonNode v) {
        return v != null && ART.equals(v.path("art").asString(""));
    }

    public static boolean beschwerdemanagement(Benutzer b) {
        return b != null && Benutzer.BESCHWERDEMANAGEMENT.equals(b.rolle);
    }

    /** Cockpit und Qualitätsberichte: Beschwerdemanagement und Teamleitung. */
    public static boolean steuert(Benutzer b) {
        return beschwerdemanagement(b) || (b != null && Benutzer.TEAMLEITER.equals(b.rolle));
    }

    public static LocalDate bestaetigungsfrist(LocalDate eingang) {
        return Vorgangsregeln.plusArbeitstage(eingang, BESTAETIGUNG_ARBEITSTAGE);
    }

    /** Was zum Abschluss fehlt: Kategorie, Ursache, Ergebnis und Lösung. Leere Liste = vollständig. */
    public static List<String> fehltZumAbschluss(ObjectNode v) {
        JsonNode b = v.path("beschwerde");
        java.util.ArrayList<String> f = new java.util.ArrayList<>();
        if (!KATEGORIEN.containsKey(b.path("kategorie").asString(""))) f.add("Kategorie");
        if (!URSACHEN.containsKey(b.path("ursache").asString(""))) f.add("Ursache");
        JsonNode l = b.path("loesung");
        if (!ERGEBNISSE.containsKey(l.path("ergebnis").asString(""))) f.add("Ergebnis");
        if (l.path("text").asString("").isBlank()) f.add("Lösung");
        return f;
    }

    public static final Set<String> SICHTBARE_FELDER = Set.of("kategorie", "kanal", "aufsicht", "bestaetigungsfrist", "bestaetigung", "wiederholung",
            "ursache", "ursacheNotiz", "massnahme", "loesung", "befragung", "weitergabe");

    private static Map<String, String> geordnet(String... paare) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < paare.length; i += 2) m.put(paare[i], paare[i + 1]);
        return java.util.Collections.unmodifiableMap(m);
    }
}
