package de.vitaplus.assistenz;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import de.vitaplus.assistenz.Textaufbereitung.Wort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Lernendes Textmodell (multinomialer Naive-Bayes-Klassifikator mit Laplace-Glättung) auf den Wörtern aus {@link Textaufbereitung}.
 * Es ordnet einen Text einer von mehreren Klassen zu, nennt die Wahrscheinlichkeit und als Begründung die Wörter, die am stärksten
 * für die gewählte Klasse sprechen. Das Modell besteht nur aus Wortzählungen und lässt sich vollständig einsehen.
 */
public final class Textmodell {

    /** Ab dieser Wahrscheinlichkeit gilt eine Einordnung als sicher; darunter bittet die Oberfläche ausdrücklich um Prüfung. */
    public static final double SICHER_AB = 0.6;

    /** Glättung (additiv) für Wörter, die in einer Klasse nicht vorkommen */
    static final double GLAETTUNG = 0.3;

    public record Beispiel(String text, String klasse) {
    }

    /**
     * @param verteilung Wahrscheinlichkeit je Klasse, absteigend
     * @param merkmale   Wörter (Schreibweise im Text), die am stärksten für die Klasse sprechen
     * @param bekannt    Anteil der Wörter des Textes, die das Modell kennt
     */
    public record Einordnung(String klasse, double wahrscheinlichkeit, Map<String, Double> verteilung, List<String> merkmale, double bekannt) {
        public boolean sicher() {
            return wahrscheinlichkeit >= SICHER_AB;
        }
    }

    private final Map<String, Integer> dokumente;
    private final Map<String, Map<String, Integer>> anzahl;
    private final Map<String, Integer> summe;
    private final Set<String> vokabular;
    private final int gesamtDokumente;

    private Textmodell(Map<String, Integer> dokumente, Map<String, Map<String, Integer>> anzahl) {
        this.dokumente = dokumente;
        this.anzahl = anzahl;
        this.summe = new HashMap<>();
        this.vokabular = new LinkedHashSet<>();
        anzahl.forEach((k, m) -> {
            summe.put(k, m.values().stream().mapToInt(Integer::intValue).sum());
            vokabular.addAll(m.keySet());
        });
        this.gesamtDokumente = dokumente.values().stream().mapToInt(Integer::intValue).sum();
    }

    public static Textmodell trainieren(List<Beispiel> beispiele) {
        Map<String, Integer> dok = new TreeMap<>();
        Map<String, Map<String, Integer>> anz = new TreeMap<>();
        for (Beispiel b : beispiele) {
            dok.merge(b.klasse(), 1, Integer::sum);
            Map<String, Integer> m = anz.computeIfAbsent(b.klasse(), k -> new TreeMap<>());
            for (String w : Textaufbereitung.grundformen(b.text())) m.merge(w, 1, Integer::sum);
        }
        if (dok.size() < 2) throw new IllegalArgumentException("Für ein Textmodell braucht es Beispiele aus mindestens zwei Klassen.");
        return new Textmodell(dok, anz);
    }

    public List<String> klassen() {
        return List.copyOf(dokumente.keySet());
    }

    public int beispiele() {
        return gesamtDokumente;
    }

    public int vokabular() {
        return vokabular.size();
    }

    private double logWort(String klasse, String wort) {
        int n = anzahl.get(klasse).getOrDefault(wort, 0);
        return Math.log((n + GLAETTUNG) / (summe.get(klasse) + GLAETTUNG * vokabular.size()));
    }

    public Einordnung einordnen(String text) {
        List<Wort> woerter = Textaufbereitung.woerter(text);
        List<Wort> bekannte = woerter.stream().filter(w -> vokabular.contains(w.grundform())).toList();
        Map<String, Double> log = new LinkedHashMap<>();
        for (String k : dokumente.keySet()) {
            double s = Math.log((double) dokumente.get(k) / gesamtDokumente);
            for (Wort w : bekannte) s += logWort(k, w.grundform());
            log.put(k, s);
        }
        double max = log.values().stream().mapToDouble(Double::doubleValue).max().orElse(0);
        double z = log.values().stream().mapToDouble(v -> Math.exp(v - max)).sum();
        Map<String, Double> vert = new LinkedHashMap<>();
        log.entrySet().stream().sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .forEach(e -> vert.put(e.getKey(), Math.exp(e.getValue() - max) / z));
        String beste = vert.keySet().iterator().next();
        // Begründung: Wörter mit dem größten Abstand zwischen der gewählten und der stärksten anderen Klasse
        Map<String, Double> gewicht = new LinkedHashMap<>();
        Map<String, String> schreibweise = new HashMap<>();
        for (Wort w : bekannte) {
            double andere = Double.NEGATIVE_INFINITY;
            for (String k : dokumente.keySet()) if (!k.equals(beste)) andere = Math.max(andere, logWort(k, w.grundform()));
            double g = logWort(beste, w.grundform()) - andere;
            if (g > 0.2) {
                gewicht.merge(w.grundform(), g, Math::max);
                schreibweise.putIfAbsent(w.grundform(), w.text());
            }
        }
        List<String> merkmale = gewicht.entrySet().stream().sorted(Map.Entry.<String, Double>comparingByValue().reversed()).limit(4)
                .map(e -> schreibweise.get(e.getKey())).distinct().toList();
        double bekanntAnteil = woerter.isEmpty() ? 0 : (double) bekannte.size() / woerter.size();
        double p = vert.get(beste);
        // Ohne bekannte Wörter entscheidet nur die Häufigkeit der Klassen – das ist keine Einordnung
        if (bekannte.isEmpty()) p = Math.min(p, 0.3);
        return new Einordnung(beste, p, vert, merkmale, bekanntAnteil);
    }

    /** Anteil richtig eingeordneter Beispiele bei k-facher Kreuzvalidierung (jedes Beispiel wird einmal ohne sich selbst geprüft). */
    public static double guete(List<Beispiel> beispiele, int k) {
        List<Beispiel> l = new ArrayList<>(beispiele);
        l.sort(Comparator.comparing(Beispiel::klasse).thenComparing(Beispiel::text));
        int richtig = 0, geprueft = 0;
        for (int f = 0; f < k; f++) {
            List<Beispiel> lernen = new ArrayList<>(), pruefen = new ArrayList<>();
            for (int i = 0; i < l.size(); i++) (i % k == f ? pruefen : lernen).add(l.get(i));
            if (pruefen.isEmpty() || lernen.stream().map(Beispiel::klasse).distinct().count() < 2) continue;
            Textmodell m = trainieren(lernen);
            for (Beispiel b : pruefen) {
                geprueft++;
                if (m.einordnen(b.text()).klasse().equals(b.klasse())) richtig++;
            }
        }
        return geprueft == 0 ? 0 : (double) richtig / geprueft;
    }

    // ------------------------------------------------------------------ Speichern

    public ObjectNode alsJson(JsonMapper json) {
        ObjectNode o = json.createObjectNode();
        o.set("dokumente", json.valueToTree(dokumente));
        o.set("woerter", json.valueToTree(anzahl));
        return o;
    }

    public static Textmodell ausJson(JsonNode n) {
        Map<String, Integer> dok = new TreeMap<>();
        n.path("dokumente").properties().forEach(e -> dok.put(e.getKey(), e.getValue().asInt()));
        Map<String, Map<String, Integer>> anz = new TreeMap<>();
        n.path("woerter").properties().forEach(e -> {
            Map<String, Integer> m = new TreeMap<>();
            e.getValue().properties().forEach(w -> m.put(w.getKey(), w.getValue().asInt()));
            anz.put(e.getKey(), m);
        });
        return new Textmodell(dok, anz);
    }
}
