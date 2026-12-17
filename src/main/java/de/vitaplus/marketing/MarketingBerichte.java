package de.vitaplus.marketing;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import de.vitaplus.gemeinsam.Berichtsquelle;
import de.vitaplus.marketing.internal.MarketingRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Reporting (VitaSale Modul 9): Kampagnenerfolg aus dem Versandprotokoll – je Sendung ein Fakt ohne Person (Kampagne bzw. Strecke,
 * Zweck, Kanal; zugestellt, geklickt, Zielaktion, abgemeldet). Die Mindestzahl von {@value Marketingregeln#MIN_AUSWERTUNG}
 * Empfängerinnen und Empfängern setzt das Reporting durch.
 */
@Component
class MarketingBerichte implements Berichtsquelle {

    static final String KAMPAGNEN = "KAMPAGNEN";

    private final MarketingRepository repo;
    private final Marketing marketing;

    MarketingBerichte(MarketingRepository repo, Marketing marketing) {
        this.repo = repo;
        this.marketing = marketing;
    }

    @Override
    public Set<String> themen() {
        return Set.of(KAMPAGNEN);
    }

    private static String t(JsonNode n, String feld) {
        JsonNode x = n.path(feld);
        return x.isMissingNode() || x.isNull() ? "" : x.asString("");
    }

    private static String kurz(String text) {
        int i = text.indexOf(" (");
        return i > 0 ? text.substring(0, i) : text;
    }

    @Override
    public List<Fakt> fakten(String thema, LocalDate von, LocalDate bis) {
        List<Fakt> l = new ArrayList<>();
        if (!KAMPAGNEN.equals(thema)) return l;
        for (ObjectNode v : repo.versandAlle()) {
            String am = t(v, "am");
            if (am.length() < 10) continue;
            LocalDate tag = LocalDate.parse(am.substring(0, 10));
            if (tag.isBefore(von) || tag.isAfter(bis)) continue;
            Map<String, String> m = new LinkedHashMap<>();
            m.put("kampagne", t(v, "quelleName"));
            m.put("art", "STRECKE".equals(t(v, "quelleArt")) ? "Kommunikationsstrecke" : "Kampagne");
            m.put("zweck", kurz(Marketingregeln.ZWECKE.getOrDefault(t(v, "zweck"), t(v, "zweck"))));
            m.put("kanal", Marketingregeln.KANAELE.getOrDefault(t(v, "kanal"), t(v, "kanal")));
            Map<String, Double> w = new LinkedHashMap<>();
            w.put("empfaenger", 1.0);
            w.put("geklickt", v.path("klicks").asInt(0) > 0 ? 1.0 : 0.0);
            w.put("zielaktionen", marketing.zielaktion(v) ? 1.0 : 0.0);
            w.put("abmeldungen", v.has("abgemeldetAm") ? 1.0 : 0.0);
            w.put("faelle", 1.0);
            l.add(new Fakt(KAMPAGNEN, tag, m, w));
        }
        return l;
    }
}
