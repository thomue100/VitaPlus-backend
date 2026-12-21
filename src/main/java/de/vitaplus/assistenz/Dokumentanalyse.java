package de.vitaplus.assistenz;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;

/**
 * Dokumente im Digitalen Posteingang und an Kontakten: Dokumenttyp erkennen und Angaben mit Fundstelle auslesen. Gelesen wird nur
 * die Textebene (PDF mit Text, vom Scan-Dienstleister erkannter Text); Bilder ohne Text gehen an die manuelle Prüfung.
 * <p>
 * Vor dem lernenden Modell greifen Schutzregeln für Dokumente mit Leistungs- oder Gesundheitsbezug (Arbeitsunfähigkeit, Heil- und
 * Kostenplan, Verordnung, Rechnung über Behandlung, Befund, Pflege). Für sie gibt es nur den Typ, die Weiterleitung an die
 * Sachbearbeitung und die Angaben zur Zuordnung (Versichertennummer, Name, Geburtsdatum, Ausstellungsdatum, Vorgangsnummer), ohne
 * umgebenden Text; fachliche Inhalte (Diagnosen, Zeiträume, Beträge, Befunde) werden nicht ausgelesen.
 */
@Component
public class Dokumentanalyse {

    /** Höchstens so viele Zeichen Text werden ausgewertet und gespeichert */
    public static final int MAX_TEXT = 20_000;
    /** Unter so vielen Zeichen gilt ein Dokument als nicht lesbar (z. B. Scan ohne Texterkennung) */
    public static final int MIN_TEXT = 20;
    private static final int UMFELD = 30;

    public static final Map<String, String> FELDER = feldnamen(
            "VERSICHERTENNUMMER", "Versichertennummer", "NAME", "Name", "GEBURTSDATUM", "Geburtsdatum", "DATUM", "Ausstellungsdatum",
            "VORGANGSNUMMER", "Vorgangs- oder Antragsnummer", "ANSCHRIFT", "Anschrift", "IBAN", "IBAN", "GUELTIG_BIS", "Gültig bis / Ende",
            "SEMESTER", "Semester", "KASSE", "Bisherige Krankenkasse", "BEGINN", "Beginn");
    /** Angaben, die auch bei Dokumenten mit Leistungsbezug ausgelesen werden (nur zur Zuordnung) */
    public static final List<String> ZUORDNUNG = List.of("VERSICHERTENNUMMER", "NAME", "GEBURTSDATUM", "DATUM", "VORGANGSNUMMER");

    /**
     * Eine ausgelesene Angabe.
     *
     * @param fundstelle Textausschnitt um den Wert; bei Dokumenten mit Leistungsbezug nur Bezeichnung und Wert
     */
    public record Angabe(String feld, String name, String wert, String fundstelle, String begruendung) {
    }

    /** Ergebnis der Typerkennung */
    public record Typ(String code, String name, String anliegen, String vorgangsart, boolean leistungsbezug, double wahrscheinlichkeit, boolean sicher,
                      List<String> merkmale, List<String> begruendung, String modell, Map<String, Double> alternativen) {
    }

    record Schutz(String code, String name, String anliegen, String vorgangsart, Pattern muster) {
    }

    private static final String D = "(\\d{1,2}\\.\\s?\\d{1,2}\\.\\s?\\d{4})";
    private static final Pattern VNR = Pattern.compile("\\b([A-Z]\\d{9})\\b");
    private static final Pattern VORGANG = Pattern.compile("\\b((?:VP|VG)-\\d{4}-\\d{6})\\b");
    private static final Pattern GEBURT = Pattern.compile("(?iu)(?:geb\\.|geboren\\s+am|geburtsdatum:?|geburtstag:?)\\s*" + D);
    private static final Pattern AUSSTELLUNG = Pattern.compile("(?iu)(?:ausgestellt\\s+am|datum:?|ort,\\s*datum:?|,\\s*den)\\s*" + D);
    private static final Pattern GUELTIG = Pattern.compile("(?iu)(?:gültig\\s+bis|gueltig\\s+bis|endet\\s+am|ende\\s+der\\s+mitgliedschaft[^:]{0,30}:|kündigung\\s+zum)\\s*" + D);
    private static final Pattern BEGINN = Pattern.compile("(?iu)(?:seit\\s+dem|ab\\s+dem|beginn[^:]{0,30}:|einzugsdatum:?|ab)\\s*" + D);
    private static final Pattern SEMESTER = Pattern.compile("(?iu)\\b((?:winter|sommer)semester\\s+\\d{4}(?:/\\d{2})?)");
    private static final Pattern IBAN = Pattern.compile("\\b(DE\\d{2}(?:\\s?\\d{4}){4}\\s?\\d{2})\\b");
    private static final Pattern ANSCHRIFT = Pattern.compile(
            "((?:[A-ZÄÖÜ][\\wäöüß.-]*\\s){0,2}[A-ZÄÖÜ]?[\\wäöüß.-]*(?:straße|strasse|str\\.|weg|platz|allee|gasse|ring|damm|ufer|markt)\\s+\\d+[a-z]?),?\\s+(\\d{5})\\s+([A-ZÄÖÜ][\\wäöüß-]+)");
    private static final Pattern ANSCHRIFT_HINWEIS = Pattern.compile("(?iu)(neue\\s+anschrift|wohnhaft\\s+in|in\\s+die\\s+wohnung|anschrift:?)");
    private static final Pattern NAME = Pattern.compile(
            "(?u)(?:Name(?:\\s+des\\s+Zahlungspflichtigen)?:|Kontoinhaber:?|Mitglied:|Versicherte(?:\\s+Person)?:?|Steuerpflichtige\\s+Person:|Arbeitnehmer:|Mitarbeiter/in|Meldepflichtige\\s+Person:|Stammversicherte/r|Sehr\\s+geehrte/r|Frau/Herr|Herr|Frau)\\s+"
                    + "([A-ZÄÖÜ][a-zäöüß]+(?:-[A-ZÄÖÜ][a-zäöüß]+)?\\s+[A-ZÄÖÜ][a-zäöüß]+(?:-[A-ZÄÖÜ][a-zäöüß]+)?)");
    private static final Pattern NAME_SATZ = Pattern.compile("(?u)(?:dass|bescheinigt,\\s+dass)\\s+([A-ZÄÖÜ][a-zäöüß]+\\s+[A-ZÄÖÜ][a-zäöüß]+),?\\s+(?:geboren|im|ist|ab|seit)");
    private static final Pattern NAME_GEBOREN = Pattern.compile("(?u)\\b([A-ZÄÖÜ][a-zäöüß]+\\s+[A-ZÄÖÜ][a-zäöüß]+),\\s+(?:geboren\\s+am|geb\\.)");
    private static final Pattern KASSE = Pattern.compile("(?u)\\b((?:[A-ZÄÖÜ][\\wäöüß]+\\s){0,2}(?:BKK|AOK|IKK|Krankenkasse|Ersatzkasse|Betriebskrankenkasse)(?:\\s[A-ZÄÖÜ][\\wäöüß]+)?)");

    private final KiModelle modelle;
    private volatile List<Schutz> schutz;

    public Dokumentanalyse(KiModelle modelle) {
        this.modelle = modelle;
    }

    private List<Schutz> schutzregeln() {
        if (schutz == null) {
            List<Schutz> l = new ArrayList<>();
            for (JsonNode g : modelle.katalog(KiVerzeichnis.DOKUMENTTYP).path("gesundheit")) {
                l.add(new Schutz(g.path("code").asString(), g.path("name").asString(), g.path("anliegen").asString(), g.path("vorgangsart").asString(),
                        Pattern.compile(g.path("muster").asString())));
            }
            schutz = List.copyOf(l);
        }
        return schutz;
    }

    /** Ist der Text lesbar genug für eine Auswertung? */
    public static boolean lesbar(String text) {
        return text != null && text.replaceAll("\\s", "").length() >= MIN_TEXT;
    }

    /** Dokumenttyp: zuerst Schutzregeln (Leistungs-/Gesundheitsbezug), sonst das lernende Textmodell */
    public Typ typ(String text) {
        for (Schutz s : schutzregeln()) {
            Matcher m = s.muster().matcher(text);
            if (m.find()) {
                return new Typ(s.code(), s.name(), s.anliegen(), s.vorgangsart(), true, 1, true, List.of(m.group()),
                        List.of("Schutzregel Leistungsbezug – Weiterleitung an die Sachbearbeitung, keine weitere Auswertung des Inhalts"),
                        "Schutzregel Leistungsbezug", Map.of());
            }
        }
        KiModelle.Stand st = modelle.aktuell(KiVerzeichnis.DOKUMENTTYP);
        Textmodell.Einordnung e = st.modell().einordnen(text);
        JsonNode k = modelle.katalog(KiVerzeichnis.DOKUMENTTYP);
        Map<String, Double> alternativen = new LinkedHashMap<>();
        e.verteilung().entrySet().stream().filter(x -> !x.getKey().equals(e.klasse()) && x.getValue() >= 0.05)
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed()).limit(2).forEach(x -> alternativen.put(x.getKey(), runden(x.getValue())));
        List<String> begruendung = new ArrayList<>();
        if (!e.merkmale().isEmpty()) begruendung.add("Ausschlaggebende Wörter: " + String.join(", ", e.merkmale()));
        if (!e.sicher()) begruendung.add("Geringe Sicherheit – bitte den Dokumenttyp besonders prüfen");
        return new Typ(e.klasse(), modelle.klassen(KiVerzeichnis.DOKUMENTTYP).getOrDefault(e.klasse(), e.klasse()),
                k.path("anliegen").path(e.klasse()).asString("SONSTIGES"), k.path("vorgangsart").path(e.klasse()).asString("SONSTIGES"),
                false, runden(e.wahrscheinlichkeit()), e.sicher(), e.merkmale(), begruendung, st.bezeichnung(KiVerzeichnis.DOKUMENTTYP), alternativen);
    }

    /** Bezeichnung eines Dokumenttyps (auch der Schutzregeln) */
    public String typName(String code) {
        for (Schutz s : schutzregeln()) if (s.code().equals(code)) return s.name();
        return modelle.klassen(KiVerzeichnis.DOKUMENTTYP).getOrDefault(code, code);
    }

    /** Typen, die Mitarbeitende beim Ändern wählen können (lernende Klassen und Schutzregel-Typen) */
    public Map<String, String> typen() {
        Map<String, String> m = new LinkedHashMap<>(modelle.klassen(KiVerzeichnis.DOKUMENTTYP));
        for (Schutz s : schutzregeln()) m.put(s.code(), s.name() + " (Leistungsbezug)");
        return m;
    }

    public boolean typMitLeistungsbezug(String code) {
        return schutzregeln().stream().anyMatch(s -> s.code().equals(code));
    }

    public String anliegenZu(String code) {
        for (Schutz s : schutzregeln()) if (s.code().equals(code)) return s.anliegen();
        return modelle.katalog(KiVerzeichnis.DOKUMENTTYP).path("anliegen").path(code).asString("SONSTIGES");
    }

    public String vorgangsartZu(String code) {
        for (Schutz s : schutzregeln()) if (s.code().equals(code)) return s.vorgangsart();
        return modelle.katalog(KiVerzeichnis.DOKUMENTTYP).path("vorgangsart").path(code).asString("SONSTIGES");
    }

    /** Angaben mit Fundstelle; bei Leistungsbezug nur die Zuordnungsdaten und ohne umgebenden Text */
    public static List<Angabe> angaben(String text, String typ, boolean leistungsbezug) {
        List<Angabe> l = new ArrayList<>();
        finden(l, text, "VERSICHERTENNUMMER", VNR, 1, leistungsbezug, "Muster: Buchstabe und neun Ziffern");
        finden(l, text, "VORGANGSNUMMER", VORGANG, 1, leistungsbezug, "Muster: VP-/VG-Nummer");
        Angabe name = erste(text, "NAME", NAME, 1, leistungsbezug, "Steht nach einer Anrede oder Bezeichnung wie „Name:“");
        if (name == null) name = erste(text, "NAME", NAME_SATZ, 1, leistungsbezug, "Steht im Satz „…, dass Vorname Nachname …“");
        if (name == null) name = erste(text, "NAME", NAME_GEBOREN, 1, leistungsbezug, "Steht vor „geboren am“");
        if (name != null) l.add(name);
        finden(l, text, "GEBURTSDATUM", GEBURT, 1, leistungsbezug, "Steht nach „geboren am“ oder „Geburtsdatum“");
        finden(l, text, "DATUM", AUSSTELLUNG, 1, leistungsbezug, "Steht nach „ausgestellt am“, „Datum“ oder „Ort, den“");
        if (!leistungsbezug) {
            Angabe a = anschrift(text);
            if (a != null) l.add(a);
            Matcher m = IBAN.matcher(text);
            while (m.find()) {
                String iban = m.group(1).replace(" ", "");
                if (!ibanGueltig(iban)) continue;
                l.add(new Angabe("IBAN", FELDER.get("IBAN"), gruppiert(iban), umfeld(text, m.start(1), m.end(1)), "IBAN mit gültiger Prüfziffer"));
                break;
            }
            finden(l, text, "GUELTIG_BIS", GUELTIG, 1, false, "Steht nach „gültig bis“, „endet am“ oder „Kündigung zum“");
            if (List.of("IMMATRIKULATION").contains(typ)) finden(l, text, "SEMESTER", SEMESTER, 1, false, "Muster: Winter-/Sommersemester");
            if (List.of("ARBEITGEBERBESCHEINIGUNG", "MELDEBESCHEINIGUNG", "FAMILIENFRAGEBOGEN").contains(typ)) {
                finden(l, text, "BEGINN", BEGINN, 1, false, "Steht nach „seit dem“, „ab dem“ oder „Beginn“");
            }
            if ("KUENDIGUNGSBESTAETIGUNG".equals(typ)) finden(l, text, "KASSE", KASSE, 1, false, "Name einer Krankenkasse im Text");
        }
        return l;
    }

    private static void finden(List<Angabe> l, String text, String feld, Pattern p, int gruppe, boolean knapp, String begruendung) {
        Angabe a = erste(text, feld, p, gruppe, knapp, begruendung);
        if (a != null) l.add(a);
    }

    private static Angabe erste(String text, String feld, Pattern p, int gruppe, boolean knapp, String begruendung) {
        Matcher m = p.matcher(text);
        if (!m.find()) return null;
        String wert = m.group(gruppe).replaceAll("\\s+", " ").strip();
        if (feld.endsWith("DATUM") || "GUELTIG_BIS".equals(feld) || "BEGINN".equals(feld)) wert = wert.replace(" ", "");
        String fundstelle = knapp ? FELDER.get(feld) + ": " + wert : umfeld(text, m.start(gruppe), m.end(gruppe));
        return new Angabe(feld, FELDER.get(feld), wert, fundstelle, begruendung);
    }

    private static Angabe anschrift(String text) {
        Matcher h = ANSCHRIFT_HINWEIS.matcher(text);
        int ab = h.find() ? h.start() : 0;
        Matcher m = ANSCHRIFT.matcher(text);
        if (!m.find(ab) && !(ab > 0 && m.find(0))) return null;
        String wert = m.group(1).strip() + ", " + m.group(2) + " " + m.group(3);
        return new Angabe("ANSCHRIFT", FELDER.get("ANSCHRIFT"), wert, umfeld(text, m.start(), m.end()),
                ab > 0 ? "Straße mit Hausnummer, Postleitzahl und Ort nach „" + h.group(1) + "“" : "Straße mit Hausnummer, Postleitzahl und Ort");
    }

    static String umfeld(String text, int start, int ende) {
        int a = Math.max(0, start - UMFELD);
        int e = Math.min(text.length(), ende + UMFELD);
        while (a > 0 && !Character.isWhitespace(text.charAt(a - 1))) a--;
        while (e < text.length() && !Character.isWhitespace(text.charAt(e))) e++;
        return (a > 0 ? "… " : "") + text.substring(a, e).replaceAll("\\s+", " ").strip() + (e < text.length() ? " …" : "");
    }

    /** IBAN-Prüfziffer nach ISO 13616 (Modulo 97) */
    public static boolean ibanGueltig(String iban) {
        String s = iban.replace(" ", "").toUpperCase(Locale.ROOT);
        if (!s.matches("[A-Z]{2}\\d{2}[A-Z0-9]{10,30}")) return false;
        String umgestellt = s.substring(4) + s.substring(0, 4);
        StringBuilder z = new StringBuilder();
        for (char c : umgestellt.toCharArray()) z.append(Character.isLetter(c) ? String.valueOf(c - 'A' + 10) : String.valueOf(c));
        return new BigInteger(z.toString()).mod(BigInteger.valueOf(97)).intValue() == 1;
    }

    private static String gruppiert(String iban) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < iban.length(); i++) {
            if (i > 0 && i % 4 == 0) b.append(' ');
            b.append(iban.charAt(i));
        }
        return b.toString();
    }

    private static double runden(double d) {
        return Math.round(d * 1000) / 1000.0;
    }

    private static Map<String, String> feldnamen(String... p) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < p.length; i += 2) m.put(p[i], p[i + 1]);
        return java.util.Collections.unmodifiableMap(m);
    }
}
