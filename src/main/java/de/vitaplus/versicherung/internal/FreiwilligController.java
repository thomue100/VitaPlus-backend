package de.vitaplus.versicherung.internal;

import java.util.Map;

import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.versicherung.FreiwilligeVersicherung;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.VitaPlusEigenschaften;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.NurRolle;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Freiwillig Versicherte: Einkommensnachweis, SEPA-Mandat, Rückstand; Demo-Werkzeug Rücklastschrift. */
@RestController
@RequestMapping("/api")
public class FreiwilligController {

    private final FreiwilligeVersicherung freiwillig;
    private final VitaPlusEigenschaften eigenschaften;

    public FreiwilligController(FreiwilligeVersicherung freiwillig, VitaPlusEigenschaften eigenschaften) {
        this.freiwillig = freiwillig;
        this.eigenschaften = eigenschaften;
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/beitraege/einkommen")
    @Transactional
    public ObjectNode einkommen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        JsonNode d = body == null ? tools.jackson.databind.node.JsonNodeFactory.instance.objectNode() : body;
        return freiwillig.einkommenMelden(k.angemeldet(), d.path("jahreseinkommen").asDouble(0), d.path("dateiId").asString(""));
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/beitraege/sepa-mandat")
    @Transactional
    public JsonNode mandat(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        JsonNode d = body == null ? tools.jackson.databind.node.JsonNodeFactory.instance.objectNode() : body;
        return freiwillig.mandatErteilen(k.angemeldet(), d.path("iban").asString(""), d.path("kontoinhaber").asString(""), d.path("einwilligung").asBoolean(false));
    }

    @NurRolle("VERSICHERTER")
    @DeleteMapping("/beitraege/sepa-mandat")
    @Transactional
    public Map<String, Boolean> mandatWiderrufen(Anfragekontext k) {
        freiwillig.mandatWiderrufen(k.angemeldet());
        return Map.of("ok", true);
    }

    /** Demo: Rückstand überweisen */
    @NurRolle("VERSICHERTER")
    @PostMapping("/beitraege/rueckstand/zahlen")
    @Transactional
    public Map<String, Object> zahlen(Anfragekontext k) {
        if (!eigenschaften.demo()) throw new ApiFehler(404, "Die angeforderte Ressource wurde nicht gefunden.");
        return freiwillig.rueckstandZahlen(k.angemeldet());
    }

    /** Demo: Die Bank gibt die letzte Lastschrift zurück */
    @NurRolle("VERSICHERTER")
    @PostMapping("/demo/ruecklastschrift")
    @Transactional
    public Map<String, Object> ruecklastschrift(Anfragekontext k) {
        if (!eigenschaften.demo()) throw new ApiFehler(404, "Die angeforderte Ressource wurde nicht gefunden.");
        if (!de.vitaplus.gemeinsam.Mandant.istSandbox()) throw new ApiFehler(409, "Eine Rücklastschrift lässt sich nur im eigenen Testbestand auslösen.", null, "KEIN_TESTBESTAND");
        return freiwillig.ruecklastschrift(k.angemeldet());
    }
}
