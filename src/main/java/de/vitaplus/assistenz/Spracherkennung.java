package de.vitaplus.assistenz;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Erkennt die Sprache eines Textes an der Schrift (arabisch, kyrillisch) und an typischen kurzen Wörtern und Sonderzeichen. Die
 * Begründung nennt die gefundenen Merkmale. Erkannt werden die Sprachen, für die es freigegebene Textbausteine gibt.
 */
public final class Spracherkennung {

    private Spracherkennung() {
    }

    public static final Map<String, String> SPRACHEN = sprachen();

    private static Map<String, String> sprachen() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("de", "Deutsch");
        m.put("en", "Englisch");
        m.put("tr", "Türkisch");
        m.put("ar", "Arabisch");
        m.put("ru", "Russisch");
        m.put("uk", "Ukrainisch");
        m.put("pl", "Polnisch");
        return java.util.Collections.unmodifiableMap(m);
    }

    public record Ergebnis(String sprache, String name, boolean sicher, List<String> merkmale) {
    }

    private static final Map<String, Set<String>> MERKWOERTER = Map.of(
            "de", Set.of("ich", "und", "die", "der", "das", "nicht", "ist", "mit", "sie", "bitte", "meine", "mein", "für", "eine", "ein", "habe", "können", "wir"),
            "en", Set.of("the", "and", "is", "my", "please", "you", "your", "with", "have", "for", "not", "would", "could", "can", "dear", "regards", "i"),
            "tr", Set.of("ve", "bir", "bu", "için", "ben", "benim", "lütfen", "merhaba", "teşekkür", "ederim", "nasıl", "değil", "var", "yok", "sigorta", "kartı"),
            "pl", Set.of("i", "jest", "nie", "się", "moja", "mój", "proszę", "dzień", "dobry", "dziękuję", "czy", "mam", "jak", "ubezpieczenie", "karta", "że"));

    private static final Pattern ARABISCH = Pattern.compile("[\\u0600-\\u06FF]");
    private static final Pattern KYRILLISCH = Pattern.compile("[\\u0400-\\u04FF]");
    private static final Pattern UKRAINISCH = Pattern.compile("[іїєґІЇЄҐ]");
    private static final Pattern RUSSISCH = Pattern.compile("[ыэъЫЭЪё]");
    private static final Pattern TUERKISCH = Pattern.compile("[ğşıİĞŞ]");
    private static final Pattern POLNISCH = Pattern.compile("[ąęłńśźżĄĘŁŃŚŹŻ]");
    private static final Pattern DEUTSCH = Pattern.compile("[äöüßÄÖÜ]");
    private static final Pattern WORT = Pattern.compile("[\\p{L}]+");

    public static Ergebnis erkennen(String text) {
        String s = text == null ? "" : text;
        int arab = zaehlen(ARABISCH, s), kyr = zaehlen(KYRILLISCH, s);
        if (arab > 10 && arab >= kyr) return new Ergebnis("ar", SPRACHEN.get("ar"), true, List.of("arabische Schrift"));
        if (kyr > 10) {
            List<String> zeichen = treffer(UKRAINISCH, s);
            if (!zeichen.isEmpty()) return new Ergebnis("uk", SPRACHEN.get("uk"), true, List.of("kyrillische Schrift", "Buchstaben " + String.join(" ", zeichen)));
            List<String> ru = treffer(RUSSISCH, s);
            return new Ergebnis("ru", SPRACHEN.get("ru"), true, ru.isEmpty() ? List.of("kyrillische Schrift") : List.of("kyrillische Schrift", "Buchstaben " + String.join(" ", ru)));
        }
        Map<String, List<String>> funde = new LinkedHashMap<>();
        Matcher m = WORT.matcher(s);
        while (m.find()) {
            String w = m.group().toLowerCase(Locale.ROOT);
            for (Map.Entry<String, Set<String>> e : MERKWOERTER.entrySet()) {
                List<String> l = funde.computeIfAbsent(e.getKey(), k -> new ArrayList<>());
                if (e.getValue().contains(w) && !l.contains(w)) l.add(w);
            }
        }
        Map<String, Integer> punkte = new LinkedHashMap<>();
        for (String sp : List.of("de", "en", "tr", "pl")) punkte.put(sp, funde.getOrDefault(sp, List.of()).size() * 2);
        punkte.merge("tr", zaehlen(TUERKISCH, s) * 3, Integer::sum);
        punkte.merge("pl", zaehlen(POLNISCH, s) * 3, Integer::sum);
        punkte.merge("de", Math.min(zaehlen(DEUTSCH, s), 3), Integer::sum);
        String beste = "de";
        for (Map.Entry<String, Integer> e : punkte.entrySet()) if (e.getValue() > punkte.get(beste)) beste = e.getKey();
        final String b = beste;
        int zweite = punkte.entrySet().stream().filter(e -> !e.getKey().equals(b)).mapToInt(Map.Entry::getValue).max().orElse(0);
        List<String> merkmale = new ArrayList<>();
        List<String> w = funde.getOrDefault(beste, List.of());
        if (!w.isEmpty()) merkmale.add("Wörter " + String.join(", ", w.subList(0, Math.min(5, w.size()))));
        List<String> z = treffer("tr".equals(beste) ? TUERKISCH : "pl".equals(beste) ? POLNISCH : "de".equals(beste) ? DEUTSCH : null, s);
        if (!z.isEmpty()) merkmale.add("Buchstaben " + String.join(" ", z));
        boolean sicher = punkte.get(beste) >= 4 && punkte.get(beste) >= 2 * zweite;
        return new Ergebnis(beste, SPRACHEN.get(beste), sicher, merkmale);
    }

    private static int zaehlen(Pattern p, String s) {
        int n = 0;
        Matcher m = p.matcher(s);
        while (m.find()) n++;
        return n;
    }

    private static List<String> treffer(Pattern p, String s) {
        List<String> l = new ArrayList<>();
        if (p == null) return l;
        Matcher m = p.matcher(s);
        while (m.find() && l.size() < 4) if (!l.contains(m.group())) l.add(m.group());
        return l;
    }
}
