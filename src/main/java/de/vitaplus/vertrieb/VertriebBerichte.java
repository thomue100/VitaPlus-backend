package de.vitaplus.vertrieb;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import de.vitaplus.gemeinsam.Berichtsquelle;
import de.vitaplus.vertrieb.internal.LeadRepository;
import de.vitaplus.vertrieb.internal.PartnerRepository;
import de.vitaplus.vertrieb.internal.VerguetungRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Reporting (VitaSale Modul 9): Leads, Vermittlungen und Vergütungsbuchungen ohne Personen – Merkmale sind Quelle, Region,
 * Partner (Unternehmen), Partnertyp, Status und Buchungsart. Vermittelnde Personen erscheinen nie.
 */
@Component
class VertriebBerichte implements Berichtsquelle {

    static final String LEADS = "LEADS", VERMITTLUNGEN = "VERMITTLUNGEN", VERGUETUNG = "VERGUETUNG";

    private final LeadRepository leads;
    private final PartnerRepository partner;
    private final VerguetungRepository verguetung;

    VertriebBerichte(LeadRepository leads, PartnerRepository partner, VerguetungRepository verguetung) {
        this.leads = leads;
        this.partner = partner;
        this.verguetung = verguetung;
    }

    @Override
    public Set<String> themen() {
        return Set.of(LEADS, VERMITTLUNGEN, VERGUETUNG);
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

    private static void setzen(Map<String, String> m, String k, String v) {
        if (v != null && !v.isEmpty()) m.put(k, v);
    }

    /** Partner-ID → {Name, Typname} */
    private Map<String, String[]> partnerdaten() {
        Map<String, String> typen = new HashMap<>();
        for (ObjectNode x : partner.typen()) typen.put(t(x, "schluessel"), t(x, "name"));
        Map<String, String[]> m = new HashMap<>();
        for (ObjectNode p : partner.partner()) m.put(t(p, "id"), new String[] { t(p, "name"), typen.getOrDefault(t(p, "typ"), t(p, "typ")) });
        return m;
    }

    @Override
    public List<Fakt> fakten(String thema, LocalDate von, LocalDate bis) {
        List<Fakt> l = new ArrayList<>();
        Map<String, String[]> p = partnerdaten();
        switch (thema) {
            case LEADS -> {
                for (ObjectNode x : leads.alle()) {
                    LocalDate d = datum(t(x, "erstelltAm"));
                    if (d == null) continue;
                    Map<String, String> m = new LinkedHashMap<>();
                    setzen(m, "quelle", Leadregeln.QUELLEN.getOrDefault(t(x, "quelle"), t(x, "quelle")));
                    setzen(m, "region", Vertriebsgebiete.NAMEN.getOrDefault(t(x, "gebiet"), t(x, "gebiet")));
                    String[] pa = p.get(t(x, "partnerId"));
                    setzen(m, "partner", pa == null ? "Ohne Partner" : pa[0]);
                    setzen(m, "partnertyp", pa == null ? "Ohne Partner" : pa[1]);
                    setzen(m, "status", Leadregeln.STATUS.getOrDefault(t(x, "status"), t(x, "status")));
                    Map<String, Double> w = new LinkedHashMap<>();
                    w.put("leads", 1.0);
                    w.put("gewonnen", "GEWONNEN".equals(t(x, "status")) ? 1.0 : 0.0);
                    w.put("entschieden", Leadregeln.OFFEN.contains(t(x, "status")) ? 0.0 : 1.0);
                    w.put("faelle", 1.0);
                    l.add(new Fakt(LEADS, d, m, w));
                }
            }
            case VERMITTLUNGEN -> {
                for (ObjectNode v : verguetung.vermittlungen()) {
                    LocalDate d = datum(t(v, "uebermitteltAm"));
                    if (d == null) continue;
                    Map<String, String> m = new LinkedHashMap<>();
                    String[] pa = p.get(t(v, "partnerId"));
                    setzen(m, "partner", pa == null ? t(v, "partnerName") : pa[0]);
                    setzen(m, "partnertyp", pa == null ? t(v.path("stand"), "typName") : pa[1]);
                    setzen(m, "status", Verguetungsregeln.VERMITTLUNGSSTATUS.getOrDefault(t(v, "status"), t(v, "status")));
                    Map<String, Double> w = new LinkedHashMap<>();
                    w.put("vermittlungen", 1.0);
                    w.put("abgeschlossen", Verguetungsregeln.LAUFEND.contains(t(v, "status")) ? 0.0 : 1.0);
                    w.put("verguetungsfaehig", Verguetungsregeln.VERGUETET.contains(t(v, "status")) ? 1.0 : 0.0);
                    w.put("faelle", 1.0);
                    l.add(new Fakt(VERMITTLUNGEN, d, m, w));
                }
            }
            case VERGUETUNG -> {
                for (ObjectNode b : verguetung.buchungen()) {
                    LocalDate d = datum(t(b, "erstellt"));
                    if (d == null) continue;
                    String st = t(b, "status");
                    if ("ABGELEHNT".equals(st) || "ENTFALLEN".equals(st)) continue;
                    Map<String, String> m = new LinkedHashMap<>();
                    String[] pa = p.get(t(b, "partnerId"));
                    setzen(m, "partner", pa == null ? t(b, "partnerId") : pa[0]);
                    setzen(m, "partnertyp", pa == null ? "" : pa[1]);
                    setzen(m, "art", Verguetungsregeln.BUCHUNGSARTEN.getOrDefault(t(b, "art"), t(b, "art")));
                    setzen(m, "status", Verguetungsregeln.BUCHUNGSSTATUS.getOrDefault(st, st));
                    double euro = b.path("betragCent").asLong(0) / 100.0;
                    Map<String, Double> w = new LinkedHashMap<>();
                    w.put("betrag", euro);
                    w.put("abgerechnet", "ABGERECHNET".equals(st) ? euro : 0.0);
                    w.put("buchungen", 1.0);
                    w.put("faelle", 1.0);
                    l.add(new Fakt(VERGUETUNG, d, m, w));
                }
            }
            default -> {
            }
        }
        return l.stream().filter(f -> !f.tag().isBefore(von) && !f.tag().isAfter(bis)).toList();
    }
}
