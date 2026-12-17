package de.vitaplus.kundenservice.internal;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.kundenservice.Vorgangsmanagement;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.NurRolle;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * VitaSale Modul 3: Vorgangs- und Fallmanagement. Bearbeitung durch Kundenberatung, Servicecenter (ohne Leistungsbezug) und
 * Teamleitung; die Konfiguration (Vorgangsarten, Workflows, Eskalationsregeln) pflegt die CRM-Administration.
 */
@RestController
public class VorgangsController {

    private static final String KB = Benutzer.KUNDENBERATER;
    private static final String SC = Benutzer.SERVICECENTER;
    private static final String TL = Benutzer.TEAMLEITER;
    private static final String CA = Benutzer.CRM_ADMINISTRATOR;
    private static final String BM = Benutzer.BESCHWERDEMANAGEMENT;

    private final Vorgangsmanagement vorgaenge;

    public VorgangsController(Vorgangsmanagement vorgaenge) {
        this.vorgaenge = vorgaenge;
    }

    private static JsonNode koerper(JsonNode body) {
        if (body == null || !body.isObject()) throw new ApiFehler(400, "Die Anfrage ist unvollständig.");
        return body;
    }

    @NurRolle({KB, SC, TL, CA, BM})
    @GetMapping("/api/kundenservice/vorgaenge/kataloge")
    public ObjectNode kataloge(Anfragekontext k) {
        return vorgaenge.kataloge(k.angemeldet());
    }

    @NurRolle({KB, SC, TL, BM})
    @GetMapping("/api/kundenservice/vorgaenge")
    public ObjectNode liste(@RequestParam(name = "ansicht", required = false) String ansicht, @RequestParam(name = "art", required = false) String art,
                            @RequestParam(name = "prioritaet", required = false) String prioritaet, @RequestParam(name = "abteilung", required = false) String abteilung,
                            @RequestParam(name = "bearbeiter", required = false) String bearbeiter, @RequestParam(name = "q", required = false) String q,
                            Anfragekontext k) {
        return vorgaenge.liste(k.angemeldet(), ansicht, art, prioritaet, abteilung, bearbeiter, q);
    }

    @NurRolle({KB, SC, TL, BM})
    @PostMapping("/api/kundenservice/vorgaenge")
    public ObjectNode anlegen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return vorgaenge.anlegen(koerper(body), k.angemeldet());
    }

    @NurRolle({KB, SC, TL, BM})
    @GetMapping("/api/kundenservice/vorgaenge/{id}")
    public ObjectNode detail(@PathVariable String id, Anfragekontext k) {
        return vorgaenge.detail(id, k.angemeldet());
    }

    @NurRolle({KB, SC, TL, BM})
    @PostMapping("/api/kundenservice/vorgaenge/{id}/schritt")
    public ObjectNode schritt(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return vorgaenge.schritt(id, koerper(body), k.angemeldet());
    }

    @NurRolle({KB, SC, TL, BM})
    @PostMapping("/api/kundenservice/vorgaenge/{id}/zustaendigkeit")
    public ObjectNode zuweisen(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return vorgaenge.zuweisen(id, koerper(body), k.angemeldet());
    }

    @NurRolle({KB, SC, TL, BM})
    @PostMapping("/api/kundenservice/vorgaenge/{id}/prioritaet")
    public ObjectNode prioritaet(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return vorgaenge.prioritaet(id, koerper(body), k.angemeldet());
    }

    @NurRolle({TL, BM})
    @PostMapping("/api/kundenservice/vorgaenge/{id}/frist")
    public ObjectNode frist(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return vorgaenge.frist(id, koerper(body), k.angemeldet());
    }

    @NurRolle({KB, SC, TL, BM})
    @PostMapping("/api/kundenservice/vorgaenge/{id}/aufgaben")
    public ObjectNode aufgabe(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return vorgaenge.aufgabe(id, koerper(body), k.angemeldet());
    }

    @NurRolle({KB, SC, TL, BM})
    @PostMapping("/api/kundenservice/vorgaenge/{id}/aufgaben/{aufgabeId}/erledigt")
    public ObjectNode aufgabeErledigt(@PathVariable String id, @PathVariable String aufgabeId, Anfragekontext k) {
        return vorgaenge.aufgabeErledigt(id, aufgabeId, k.angemeldet());
    }

    @NurRolle({KB, SC, TL, BM})
    @PostMapping("/api/kundenservice/vorgaenge/{id}/kommentare")
    public ObjectNode kommentar(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return vorgaenge.kommentar(id, koerper(body), k.angemeldet());
    }

    @NurRolle({KB, SC, TL, BM})
    @PutMapping("/api/kundenservice/vorgaenge/{id}/wiedervorlage")
    public ObjectNode wiedervorlage(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return vorgaenge.wiedervorlage(id, body, k.angemeldet());
    }

    @NurRolle({KB, SC, TL, BM})
    @PostMapping("/api/kundenservice/vorgaenge/{id}/dokumente")
    public ObjectNode dokument(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return vorgaenge.dokument(id, koerper(body), true, k.angemeldet());
    }

    @NurRolle({KB, SC, TL, BM})
    @PostMapping("/api/kundenservice/vorgaenge/{id}/dokumente/entfernen")
    public ObjectNode dokumentEntfernen(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return vorgaenge.dokument(id, koerper(body), false, k.angemeldet());
    }

    @NurRolle({KB, SC, TL, BM})
    @PutMapping("/api/kundenservice/vorgaenge/{id}/fachvorgang")
    public ObjectNode fachvorgang(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return vorgaenge.fachvorgang(id, koerper(body), k.angemeldet());
    }

    @NurRolle({KB, SC, TL, BM})
    @PostMapping("/api/kundenservice/vorgaenge/{id}/abschluss")
    public ObjectNode abschliessen(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return vorgaenge.abschliessen(id, koerper(body), k.angemeldet());
    }

    @NurRolle({KB, SC, TL, BM})
    @PostMapping("/api/kundenservice/vorgaenge/{id}/wiedereroeffnung")
    public ObjectNode wiedereroeffnen(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return vorgaenge.wiedereroeffnen(id, koerper(body), k.angemeldet());
    }

    @NurRolle({TL, BM})
    @PostMapping("/api/kundenservice/vorgaenge/{id}/eskalation/quittung")
    public ObjectNode quittieren(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return vorgaenge.quittieren(id, koerper(body), k.angemeldet());
    }

    // ------------------------------------------------------------------ Konfiguration

    @NurRolle({CA})
    @GetMapping("/api/kundenservice/vorgaenge/konfiguration")
    public ObjectNode konfiguration(Anfragekontext k) {
        return vorgaenge.konfiguration(k.angemeldet());
    }

    @NurRolle({CA})
    @PutMapping("/api/kundenservice/vorgaenge/konfiguration/arten/{code}")
    public ObjectNode art(@PathVariable String code, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return vorgaenge.artSpeichern(code, koerper(body), k.angemeldet());
    }

    @NurRolle({CA})
    @PutMapping("/api/kundenservice/vorgaenge/konfiguration/workflows/{code}")
    public ObjectNode workflow(@PathVariable String code, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return vorgaenge.workflowSpeichern(code, koerper(body), k.angemeldet());
    }

    @NurRolle({CA})
    @PostMapping("/api/kundenservice/vorgaenge/konfiguration/regeln")
    public ObjectNode regelNeu(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return vorgaenge.regelSpeichern(null, koerper(body), k.angemeldet());
    }

    @NurRolle({CA})
    @PutMapping("/api/kundenservice/vorgaenge/konfiguration/regeln/{id}")
    public ObjectNode regel(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return vorgaenge.regelSpeichern(id, koerper(body), k.angemeldet());
    }

    @NurRolle({CA})
    @DeleteMapping("/api/kundenservice/vorgaenge/konfiguration/regeln/{id}")
    public ObjectNode regelLoeschen(@PathVariable String id, Anfragekontext k) {
        return vorgaenge.regelLoeschen(id, k.angemeldet());
    }
}
