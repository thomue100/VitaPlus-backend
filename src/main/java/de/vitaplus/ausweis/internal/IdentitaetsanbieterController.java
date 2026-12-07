package de.vitaplus.ausweis.internal;

import java.util.List;
import java.util.Map;

import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.ausweis.Identitaetsanbieter;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.VitaPlusEigenschaften;
import de.vitaplus.zugang.Zugang.Oeffentlich;
import tools.jackson.databind.JsonNode;

/**
 * Demo-Identitätsanbieter (eigene Seite im AusweisApp-Stil): Ablauf Identifizierung starten → Ausweis auflegen → PIN.
 * Nur im Demo-Betrieb; im Demo-Bereich sind die Testausweise mit PIN sichtbar und entsperrbar.
 */
@RestController
public class IdentitaetsanbieterController {

    private final Identitaetsanbieter idp;
    private final VitaPlusEigenschaften eigenschaften;

    public IdentitaetsanbieterController(Identitaetsanbieter idp, VitaPlusEigenschaften eigenschaften) {
        this.idp = idp;
        this.eigenschaften = eigenschaften;
    }

    private void demoPruefen() {
        if (!eigenschaften.demo()) throw new ApiFehler(404, "Die angeforderte Ressource wurde nicht gefunden.");
    }

    private static String text(JsonNode body, String feld) {
        return body == null ? "" : body.path(feld).asString("");
    }

    /** Ausweise, die sich auf das (simulierte) Lesegerät legen lassen – ohne PIN */
    @Oeffentlich
    @GetMapping("/api/demo-idp/ausweise")
    public List<Map<String, Object>> ausweise() {
        demoPruefen();
        return idp.testausweise(false);
    }

    @Oeffentlich
    @PostMapping("/api/demo-idp/vorgaenge")
    @Transactional
    public Map<String, Object> starten(@RequestBody(required = false) JsonNode body) {
        demoPruefen();
        return idp.vorgangStarten(text(body, "zweck"));
    }

    @Oeffentlich
    @PostMapping("/api/demo-idp/vorgaenge/{id}/ausweis")
    @Transactional
    public Map<String, Object> ausweisAuflegen(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        demoPruefen();
        return idp.ausweisAuflegen(id, text(body, "ausweisId"));
    }

    @Oeffentlich
    @PostMapping("/api/demo-idp/vorgaenge/{id}/pin")
    @Transactional(noRollbackFor = ApiFehler.class)
    public Map<String, Object> pin(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        demoPruefen();
        return idp.pinPruefen(id, text(body, "pin"));
    }

    /** Demo-Bereich: Testausweise mit PIN und Status */
    @Oeffentlich
    @GetMapping("/api/demo/testausweise")
    public List<Map<String, Object>> testausweise() {
        demoPruefen();
        return idp.testausweise(true);
    }

    @Oeffentlich
    @PostMapping("/api/demo/testausweise/{id}/entsperren")
    @Transactional
    public Map<String, Boolean> entsperren(@PathVariable String id) {
        demoPruefen();
        idp.entsperren(id);
        return Map.of("ok", true);
    }
}
