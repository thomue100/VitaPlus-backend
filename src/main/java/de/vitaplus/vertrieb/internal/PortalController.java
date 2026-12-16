package de.vitaplus.vertrieb.internal;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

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
import de.vitaplus.vertrieb.Partnerportal;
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
    private final Partnerportal portal;
    private final JsonMapper json;

    public PortalController(Portalkonten konten, Partnerverwaltung partner, Partnerportal portal, JsonMapper json) {
        this.portal = portal;
        this.konten = konten;
        this.partner = partner;
        this.json = json;
    }

    private JsonNode rumpf(JsonNode body) {
        return body == null || !body.isObject() ? json.createObjectNode() : body;
    }

    private Portalkonten.Kontext x(Anfragekontext k) {
        return konten.kontext(k.angemeldet());
    }

    private static ResponseEntity<byte[]> datei(String name, String mimeType, byte[] inhalt) {
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(mimeType))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline().filename(name, StandardCharsets.UTF_8).build().toString()).body(inhalt);
    }

    private static ArrayNode liste(JsonMapper json, List<ObjectNode> l) {
        ArrayNode a = json.createArrayNode();
        l.forEach(a::add);
        return a;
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

    // ------------------------------------------------------------------ Startseite, Vermittlungen

    @NurRolle({PARTNER, VERMITTLER})
    @GetMapping("/api/portal/start")
    public ObjectNode start(Anfragekontext k) {
        return portal.start(x(k));
    }

    @NurRolle({PARTNER, VERMITTLER})
    @GetMapping("/api/portal/vermittlungen")
    public ArrayNode vermittlungen(Anfragekontext k) {
        return portal.vermittlungen(x(k));
    }

    @NurRolle({PARTNER, VERMITTLER})
    @GetMapping("/api/portal/vermittlungen/formular")
    public ObjectNode formular(Anfragekontext k) {
        return portal.formular(x(k));
    }

    @NurRolle({PARTNER, VERMITTLER})
    @Begrenzt(anzahl = 30)
    @PostMapping("/api/portal/vermittlungen")
    @Transactional
    public ObjectNode uebermitteln(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return portal.uebermitteln(x(k), rumpf(body));
    }

    @NurRolle({PARTNER, VERMITTLER})
    @GetMapping("/api/portal/vermittlungen/{id}")
    public ObjectNode vermittlung(@PathVariable String id, Anfragekontext k) {
        return portal.vermittlung(x(k), id);
    }

    @NurRolle({PARTNER, VERMITTLER})
    @PutMapping("/api/portal/vermittlungen/{id}")
    @Transactional
    public ObjectNode korrigieren(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return portal.korrigieren(x(k), id, rumpf(body));
    }

    @NurRolle({PARTNER, VERMITTLER})
    @PostMapping("/api/portal/vermittlungen/{id}/nachweise")
    @Transactional
    public ObjectNode vermittlungNachweis(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return portal.vermittlungNachweis(x(k), id, rumpf(body));
    }

    // ------------------------------------------------------------------ Abrechnung

    @NurRolle({PARTNER, VERMITTLER})
    @GetMapping("/api/portal/abrechnungen")
    public ObjectNode abrechnungen(Anfragekontext k) {
        return portal.abrechnungen(x(k));
    }

    @NurRolle({PARTNER, VERMITTLER})
    @GetMapping("/api/portal/abrechnungen/{id}")
    public ObjectNode abrechnung(@PathVariable String id, Anfragekontext k) {
        return portal.abrechnung(x(k), id);
    }

    @NurRolle({PARTNER, VERMITTLER})
    @GetMapping("/api/portal/abrechnungen/{id}/beleg")
    public ResponseEntity<byte[]> beleg(@PathVariable String id, Anfragekontext k) {
        Partnerportal.Beleg b = portal.beleg(x(k), id);
        return datei(b.dateiname(), "application/pdf", b.inhalt());
    }

    @NurRolle({PARTNER})
    @PostMapping("/api/portal/abrechnungen/{id}/rechnung")
    @Transactional
    public ObjectNode rechnung(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return portal.rechnungEinreichen(x(k), id, rumpf(body));
    }

    // ------------------------------------------------------------------ Stammdaten, Vermittler, Nachweise

    @NurRolle({PARTNER, VERMITTLER})
    @GetMapping("/api/portal/stammdaten")
    public ObjectNode stammdaten(Anfragekontext k) {
        return portal.stammdaten(x(k));
    }

    @NurRolle({PARTNER})
    @PutMapping("/api/portal/stammdaten")
    @Transactional
    public ObjectNode stammdatenAendern(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return portal.stammdatenAendern(x(k), rumpf(body));
    }

    @NurRolle({PARTNER})
    @PostMapping("/api/portal/nachweise")
    @Transactional
    public ObjectNode nachweisPartner(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Portalkonten.Kontext c = x(k);
        return portal.nachweisHochladen(c, "PARTNER", c.partnerId(), rumpf(body));
    }

    @NurRolle({PARTNER, VERMITTLER})
    @PostMapping("/api/portal/vermittler/{id}/nachweise")
    @Transactional
    public ObjectNode nachweisVermittler(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return portal.nachweisHochladen(x(k), "VERMITTLER", id, rumpf(body));
    }

    @NurRolle({PARTNER})
    @PostMapping("/api/portal/vermittler")
    @Transactional
    public ObjectNode vermittlerMelden(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return portal.vermittlerMelden(x(k), rumpf(body));
    }

    @NurRolle({PARTNER})
    @PostMapping("/api/portal/registrierung/einreichen")
    @Transactional
    public ObjectNode einreichen(Anfragekontext k) {
        return portal.einreichen(x(k));
    }

    // ------------------------------------------------------------------ Dokumente

    @NurRolle({PARTNER, VERMITTLER})
    @GetMapping("/api/portal/dokumente")
    public ArrayNode dokumente(Anfragekontext k) {
        return liste(json, portal.dokumente(x(k)));
    }

    @NurRolle({PARTNER, VERMITTLER})
    @GetMapping("/api/portal/dokumente/{id}/inhalt")
    public ResponseEntity<byte[]> dokumentInhalt(@PathVariable String id, Anfragekontext k) {
        Partnerportal.Inhalt i = portal.dokumentInhalt(x(k), id);
        return datei(i.name(), i.mimeType(), i.daten());
    }

    @NurRolle({PARTNER, VERMITTLER})
    @PostMapping("/api/portal/dokumente/{id}/kenntnisnahme")
    @Transactional
    public ArrayNode kenntnisnahme(@PathVariable String id, Anfragekontext k) {
        return liste(json, portal.kenntnisnehmen(x(k), id));
    }

    // ------------------------------------------------------------------ Nachrichten, Benachrichtigungen

    @NurRolle({PARTNER, VERMITTLER})
    @GetMapping("/api/portal/nachrichten")
    public ArrayNode nachrichten(Anfragekontext k) {
        return portal.nachrichten(x(k));
    }

    @NurRolle({PARTNER, VERMITTLER})
    @Begrenzt(anzahl = 20)
    @PostMapping("/api/portal/nachrichten")
    @Transactional
    public ObjectNode nachrichtSenden(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return portal.nachrichtSenden(x(k), rumpf(body));
    }

    @NurRolle({PARTNER, VERMITTLER})
    @GetMapping("/api/portal/nachrichten/{id}")
    @Transactional
    public ObjectNode nachricht(@PathVariable String id, Anfragekontext k) {
        return portal.nachricht(x(k), id);
    }

    @NurRolle({PARTNER, VERMITTLER})
    @Begrenzt(anzahl = 30)
    @PostMapping("/api/portal/nachrichten/{id}/antwort")
    @Transactional
    public ObjectNode antworten(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return portal.antworten(x(k), id, rumpf(body));
    }

    @NurRolle({PARTNER, VERMITTLER})
    @GetMapping("/api/portal/nachrichten/{id}/anhang/{dateiId}")
    public ResponseEntity<byte[]> anhang(@PathVariable String id, @PathVariable String dateiId, Anfragekontext k) {
        Partnerportal.Inhalt i = portal.nachrichtAnhang(x(k), id, dateiId);
        return datei(i.name(), i.mimeType(), i.daten());
    }

    @NurRolle({PARTNER, VERMITTLER})
    @GetMapping("/api/portal/benachrichtigungen")
    public ObjectNode benachrichtigungen(Anfragekontext k) {
        return portal.benachrichtigungen(x(k));
    }

    @NurRolle({PARTNER, VERMITTLER})
    @PutMapping("/api/portal/benachrichtigungen/{id}/gelesen")
    @Transactional
    public ObjectNode gelesen(@PathVariable String id, Anfragekontext k) {
        return portal.gelesen(x(k), id);
    }

    // ------------------------------------------------------------------ VitaSale: Nachrichteneingang und Bibliothek

    @NurRolle({Benutzer.PARTNERBETREUER, Benutzer.COMPLIANCE, Benutzer.VERTRIEBSLEITUNG})
    @GetMapping("/api/vertrieb/portalnachrichten")
    public ArrayNode eingang(Anfragekontext k) {
        return portal.eingang(k.angemeldet());
    }

    @NurRolle({Benutzer.PARTNERBETREUER, Benutzer.COMPLIANCE, Benutzer.VERTRIEBSLEITUNG})
    @GetMapping("/api/vertrieb/portalnachrichten/{id}")
    @Transactional
    public ObjectNode nachrichtIntern(@PathVariable String id, Anfragekontext k) {
        return portal.nachrichtIntern(id, k.angemeldet());
    }

    @NurRolle({Benutzer.PARTNERBETREUER, Benutzer.COMPLIANCE, Benutzer.VERTRIEBSLEITUNG})
    @PostMapping("/api/vertrieb/portalnachrichten/{id}/antwort")
    @Transactional
    public ObjectNode antwortenIntern(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return portal.antwortenIntern(id, rumpf(body), k.angemeldet());
    }

    @NurRolle({Benutzer.PARTNERBETREUER, Benutzer.COMPLIANCE, Benutzer.VERTRIEBSLEITUNG})
    @PostMapping("/api/vertrieb/portalnachrichten/{id}/erledigt")
    @Transactional
    public ObjectNode erledigt(@PathVariable String id, Anfragekontext k) {
        return portal.nachrichtErledigt(id, k.angemeldet());
    }

    @NurRolle({Benutzer.PARTNERBETREUER, Benutzer.COMPLIANCE, Benutzer.VERTRIEBSLEITUNG})
    @GetMapping("/api/vertrieb/portalnachrichten/{id}/anhang/{dateiId}")
    public ResponseEntity<byte[]> anhangIntern(@PathVariable String id, @PathVariable String dateiId, Anfragekontext k) {
        Partnerportal.Inhalt i = portal.nachrichtAnhangIntern(id, dateiId, k.angemeldet());
        return datei(i.name(), i.mimeType(), i.daten());
    }

    @NurRolle({Benutzer.PARTNERBETREUER, Benutzer.COMPLIANCE, Benutzer.VERTRIEBSLEITUNG})
    @GetMapping("/api/vertrieb/partner/{id}/portalnachrichten")
    public ArrayNode nachrichtenZumPartner(@PathVariable String id, Anfragekontext k) {
        return portal.nachrichtenZumPartner(id, k.angemeldet());
    }

    @NurRolle({Benutzer.PARTNERBETREUER, Benutzer.COMPLIANCE, Benutzer.VERTRIEBSLEITUNG})
    @PostMapping("/api/vertrieb/partner/{id}/portalnachrichten")
    @Transactional
    public ObjectNode nachrichtAnPartner(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return portal.nachrichtAnPartner(id, rumpf(body), k.angemeldet());
    }

    @NurRolle({Benutzer.PARTNERBETREUER, Benutzer.COMPLIANCE, Benutzer.VERTRIEBSLEITUNG})
    @GetMapping("/api/vertrieb/portaldokumente")
    public ArrayNode bibliothek(Anfragekontext k) {
        return liste(json, portal.bibliothek(k.angemeldet()));
    }

    @NurRolle({Benutzer.PARTNERBETREUER, Benutzer.COMPLIANCE, Benutzer.VERTRIEBSLEITUNG})
    @PostMapping("/api/vertrieb/portaldokumente")
    @Transactional
    public ObjectNode dokumentAnlegen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return portal.dokumentAnlegen(rumpf(body), k.angemeldet());
    }

    @NurRolle({Benutzer.PARTNERBETREUER, Benutzer.COMPLIANCE, Benutzer.VERTRIEBSLEITUNG})
    @PostMapping("/api/vertrieb/portaldokumente/{id}/zurueckziehen")
    @Transactional
    public ObjectNode dokumentZurueckziehen(@PathVariable String id, Anfragekontext k) {
        return portal.dokumentZurueckziehen(id, k.angemeldet());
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
