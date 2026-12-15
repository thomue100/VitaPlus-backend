package de.vitaplus.vertrieb.internal;

import java.util.Map;
import java.util.Optional;

import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.vertrieb.Partnerverwaltung;
import de.vitaplus.vertrieb.Portalkonten;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.Begrenzt;
import de.vitaplus.zugang.Zugang.NurRolle;
import de.vitaplus.zugang.Zugang.Oeffentlich;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Partnerportal: Schnittstelle für externe Konten ({@code /api/portal/**}) und die Verwaltung der Portalkonten in VitaSale. Externe
 * Konten erreichen nur Endpunkte, die ihre Rolle nennen (Zugangsprüfung); die Authenticator-App ist Pflicht.
 */
@RestController
public class PortalController {

    static final String PARTNER = Benutzer.EXTERNER_PARTNER;
    static final String VERMITTLER = Benutzer.EXTERNER_VERMITTLER;

    private final Portalkonten konten;
    private final Partnerverwaltung partner;
    private final JsonMapper json;

    public PortalController(Portalkonten konten, Partnerverwaltung partner, JsonMapper json) {
        this.konten = konten;
        this.partner = partner;
        this.json = json;
    }

    private JsonNode rumpf(JsonNode body) {
        return body == null || !body.isObject() ? json.createObjectNode() : body;
    }

    // ------------------------------------------------------------------ Öffentlich: Registrierung, Einladung, Passwort

    /** Partnertypen, unter denen man sich registrieren kann (nur Name und Beschreibung). */
    @Oeffentlich
    @GetMapping("/api/portal/registrierung/typen")
    public ArrayNode typen() {
        ArrayNode l = json.createArrayNode();
        for (ObjectNode t : partner.typen()) {
            if (!t.path("aktiv").asBoolean(true)) continue;
            l.addObject().put("schluessel", t.path("schluessel").asString()).put("name", t.path("name").asString())
                    .put("beschreibung", t.path("beschreibung").asString("")).put("rechtsformPflicht", t.path("rechtsformPflicht").asBoolean(false))
                    .put("verguetung", t.path("verguetung").asBoolean(false));
        }
        return l;
    }

    @Oeffentlich
    @Begrenzt(anzahl = 5)
    @PostMapping("/api/portal/registrierung")
    @Transactional
    public Map<String, Object> registrieren(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return konten.registrieren(rumpf(body), k.geraet());
    }

    @Oeffentlich
    @Begrenzt(anzahl = 10)
    @PostMapping("/api/portal/aktivieren")
    @Transactional
    public Map<String, Object> aktivieren(@RequestBody(required = false) JsonNode body) {
        return konten.aktivieren(rumpf(body).path("token").asString(""));
    }

    @Oeffentlich
    @Begrenzt(anzahl = 20)
    @GetMapping("/api/portal/einladung")
    public Map<String, Object> einladung(@RequestParam(required = false) String token) {
        return konten.einladung(token);
    }

    @Oeffentlich
    @Begrenzt(anzahl = 10)
    @PostMapping("/api/portal/einladung")
    @Transactional
    public Map<String, Object> einladungAnnehmen(@RequestBody(required = false) JsonNode body) {
        return konten.einladungAnnehmen(rumpf(body));
    }

    @Oeffentlich
    @Begrenzt(anzahl = 5)
    @PostMapping("/api/portal/passwort/vergessen")
    @Transactional
    public Map<String, Object> passwortVergessen(@RequestBody(required = false) JsonNode body) {
        return konten.passwortVergessen(rumpf(body));
    }

    @Oeffentlich
    @Begrenzt(anzahl = 10)
    @PostMapping("/api/portal/passwort/neu")
    @Transactional
    public Map<String, Object> passwortNeu(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return konten.passwortNeu(rumpf(body), k.geraet());
    }

    // ------------------------------------------------------------------ Angemeldet im Portal

    @NurRolle({PARTNER, VERMITTLER})
    @GetMapping("/api/portal/ich")
    public ObjectNode ich(Anfragekontext k) {
        return konten.ich(konten.kontext(k.angemeldet()));
    }

    @NurRolle({PARTNER, VERMITTLER})
    @PutMapping("/api/portal/konto/passwort")
    @Transactional
    public Map<String, Object> passwort(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        konten.kontext(k.angemeldet());
        return konten.passwortAendern(k.angemeldet(), rumpf(body), k.geraet());
    }

    /** Portalkonten des eigenen Partners (Unternehmenskonto). */
    @NurRolle({PARTNER})
    @GetMapping("/api/portal/konten")
    public ArrayNode kontenDesPartners(Anfragekontext k) {
        Portalkonten.Kontext x = konten.kontext(k.angemeldet());
        if (!x.unternehmen()) throw new ApiFehler(403, "Keine Berechtigung für diese Funktion.");
        return konten.konten(x.partnerId());
    }

    @NurRolle({PARTNER})
    @PostMapping("/api/portal/vermittler/{id}/einladung")
    @Transactional
    public Map<String, Object> vermittlerEinladen(@PathVariable String id, Anfragekontext k) {
        return konten.vermittlerEinladen(konten.kontext(k.angemeldet()), id);
    }

    @NurRolle({PARTNER})
    @PostMapping("/api/portal/konten/{id}/sperre")
    @Transactional
    public ObjectNode kontoSperrenImPortal(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        JsonNode d = rumpf(body);
        return konten.kontoSperren(id, d.path("sperren").asBoolean(true), d.path("grund").asString(""), k.angemeldet(), Optional.of(konten.kontext(k.angemeldet())));
    }

    // ------------------------------------------------------------------ VitaSale: Portalkonten verwalten

    @NurRolle({Benutzer.PARTNERBETREUER, Benutzer.COMPLIANCE, Benutzer.VERTRIEBSLEITUNG})
    @GetMapping("/api/vertrieb/partner/{id}/portalkonten")
    public ArrayNode kontenIntern(@PathVariable String id, Anfragekontext k) {
        return konten.kontenIntern(id, k.angemeldet());
    }

    @NurRolle({Benutzer.PARTNERBETREUER, Benutzer.VERTRIEBSLEITUNG})
    @PostMapping("/api/vertrieb/partner/{id}/portalkonten")
    @Transactional
    public Map<String, Object> unternehmenEinladen(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return konten.unternehmenEinladen(id, rumpf(body), k.angemeldet());
    }

    @NurRolle({Benutzer.PARTNERBETREUER, Benutzer.COMPLIANCE, Benutzer.VERTRIEBSLEITUNG})
    @PostMapping("/api/vertrieb/portalkonten/{id}/sperre")
    @Transactional
    public ObjectNode kontoSperrenIntern(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        JsonNode d = rumpf(body);
        return konten.kontoSperren(id, d.path("sperren").asBoolean(true), d.path("grund").asString(""), k.angemeldet(), Optional.empty());
    }
}
