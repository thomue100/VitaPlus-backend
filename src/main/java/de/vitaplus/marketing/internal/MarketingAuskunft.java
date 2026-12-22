package de.vitaplus.marketing.internal;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Kundenauskunft;
import de.vitaplus.marketing.Marketing;
import de.vitaplus.marketing.Marketingregeln;
import org.springframework.stereotype.Component;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Auskunft und Umsetzung von Betroffenenrechten für Marketingdaten: Widerspruch und Versandprotokoll. */
@Component
class MarketingAuskunft implements Kundenauskunft {

    private final MarketingRepository repo;
    private final Marketing marketing;

    MarketingAuskunft(MarketingRepository repo, Marketing marketing) {
        this.repo = repo;
        this.marketing = marketing;
    }

    @Override
    public List<Bereich> fuer(String kundenId) {
        List<ObjectNode> versand = repo.versandAn(kundenId);
        boolean widerspruch = marketing.widerspruch(kundenId);
        if (versand.isEmpty() && !widerspruch) return List.of();
        List<String> e = new ArrayList<>();
        e.add(widerspruch ? "Widerspruch gegen Informationen: ja – keine Werbung und keine Informationen" : "Widerspruch gegen Informationen: nein");
        if (!versand.isEmpty()) {
            Map<String, Integer> kanaele = new TreeMap<>();
            for (ObjectNode v : versand) kanaele.merge(Marketingregeln.KANAELE.getOrDefault(v.path("kanal").asString(""), v.path("kanal").asString("")), 1, Integer::sum);
            List<String> tage = versand.stream().map(v -> v.path("am").asString("")).filter(s -> s.length() >= 10).map(s -> s.substring(0, 10)).sorted().toList();
            e.add(versand.size() + (versand.size() == 1 ? " Nachricht" : " Nachrichten") + " aus Kampagnen"
                    + (tage.isEmpty() ? "" : " vom " + Datum.format(tage.getFirst()) + " bis " + Datum.format(tage.getLast())) + " – "
                    + String.join(", ", kanaele.entrySet().stream().map(x -> x.getKey() + " " + x.getValue()).toList()));
        }
        return List.of(new Bereich("MARKETING", "Marketing", "Information über Angebote der Krankenkasse auf Grundlage der Einwilligung",
                "Art. 6 Abs. 1 Buchst. a DSGVO (Einwilligung), Art. 7 Abs. 1 DSGVO (Nachweis), § 7 UWG", "keine Weitergabe; Versand über Postfach, E-Mail oder Brief",
                "Versandprotokoll 24 Monate (Löschkonzept)", "Einwilligungen der Person in der Online-Geschäftsstelle", e, false,
                "Das Versandprotokoll weist die Einwilligung nach (Art. 7 Abs. 1 DSGVO) und wird nach 24 Monaten gelöscht; weitere Werbung wird durch Widerspruch ausgeschlossen"));
    }

    @Override
    public List<String> umsetzen(String kundenId, String art, String anfrageId, Benutzer b) {
        if (!List.of("LOESCHUNG", "EINSCHRAENKUNG", "WIDERSPRUCH").contains(art)) return List.of();
        try {
            if (marketing.widerspruch(kundenId)) return List.of("Marketing: Widerspruch gegen Informationen bestand bereits.");
            marketing.widerspruchSetzen(kundenId, true, "Datenschutz", b);
            return List.of("Marketing: Widerspruch gegen Informationen eingetragen – keine weitere Werbung.");
        } catch (ApiFehler e) {
            return List.of();
        }
    }
}
