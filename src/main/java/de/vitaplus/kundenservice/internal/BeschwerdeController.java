package de.vitaplus.kundenservice.internal;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.kundenservice.Befragungen;
import de.vitaplus.kundenservice.Beschwerdemanagement;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.NurRolle;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * VitaSale Modul 6: Beschwerde- und Qualitätsmanagement. Beschwerden sind CRM-Vorgänge (Bearbeitung über /api/kundenservice/vorgaenge);
 * hier die Beschwerdeangaben, das Cockpit, der Qualitätsbericht und – für Versicherte – die Zufriedenheitsbefragung.
 */
@RestController
public class BeschwerdeController {

    private static final String KB = Benutzer.KUNDENBERATER, SC = Benutzer.SERVICECENTER, TL = Benutzer.TEAMLEITER, BM = Benutzer.BESCHWERDEMANAGEMENT;

    private final Beschwerdemanagement beschwerden;
    private final Befragungen befragungen;

    public BeschwerdeController(Beschwerdemanagement beschwerden, Befragungen befragungen) {
        this.beschwerden = beschwerden;
        this.befragungen = befragungen;
    }

    private static JsonNode koerper(JsonNode body) {
        if (body == null || !body.isObject()) throw new ApiFehler(400, "Die Anfrage ist unvollständig.");
        return body;
    }

    @NurRolle({KB, SC, TL, BM})
    @GetMapping("/api/kundenservice/beschwerden")
    public ObjectNode uebersicht(Anfragekontext k) {
        return beschwerden.uebersicht(k.angemeldet());
    }

    @NurRolle({TL, BM})
    @GetMapping("/api/kundenservice/beschwerden/cockpit")
    public ObjectNode cockpit(Anfragekontext k) {
        return beschwerden.cockpit(k.angemeldet());
    }

    @NurRolle({TL, BM})
    @GetMapping("/api/kundenservice/beschwerden/bericht")
    public ObjectNode bericht(@RequestParam(name = "von", required = false) String von, @RequestParam(name = "bis", required = false) String bis, Anfragekontext k) {
        return beschwerden.bericht(von, bis, k.angemeldet());
    }

    @NurRolle({BM})
    @GetMapping("/api/kundenservice/beschwerden/personen/{kundenId}")
    public ObjectNode person(@PathVariable String kundenId, Anfragekontext k) {
        return beschwerden.person(kundenId, k.angemeldet());
    }

    @NurRolle({KB, SC, TL, BM})
    @PutMapping("/api/kundenservice/beschwerden/{id}")
    public ObjectNode aendern(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return beschwerden.aendern(id, koerper(body), k.angemeldet());
    }

    @NurRolle({KB, SC, TL, BM})
    @PostMapping("/api/kundenservice/beschwerden/{id}/bestaetigung")
    public ObjectNode bestaetigen(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return beschwerden.bestaetigen(id, koerper(body), k.angemeldet());
    }

    @NurRolle({KB, SC, TL, BM})
    @PutMapping("/api/kundenservice/beschwerden/{id}/loesung")
    public ObjectNode loesung(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return beschwerden.loesung(id, koerper(body), k.angemeldet());
    }

    @NurRolle({BM})
    @PostMapping("/api/kundenservice/beschwerden/{id}/weitergabe")
    public ObjectNode weitergeben(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return beschwerden.weitergeben(id, body == null ? new tools.jackson.databind.node.ObjectNode(tools.jackson.databind.node.JsonNodeFactory.instance) : koerper(body),
                k.angemeldet());
    }

    // ------------------------------------------------------------------ Zufriedenheitsbefragung (Online-Geschäftsstelle)

    @NurRolle("VERSICHERTER")
    @GetMapping("/api/befragungen/{id}")
    public ObjectNode befragung(@PathVariable String id, Anfragekontext k) {
        return befragungen.ansehen(id, k.angemeldet());
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/api/befragungen/{id}/antwort")
    public ObjectNode antworten(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return befragungen.antworten(id, koerper(body), k.angemeldet());
    }
}
