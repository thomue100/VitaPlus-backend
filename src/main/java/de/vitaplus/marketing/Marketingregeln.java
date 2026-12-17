package de.vitaplus.marketing;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import de.vitaplus.benutzer.Benutzer;

/**
 * Regeln des Marketings (Modul 5). Entscheidungen der Nutzerin/des Nutzers (2026-12-17): Werbung nur mit Einwilligung je Kanal,
 * Information an Versicherte ohne Einwilligung mit jederzeitigem Widerspruch, Befragungen nur mit Befragungs-Einwilligung;
 * Zielgruppen nur aus Stammdaten (nie Gesundheits- oder Leistungsdaten); Freigabe durch Compliance; Erfolgsmessung über Klicks und
 * Zielaktionen ohne Öffnungspixel, zusammengefasst erst ab 10 Empfängerinnen und Empfängern.
 */
public final class Marketingregeln {

    private Marketingregeln() {
    }

    static Map<String, String> geordnet(String... paare) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < paare.length; i += 2) m.put(paare[i], paare[i + 1]);
        return java.util.Collections.unmodifiableMap(m);
    }

    public static final Map<String, String> ZWECKE = geordnet("WERBUNG", "Werbung (Zusatzangebote, Kurse, Mitgliedergewinnung)",
            "INFORMATION", "Information (Satzungsleistungen, Bonusprogramm, allgemeine Vorsorge)", "BEFRAGUNG", "Feedbackbefragung");
    public static final Map<String, String> KANAELE = geordnet("EMAIL", "E-Mail", "PUSH", "App-Mitteilung", "BRIEF", "Brief");
    /** Einwilligung für Werbung je Kanal (Modul konto, Einwilligungen) */
    public static final Map<String, String> WERBEEINWILLIGUNG = Map.of("EMAIL", "WERBUNG_EMAIL", "PUSH", "WERBUNG_PUSH", "BRIEF", "WERBUNG_POST");
    public static final String BEFRAGUNGSEINWILLIGUNG = "KUNDENBEFRAGUNG";

    public static final Map<String, String> PERSONENKREISE = geordnet("VERSICHERTE", "Versicherte (Mitglieder)", "INTERESSENTEN", "Interessentinnen und Interessenten");
    public static final Map<String, String> BESCHAEFTIGUNG = geordnet("ANGESTELLT", "Angestellt", "SELBSTSTAENDIG", "Selbstständig", "AUSZUBILDEND",
            "In Ausbildung", "STUDENT", "Studium", "RENTNER", "Rente", "ARBEITSSUCHEND", "Arbeitssuchend");
    public static final Map<String, String> BONUS = geordnet("TEILNEHMER", "Nimmt am Bonusprogramm teil", "KEINE_TEILNAHME", "Nimmt nicht teil");
    /** Zulässige Kriterien; alles andere wird abgelehnt (400 KRITERIUM_UNZULAESSIG). */
    public static final List<String> KRITERIEN = List.of("personenkreis", "alterVon", "alterBis", "neuMitgliedMonate", "mitKindern", "beschaeftigung",
            "bundeslaender", "bonus");
    /** Nur für Versicherte sinnvoll */
    public static final Set<String> NUR_VERSICHERTE = Set.of("neuMitgliedMonate", "mitKindern", "beschaeftigung", "bonus");
    /** Hinweis bei Kriterien, die nach Gesundheits- oder Leistungsdaten klingen */
    static final Pattern GESUNDHEIT = Pattern.compile("(?i).*(diagnos|krank|leistung|gesundheit|medikament|behandl|therap|pflege|schwanger|behinder|icd|arzt|kranken|reha|hilfsmittel).*");

    /** Fertige Zielgruppen aus dem Pflichtenheft 7.3 (Vorschläge für die Oberfläche) */
    public static final List<Map<String, Object>> ZIELGRUPPEN = List.of(
            Map.of("code", "NEUE_MITGLIEDER", "name", "Neue Mitglieder", "kriterien", Map.of("personenkreis", "VERSICHERTE", "neuMitgliedMonate", 12)),
            Map.of("code", "FAMILIEN", "name", "Familien", "kriterien", Map.of("personenkreis", "VERSICHERTE", "mitKindern", true)),
            Map.of("code", "JUNGE_ERWACHSENE", "name", "Junge Erwachsene", "kriterien", Map.of("personenkreis", "VERSICHERTE", "alterVon", 18, "alterBis", 29)),
            Map.of("code", "BERUFSTAETIGE", "name", "Berufstätige", "kriterien", Map.of("personenkreis", "VERSICHERTE", "beschaeftigung", List.of("ANGESTELLT", "SELBSTSTAENDIG"))),
            Map.of("code", "RENTNER", "name", "Rentnerinnen und Rentner", "kriterien", Map.of("personenkreis", "VERSICHERTE", "beschaeftigung", List.of("RENTNER"))),
            Map.of("code", "INTERESSENTEN", "name", "Interessentinnen und Interessenten", "kriterien", Map.of("personenkreis", "INTERESSENTEN")),
            Map.of("code", "BONUS", "name", "Teilnehmende am Bonusprogramm", "kriterien", Map.of("personenkreis", "VERSICHERTE", "bonus", "TEILNEHMER")));

    public static final Map<String, String> ZIELAKTIONEN = geordnet("KEINE", "Keine (nur Klicks)", "BONUS_ANMELDUNG", "Anmeldung zum Bonusprogramm",
            "KURSBUCHUNG", "Buchung eines Gesundheitskurses", "MITGLIEDSCHAFT", "Mitgliedsantrag (Interessenten)", "ANTWORT", "Antwort auf die Befragung");
    /** Ziele des Kampagnenlinks (Seiten der Online-Geschäftsstelle bzw. öffentliche Seiten) */
    public static final Map<String, String> LINKZIELE = geordnet("/bonus", "Bonusprogramm", "/kurse", "Gesundheitskurse", "/vorsorge", "Vorsorge & Ziele",
            "/leistungen", "Leistungen", "/mitglied-werden", "Mitglied werden", "/digital", "Digitale Gesundheit");

    public static final Map<String, String> STATUS = geordnet("ENTWURF", "Entwurf", "EINGEREICHT", "Zur Freigabe eingereicht", "ZURUECKGEGEBEN", "Zurückgegeben",
            "FREIGEGEBEN", "Freigegeben", "VERSANDT", "Versandt", "ABGEBROCHEN", "Abgebrochen");
    public static final Map<String, String> STRECKENSTATUS = geordnet("ENTWURF", "Entwurf", "EINGEREICHT", "Zur Freigabe eingereicht", "ZURUECKGEGEBEN", "Zurückgegeben", "AKTIV", "Aktiv",
            "PAUSIERT", "Pausiert");
    public static final Map<String, String> AUSLOESER = geordnet("NEUES_MITGLIED", "Neues Mitglied (Beginn der Mitgliedschaft)",
            "NEUER_INTERESSENT", "Neue Interessentin bzw. neuer Interessent mit Einwilligung", "BONUS_TEILNAHME", "Anmeldung zum Bonusprogramm");

    public static final Map<String, String> AUSSCHLUSSGRUENDE = geordnet("KEINE_EINWILLIGUNG", "Keine Einwilligung für Zweck und Kanal",
            "WIDERSPRUCH", "Widerspruch gegen Informationen", "KEINE_ANSCHRIFT", "Keine E-Mail-Adresse bzw. Anschrift", "MITTEILUNGEN_AUS",
            "Keine App bzw. Mitteilungen ausgeschaltet", "KONTAKTGRENZE", "Kontaktgrenze erreicht");

    /** Platzhalter in Vorlagen und Kampagnentexten */
    public static final List<String> PLATZHALTER = List.of("anrede", "vorname", "nachname");
    static final Pattern PLATZHALTER_MUSTER = Pattern.compile("\\{([^{}]*)}");

    public static final int MAX_NAME = 120;
    public static final int MAX_BETREFF = 150;
    public static final int MAX_TEXT = 5000;
    public static final int MAX_PUSH_TEXT = 240;
    public static final int MAX_ANTWORTTEXT = 500;
    public static final int MAX_SCHRITTE = 6;
    public static final int MAX_TAG = 365;
    /** Kontaktgrenze: höchstens so viele Marketingsendungen je Person in KONTAKT_TAGE Tagen (Kommunikationsplanung) */
    public static final int MAX_KONTAKTE = 2;
    public static final int KONTAKT_TAGE = 30;
    /** Auswertung erst ab so vielen Empfängerinnen und Empfängern (Entscheidung), Befragungsantworten erst ab MIN_ANTWORTEN */
    public static final int MIN_AUSWERTUNG = 10;
    public static final int MIN_ANTWORTEN = 5;
    /** Strecken: ein fälliger Schritt wird höchstens so viele Tage nachgeholt */
    public static final int NACHHOLTAGE = 7;
    /** Versandprotokoll und Reaktionen werden nach so vielen Monaten gelöscht */
    public static final int AUFBEWAHRUNG_MONATE = 24;

    public static boolean marketing(Benutzer b) {
        return Benutzer.MARKETING.equals(b.rolle);
    }

    public static boolean compliance(Benutzer b) {
        return Benutzer.COMPLIANCE.equals(b.rolle);
    }

    /** Unbekannte Platzhalter in einem Text (leer = in Ordnung) */
    public static List<String> unbekanntePlatzhalter(String text) {
        List<String> l = new java.util.ArrayList<>();
        Matcher m = PLATZHALTER_MUSTER.matcher(text == null ? "" : text);
        while (m.find()) if (!PLATZHALTER.contains(m.group(1))) l.add("{" + m.group(1) + "}");
        return l;
    }

    public static String einsetzen(String text, String anrede, String vorname, String nachname) {
        return text.replace("{anrede}", anrede).replace("{vorname}", vorname).replace("{nachname}", nachname);
    }
}
