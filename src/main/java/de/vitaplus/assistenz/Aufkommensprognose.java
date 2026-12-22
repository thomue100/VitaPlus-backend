package de.vitaplus.assistenz;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * Prognose eines Tagesaufkommens (Kontakte je Arbeitstag) aus dem Verlauf – erklärbar in vier Zahlen: Grundniveau, Entwicklung
 * zum Vorjahr, Wochentagsfaktor und Monatsfaktor. Lokal, ohne lernende Blackbox:
 * <ul>
 * <li>Wochentag: Mittel je Wochentag der letzten 26 Wochen geteilt durch das Gesamtmittel.</li>
 * <li>Monat: aus den letzten 12 Monaten (um Wochentag und Entwicklung bereinigt) je Monat geteilt durch das Jahresmittel – erst ab
 * {@value #MIN_TAGE_SAISON} Tagen Verlauf, sonst 1.</li>
 * <li>Entwicklung: die letzten 12 Wochen im Vergleich zu denselben Wochen ein Jahr zuvor (bereinigt um den Wochentag), höchstens
 * ±{@value #MAX_ENTWICKLUNG_PROZENT} % im Jahr.</li>
 * <li>Grundniveau: Mittel der letzten 4 Wochen, bereinigt um Wochentag und Monat.</li>
 * </ul>
 * Die Spanne und die Güte kommen aus einem Rückblick: Das Verfahren rechnet von drei früheren Stichtagen jeweils vier Wochen voraus
 * und vergleicht mit dem tatsächlichen Aufkommen (10 %- und 90 %-Quantil des Verhältnisses Ist zu Prognose).
 */
public final class Aufkommensprognose {

    private Aufkommensprognose() {
    }

    public static final String VERFAHREN = "Aufkommensprognose Version 1 (Wochentag × Monat × Entwicklung, Rückblick über 12 Wochen)";
    public static final int MIN_TAGE_SAISON = 330;
    public static final int MAX_ENTWICKLUNG_PROZENT = 15;
    private static final int WOCHEN_WOCHENTAG = 26;
    private static final int TAGE_NIVEAU = 28;
    private static final int TAGE_ENTWICKLUNG = 84;
    private static final int RUECKBLICK_HORIZONT = 28;
    private static final int RUECKBLICK_STICHTAGE = 3;

    /** Die Bestandteile des Modells – zugleich die Begründung. */
    public record Erklaerung(double niveau, double entwicklungProJahr, Map<DayOfWeek, Double> wochentag, Map<Integer, Double> monat,
                             boolean mitSaison, boolean mitEntwicklung, int tageGrundlage) {
    }

    public record Tag(LocalDate tag, double wert, double unten, double oben) {
    }

    public record Rueckblick(LocalDate tag, double prognose, double ist) {
    }

    /**
     * @param abweichungProzent mittlere absolute Abweichung im Rückblick in Prozent (null, wenn der Verlauf dafür nicht reicht)
     * @param faktorUnten       Verhältnis Ist/Prognose, das im Rückblick in 10 % der Fälle unterschritten wurde
     * @param faktorOben        Verhältnis Ist/Prognose, das im Rückblick in 10 % der Fälle überschritten wurde
     */
    public record Ergebnis(List<Tag> tage, Erklaerung erklaerung, Double abweichungProzent, double faktorUnten, double faktorOben,
                           List<Rueckblick> rueckblick) {
    }

    private record Modell(double niveau, LocalDate bezug, double entwicklung, Map<DayOfWeek, Double> wochentag, Map<Integer, Double> monat,
                          boolean mitSaison, boolean mitEntwicklung, int tage) {

        double vorhersage(LocalDate d) {
            double jahre = ChronoUnit.DAYS.between(bezug, d) / 365.0;
            return Math.max(0, niveau * Math.pow(1 + entwicklung, jahre) * wochentag.getOrDefault(d.getDayOfWeek(), 1.0) * monat.getOrDefault(d.getMonthValue(), 1.0));
        }
    }

    private static double mittel(List<Double> l) {
        return l.isEmpty() ? 0 : l.stream().mapToDouble(Double::doubleValue).sum() / l.size();
    }

    /** Modell aus dem Verlauf bis einschließlich {@code bis}. */
    private static Modell anpassen(NavigableMap<LocalDate, Double> alle, LocalDate bis) {
        NavigableMap<LocalDate, Double> v = alle.headMap(bis, true);
        if (v.isEmpty()) return new Modell(0, bis, 0, Map.of(), Map.of(), false, false, 0);
        int tage = (int) ChronoUnit.DAYS.between(v.firstKey(), bis) + 1;

        // Wochentag
        NavigableMap<LocalDate, Double> jung = v.tailMap(bis.minusWeeks(WOCHEN_WOCHENTAG), false);
        double gesamt = mittel(new ArrayList<>(jung.values()));
        Map<DayOfWeek, List<Double>> jeTag = new EnumMap<>(DayOfWeek.class);
        jung.forEach((d, y) -> jeTag.computeIfAbsent(d.getDayOfWeek(), k -> new ArrayList<>()).add(y));
        Map<DayOfWeek, Double> wt = new EnumMap<>(DayOfWeek.class);
        jeTag.forEach((t, l) -> wt.put(t, gesamt > 0 ? mittel(l) / gesamt : 1.0));

        // Entwicklung zum Vorjahr (bereinigt um den Wochentag)
        double entwicklung = 0;
        boolean mitEntwicklung = false;
        LocalDate abJetzt = bis.minusDays(TAGE_ENTWICKLUNG);
        List<Double> jetzt = new ArrayList<>(), vorjahr = new ArrayList<>();
        v.tailMap(abJetzt, false).forEach((d, y) -> jetzt.add(y / wt.getOrDefault(d.getDayOfWeek(), 1.0)));
        v.subMap(abJetzt.minusDays(365), false, bis.minusDays(365), true).forEach((d, y) -> vorjahr.add(y / wt.getOrDefault(d.getDayOfWeek(), 1.0)));
        if (jetzt.size() >= 20 && vorjahr.size() >= 20 && mittel(vorjahr) > 0) {
            double grenze = MAX_ENTWICKLUNG_PROZENT / 100.0;
            entwicklung = Math.max(-grenze, Math.min(grenze, mittel(jetzt) / mittel(vorjahr) - 1));
            mitEntwicklung = true;
        }

        // Monat (letzte 12 Monate, bereinigt um Wochentag und Entwicklung)
        Map<Integer, Double> monat = new TreeMap<>();
        boolean mitSaison = tage >= MIN_TAGE_SAISON;
        if (mitSaison) {
            Map<Integer, List<Double>> jeMonat = new TreeMap<>();
            List<Double> alleWerte = new ArrayList<>();
            final double e = entwicklung;
            v.tailMap(bis.minusDays(365), false).forEach((d, y) -> {
                double z = y / wt.getOrDefault(d.getDayOfWeek(), 1.0) / Math.pow(1 + e, -ChronoUnit.DAYS.between(d, bis) / 365.0);
                jeMonat.computeIfAbsent(d.getMonthValue(), k -> new ArrayList<>()).add(z);
                alleWerte.add(z);
            });
            double jahr = mittel(alleWerte);
            jeMonat.forEach((m, l) -> monat.put(m, jahr > 0 && l.size() >= 5 ? mittel(l) / jahr : 1.0));
        }

        // Grundniveau (letzte 4 Wochen, bereinigt), bezogen auf die Mitte des Zeitraums
        List<Double> niveau = new ArrayList<>();
        v.tailMap(bis.minusDays(TAGE_NIVEAU), false).forEach((d, y) -> niveau.add(y / wt.getOrDefault(d.getDayOfWeek(), 1.0) / monat.getOrDefault(d.getMonthValue(), 1.0)));
        return new Modell(mittel(niveau), bis.minusDays(TAGE_NIVEAU / 2), entwicklung, wt, monat, mitSaison, mitEntwicklung, tage);
    }

    private static double quantil(List<Double> sortiert, double q) {
        if (sortiert.isEmpty()) return 1;
        double pos = q * (sortiert.size() - 1);
        int i = (int) Math.floor(pos);
        double rest = pos - i;
        return i + 1 < sortiert.size() ? sortiert.get(i) * (1 - rest) + sortiert.get(i + 1) * rest : sortiert.get(i);
    }

    /**
     * @param verlauf  Aufkommen je Arbeitstag (nur Tage mit Betrieb), bis einschließlich {@code stichtag}
     * @param zieltage die Arbeitstage, für die vorhergesagt wird
     */
    public static Ergebnis prognostizieren(Map<LocalDate, Double> verlauf, List<LocalDate> zieltage, LocalDate stichtag) {
        NavigableMap<LocalDate, Double> v = new TreeMap<>(verlauf);
        // Rückblick: von früheren Stichtagen aus vorhersagen und mit dem Ist vergleichen
        List<Double> verhaeltnis = new ArrayList<>(), abweichung = new ArrayList<>();
        List<Rueckblick> rueckblick = new ArrayList<>();
        for (int i = RUECKBLICK_STICHTAGE; i >= 1; i--) {
            LocalDate ab = stichtag.minusDays((long) RUECKBLICK_HORIZONT * i);
            if (v.headMap(ab, true).size() < 60) continue;
            Modell m = anpassen(v, ab);
            for (var e : v.subMap(ab, false, ab.plusDays(RUECKBLICK_HORIZONT), true).entrySet()) {
                double p = m.vorhersage(e.getKey());
                if (p <= 0) continue;
                verhaeltnis.add(e.getValue() / p);
                abweichung.add(Math.abs(e.getValue() - p) / Math.max(1, e.getValue()));
                if (i == 1) rueckblick.add(new Rueckblick(e.getKey(), p, e.getValue()));
            }
        }
        verhaeltnis.sort(Double::compare);
        double unten = Math.min(0.95, quantil(verhaeltnis, 0.1)), oben = Math.max(1.05, quantil(verhaeltnis, 0.9));
        Double mape = abweichung.size() >= 10 ? Math.round(mittel(abweichung) * 1000) / 10.0 : null;

        Modell m = anpassen(v, stichtag);
        List<Tag> tage = new ArrayList<>();
        for (LocalDate d : zieltage) {
            double p = m.vorhersage(d);
            tage.add(new Tag(d, p, p * unten, p * oben));
        }
        Erklaerung e = new Erklaerung(m.niveau(), m.entwicklung(), m.wochentag(), m.monat(), m.mitSaison(), m.mitEntwicklung(), m.tage());
        return new Ergebnis(tage, e, mape, unten, oben, rueckblick);
    }

    // ------------------------------------------------------------------ Personalbedarf (Erlang C)

    /**
     * Erlang C: Wahrscheinlichkeit, dass ein Anruf warten muss, bei {@code plaetze} besetzten Plätzen und einem Angebot von
     * {@code erlang} (Anrufe je Stunde × Bearbeitungszeit in Stunden).
     */
    static double wartewahrscheinlichkeit(int plaetze, double erlang) {
        if (plaetze <= erlang) return 1;
        double b = 1;
        for (int n = 1; n <= plaetze; n++) b = erlang * b / (n + erlang * b);
        return plaetze * b / (plaetze - erlang * (1 - b));
    }

    /** Anteil der Anrufe, die innerhalb von {@code sekunden} angenommen werden. */
    public static double servicelevel(int plaetze, double erlang, double bearbeitungSek, int sekunden) {
        if (plaetze <= erlang) return 0;
        return 1 - wartewahrscheinlichkeit(plaetze, erlang) * Math.exp(-(plaetze - erlang) * sekunden / bearbeitungSek);
    }

    /** Kleinste Zahl besetzter Plätze, mit der das Servicelevel-Ziel (Anteil in Prozent innerhalb von Sekunden) erreicht wird. */
    public static int plaetze(double anrufeJeStunde, double bearbeitungSek, int zielProzent, int sekunden) {
        if (anrufeJeStunde <= 0) return 0;
        double erlang = anrufeJeStunde * bearbeitungSek / 3600.0;
        int n = Math.max(1, (int) Math.floor(erlang) + 1);
        while (servicelevel(n, erlang, bearbeitungSek, sekunden) * 100 < zielProzent && n < 1000) n++;
        return n;
    }
}
