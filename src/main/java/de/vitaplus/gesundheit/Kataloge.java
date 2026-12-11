package de.vitaplus.gesundheit;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.regelwerk.Fachwerte;
import de.vitaplus.regelwerk.Grenzwerte;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Feste Kataloge (Arztsuche, Gesundheitskurse, Leistungen A–Z) aus {@code kataloge/}. */
@Component
public class Kataloge {

    private final List<ObjectNode> aerzte;
    private final List<ObjectNode> kurse;
    private final List<ObjectNode> leistungen;
    private final Zeit zeit;
    private static final Pattern PLATZHALTER = Pattern.compile("\\{([a-zA-Z.]+)}");

    public Kataloge(JsonMapper json, Zeit zeit) {
        this.zeit = zeit;
        this.aerzte = lesen(json, "kataloge/aerzte.json");
        this.kurse = lesen(json, "kataloge/kurse.json");
        this.leistungen = lesen(json, "kataloge/leistungen.json");
    }

    private static List<ObjectNode> lesen(JsonMapper json, String pfad) {
        try (InputStream in = new ClassPathResource(pfad).getInputStream()) {
            List<ObjectNode> l = new ArrayList<>();
            for (JsonNode n : json.readTree(in)) l.add((ObjectNode) n);
            return List.copyOf(l);
        } catch (IOException e) {
            throw new UncheckedIOException("Katalog nicht lesbar: " + pfad, e);
        }
    }

    public List<ObjectNode> aerzte() {
        return aerzte;
    }

    public List<ObjectNode> kurse() {
        return kurse;
    }

    /**
     * Leistungen A–Z mit Anspruch je Tarif, Suchbegriffen und Lebenslagen. Platzhalter wie {@code {kinderkrankengeld.tageJeKind}}
     * im Text werden mit den Werten des laufenden Jahres aus der Jahrestabelle und den Fachwerten gefüllt.
     */
    public List<ObjectNode> leistungen() {
        Map<String, String> werte = werte();
        return leistungen.stream().map(l -> {
            String text = l.path("text").asString("");
            if (!text.contains("{")) return l;
            Matcher m = PLATZHALTER.matcher(text);
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                String w = werte.get(m.group(1));
                if (w == null) throw new IllegalStateException("Unbekannter Platzhalter im Leistungskatalog: " + m.group());
                m.appendReplacement(sb, Matcher.quoteReplacement(w));
            }
            m.appendTail(sb);
            ObjectNode o = l.deepCopy();
            o.put("text", sb.toString());
            return o;
        }).toList();
    }

    private Map<String, String> werte() {
        Grenzwerte.Jahreswerte gw = Grenzwerte.fuer(zeit.heute());
        Grenzwerte.Kinderkrankengeld kkg = gw.kinderkrankengeld();
        return Map.of("kinderkrankengeld.jahr", String.valueOf(gw.jahr()),
                "kinderkrankengeld.altersgrenze", String.valueOf(Fachwerte.KINDERKRANKENGELD_ALTERSGRENZE),
                "kinderkrankengeld.tageJeKind", String.valueOf(kkg.tageJeKind()),
                "kinderkrankengeld.tageJeKindAlleinerziehend", String.valueOf(kkg.tageJeKindAlleinerziehend()),
                "kinderkrankengeld.tageGesamt", String.valueOf(kkg.tageGesamt()),
                "kinderkrankengeld.tageGesamtAlleinerziehend", String.valueOf(kkg.tageGesamtAlleinerziehend()),
                "kinderkrankengeld.prozent", String.valueOf(Fachwerte.KINDERKRANKENGELD_PROZENT),
                "kinderkrankengeld.hoechstbetragTag", JsWerte.euro(gw.kinderkrankengeldHoechstbetragTag()));
    }
}
