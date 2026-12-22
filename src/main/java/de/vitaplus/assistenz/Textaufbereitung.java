package de.vitaplus.assistenz;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Zerlegt deutsche Texte in Wörter für die KI-Verfahren: Kleinschreibung, Umlaute vereinheitlicht, Füllwörter entfernt, einfache
 * Grundform (Endungen gekürzt) und Zerlegung zusammengesetzter Fachwörter („Mitgliedsbescheinigung“ → auch „Bescheinigung“).
 * Jedes Wort behält seine Schreibweise im Text, damit Begründungen lesbar bleiben.
 */
public final class Textaufbereitung {

    private Textaufbereitung() {
    }

    /** Ein Wort des Textes: Grundform für die Statistik und die Schreibweise im Text für Begründungen. */
    public record Wort(String grundform, String text) {
    }

    private static final Pattern WORT = Pattern.compile("[\\p{L}][\\p{L}\\-]*");

    private static final Set<String> FUELLWOERTER = Set.of("der", "die", "das", "den", "dem", "des", "ein", "eine", "einen", "einem", "einer", "eines",
            "und", "oder", "aber", "auch", "noch", "schon", "nur", "sehr", "mal", "bitte", "danke", "vielen", "dank", "gruss", "gruesse", "grussen",
            "freundlichen", "freundliche", "liebe", "lieber", "hallo", "guten", "tag", "geehrte", "geehrter", "damen", "herren",
            "ich", "mich", "mir", "mein", "meine", "meinen", "meinem", "meiner", "wir", "uns", "unser", "unsere", "sie", "ihr", "ihre", "ihnen",
            "ihren", "ihrem", "er", "es", "man", "du", "dich", "dir", "ist", "sind", "war", "waren", "bin", "bist", "hat", "habe", "haben", "hatte",
            "hatten", "wird", "werden", "wurde", "wurden", "kann", "koennen", "koennte", "konnte", "muss", "muessen", "soll", "sollen", "moechte",
            "will", "wuerde", "wuerden", "darf", "zu", "zur", "zum", "im", "in", "ins", "am", "an", "auf", "aus", "bei", "mit", "nach", "von", "vom",
            "fuer", "ueber", "unter", "vor", "bis", "seit", "durch", "gegen", "ohne", "um", "als", "wie", "wenn", "dass", "ob", "weil", "da",
            "so", "nicht", "kein", "keine", "keinen", "was", "wer", "wo", "wann", "warum", "welche", "welcher", "welches", "dieser", "diese",
            "dieses", "diesen", "jetzt", "hier", "dort", "dann", "denn", "doch", "etwas", "alle", "allem", "gerne", "gern", "einfach", "viele",
            "geht", "gibt", "machen", "frage", "fragen", "anliegen", "nachricht", "schreiben", "schreibe", "geschrieben", "info", "mfg", "vg", "lg");

    /** Grundwörter, die in zusammengesetzten Wörtern zusätzlich als eigenes Wort gelten. */
    private static final List<String> GRUNDWOERTER = List.of("bescheinigung", "karte", "beitrag", "beitraege", "versicherung", "mitgliedschaft",
            "adresse", "anschrift", "nummer", "wechsel", "kuendigung", "erhoehung", "zahlung", "rechnung", "verbindung", "bestaetigung",
            "befreiung", "antrag", "frist", "mahnung", "beschwerde", "partner", "kind", "kinder", "arbeitgeber", "konto", "lastschrift");

    private static final Pattern E_MAIL = Pattern.compile("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+");
    private static final Pattern IBAN = Pattern.compile("\\b[A-Z]{2}\\d{2}(?: ?[A-Z0-9]{4}){3,7}(?: ?[A-Z0-9]{1,4})?\\b");
    private static final Pattern VERSICHERTENNUMMER = Pattern.compile("\\b[A-Z]\\d{9}\\b");
    private static final Pattern GRUSS = Pattern.compile("(?iu)(viele|beste|freundliche|liebe|herzliche)\\s+grü(ß|ss)e|mit\\s+freundlichen\\s+grü(ß|ss)en|\\bmfg\\b");
    private static final Pattern ZAHLEN = Pattern.compile("[+]?\\d[\\d /.-]{2,}\\d");

    public static String einheitlich(String s) {
        String t = s.toLowerCase(Locale.GERMAN).replace("ä", "ae").replace("ö", "oe").replace("ü", "ue").replace("ß", "ss");
        return Normalizer.normalize(t, Normalizer.Form.NFC);
    }

    /** Grundform: häufige Endungen kürzen, solange mindestens vier Buchstaben bleiben. */
    static String grundform(String wort) {
        // Umlaute für die Grundform zusammenführen („Beiträge“ wie „Beitrag“)
        String w = wort.replace("ae", "a").replace("oe", "o").replace("ue", "u");
        for (String e : List.of("ungen", "ung", "innen", "heit", "keit", "lich", "isch", "ern", "en", "er", "es", "em", "et", "st", "e", "n", "s", "t")) {
            if (w.endsWith(e) && w.length() - e.length() >= 4) return w.substring(0, w.length() - e.length());
        }
        return w;
    }

    public static List<Wort> woerter(String text) {
        List<Wort> l = new ArrayList<>();
        if (text == null) return l;
        var m = WORT.matcher(text);
        while (m.find()) {
            String roh = m.group();
            for (String teil : roh.split("-")) {
                if (teil.length() < 3) continue;
                String e = einheitlich(teil);
                if (FUELLWOERTER.contains(e)) continue;
                l.add(new Wort(grundform(e), teil));
                for (String g : GRUNDWOERTER) {
                    if (e.length() > g.length() + 2 && e.endsWith(g)) {
                        l.add(new Wort(grundform(g), teil));
                        break;
                    }
                }
            }
        }
        return l;
    }

    // ------------------------------------------------------------------ Wortstämme für weitere Sprachen

    private static final Pattern WORT_MIT_ZEICHEN = Pattern.compile("[\\p{L}][\\p{L}\\p{M}]*");
    private static final Pattern ARABISCHER_ARTIKEL = Pattern.compile("^(وال|بال|فال|لل|ال)(?=.{3,})");
    /** Stammlänge: Wörter werden auf ihre ersten Buchstaben gekürzt („belgesi“, „belgenizi“ → „belge“). */
    public static final int STAMMLAENGE = 5;
    private static final Set<String> FUELLWOERTER_WEITERE = Set.of("the", "and", "you", "your", "for", "with", "please", "can", "have", "this", "that", "our",
            "will", "are", "would", "could", "thank", "thanks", "hello", "dear", "regards", "kind",
            "bir", "icin", "ben", "benim", "lutfen", "merhaba", "tesekkur", "ederim", "misiniz", "musunuz", "ile", "cok", "bana",
            "sie", "jest", "nie", "czy", "dla", "dzien", "dobry", "dziekuje", "prosze", "mam", "moje", "moj", "moja", "pozdrawiam",
            "здравствуите", "спасибо", "пожалуиста", "меня", "мне", "мои", "моя", "что", "как", "это", "для",
            "добрии", "день", "дякую", "будь", "ласка", "мене", "мені", "міи", "що", "це",
            "مرحبا", "شكرا", "هل", "من", "في", "على", "الى", "عن", "مع");

    /** Einheitliche Form für Sprachen ohne eigene Grundformbildung: klein, ohne Akzente und Vokalzeichen. */
    static String ohneZeichen(String wort) {
        return Normalizer.normalize(wort.toLowerCase(Locale.ROOT), Normalizer.Form.NFD).replaceAll("\\p{M}", "");
    }

    /**
     * Wortstämme eines Textes in beliebiger Sprache: Kleinschreibung ohne Akzente, ohne arabischen Artikel, Füllwörter entfernt, auf
     * {@value #STAMMLAENGE} Buchstaben gekürzt. Grob, aber erklärbar – für Sprachen mit vielen Endungen (Türkisch, Polnisch, Russisch …).
     */
    public static List<Wort> staemme(String text) {
        List<Wort> l = new ArrayList<>();
        if (text == null) return l;
        var m = WORT_MIT_ZEICHEN.matcher(text);
        while (m.find()) {
            String x = ARABISCHER_ARTIKEL.matcher(ohneZeichen(m.group())).replaceFirst("");
            if (x.length() < 3 || FUELLWOERTER_WEITERE.contains(x)) continue;
            l.add(new Wort(x.length() > STAMMLAENGE ? x.substring(0, STAMMLAENGE) : x, m.group()));
        }
        return l;
    }

    public static List<String> grundformen(String text) {
        return woerter(text).stream().map(Wort::grundform).toList();
    }

    private static final Pattern TELEFON = Pattern.compile("[+]?\\d[\\d /-]{6,}\\d");

    /** Enthält der Text Kennungen einer Person (E-Mail-Adresse, IBAN, Versichertennummer, Telefonnummer)? */
    public static boolean enthaeltKennungen(String text) {
        if (text == null) return false;
        return E_MAIL.matcher(text).find() || IBAN.matcher(text).find() || VERSICHERTENNUMMER.matcher(text).find() || TELEFON.matcher(text).find();
    }

    /**
     * Für Trainingsbeispiele: E-Mail-Adressen, IBAN, Versichertennummern und Zahlenfolgen ersetzen, bekannte Namen (z. B. des Absenders)
     * entfernen und alles ab der Grußformel abschneiden.
     */
    public static String pseudonymisieren(String text, List<String> namen) {
        if (text == null) return "";
        String s = text;
        var g = GRUSS.matcher(s);
        int gruss = g.find() ? g.start() : -1;
        if (gruss > 0) s = s.substring(0, Math.min(gruss, s.length()));
        s = E_MAIL.matcher(s).replaceAll("[E-Mail]");
        s = IBAN.matcher(s).replaceAll("[IBAN]");
        s = VERSICHERTENNUMMER.matcher(s).replaceAll("[Versichertennummer]");
        s = ZAHLEN.matcher(s).replaceAll("[Zahl]");
        for (String n : namen) {
            if (n == null) continue;
            for (String teil : n.split("\\s+")) {
                if (teil.length() >= 3) s = s.replaceAll("(?i)\\b" + Pattern.quote(teil) + "\\b", "[Name]");
            }
        }
        return s.strip();
    }

}
