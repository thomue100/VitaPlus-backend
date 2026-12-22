package de.vitaplus.kundenservice.internal;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.kundenservice.Servicecenter;
import de.vitaplus.kundenservice.Serviceprognose;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.NurRolle;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * VitaSale Modul 4: Servicecenter und Mitarbeiterverwaltung. Dashboard und Personal lesen Kundenberatung, Servicecenter,
 * Teamleitung und CRM-Administration; Teams und Ziele pflegt die CRM-Administration, Aufgabenverteilung und Coaching die
 * Teamleitung. Persönliche Kennzahlen nur für die Person selbst und ihre eigene Teamleitung (Prüfung im Dienst).
 */
@RestController
public class ServicecenterController {

    private static final String KB = Benutzer.KUNDENBERATER, SC = Benutzer.SERVICECENTER, TL = Benutzer.TEAMLEITER, CA = Benutzer.CRM_ADMINISTRATOR;

    private final Servicecenter servicecenter;
    private final Serviceprognose prognose;
    private final JsonMapper json;

    public ServicecenterController(Servicecenter servicecenter, Serviceprognose prognose, JsonMapper json) {
        this.servicecenter = servicecenter;
        this.prognose = prognose;
        this.json = json;
    }

    /** Modul 8: Prognose des Serviceaufkommens und Personalbedarf (Teamleitung, CRM-Administration) */
    @NurRolle({TL, CA})
    @GetMapping("/api/servicecenter/prognose")
    public ObjectNode prognose(Anfragekontext k) {
        return prognose.prognose(k.angemeldet());
    }

    @NurRolle({TL})
    @PostMapping("/api/servicecenter/prognose/entscheidung")
    public ObjectNode prognoseEntscheiden(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return prognose.entscheiden(body, k.angemeldet());
    }

    @NurRolle({TL, CA})
    @PutMapping("/api/servicecenter/prognose/annahmen")
    public ObjectNode prognoseAnnahmen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return prognose.annahmenSetzen(body, k.angemeldet());
    }

    private JsonNode koerper(JsonNode body) {
        return body == null ? json.createObjectNode() : body;
    }

    @NurRolle({KB, SC, TL, CA})
    @GetMapping("/api/servicecenter")
    public ObjectNode uebersicht(Anfragekontext k) {
        return servicecenter.uebersicht(k.angemeldet());
    }

    @NurRolle({KB, SC, TL, CA})
    @GetMapping("/api/servicecenter/dashboard")
    public ObjectNode dashboard(@RequestParam(name = "zeitraum", required = false) String zeitraum, Anfragekontext k) {
        return servicecenter.dashboard(k.angemeldet(), zeitraum);
    }

    @NurRolle({KB, SC, TL, CA})
    @GetMapping("/api/servicecenter/personal")
    public ObjectNode personal(Anfragekontext k) {
        return servicecenter.personal(k.angemeldet());
    }

    @NurRolle({CA})
    @PostMapping("/api/servicecenter/teams")
    public ObjectNode teamAnlegen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return servicecenter.teamAnlegen(koerper(body), k.angemeldet());
    }

    @NurRolle({CA})
    @PutMapping("/api/servicecenter/teams/{id}")
    public ObjectNode teamAendern(@PathVariable("id") String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return servicecenter.teamAendern(id, koerper(body), k.angemeldet());
    }

    @NurRolle({TL, CA})
    @PutMapping("/api/servicecenter/mitarbeitende/{id}")
    public ObjectNode profilAendern(@PathVariable("id") String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return servicecenter.profilAendern(id, koerper(body), k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @PutMapping("/api/servicecenter/anwesenheit")
    public ObjectNode anwesenheit(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return servicecenter.anwesenheitSetzen(koerper(body), k.angemeldet());
    }

    @NurRolle({CA})
    @PutMapping("/api/servicecenter/ziele")
    public ObjectNode ziele(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return servicecenter.zieleSetzen(koerper(body), k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @GetMapping("/api/servicecenter/auswertung")
    public ObjectNode auswertung(@RequestParam(name = "mitarbeiter", required = false) String mitarbeiter, @RequestParam(name = "von", required = false) String von,
                                 @RequestParam(name = "bis", required = false) String bis, Anfragekontext k) {
        return servicecenter.auswertung(mitarbeiter, von, bis, k.angemeldet());
    }

    @NurRolle({TL})
    @GetMapping("/api/servicecenter/aufgabenverteilung")
    public ObjectNode aufgabenverteilung(Anfragekontext k) {
        return servicecenter.aufgabenverteilung(k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @GetMapping("/api/servicecenter/leitfaeden")
    public ArrayNode leitfaeden(@RequestParam(name = "anliegen", required = false) String anliegen, Anfragekontext k) {
        return servicecenter.leitfaeden(k.angemeldet(), anliegen);
    }

    @NurRolle({KB, SC, TL})
    @GetMapping("/api/servicecenter/bewertungen")
    public ObjectNode bewertungen(Anfragekontext k) {
        return servicecenter.bewertungen(k.angemeldet());
    }

    @NurRolle({TL})
    @GetMapping("/api/servicecenter/stichprobe")
    public ArrayNode stichprobe(Anfragekontext k) {
        return servicecenter.stichprobe(k.angemeldet());
    }

    @NurRolle({TL})
    @PostMapping("/api/servicecenter/bewertungen")
    public ObjectNode bewertungAnlegen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return servicecenter.bewertungAnlegen(koerper(body), k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @PostMapping("/api/servicecenter/bewertungen/{id}/kenntnisnahme")
    public ObjectNode kenntnisnahme(@PathVariable("id") String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return servicecenter.kenntnisnahme(id, koerper(body), k.angemeldet());
    }
}
