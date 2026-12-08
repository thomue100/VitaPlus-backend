package de.vitaplus.kassenwahl.internal;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kassenwahl.Kassenwahlkontext;
import de.vitaplus.kassenwahl.Kassenwahlregeln;
import de.vitaplus.regelwerk.Kassenwahlfristen;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.NurRolle;
import de.vitaplus.zugang.Zugang.Oeffentlich;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Fristen, Wechselrechner und Vorprüfung der Kassenwahl. */
@RestController
@RequestMapping("/api/kassenwahl")
public class KassenwahlController {

    private final Kassenwahlkontext kontext;
    private final JsonMapper json;
    private final Zeit zeit;

    public KassenwahlController(Kassenwahlkontext kontext, JsonMapper json, Zeit zeit) {
        this.kontext = kontext;
        this.json = json;
        this.zeit = zeit;
    }

    @Oeffentlich
    @GetMapping("/fristen")
    public ObjectNode fristen() {
        ObjectNode o = json.createObjectNode();
        o.put("bindungMonate", Kassenwahlfristen.BINDUNG_MONATE);
        o.put("kuendigungMonate", Kassenwahlfristen.KUENDIGUNG_MONATE);
        o.put("rueckmeldungTage", Kassenwahlfristen.RUECKMELDUNG_TAGE);
        o.put("wahlPflichtTage", Kassenwahlfristen.WAHL_PFLICHT_TAGE);
        o.put("beitrittMonate", Kassenwahlfristen.BEITRITT_MONATE);
        o.put("wahlrechtAbJahre", Kassenwahlfristen.WAHLRECHT_AB_JAHRE);
        o.put("vorausMonate", Kassenwahlfristen.VORAUS_MONATE);
        ArrayNode z = o.putArray("zusatzbeitraege");
        for (Kassenwahlfristen.Zusatzbeitrag x : Kassenwahlfristen.ZUSATZBEITRAEGE) {
            z.addObject().put("ab", x.ab().toString()).put("satz", x.satz()).put("bekanntgabe", x.bekanntgabe() == null ? null : x.bekanntgabe().toString());
        }
        o.put("zusatzbeitragAktuell", Kassenwahlfristen.zusatzbeitrag(Kassenwahlfristen.ZUSATZBEITRAEGE, zeit.heute()));
        return o;
    }

    /** Öffentlicher Wechselrechner: Termine aus den eigenen Angaben, ohne Konto */
    @Oeffentlich
    @PostMapping("/rechner")
    public Map<String, Object> rechner(@RequestBody(required = false) JsonNode body) {
        JsonNode b = body == null ? json.createObjectNode() : body;
        String sicht = b.path("sicht").asString("");
        JsonNode angaben = b.path("angaben").isObject() ? b.path("angaben") : json.createObjectNode();
        Kassenwahlregeln.Ergebnis e = switch (sicht) {
            case "BEITRITT" -> Kassenwahlregeln.beitritt(angaben, kontext.rechner(b.path("kontext"), true));
            case "KUENDIGUNG" -> Kassenwahlregeln.kuendigung(angaben, kontext.rechner(b.path("kontext"), false));
            default -> throw new ApiFehler(400, "Unbekannte Sicht.", "sicht");
        };
        return Map.of("ergebnis", e.alsJson(json));
    }

    /** Vorprüfung für das angemeldete Mitglied mit den Daten des Kontos */
    @NurRolle("VERSICHERTER")
    @PostMapping("/vorpruefung/{sicht}")
    public Map<String, Object> vorpruefung(@PathVariable String sicht, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        JsonNode angaben = body == null ? json.createObjectNode() : body;
        Kassenwahlregeln.Kontext kx = kontext.mitglied(k.angemeldet());
        Kassenwahlregeln.Ergebnis e = switch (sicht) {
            case "kuendigung" -> Kassenwahlregeln.kuendigung(angaben, kx);
            case "bescheinigung" -> Kassenwahlregeln.bescheinigung(angaben, kx);
            default -> throw new ApiFehler(404, "Unbekannte Vorprüfung.", "sicht");
        };
        return Map.of("ergebnis", e.alsJson(json));
    }
}
