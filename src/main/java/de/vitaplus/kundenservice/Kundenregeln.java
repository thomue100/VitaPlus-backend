package de.vitaplus.kundenservice;

import java.util.List;
import java.util.Locale;
import java.util.Set;

import de.vitaplus.benutzer.Benutzer;
import tools.jackson.databind.JsonNode;

/**
 * Regeln der Versichertenübersicht: Kunden-ID, zulässige Suchmerkmale und wer welche Angaben sieht.
 * <p>
 * Sozialgeheimnis (§ 35 SGB I) und Zweckbindung (§ 284 SGB V): Das Servicecenter sieht, was es für Auskünfte zu Mitgliedschaft,
 * Erreichbarkeit und Bearbeitungsstand braucht. Angaben mit Leistungs- bzw. Gesundheitsbezug (Leistungsvorgänge, Inhalte der
 * Korrespondenz, Bonusprogramm, Pflegegrad, Hinweise mit Leistungsbezug) sieht nur die Kundenberatung.
 */
public final class Kundenregeln {

    private Kundenregeln() {
    }

    /** Präfixe der CRM-internen Kunden-ID: Versicherte (auch ohne Online-Konto und Familienversicherte) und Interessenten. */
    public static final String VERSICHERTE = "K-";
    public static final String INTERESSENTEN = "I-";
    /** Zugriffsüberwachung: Kontakte, Rückrufe und Vorgänge der letzten so vielen Tage gelten als Anlass für einen Aufruf */
    public static final int ANLASS_TAGE = 30;

    public static final int MIN_NAMENSLAENGE = 3;
    public static final int MIN_TELEFONZIFFERN = 6;
    public static final int HOECHSTENS_TREFFER = 25;
    public static final int MAX_HINWEIS = 2000;

    /**
     * Vorgangsarten ohne Leistungsbezug: Mitgliedschaft, Beiträge, Stammdaten, Rechtliches und Kontakt. Alle anderen Arten
     * (Leistungen, Pflege, Krankengeld, digitale Gesundheitsangebote, Bonus, Mutterschaft) gelten als leistungsbezogen.
     */
    public static final Set<String> VORGAENGE_OHNE_LEISTUNGSBEZUG = Set.of("MITGLIEDSANTRAG", "ARBEITGEBERWECHSEL", "BESCHAEFTIGUNGSENDE",
            "SELBSTSTAENDIGKEIT", "STUDIUM", "AUSBILDUNG", "RENTE", "AUSLAND", "KUENDIGUNG", "EINKOMMEN", "EINKOMMENSNACHWEIS", "STEUERBESCHEID",
            "RATENZAHLUNG", "STUNDUNG", "FAMILIENSTAND", "STAMMDATEN_KORREKTUR", "STAATSANGEHOERIGKEIT", "NAMENSAENDERUNG", "ERSATZKARTE",
            "FAMILIENVERSICHERUNG", "FAMILIE_FRAGEBOGEN", "ELTERNZEIT", "GEBURT", "TODESFALL", "WIDERSPRUCH", "AKTENEINSICHT", "DATENSCHUTZANFRAGE",
            "DATENSCHUTZBESCHWERDE", "RUECKRUF", "BESCHWERDE");

    /** Vorgangsarten der Beschwerdehistorie. */
    public static final Set<String> BESCHWERDEN = Set.of("BESCHWERDE", "DATENSCHUTZBESCHWERDE");

    /** Postfach-Kategorien ohne Leistungsbezug; Nachrichten anderer Kategorien zeigt das Servicecenter nur als „Nachricht zu Leistungen“. */
    public static final Set<String> NACHRICHTEN_OHNE_LEISTUNGSBEZUG = Set.of("BEITRAG", "MITGLIEDSCHAFT", "SYSTEM", "ALLGEMEIN", "KONTAKT");

    public static final List<String> SICHTBARKEITEN = List.of("SERVICE", "LEISTUNG");

    public static String kundenId(String versichertennummer) {
        return VERSICHERTE + versichertennummer;
    }

    public static String interessentId(String leadId) {
        return INTERESSENTEN + leadId;
    }

    public static boolean istVersichertennummer(String s) {
        return s != null && s.matches("^[A-Z]\\d{9}$");
    }

    /** Sieht die Person Angaben mit Leistungs- bzw. Gesundheitsbezug? */
    public static boolean leistungsbezug(Benutzer b) {
        return b != null && (Benutzer.KUNDENBERATER.equals(b.rolle) || Benutzer.TEAMLEITER.equals(b.rolle));
    }

    public static boolean leistungsbezogen(String vorgangstyp) {
        return !VORGAENGE_OHNE_LEISTUNGSBEZUG.contains(vorgangstyp);
    }

    public static boolean nachrichtLeistungsbezogen(JsonNode n) {
        return !NACHRICHTEN_OHNE_LEISTUNGSBEZUG.contains(n.path("kategorie").asString(""));
    }

    /** Darf die Person diesen Hinweis sehen? Hinweise mit Leistungsbezug nur die Kundenberatung. */
    public static boolean sichtbar(JsonNode hinweis, Benutzer b) {
        return "SERVICE".equals(hinweis.path("sichtbarkeit").asString()) || leistungsbezug(b);
    }

    /** Für den Vergleich von Namen: klein, Umlaute und ß ausgeschrieben, Leerraum vereinheitlicht. */
    public static String namensform(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.ROOT).replace("ä", "ae").replace("ö", "oe").replace("ü", "ue").replace("ß", "ss")
                .replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").strip();
    }

    /** Ziffern einer Telefonnummer in nationaler Form (+49 bzw. 0049 → 0). */
    public static String telefonZiffern(String s) {
        if (s == null) return "";
        String t = s.strip();
        String z = t.replaceAll("\\D", "");
        if (t.startsWith("+49")) z = "0" + z.substring(2);
        else if (z.startsWith("0049")) z = "0" + z.substring(4);
        return z;
    }

    public static boolean telefonGueltig(String tel) {
        return tel == null || tel.isEmpty() || tel.strip().matches("^(\\+\\d{2}|0)[\\d\\s/-]{6,18}$");
    }

    /** Passen alle Wörter der Suche auf den Namen? */
    public static boolean namePasst(String suche, String vorname, String nachname) {
        String name = " " + namensform(vorname + " " + nachname) + " ";
        for (String wort : namensform(suche).split(" ")) {
            if (wort.isEmpty()) continue;
            if (!name.contains(wort)) return false;
        }
        return true;
    }
}
