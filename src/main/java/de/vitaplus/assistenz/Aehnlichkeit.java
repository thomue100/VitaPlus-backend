package de.vitaplus.assistenz;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import de.vitaplus.assistenz.Textaufbereitung.Wort;

/**
 * Inhaltliche Ähnlichkeit zweier Texte: Kosinus der Wortvektoren (gedämpfte Häufigkeit der Grundformen). Die Begründung nennt die
 * gemeinsamen Wörter, die am meisten beitragen.
 */
public final class Aehnlichkeit {

    private Aehnlichkeit() {
    }

    /** Ab diesem Wert gilt ein anderer Text als möglicherweise dasselbe Anliegen. */
    public static final double DOPPEL_AB = 0.35;

    public record Ergebnis(double wert, List<String> gemeinsam) {
    }

    private static Map<String, Double> vektor(List<Wort> woerter) {
        Map<String, Integer> n = new HashMap<>();
        for (Wort w : woerter) n.merge(w.grundform(), 1, Integer::sum);
        Map<String, Double> v = new HashMap<>();
        n.forEach((k, a) -> v.put(k, 1 + Math.log(a)));
        return v;
    }

    public static Ergebnis vergleichen(String a, String b) {
        return vergleichen(Textaufbereitung.woerter(a), Textaufbereitung.woerter(b));
    }

    /** Ab diesem Wert passt eine Fassung in einer weiteren Sprache (Vergleich der Wortstämme, Fassungen sind länger als Anfragen). */
    public static final double STAEMME_AB = 0.2;

    /** Ähnlichkeit über Wortstämme – für Texte in anderen Sprachen als Deutsch (siehe {@link Textaufbereitung#staemme}). */
    public static Ergebnis vergleichenStaemme(String a, String b) {
        return vergleichen(Textaufbereitung.staemme(a), Textaufbereitung.staemme(b));
    }

    private static Ergebnis vergleichen(List<Wort> wa, List<Wort> wb) {
        Map<String, Double> va = vektor(wa), vb = vektor(wb);
        double skalar = 0, la = 0, lb = 0;
        Map<String, Double> beitrag = new HashMap<>();
        for (Map.Entry<String, Double> e : va.entrySet()) {
            la += e.getValue() * e.getValue();
            Double x = vb.get(e.getKey());
            if (x != null) {
                skalar += e.getValue() * x;
                beitrag.put(e.getKey(), e.getValue() * x);
            }
        }
        for (double x : vb.values()) lb += x * x;
        double wert = la == 0 || lb == 0 ? 0 : skalar / Math.sqrt(la * lb);
        Map<String, String> schreibweise = new HashMap<>();
        for (Wort w : wa) schreibweise.putIfAbsent(w.grundform(), w.text());
        List<String> gemeinsam = new ArrayList<>(beitrag.entrySet().stream().sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .limit(4).map(e -> schreibweise.get(e.getKey())).distinct().toList());
        return new Ergebnis(Math.round(wert * 100) / 100.0, gemeinsam);
    }
}
