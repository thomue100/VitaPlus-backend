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
import de.vitaplus.kundenservice.Wissensmanagement;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.NurRolle;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * VitaSale Modul 7: Wissensmanagement. Lesen dürfen alle internen VitaSale-Rollen außer dem Auditor (je nach Zielrollen des
 * Artikels); Artikel und Fassungen pflegen die Wissensredaktion und die Teamleitung Kundenservice.
 */
@RestController
public class WissenController {

    private static final String KB = Benutzer.KUNDENBERATER, SC = Benutzer.SERVICECENTER, TL = Benutzer.TEAMLEITER, WR = Benutzer.WISSENSREDAKTION,
            CA = Benutzer.CRM_ADMINISTRATOR, VT = Benutzer.VERTRIEB, AD = Benutzer.AUSSENDIENST, VL = Benutzer.VERTRIEBSLEITUNG, PB = Benutzer.PARTNERBETREUER,
            CO = Benutzer.COMPLIANCE, AB = Benutzer.ABRECHNUNG;

    private final Wissensmanagement wissen;

    public WissenController(Wissensmanagement wissen) {
        this.wissen = wissen;
    }

    @NurRolle({KB, SC, TL, WR, CA, VT, AD, VL, PB, CO, AB})
    @GetMapping("/api/wissen/kataloge")
    public ObjectNode kataloge(Anfragekontext k) {
        return wissen.kataloge(k.angemeldet());
    }

    @NurRolle({KB, SC, TL, WR, CA, VT, AD, VL, PB, CO, AB})
    @GetMapping("/api/wissen")
    public ObjectNode suche(@RequestParam(name = "q", required = false) String q, @RequestParam(name = "art", required = false) String art,
                            @RequestParam(name = "region", required = false) String region, @RequestParam(name = "ansicht", required = false) String ansicht,
                            Anfragekontext k) {
        return wissen.suche(k.angemeldet(), q, art, region, ansicht);
    }

    @NurRolle({KB, SC, TL, WR, CA, VT, AD, VL, PB, CO, AB})
    @GetMapping("/api/wissen/passend")
    public ArrayNode passend(@RequestParam(name = "vorgangsart", required = false) String vorgangsart, @RequestParam(name = "anliegen", required = false) String anliegen,
                             Anfragekontext k) {
        return wissen.passend(k.angemeldet(), vorgangsart, anliegen);
    }

    /** Wissensassistent: Fundstellen zu einer Frage (Modul 8) */
    @NurRolle({KB, SC, TL, WR, CA, VT, AD, VL, PB, CO, AB})
    @PostMapping("/api/wissen/assistent")
    public ObjectNode assistent(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return wissen.assistent(body, k.angemeldet());
    }

    @NurRolle({KB, SC, TL, WR, CA, VT, AD, VL, PB, CO, AB})
    @PostMapping("/api/wissen/assistent/{kiId}")
    public ObjectNode assistentRueckmeldung(@PathVariable String kiId, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return wissen.assistentRueckmeldung(kiId, body, k.angemeldet());
    }

    @NurRolle({KB, SC, TL, WR, CA, VT, AD, VL, PB, CO, AB})
    @PostMapping("/api/wissen/luecken")
    public ObjectNode lueckeMelden(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return wissen.lueckeMelden(body, k.angemeldet());
    }

    @NurRolle({WR, TL})
    @GetMapping("/api/wissen/luecken")
    public ObjectNode luecken(Anfragekontext k) {
        return wissen.luecken(k.angemeldet());
    }

    @NurRolle({WR, TL})
    @PostMapping("/api/wissen/luecken/{id}/erledigt")
    public ObjectNode lueckeErledigen(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return wissen.lueckeErledigen(id, body, k.angemeldet());
    }

    @NurRolle({KB, SC, TL, WR, CA, VT, AD, VL, PB, CO, AB})
    @GetMapping("/api/wissen/{id}")
    public ObjectNode detail(@PathVariable("id") String id, @RequestParam(name = "version", required = false) Integer version, Anfragekontext k) {
        return wissen.detail(id, version, k.angemeldet());
    }

    @NurRolle({KB, SC, TL, WR, CA, VT, AD, VL, PB, CO, AB})
    @PostMapping("/api/wissen/{id}/meldungen")
    public ObjectNode melden(@PathVariable("id") String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return wissen.melden(id, body, k.angemeldet());
    }

    @NurRolle({WR, TL})
    @PostMapping("/api/wissen")
    public ObjectNode anlegen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return wissen.anlegen(body, k.angemeldet());
    }

    @NurRolle({WR, TL})
    @PostMapping("/api/wissen/{id}/fassungen")
    public ObjectNode neueFassung(@PathVariable("id") String id, Anfragekontext k) {
        return wissen.neueFassung(id, k.angemeldet());
    }

    @NurRolle({WR, TL})
    @PutMapping("/api/wissen/{id}/entwurf")
    public ObjectNode entwurf(@PathVariable("id") String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return wissen.entwurfSpeichern(id, body, k.angemeldet());
    }

    @NurRolle({WR, TL})
    @DeleteMapping("/api/wissen/{id}/entwurf")
    public ObjectNode verwerfen(@PathVariable("id") String id, Anfragekontext k) {
        return wissen.verwerfen(id, k.angemeldet());
    }

    @NurRolle({WR, TL})
    @PostMapping("/api/wissen/{id}/einreichung")
    public ObjectNode einreichen(@PathVariable("id") String id, Anfragekontext k) {
        return wissen.einreichen(id, k.angemeldet());
    }

    @NurRolle({WR, TL})
    @PostMapping("/api/wissen/{id}/freigabe")
    public ObjectNode freigeben(@PathVariable("id") String id, Anfragekontext k) {
        return wissen.freigeben(id, k.angemeldet());
    }

    @NurRolle({WR, TL})
    @PostMapping("/api/wissen/{id}/rueckgabe")
    public ObjectNode zurueckweisen(@PathVariable("id") String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return wissen.zurueckweisen(id, body, k.angemeldet());
    }

    @NurRolle({WR, TL})
    @PostMapping("/api/wissen/{id}/pruefung")
    public ObjectNode pruefung(@PathVariable("id") String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return wissen.pruefungBestaetigen(id, body, k.angemeldet());
    }

    @NurRolle({WR, TL})
    @PostMapping("/api/wissen/{id}/zurueckziehen")
    public ObjectNode zurueckziehen(@PathVariable("id") String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return wissen.zurueckziehen(id, body, k.angemeldet());
    }

    @NurRolle({WR, TL})
    @PostMapping("/api/wissen/{id}/reaktivieren")
    public ObjectNode reaktivieren(@PathVariable("id") String id, Anfragekontext k) {
        return wissen.reaktivieren(id, k.angemeldet());
    }

    @NurRolle({WR, TL})
    @PostMapping("/api/wissen/{id}/meldungen/{meldung}/erledigt")
    public ObjectNode meldungErledigt(@PathVariable("id") String id, @PathVariable("meldung") String meldung, @RequestBody(required = false) JsonNode body,
                                      Anfragekontext k) {
        return wissen.meldungErledigen(id, meldung, body, k.angemeldet());
    }
}
