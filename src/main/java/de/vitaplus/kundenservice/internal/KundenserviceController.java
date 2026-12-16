package de.vitaplus.kundenservice.internal;

import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.VitaPlusEigenschaften;
import de.vitaplus.kundenservice.Versichertenuebersicht;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.NurRolle;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * VitaSale: Versichertenübersicht (360°) für Kundenberatung und Servicecenter. Was jede Rolle sieht, regelt
 * {@link de.vitaplus.kundenservice.Kundenregeln}; alle anderen Rollen erhalten 403.
 */
@RestController
public class KundenserviceController {

    private static final String KB = Benutzer.KUNDENBERATER;
    private static final String SC = Benutzer.SERVICECENTER;

    private final Versichertenuebersicht uebersicht;
    private final VitaPlusEigenschaften eigenschaften;

    public KundenserviceController(Versichertenuebersicht uebersicht, VitaPlusEigenschaften eigenschaften) {
        this.uebersicht = uebersicht;
        this.eigenschaften = eigenschaften;
    }

    @NurRolle({KB, SC})
    @GetMapping("/api/kundenservice/kunden")
    public Map<String, Object> suchen(@RequestParam(name = "q", required = false) String q,
                                      @RequestParam(name = "geburtsdatum", required = false) String geburtsdatum) {
        return uebersicht.suchen(q, geburtsdatum);
    }

    @NurRolle({KB, SC})
    @GetMapping("/api/kundenservice/kunden/{kundenId}")
    public ObjectNode kunde(@PathVariable String kundenId, Anfragekontext k) {
        return uebersicht.uebersicht(kundenId, k.angemeldet());
    }

    @NurRolle({KB, SC})
    @PutMapping("/api/kundenservice/kunden/{kundenId}/kontakt")
    public ObjectNode kontakt(@PathVariable String kundenId, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return uebersicht.kontaktAendern(kundenId, body, k.angemeldet());
    }

    @NurRolle({KB, SC})
    @PostMapping("/api/kundenservice/kunden/{kundenId}/einwilligungen/{code}/widerruf")
    public ObjectNode widerruf(@PathVariable String kundenId, @PathVariable String code, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return uebersicht.widerrufErfassen(kundenId, code, body, k.angemeldet());
    }

    @NurRolle({KB, SC})
    @PostMapping("/api/kundenservice/kunden/{kundenId}/hinweise")
    public ObjectNode hinweis(@PathVariable String kundenId, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return uebersicht.hinweisAnlegen(kundenId, body, k.angemeldet());
    }

    @NurRolle({KB, SC})
    @PostMapping("/api/kundenservice/kunden/{kundenId}/hinweise/{hinweisId}/erledigt")
    public ObjectNode erledigt(@PathVariable String kundenId, @PathVariable String hinweisId, Anfragekontext k) {
        return uebersicht.hinweisErledigen(kundenId, hinweisId, k.angemeldet());
    }

    @NurRolle({KB, SC})
    @GetMapping("/api/kundenservice/wiedervorlagen")
    public List<ObjectNode> wiedervorlagen(Anfragekontext k) {
        return uebersicht.meineWiedervorlagen(k.angemeldet());
    }

    @NurRolle({KB, SC})
    @GetMapping("/api/kundenservice/mitarbeitende")
    public List<Map<String, Object>> mitarbeitende() {
        return uebersicht.mitarbeitende();
    }

    /** Demo-Werkzeug: Erreichbarkeit des Bestandssystems (führendes System) lesen und umschalten. */
    @NurRolle({KB, SC})
    @GetMapping("/api/kundenservice/demo/bestand")
    public Map<String, Object> bestand() {
        if (!eigenschaften.demo()) throw new ApiFehler(404, "Die angeforderte Ressource wurde nicht gefunden.");
        return Map.of("erreichbar", uebersicht.bestandErreichbar());
    }

    @NurRolle({KB, SC})
    @PutMapping("/api/kundenservice/demo/bestand")
    public Map<String, Object> bestandSetzen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        if (!eigenschaften.demo()) throw new ApiFehler(404, "Die angeforderte Ressource wurde nicht gefunden.");
        return uebersicht.bestandSetzen(body != null && JsWerte.wahr(body.path("erreichbar")), k.angemeldet());
    }
}
