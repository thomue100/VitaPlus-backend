package de.vitaplus.marketing.internal;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.marketing.Marketing;
import de.vitaplus.marketing.Zielgruppen;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.Begrenzt;
import de.vitaplus.zugang.Zugang.NurRolle;
import de.vitaplus.zugang.Zugang.Oeffentlich;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * VitaSale Modul 5: Marketing Automation und Mitgliederbindung. Marketing legt Kampagnen, Vorlagen und Strecken an, Compliance gibt
 * frei oder zurück; öffentlich nur der Kampagnenlink über ein zufälliges Token (Klick, Abmeldung, Befragung).
 */
@RestController
public class MarketingController {

    private static final String MK = Benutzer.MARKETING, CO = Benutzer.COMPLIANCE;
    private static final String KB = Benutzer.KUNDENBERATER, SC = Benutzer.SERVICECENTER, TL = Benutzer.TEAMLEITER;

    private final Marketing marketing;
    private final JsonMapper json;

    public MarketingController(Marketing marketing, JsonMapper json) {
        this.marketing = marketing;
        this.json = json;
    }

    private static JsonNode koerper(JsonNode body) {
        if (body == null || !body.isObject()) throw new ApiFehler(400, "Die Anfrage ist unvollständig.");
        return body;
    }

    private JsonNode oderLeer(JsonNode body) {
        return body == null || !body.isObject() ? json.createObjectNode() : body;
    }

    @NurRolle({MK, CO})
    @GetMapping("/api/marketing/kataloge")
    public ObjectNode kataloge() {
        return marketing.kataloge();
    }

    @NurRolle({MK, CO})
    @PostMapping("/api/marketing/vorschau")
    public ObjectNode vorschau(@RequestBody(required = false) JsonNode body) {
        return marketing.vorschau(koerper(body));
    }

    @NurRolle({MK, CO})
    @GetMapping("/api/marketing/einwilligungen")
    public ObjectNode einwilligungen() {
        return marketing.einwilligungsuebersicht();
    }

    // ------------------------------------------------------------------ Vorlagen

    @NurRolle({MK, CO})
    @GetMapping("/api/marketing/vorlagen")
    public List<ObjectNode> vorlagen() {
        return marketing.vorlagen();
    }

    @NurRolle({MK})
    @PostMapping("/api/marketing/vorlagen")
    public ObjectNode vorlageAnlegen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return marketing.vorlageAnlegen(koerper(body), k.angemeldet());
    }

    @NurRolle({MK})
    @PutMapping("/api/marketing/vorlagen/{id}")
    public ObjectNode vorlageAendern(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return marketing.vorlageAendern(id, koerper(body), k.angemeldet());
    }

    // ------------------------------------------------------------------ Kampagnen

    @NurRolle({MK, CO})
    @GetMapping("/api/marketing/kampagnen")
    public List<ObjectNode> kampagnen() {
        return marketing.kampagnen();
    }

    @NurRolle({MK, CO})
    @GetMapping("/api/marketing/kampagnen/{id}")
    public ObjectNode kampagne(@PathVariable String id) {
        return marketing.kampagne(id);
    }

    @NurRolle({MK})
    @PostMapping("/api/marketing/kampagnen")
    public ObjectNode anlegen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return marketing.anlegen(koerper(body), k.angemeldet());
    }

    @NurRolle({MK})
    @PutMapping("/api/marketing/kampagnen/{id}")
    public ObjectNode aendern(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return marketing.aendern(id, koerper(body), k.angemeldet());
    }

    @NurRolle({MK})
    @PostMapping("/api/marketing/kampagnen/{id}/einreichung")
    public ObjectNode einreichen(@PathVariable String id, Anfragekontext k) {
        return marketing.einreichen(id, k.angemeldet());
    }

    @NurRolle({CO})
    @PostMapping("/api/marketing/kampagnen/{id}/freigabe")
    public ObjectNode freigeben(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return marketing.freigeben(id, oderLeer(body), k.angemeldet());
    }

    @NurRolle({CO})
    @PostMapping("/api/marketing/kampagnen/{id}/rueckgabe")
    public ObjectNode zurueckgeben(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return marketing.zurueckgeben(id, koerper(body), k.angemeldet());
    }

    @NurRolle({MK})
    @PostMapping("/api/marketing/kampagnen/{id}/versand")
    public ObjectNode versenden(@PathVariable String id, Anfragekontext k) {
        return marketing.versenden(id, k.angemeldet());
    }

    @NurRolle({MK})
    @PostMapping("/api/marketing/kampagnen/{id}/abbruch")
    public ObjectNode abbrechen(@PathVariable String id, Anfragekontext k) {
        return marketing.abbrechen(id, k.angemeldet());
    }

    // ------------------------------------------------------------------ Strecken

    @NurRolle({MK, CO})
    @GetMapping("/api/marketing/strecken")
    public List<ObjectNode> strecken() {
        return marketing.strecken();
    }

    @NurRolle({MK})
    @PostMapping("/api/marketing/strecken")
    public ObjectNode streckeAnlegen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return marketing.streckeAnlegen(koerper(body), k.angemeldet());
    }

    @NurRolle({MK})
    @PutMapping("/api/marketing/strecken/{id}")
    public ObjectNode streckeAendern(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return marketing.streckeAendern(id, koerper(body), k.angemeldet());
    }

    @NurRolle({MK})
    @PostMapping("/api/marketing/strecken/{id}/einreichung")
    public ObjectNode streckeEinreichen(@PathVariable String id, Anfragekontext k) {
        return marketing.streckeEinreichen(id, k.angemeldet());
    }

    @NurRolle({CO})
    @PostMapping("/api/marketing/strecken/{id}/freigabe")
    public ObjectNode streckeFreigeben(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return marketing.streckeFreigeben(id, oderLeer(body), k.angemeldet());
    }

    @NurRolle({CO})
    @PostMapping("/api/marketing/strecken/{id}/rueckgabe")
    public ObjectNode streckeZurueckgeben(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return marketing.streckeZurueckgeben(id, koerper(body), k.angemeldet());
    }

    @NurRolle({MK})
    @PostMapping("/api/marketing/strecken/{id}/pause")
    public ObjectNode streckePausieren(@PathVariable String id, Anfragekontext k) {
        return marketing.streckePausieren(id, true, k.angemeldet());
    }

    @NurRolle({MK})
    @PostMapping("/api/marketing/strecken/{id}/fortsetzung")
    public ObjectNode streckeFortsetzen(@PathVariable String id, Anfragekontext k) {
        return marketing.streckePausieren(id, false, k.angemeldet());
    }

    // ------------------------------------------------------------------ Widerspruch gegen Informationen

    @NurRolle("VERSICHERTER")
    @GetMapping("/api/marketing/mein-widerspruch")
    public ObjectNode meinWiderspruch(Anfragekontext k) {
        Benutzer b = k.angemeldet();
        String id = Zielgruppen.VERSICHERTE + b.versichertennummer;
        return json.createObjectNode().put("widerspruch", marketing.widerspruch(id));
    }

    @NurRolle("VERSICHERTER")
    @PutMapping("/api/marketing/mein-widerspruch")
    public ObjectNode meinWiderspruchSetzen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        JsonNode w = koerper(body).path("widerspruch");
        if (!w.isBoolean()) throw new ApiFehler(400, "Bitte geben Sie an, ob Sie widersprechen.", "widerspruch");
        Benutzer b = k.angemeldet();
        return json.createObjectNode().put("widerspruch", marketing.widerspruchSetzen(Zielgruppen.VERSICHERTE + b.versichertennummer, w.asBoolean(), "Online", b));
    }

    @NurRolle({KB, SC, TL})
    @PutMapping("/api/marketing/personen/{kundenId}/widerspruch")
    public ObjectNode widerspruchSetzen(@PathVariable String kundenId, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        JsonNode w = koerper(body).path("widerspruch");
        if (!w.isBoolean()) throw new ApiFehler(400, "Bitte geben Sie an, ob die Person widerspricht.", "widerspruch");
        return json.createObjectNode().put("widerspruch", marketing.widerspruchSetzen(kundenId, w.asBoolean(), "Kundenservice", k.angemeldet()));
    }

    // ------------------------------------------------------------------ Kampagnenlink (öffentlich)

    @Oeffentlich
    @Begrenzt(anzahl = 30)
    @GetMapping("/api/oeffentlich/marketing/{token}")
    public ObjectNode link(@PathVariable String token) {
        return marketing.link(token);
    }

    @Oeffentlich
    @Begrenzt(anzahl = 30)
    @PostMapping("/api/oeffentlich/marketing/{token}/klick")
    public ObjectNode klick(@PathVariable String token) {
        return marketing.klick(token);
    }

    @Oeffentlich
    @Begrenzt(anzahl = 20)
    @PostMapping("/api/oeffentlich/marketing/{token}/abmeldung")
    public ObjectNode abmelden(@PathVariable String token) {
        return marketing.abmelden(token);
    }

    @Oeffentlich
    @Begrenzt(anzahl = 20)
    @PostMapping("/api/oeffentlich/marketing/{token}/antwort")
    public ObjectNode antworten(@PathVariable String token, @RequestBody(required = false) JsonNode body) {
        return marketing.antworten(token, koerper(body));
    }
}
