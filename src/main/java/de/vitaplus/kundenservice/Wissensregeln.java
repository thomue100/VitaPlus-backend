package de.vitaplus.kundenservice;

import java.text.Normalizer;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Kalender;
import tools.jackson.databind.JsonNode;

/**
 * Fachliche Regeln des Wissensmanagements (VitaSale Modul 7, Pflichtenheft Abschnitt 9): Artikelarten, Zielrollen, Regionen,
 * Status der Fassungen, Grenzwerte, Prüfung einer Fassung und die Suche.
 *
 * Jede inhaltliche Änderung ist eine neue Fassung, die erst nach Freigabe durch eine zweite Person gilt. Eine Fassung gilt in
 * ihrem Gültigkeitszeitraum; eine spätere Fassung beendet die vorige am Vortag ihres Beginns. Veraltet ist ein Inhalt, wenn seine
 * Gültigkeit abgelaufen ist, die regelmäßige Überprüfung überfällig ist oder ein Mitarbeitender ihn als veraltet gemeldet hat.
 */
public final class Wissensregeln {

    private Wissensregeln() {
    }

    public static final Map<String, String> ARTEN = geordnet(
            "LEISTUNG", "Leistungsinformation",
            "PROZESS", "Prozessbeschreibung",
            "LEITFADEN", "Gesprächsleitfaden",
            "ARBEITSANWEISUNG", "Arbeitsanweisung",
            "FAQ", "Häufige Frage",
            "RECHT", "Rechtliche Grundlage",
            "ZUSTAENDIGKEIT", "Zuständigkeitsverzeichnis");

    /** Rollen, die Wissensartikel lesen (der Auditor liest nur das Protokoll); leere Zielrollen = alle. */
    public static final Map<String, String> LESERROLLEN = geordnet(
            Benutzer.KUNDENBERATER, "Kundenberatung",
            Benutzer.SERVICECENTER, "Servicecenter",
            Benutzer.TEAMLEITER, "Teamleitung Kundenservice",
            Benutzer.WISSENSREDAKTION, "Wissensredaktion",
            Benutzer.CRM_ADMINISTRATOR, "CRM-Administration",
            Benutzer.VERTRIEB, "Vertrieb",
            Benutzer.AUSSENDIENST, "Außendienst",
            Benutzer.VERTRIEBSLEITUNG, "Vertriebsleitung",
            Benutzer.PARTNERBETREUER, "Partnerbetreuung",
            Benutzer.COMPLIANCE, "Compliance",
            Benutzer.ABRECHNUNG, "Abrechnung");

    /** Bundesländer (Kürzel wie im Kalender); leere Regionen = bundesweit. */
    public static final Map<String, String> REGIONEN = java.util.Collections.unmodifiableMap(new TreeMap<>(Kalender.LAENDER));

    public static final Map<String, String> STATUS = geordnet(
            "ENTWURF", "Entwurf",
            "ZUR_FREIGABE", "Zur Freigabe",
            "FREIGEGEBEN", "Freigegeben",
            "ERSETZT", "Ersetzt");

    public static final int MAX_TITEL = 150;
    public static final int MAX_ZUSAMMENFASSUNG = 500;
    public static final int MAX_ABSCHNITTE = 20;
    public static final int MAX_UEBERSCHRIFT = 120;
    public static final int MAX_ABSCHNITT = 4000;
    public static final int MAX_SCHLAGWOERTER = 15;
    public static final int MAX_SCHLAGWORT = 40;
    public static final int MAX_FUNDSTELLE = 300;
    public static final int MAX_HINWEIS = 1000;
    public static final int MAX_ANTWORTBAUSTEIN = 1500;
    public static final int MAX_PRUEFVERMERK = 200;

    /** Sprachen, in denen ein Antwortbaustein zusätzlich vorliegen kann (geprüfte Übersetzungen, kein maschinelles Übersetzen). */
    public static final Map<String, String> BAUSTEINSPRACHEN = bausteinsprachen();

    private static Map<String, String> bausteinsprachen() {
        Map<String, String> m = new LinkedHashMap<>(de.vitaplus.assistenz.Spracherkennung.SPRACHEN);
        m.remove("de");
        return java.util.Collections.unmodifiableMap(m);
    }

    public static final String DEMO_UEBERSETZUNG = "Demo-Übersetzung, vor Produktivsetzung vom Übersetzungsdienst prüfen";

    /** Kennung der deutschen Fassung, gegen die eine Übersetzung geprüft wurde – ändert sich der deutsche Baustein, ist sie veraltet. */
    public static String bausteinKennung(String baustein) {
        try {
            byte[] h = java.security.MessageDigest.getInstance("SHA-256").digest(baustein.strip().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(h, 0, 8);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Ist die Sprachfassung geprüft und passt sie zur aktuellen deutschen Fassung? */
    public static boolean fassungAktuell(JsonNode sprachfassung, String baustein) {
        return sprachfassung.path("geprueft").asBoolean(false) && !baustein.isEmpty()
                && bausteinKennung(baustein).equals(sprachfassung.path("basis").asString(""));
    }
    public static final int MAX_FRAGE = 300;
    public static final int MAX_BEGRUENDUNG = 1000;
    public static final int MIN_PRUEFINTERVALL = 1;
    public static final int MAX_PRUEFINTERVALL = 36;
    public static final int STANDARD_PRUEFINTERVALL = 12;

    /** Darf die Person Wissensartikel lesen? */
    public static boolean liest(Benutzer b) {
        return b != null && LESERROLLEN.containsKey(b.rolle);
    }

    /** Redaktion: Fassungen anlegen, bearbeiten, freigeben, Artikel prüfen und zurückziehen. */
    public static boolean redigiert(Benutzer b) {
        return b != null && (Benutzer.WISSENSREDAKTION.equals(b.rolle) || Benutzer.TEAMLEITER.equals(b.rolle));
    }

    /** Ist eine Fassung für die Rolle bestimmt (leere Zielrollen = alle Leserrollen)? */
    public static boolean fuerRolle(JsonNode fassung, String rolle) {
        JsonNode r = fassung.path("rollen");
        if (!r.isArray() || r.isEmpty()) return true;
        for (JsonNode x : r) if (rolle.equals(x.asString(""))) return true;
        return false;
    }

    /** Gilt die Fassung in der Region (leer = bundesweit; ohne gewählte Region gilt alles)? */
    public static boolean fuerRegion(JsonNode fassung, String region) {
        if (region == null || region.isEmpty()) return true;
        JsonNode r = fassung.path("regionen");
        if (!r.isArray() || r.isEmpty()) return true;
        for (JsonNode x : r) if (region.equals(x.asString(""))) return true;
        return false;
    }

    /** Gilt die Fassung am Tag? */
    public static boolean gilt(JsonNode fassung, LocalDate tag) {
        String ab = fassung.path("gueltigAb").asString(""), bis = fassung.path("gueltigBis").asString("");
        return !ab.isEmpty() && !LocalDate.parse(ab).isAfter(tag) && (bis.isEmpty() || !LocalDate.parse(bis).isBefore(tag));
    }

    /** Nächster Prüftermin: letzte Prüfung plus Prüfintervall in Monaten. */
    public static LocalDate naechstePruefung(LocalDate letzte, int monate) {
        return letzte.plusMonths(monate);
    }

    private static String text(JsonNode n, String feld) {
        JsonNode v = n.path(feld);
        return v.isString() ? v.asString().strip() : "";
    }

    private static LocalDate datum(JsonNode n, String feld, String fehlt, boolean pflicht) {
        String s = text(n, feld);
        if (s.isEmpty()) {
            if (pflicht) throw new ApiFehler(400, fehlt, feld);
            return null;
        }
        try {
            return LocalDate.parse(s);
        } catch (RuntimeException e) {
            throw new ApiFehler(400, "Bitte geben Sie ein gültiges Datum an.", feld);
        }
    }

    /**
     * Fassungen des Antwortbausteins in weiteren Sprachen: je Sprache höchstens eine, nur zu einem deutschen Baustein, ohne
     * Platzhalter. Beim Einreichen und Freigeben muss jede Fassung als vom Übersetzungsdienst geprüft bestätigt sein und zur
     * aktuellen deutschen Fassung passen.
     */
    /** „englische“, „türkische“ … für Sätze wie „die englische Fassung“. */
    public static String sprachAdjektiv(String sprache) {
        return BAUSTEINSPRACHEN.getOrDefault(sprache, sprache).toLowerCase(Locale.GERMAN) + "e";
    }

    static void sprachfassungenPruefen(JsonNode f, String baustein, boolean vollstaendig) {
        JsonNode l = f.path("antwortbausteinSprachen");
        if (l.isMissingNode() || l.isNull()) return;
        if (!l.isArray()) throw new ApiFehler(400, "Die Sprachfassungen sind ungültig.", "antwortbausteinSprachen");
        if (!l.isEmpty() && baustein.isEmpty()) {
            throw new ApiFehler(400, "Fassungen in weiteren Sprachen gibt es nur zu einem deutschen Antwortbaustein.", "antwortbausteinSprachen");
        }
        java.util.Set<String> schon = new java.util.HashSet<>();
        int i = 0;
        for (JsonNode x : l) {
            String sp = text(x, "sprache"), feld = "antwortbausteinSprachen." + i;
            if (!BAUSTEINSPRACHEN.containsKey(sp)) throw new ApiFehler(400, "Bitte wählen Sie die Sprache der Fassung.", feld + ".sprache");
            if (!schon.add(sp)) throw new ApiFehler(400, "Für " + BAUSTEINSPRACHEN.get(sp) + " gibt es schon eine Fassung.", feld + ".sprache");
            String t = text(x, "text");
            if (t.isEmpty()) throw new ApiFehler(400, "Bitte geben Sie die " + sprachAdjektiv(sp) + " Fassung ein oder entfernen Sie sie.", feld + ".text");
            laenge(t, MAX_ANTWORTBAUSTEIN, "Die Fassung", feld + ".text");
            if (t.matches("(?s).*[\\[\\]{}].*")) throw new ApiFehler(400, "Eine Fassung enthält keine Platzhalter in Klammern.", feld + ".text");
            laenge(text(x, "vermerk"), MAX_PRUEFVERMERK, "Der Prüfvermerk", feld + ".vermerk");
            if (vollstaendig && !x.path("geprueft").asBoolean(false)) {
                throw new ApiFehler(400, "Bitte bestätigen Sie, dass der Übersetzungsdienst die " + sprachAdjektiv(sp)
                        + " Fassung geprüft hat – oder entfernen Sie sie.", feld + ".geprueft");
            }
            if (vollstaendig && !fassungAktuell(x, baustein)) {
                throw new ApiFehler(400, "Die " + sprachAdjektiv(sp) + " Fassung passt nicht mehr zum geänderten deutschen Baustein – bitte "
                        + "vom Übersetzungsdienst prüfen lassen und erneut bestätigen oder entfernen.", feld + ".geprueft");
            }
            i++;
        }
    }

    private static void laenge(String s, int max, String bezeichnung, String feld) {
        if (s.length() > max) throw new ApiFehler(400, bezeichnung + " darf höchstens " + max + " Zeichen lang sein.", feld);
    }

    /**
     * Prüft die Felder einer Fassung. {@code vollstaendig}: beim Einreichen und Freigeben müssen alle Pflichtangaben vorliegen
     * (ein Entwurf darf unvollständig gespeichert werden, braucht aber einen Titel).
     */
    public static void fassungPruefen(String art, JsonNode f, boolean vollstaendig) {
        String titel = text(f, "titel");
        if (titel.isEmpty()) throw new ApiFehler(400, "Bitte geben Sie einen Titel an.", "titel");
        laenge(titel, MAX_TITEL, "Der Titel", "titel");
        laenge(text(f, "zusammenfassung"), MAX_ZUSAMMENFASSUNG, "Die Zusammenfassung", "zusammenfassung");
        JsonNode abschnitte = f.path("abschnitte");
        if (abschnitte.size() > MAX_ABSCHNITTE) throw new ApiFehler(400, "Höchstens " + MAX_ABSCHNITTE + " Abschnitte.", "abschnitte");
        int i = 0;
        for (JsonNode a : abschnitte) {
            laenge(text(a, "ueberschrift"), MAX_UEBERSCHRIFT, "Die Überschrift", "abschnitte." + i + ".ueberschrift");
            laenge(text(a, "text"), MAX_ABSCHNITT, "Der Abschnitt", "abschnitte." + i + ".text");
            if (vollstaendig && text(a, "text").isEmpty()) throw new ApiFehler(400, "Bitte füllen Sie den Abschnitt aus oder entfernen Sie ihn.", "abschnitte." + i + ".text");
            i++;
        }
        if (vollstaendig && abschnitte.isEmpty()) throw new ApiFehler(400, "Ein Artikel braucht mindestens einen Abschnitt.", "abschnitte");
        JsonNode sw = f.path("schlagwoerter");
        if (sw.size() > MAX_SCHLAGWOERTER) throw new ApiFehler(400, "Höchstens " + MAX_SCHLAGWOERTER + " Schlagwörter.", "schlagwoerter");
        for (JsonNode s : sw) laenge(s.asString(""), MAX_SCHLAGWORT, "Ein Schlagwort", "schlagwoerter");
        String baustein = text(f, "antwortbaustein");
        laenge(baustein, MAX_ANTWORTBAUSTEIN, "Der Antwortbaustein", "antwortbaustein");
        if (baustein.matches("(?s).*[\\[\\]{}].*")) {
            throw new ApiFehler(400, "Ein Antwortbaustein enthält keine Platzhalter in Klammern – Anrede und Gruß ergänzt die Versandvorlage.", "antwortbaustein");
        }
        sprachfassungenPruefen(f, baustein, vollstaendig);
        String fundstelle = text(f, "fundstelle");
        laenge(fundstelle, MAX_FUNDSTELLE, "Die Fundstelle", "fundstelle");
        if (vollstaendig && "RECHT".equals(art) && fundstelle.isEmpty()) {
            throw new ApiFehler(400, "Eine rechtliche Grundlage braucht die Fundstelle (Gesetz, Paragraf).", "fundstelle");
        }
        for (JsonNode r : f.path("rollen")) if (!LESERROLLEN.containsKey(r.asString(""))) throw new ApiFehler(400, "Unbekannte Rolle.", "rollen");
        for (JsonNode r : f.path("regionen")) if (!REGIONEN.containsKey(r.asString(""))) throw new ApiFehler(400, "Unbekanntes Bundesland.", "regionen");
        int h = 0;
        for (JsonNode x : f.path("regionaleHinweise")) {
            if (!REGIONEN.containsKey(text(x, "region"))) throw new ApiFehler(400, "Bitte wählen Sie das Bundesland des Hinweises.", "regionaleHinweise." + h + ".region");
            if (text(x, "text").isEmpty()) throw new ApiFehler(400, "Bitte geben Sie den regionalen Hinweis ein.", "regionaleHinweise." + h + ".text");
            laenge(text(x, "text"), MAX_HINWEIS, "Der Hinweis", "regionaleHinweise." + h + ".text");
            h++;
        }
        for (JsonNode a : f.path("bezuege").path("anliegen")) {
            if (!Kontaktregeln.ANLIEGEN.containsKey(a.asString(""))) throw new ApiFehler(400, "Unbekanntes Anliegen.", "bezuege");
        }
        JsonNode p = f.path("pruefintervallMonate");
        if (!p.isMissingNode() && !p.isNull() && (!p.isIntegralNumber() || p.asInt() < MIN_PRUEFINTERVALL || p.asInt() > MAX_PRUEFINTERVALL)) {
            throw new ApiFehler(400, "Das Prüfintervall beträgt " + MIN_PRUEFINTERVALL + " bis " + MAX_PRUEFINTERVALL + " Monate.", "pruefintervallMonate");
        }
        LocalDate ab = datum(f, "gueltigAb", "Bitte geben Sie an, ab wann die Fassung gilt.", vollstaendig);
        LocalDate bis = datum(f, "gueltigBis", "", false);
        if (ab != null && bis != null && bis.isBefore(ab)) throw new ApiFehler(400, "„Gültig bis“ liegt vor „Gültig ab“.", "gueltigBis");
    }

    // ------------------------------------------------------------------ Suche

    /** Kleinbuchstaben, Umlaute und ß ausgeschrieben, Akzente entfernt – „Zuzahlungsbefreiung“ findet „zuzahlung“, „Härtefall“ „haertefall“. */
    public static String normal(String s) {
        String x = s.toLowerCase(Locale.GERMAN).replace("ä", "ae").replace("ö", "oe").replace("ü", "ue").replace("ß", "ss");
        return Normalizer.normalize(x, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
    }

    /** Suchbegriffe: Wörter mit mindestens zwei Zeichen. */
    public static List<String> begriffe(String q) {
        if (q == null) return List.of();
        return java.util.Arrays.stream(normal(q).split("[^\\p{L}\\p{N}§]+")).filter(w -> w.length() >= 2 || w.equals("§")).toList();
    }

    /**
     * Treffergewicht einer Fassung: jeder Begriff muss vorkommen (sonst 0). Titel zählt 5, Schlagwort 3, Fundstelle 2, sonst 1.
     */
    public static int gewicht(JsonNode f, List<String> begriffe) {
        if (begriffe.isEmpty()) return 1;
        String titel = normal(text(f, "titel"));
        StringBuilder sw = new StringBuilder();
        for (JsonNode s : f.path("schlagwoerter")) sw.append(' ').append(normal(s.asString("")));
        String fund = normal(text(f, "fundstelle"));
        StringBuilder rest = new StringBuilder(normal(text(f, "zusammenfassung")));
        for (JsonNode a : f.path("abschnitte")) rest.append(' ').append(normal(text(a, "ueberschrift"))).append(' ').append(normal(text(a, "text")));
        for (JsonNode a : f.path("regionaleHinweise")) rest.append(' ').append(normal(text(a, "text")));
        int summe = 0;
        for (String b : begriffe) {
            int g = titel.contains(b) ? 5 : sw.toString().contains(b) ? 3 : fund.contains(b) ? 2 : rest.toString().contains(b) ? 1 : 0;
            if (g == 0) return 0;
            summe += g;
        }
        return summe;
    }

    private static Map<String, String> geordnet(String... paare) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < paare.length; i += 2) m.put(paare[i], paare[i + 1]);
        return java.util.Collections.unmodifiableMap(m);
    }
}
