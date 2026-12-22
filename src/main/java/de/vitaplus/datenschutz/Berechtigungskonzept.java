package de.vitaplus.datenschutz;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.zugang.Zugang;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Datenschutz- und Berechtigungskonzept (Pflichtenheft 12.4): Die Matrix Rolle × Datenbereich wird aus den Rollenangaben
 * ({@link Zugang.NurRolle}) der Endpunkte im laufenden System erzeugt – sie kann also nicht vom Code abweichen. Inhaltsregeln
 * innerhalb eines Bereichs (z. B. Leistungsbezug) und die Maßnahmen kommen aus dem Katalog, jeweils mit Fundstelle.
 */
@Service
public class Berechtigungskonzept {

    /** Zugriff einer Rolle auf einen Bereich */
    public static final String AENDERN = "AENDERN", LESEN = "LESEN";
    /** Rollen in der Matrix: VitaSale und Partnerportal */
    public static final List<String> ROLLEN;

    static {
        List<String> r = new ArrayList<>(Benutzer.VITASALE_ROLLEN);
        r.addAll(Benutzer.EXTERNE_ROLLEN);
        ROLLEN = List.copyOf(r);
    }

    /** Endpunkt mit Methoden und zugelassenen Rollen */
    public record Endpunkt(String pfad, Set<String> methoden, List<String> rollen, boolean oeffentlich) {
        boolean aendernd() {
            return methoden.stream().anyMatch(m -> !"GET".equals(m));
        }
    }

    private final ApplicationContext kontext;
    private final Datenschutzkatalog katalog;
    private final JsonMapper json;
    private volatile List<Endpunkt> endpunkte;

    public Berechtigungskonzept(ApplicationContext kontext, Datenschutzkatalog katalog, JsonMapper json) {
        this.kontext = kontext;
        this.katalog = katalog;
        this.json = json;
    }

    /** Alle API-Endpunkte mit ihren Rollen (einmal ermittelt) */
    public List<Endpunkt> endpunkte() {
        List<Endpunkt> e = endpunkte;
        if (e == null) {
            List<Endpunkt> l = new ArrayList<>();
            RequestMappingHandlerMapping mapping = kontext.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
            for (Map.Entry<RequestMappingInfo, HandlerMethod> x : mapping.getHandlerMethods().entrySet()) {
                RequestMappingInfo info = x.getKey();
                HandlerMethod h = x.getValue();
                Set<String> methoden = new TreeSet<>();
                for (RequestMethod m : info.getMethodsCondition().getMethods()) methoden.add(m.name());
                if (methoden.isEmpty()) methoden.add("GET");
                Zugang.NurRolle nur = h.getMethodAnnotation(Zugang.NurRolle.class);
                boolean oeffentlich = h.hasMethodAnnotation(Zugang.Oeffentlich.class);
                List<String> rollen = nur != null ? List.of(nur.value()) : List.of();
                for (String pfad : info.getPatternValues()) if (pfad.startsWith("/api/")) l.add(new Endpunkt(pfad, methoden, rollen, oeffentlich));
            }
            l.sort(Comparator.comparing(Endpunkt::pfad).thenComparing(p -> String.join(",", p.methoden())));
            endpunkte = e = List.copyOf(l);
        }
        return e;
    }

    /** Ohne Rollenangabe gilt ein Endpunkt für alle angemeldeten Mitarbeitenden (Prüfung im Dienst), nicht für externe Konten. */
    static boolean erlaubt(Endpunkt p, String rolle) {
        if (p.oeffentlich()) return false;
        if (p.rollen().isEmpty()) return !Benutzer.EXTERNE_ROLLEN.contains(rolle) && !Benutzer.VERSICHERTER.equals(rolle);
        return p.rollen().contains(rolle);
    }

    private static boolean passt(String pfad, String praefix) {
        return pfad.equals(praefix) || pfad.startsWith(praefix + "/");
    }

    /** Bereich eines Pfads: das längste passende Präfix im Katalog, sonst {@code null} */
    String bereich(String pfad) {
        String bester = null;
        int laenge = -1;
        for (JsonNode b : katalog.bereiche()) {
            for (JsonNode p : b.path("pfade")) {
                String praefix = p.asString();
                if (passt(pfad, praefix) && praefix.length() > laenge) {
                    laenge = praefix.length();
                    bester = b.path("code").asString();
                }
            }
        }
        return bester;
    }

    /** Zugriff je Bereich und Rolle: {@link #AENDERN}, {@link #LESEN} oder {@code null} */
    public Map<String, Map<String, String>> matrix() {
        Map<String, Map<String, String>> m = new LinkedHashMap<>();
        for (JsonNode b : katalog.bereiche()) m.put(b.path("code").asString(), new LinkedHashMap<>());
        for (Endpunkt p : endpunkte()) {
            String bereich = bereich(p.pfad());
            if (bereich == null) continue;
            Map<String, String> zeile = m.get(bereich);
            for (String r : ROLLEN) {
                if (!erlaubt(p, r)) continue;
                if (p.aendernd()) zeile.put(r, AENDERN);
                else zeile.putIfAbsent(r, LESEN);
            }
        }
        return m;
    }

    public ObjectNode ansicht() {
        ObjectNode o = json.createObjectNode();
        o.put("hinweis", katalog.hinweis()).put("erzeugt", Instant.now().toString());
        ArrayNode rollen = o.putArray("rollen");
        ROLLEN.forEach(rollen::add);
        Map<String, Map<String, String>> matrix = matrix();
        int gezaehlt = 0;
        ArrayNode bereiche = o.putArray("bereiche");
        for (JsonNode b : katalog.bereiche()) {
            String code = b.path("code").asString();
            ObjectNode z = bereiche.addObject();
            z.put("code", code).put("name", b.path("name").asString()).put("daten", b.path("daten").asString());
            z.set("inhaltsregeln", b.path("inhaltsregeln").deepCopy());
            ObjectNode zugriff = z.putObject("zugriff");
            matrix.get(code).forEach(zugriff::put);
            ArrayNode liste = z.putArray("endpunkte");
            for (Endpunkt p : endpunkte()) {
                if (!code.equals(bereich(p.pfad()))) continue;
                gezaehlt++;
                ObjectNode e = liste.addObject().put("pfad", p.pfad()).put("methoden", String.join(", ", p.methoden()));
                ArrayNode r = e.putArray("rollen");
                ROLLEN.stream().filter(x -> erlaubt(p, x)).forEach(r::add);
            }
        }
        o.put("endpunkte", gezaehlt);
        o.set("massnahmen", katalog.massnahmen().deepCopy());
        return o;
    }

}
