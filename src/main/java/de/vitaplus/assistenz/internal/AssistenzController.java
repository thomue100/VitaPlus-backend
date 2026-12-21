package de.vitaplus.assistenz.internal;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.assistenz.KiModelle;
import de.vitaplus.assistenz.KiProtokoll;
import de.vitaplus.assistenz.KiVerzeichnis;
import de.vitaplus.assistenz.KiVerzeichnis.Komponente;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.NurRolle;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * KI-Assistenz in VitaSale: Verzeichnis der KI-Komponenten mit Kennzahlen (je Komponente, nie je Person), Protokoll der Vorschläge
 * für Revision und Compliance, Pflege der Trainingsbeispiele und Training neuer Modellversionen durch die CRM-Administration.
 */
@RestController
public class AssistenzController {

    private static final String KB = Benutzer.KUNDENBERATER, SC = Benutzer.SERVICECENTER, TL = Benutzer.TEAMLEITER, CA = Benutzer.CRM_ADMINISTRATOR,
            CO = Benutzer.COMPLIANCE, AU = Benutzer.AUDITOR, BM = Benutzer.BESCHWERDEMANAGEMENT, WR = Benutzer.WISSENSREDAKTION;

    /** Kennzahlen der Komponenten sehen Teamleitung, CRM-Administration, Compliance und Revision. */
    private static final List<String> KENNZAHLEN = List.of(TL, CA, CO, AU);
    private static final int KENNZAHLEN_TAGE = 90;

    private final KiProtokoll protokoll;
    private final KiModelle modelle;
    private final JsonMapper json;

    public AssistenzController(KiProtokoll protokoll, KiModelle modelle, JsonMapper json) {
        this.protokoll = protokoll;
        this.modelle = modelle;
        this.json = json;
    }

    @NurRolle({KB, SC, TL, CA, CO, AU, BM, WR})
    @GetMapping("/api/assistenz/verzeichnis")
    public ObjectNode verzeichnis(Anfragekontext k) {
        Benutzer b = k.angemeldet();
        boolean zahlen = KENNZAHLEN.contains(b.rolle);
        Map<String, Map<String, Long>> kz = zahlen ? protokoll.kennzahlen(KENNZAHLEN_TAGE) : Map.of();
        ObjectNode o = json.createObjectNode();
        o.put("aufbewahrungMonate", KiProtokoll.AUFBEWAHRUNG_MONATE);
        o.put("kennzahlenTage", KENNZAHLEN_TAGE);
        ArrayNode l = o.putArray("komponenten");
        for (Komponente c : KiVerzeichnis.KOMPONENTEN) {
            ObjectNode x = json.valueToTree(c);
            l.add(x);
            if (c.lernend()) {
                ObjectNode v = modelle.versionen(c.code()).get(0);
                x.putObject("modell").put("version", v.path("version").asInt()).put("erstellt", v.path("erstellt").asString()).put("beispiele", v.path("beispiele").asInt())
                        .put("korrekturen", v.path("korrekturen").asInt()).put("guete", v.path("guete").asDouble());
            }
            if (zahlen && c.vorschlaege()) {
                Map<String, Long> z = kz.getOrDefault(c.code(), Map.of());
                long ue = z.getOrDefault(KiProtokoll.UEBERNOMMEN, 0L), ge = z.getOrDefault(KiProtokoll.GEAENDERT, 0L), ab = z.getOrDefault(KiProtokoll.ABGELEHNT, 0L),
                        of = z.getOrDefault(KiProtokoll.OFFEN, 0L);
                ObjectNode n = x.putObject("kennzahlen").put("vorschlaege", ue + ge + ab + of).put("uebernommen", ue).put("geaendert", ge).put("abgelehnt", ab).put("offen", of);
                if (ue + ge + ab > 0) n.put("uebernahmequote", Math.round(100.0 * ue / (ue + ge + ab)));
            }
        }
        ObjectNode r = o.putObject("rechte");
        r.put("kennzahlen", zahlen);
        r.put("protokoll", List.of(CA, CO, AU).contains(b.rolle));
        r.put("training", CA.equals(b.rolle));
        return o;
    }

    @NurRolle({CA, CO, AU})
    @GetMapping("/api/assistenz/vorschlaege")
    public ObjectNode vorschlaege(@RequestParam(required = false) String komponente) {
        if (komponente != null && KiVerzeichnis.komponente(komponente) == null) throw new ApiFehler(400, "Unbekannte KI-Komponente.", "komponente");
        ObjectNode o = json.createObjectNode();
        ArrayNode l = o.putArray("vorschlaege");
        for (ObjectNode v : protokoll.neueste(komponente, 200)) {
            ObjectNode x = v.deepCopy();
            x.put("statusText", KiProtokoll.STATUS.getOrDefault(v.path("status").asString(), ""));
            l.add(x);
        }
        o.set("status", json.valueToTree(KiProtokoll.STATUS));
        return o;
    }

    private static String lernend(String komponente) {
        Komponente c = KiVerzeichnis.komponente(komponente);
        if (c == null || !c.lernend()) throw new ApiFehler(404, "Diese KI-Komponente lernt nicht aus Beispielen.", null, "NICHT_GEFUNDEN");
        return komponente;
    }

    @NurRolle(CA)
    @GetMapping("/api/assistenz/modelle/{komponente}")
    public ObjectNode modell(@PathVariable String komponente) {
        lernend(komponente);
        ObjectNode o = json.createObjectNode();
        o.put("komponente", komponente).put("name", KiVerzeichnis.name(komponente));
        o.set("klassen", json.valueToTree(modelle.klassen(komponente)));
        o.set("versionen", json.valueToTree(modelle.versionen(komponente)));
        Map<String, Long> klassen = new LinkedHashMap<>();
        modelle.startbeispiele(komponente).forEach(b -> klassen.merge(b.klasse(), 1L, Long::sum));
        o.set("startbeispieleJeKlasse", json.valueToTree(klassen));
        ArrayNode bsp = o.putArray("beispiele");
        for (ObjectNode b : modelle.beispiele(komponente)) bsp.add(b.deepCopy().put("statusText", KiModelle.BEISPIELSTATUS.getOrDefault(b.path("status").asString(), "")));
        return o;
    }

    @NurRolle(CA)
    @PostMapping("/api/assistenz/trainingsbeispiele/{id}")
    public ObjectNode beispielEntscheiden(@PathVariable String id, @RequestBody(required = false) JsonNode d, Anfragekontext k) {
        if (d == null || !d.isObject()) throw new ApiFehler(400, "Die Anfrage ist unvollständig.");
        return modelle.beispielEntscheiden(id, d, k.angemeldet());
    }

    @NurRolle(CA)
    @PostMapping("/api/assistenz/modelle/{komponente}/training")
    public ObjectNode trainieren(@PathVariable String komponente, Anfragekontext k) {
        return modelle.trainieren(lernend(komponente), k.angemeldet());
    }
}
