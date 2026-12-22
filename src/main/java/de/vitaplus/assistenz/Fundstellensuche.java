package de.vitaplus.assistenz;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Sucht zu einer Frage in eigenen Worten die Abschnitte, in denen die Antwort am wahrscheinlichsten steht. Gewichtet werden die
 * Wörter der Frage nach ihrer Seltenheit in allen Abschnitten (seltene Wörter sagen mehr); Wörter im Titel oder in den
 * Schlagwörtern zählen mehr. Verwandte Wortformen gelten über einen gemeinsamen Wortanfang, typische Frageformen über eine kleine,
 * feste Liste gleichbedeutender Wörter. Ergebnis ist der Anteil der Frage, den ein Abschnitt abdeckt (0 bis 1) und die Wörter,
 * die gepasst haben – es wird kein Text erzeugt.
 */
public final class Fundstellensuche {

    private Fundstellensuche() {
    }

    /** Ab diesem Anteil gilt ein Abschnitt als Fundstelle. */
    public static final double FUNDSTELLE_AB = 0.3;

    /** Ein durchsuchbarer Abschnitt: {@code kopf} sind Titel und Schlagwörter des Dokuments, {@code text} der Abschnitt selbst. */
    public record Abschnitt(String dokument, int nr, String kopf, String text) {
    }

    public record Treffer(String dokument, int nr, double wert, List<String> woerter) {
    }

    /** Wörter, die in Fragen an das Wissen fast immer vorkommen und nichts unterscheiden. */
    private static final Set<String> FRAGEWOERTER = Set.of("kunde", "kundin", "kunden", "versicherte", "versicherter", "versicherten", "person",
            "mache", "machen", "lege", "sich", "braucht", "brauche", "tun", "gilt", "kasse", "krankenkasse", "vitaplus", "wieviel", "viel", "sein",
            "seine", "seinen", "fragt", "bekommt", "bekomme", "zeit", "gibt", "jemand", "neue", "neuen", "neuer");

    /** Typische Frageformen und Alltagswörter und das Wort, das in Artikeln dafür steht. */
    private static final Map<String, String> GLEICHBEDEUTEND = Map.ofEntries(Map.entry("hoch", "höhe"), Map.entry("lange", "dauer"),
            Map.entry("ehemann", "ehegatte"), Map.entry("ehefrau", "ehegatte"), Map.entry("mann", "ehegatte"), Map.entry("frau", "ehegatte"),
            Map.entry("mitversichert", "familienversichert"), Map.entry("mitversichern", "familienversichert"), Map.entry("tochter", "angehörige"),
            Map.entry("sohn", "angehörige"), Map.entry("mutter", "angehörige"), Map.entry("vater", "angehörige"), Map.entry("umgezogen", "umzug"),
            Map.entry("umziehen", "umzug"), Map.entry("gestiegen", "erhöhung"), Map.entry("teurer", "erhöhung"), Map.entry("beschwert", "beschwerde"),
            Map.entry("anrufer", "telefon"), Map.entry("anruf", "telefon"), Map.entry("anrufen", "telefon"), Map.entry("lege", "anlegen"),
            Map.entry("wann", "beginn"), Map.entry("kosten", "beitrag"), Map.entry("verloren", "verlust"), Map.entry("geklaut", "verlust"),
            Map.entry("gestohlen", "verlust"));

    private static final int MIN_ANFANG = 5;

    private static List<String> frage(String text) {
        StringBuilder b = new StringBuilder();
        for (String w : text.split("[^\\p{L}]+")) {
            if (w.isEmpty()) continue;
            String g = GLEICHBEDEUTEND.get(w.toLowerCase(Locale.GERMAN));
            if (g != null) b.append(g).append(' ');
            if (!FRAGEWOERTER.contains(Textaufbereitung.einheitlich(w))) b.append(w).append(' ');
        }
        return Textaufbereitung.grundformen(b.toString()).stream().distinct().toList();
    }

    private static boolean verwandt(String a, String b) {
        return a.length() >= MIN_ANFANG && b.length() >= MIN_ANFANG && (a.startsWith(b) || b.startsWith(a));
    }

    /** 1 bei gleicher Grundform, 0,7 bei gemeinsamem Wortanfang, sonst 0; liefert zusätzlich das passende Wort. */
    private static Object[] treffer(String q, Map<String, String> woerter) {
        String w = woerter.get(q);
        if (w != null) return new Object[]{1.0, w};
        for (Map.Entry<String, String> e : woerter.entrySet()) if (verwandt(q, e.getKey())) return new Object[]{0.7, e.getValue()};
        return new Object[]{0.0, null};
    }

    private static Map<String, String> woerter(String text) {
        Map<String, String> m = new LinkedHashMap<>();
        for (Textaufbereitung.Wort w : Textaufbereitung.woerter(text)) m.putIfAbsent(w.grundform(), w.text());
        return m;
    }

    /** Die besten Abschnitte, höchstens einer je Dokument, absteigend; nur Abschnitte ab {@code ab}. */
    public static List<Treffer> suchen(String frage, List<Abschnitt> abschnitte, int max, double ab) {
        List<String> q = frage(frage == null ? "" : frage);
        if (q.isEmpty() || abschnitte.isEmpty()) return List.of();
        List<Map<String, String>> alle = new ArrayList<>(), koepfe = new ArrayList<>();
        Map<String, Integer> df = new HashMap<>();
        for (Abschnitt a : abschnitte) {
            Map<String, String> w = woerter(a.kopf() + " " + a.text());
            alle.add(w);
            koepfe.add(woerter(a.kopf()));
            for (String g : w.keySet()) df.merge(g, 1, Integer::sum);
        }
        int n = abschnitte.size();
        Map<String, Double> gewicht = new HashMap<>();
        for (String w : q) {
            int d = df.getOrDefault(w, 0);
            if (d == 0) for (Map.Entry<String, Integer> e : df.entrySet()) if (verwandt(w, e.getKey())) d = Math.max(d, e.getValue());
            // Wörter, die nirgends vorkommen, können nicht helfen und senken den Anteil nur wenig
            gewicht.put(w, d == 0 ? 1.0 : Math.log(1 + (double) n / d));
        }
        double summe = gewicht.values().stream().mapToDouble(Double::doubleValue).sum();
        Map<String, Treffer> best = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            Abschnitt a = abschnitte.get(i);
            double s = 0;
            Set<String> passend = new HashSet<>();
            List<String> reihenfolge = new ArrayList<>();
            for (String w : q) {
                Object[] t = treffer(w, alle.get(i));
                double m = (double) t[0];
                if (m == 0) continue;
                if ((double) treffer(w, koepfe.get(i))[0] > 0) m *= 1.3;
                s += m * gewicht.get(w);
                if (passend.add(((String) t[1]).toLowerCase(Locale.GERMAN))) reihenfolge.add((String) t[1]);
            }
            double wert = Math.round(Math.min(1, s / summe) * 100) / 100.0;
            Treffer bisher = best.get(a.dokument());
            if (bisher == null || wert > bisher.wert()) best.put(a.dokument(), new Treffer(a.dokument(), a.nr(), wert, reihenfolge));
        }
        return best.values().stream().filter(t -> t.wert() >= ab && t.wert() > 0)
                .sorted(Comparator.comparingDouble(Treffer::wert).reversed()).limit(max).toList();
    }
}
