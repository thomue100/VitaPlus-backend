package de.vitaplus.vorgaenge;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import de.vitaplus.gemeinsam.Berichtsquelle;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Reporting (VitaSale Modul 9): Online-Anträge aus dem Portal ohne Personen – Eingang und Entscheidung je Antragsart sowie die
 * Automatisierung (Dunkelverarbeitung: regelbasiert ohne menschliche Prüfung entschieden). Titel und Inhalte bleiben außen vor.
 */
@Component
class VorgaengeBerichte implements Berichtsquelle {

    static final String VORGAENGE = "VORGAENGE", AUTOMATISIERUNG = "AUTOMATISIERUNG";
    private static final Set<String> ENTSCHIEDEN = Set.of("GENEHMIGT", "TEILWEISE_GENEHMIGT", "ABGELEHNT", "AUSGEZAHLT");
    private static final Map<String, String> ARTEN = Map.ofEntries(Map.entry("MITGLIEDSANTRAG", "Mitgliedsantrag"),
            Map.entry("KOSTENERSTATTUNG", "Kostenerstattung"), Map.entry("FAMILIENVERSICHERUNG", "Familienversicherung"),
            Map.entry("ARBEITSUNFAEHIGKEIT", "Arbeitsunfähigkeit"), Map.entry("ZAHNERSATZ", "Zahnersatz"), Map.entry("WIDERSPRUCH", "Widerspruch"),
            Map.entry("FAMILIE_FRAGEBOGEN", "Familienfragebogen"), Map.entry("BONUS_AUSZAHLUNG", "Bonusauszahlung"), Map.entry("FAHRKOSTEN", "Fahrkosten"),
            Map.entry("ZUZAHLUNGSBEFREIUNG", "Zuzahlungsbefreiung"), Map.entry("KINDERKRANKENGELD", "Kinderkrankengeld"), Map.entry("KRANKENGELD", "Krankengeld"),
            Map.entry("STAATSANGEHOERIGKEIT", "Staatsangehörigkeit"), Map.entry("ARBEITGEBERWECHSEL", "Arbeitgeberwechsel"),
            Map.entry("BESCHAEFTIGUNGSENDE", "Beschäftigungsende"), Map.entry("KUENDIGUNG", "Kündigung"), Map.entry("DIGA", "DiGA"), Map.entry("DMP", "DMP"));

    private final VorgangRepository repo;

    VorgaengeBerichte(VorgangRepository repo) {
        this.repo = repo;
    }

    @Override
    public Set<String> themen() {
        return Set.of(VORGAENGE, AUTOMATISIERUNG);
    }

    private static String t(JsonNode n, String feld) {
        JsonNode x = n.path(feld);
        return x.isMissingNode() || x.isNull() ? "" : x.asString("");
    }

    private static LocalDate datum(String s) {
        if (s == null || s.length() < 10) return null;
        try {
            return LocalDate.parse(s.substring(0, 10));
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Lesbare Antragsart ohne Titel (der kann Namen enthalten) */
    static String art(String typ) {
        if (ARTEN.containsKey(typ)) return ARTEN.get(typ);
        String s = typ.replace('_', ' ').toLowerCase();
        return s.isEmpty() ? "Sonstiger Antrag" : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    /** Dunkelverarbeitung: Spur DUNKEL (bei Altfällen ohne Spur aus der Art) und nicht zur manuellen Prüfung vorgelegt */
    private static boolean automatisch(ObjectNode v) {
        JsonNode p = v.path("verarbeitung");
        if (p.path("manuell").asBoolean(false)) return false;
        String spur = t(p, "spur");
        if (spur.isEmpty()) spur = Vorgaenge.dunkel(t(v, "typ")) ? "DUNKEL" : "SACHBEARBEITUNG";
        return "DUNKEL".equals(spur);
    }

    @Override
    public List<Fakt> fakten(String thema, LocalDate von, LocalDate bis) {
        List<Fakt> l = new ArrayList<>();
        for (ObjectNode v : repo.alle()) {
            String status = t(v, "status");
            if ("ENTWURF".equals(status) || "STORNIERT".equals(status)) continue;
            String typ = t(v, "typ");
            if (typ.isEmpty() || "INFO".equals(typ) || "WARNUNG".equals(typ)) continue;
            LocalDate ein = datum(t(v, "erstelltAm"));
            if (ein == null) continue;
            boolean entschieden = ENTSCHIEDEN.contains(status);
            LocalDate am = entschieden ? datum(t(v, "bescheidAm").isEmpty() ? t(v, "geaendertAm") : t(v, "bescheidAm")) : null;
            if (VORGAENGE.equals(thema)) {
                Map<String, String> m = new LinkedHashMap<>();
                m.put("quelle", "Online-Antrag");
                m.put("art", art(typ));
                m.put("abteilung", "Sachbearbeitung (Online-Anträge)");
                m.put("kanal", "Online-Geschäftsstelle");
                l.add(new Fakt(VORGAENGE, ein, m, w("eingang", 1, "faelle", 1)));
                if (am != null) l.add(new Fakt(VORGAENGE, am, m, w("abgeschlossen", 1, "dauerTage", Math.max(0, ChronoUnit.DAYS.between(ein, am)), "faelle", 1)));
            } else if (AUTOMATISIERUNG.equals(thema) && am != null) {
                boolean auto = automatisch(v);
                Map<String, String> m = new LinkedHashMap<>();
                m.put("bereich", "Entscheidung über Online-Anträge");
                m.put("verfahren", auto ? "Dunkelverarbeitung (regelbasiert)" : "Sachbearbeitung");
                m.put("art", art(typ));
                l.add(new Fakt(AUTOMATISIERUNG, am, m, w("gesamt", 1, "automatisch", auto ? 1 : 0, "faelle", 1)));
            }
        }
        return l.stream().filter(f -> !f.tag().isBefore(von) && !f.tag().isAfter(bis)).toList();
    }

    private static Map<String, Double> w(Object... paare) {
        Map<String, Double> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < paare.length; i += 2) m.put((String) paare[i], ((Number) paare[i + 1]).doubleValue());
        return m;
    }
}
