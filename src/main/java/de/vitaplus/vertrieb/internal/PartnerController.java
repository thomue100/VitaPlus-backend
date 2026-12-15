package de.vitaplus.vertrieb.internal;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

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
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.vertrieb.Partnerregeln;
import de.vitaplus.vertrieb.Partnerverwaltung;
import de.vitaplus.vertrieb.Vertriebsgebiete;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.NurRolle;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * VitaSale: Schnittstelle des Partnermanagements. Partnerbetreuung, Compliance und Vertriebsleitung; die Revision (Auditor) liest
 * nur das Protokoll. Alle anderen – auch Versicherte und Sachbearbeitung – erhalten 403. Der zweite Faktor ist für alle
 * Mitarbeitenden Pflicht (Zugangsprüfung).
 */
@RestController
public class PartnerController {

    private static final String BETREUUNG = Benutzer.PARTNERBETREUER;
    private static final String COMPLIANCE = Benutzer.COMPLIANCE;
    private static final String LEITUNG = Benutzer.VERTRIEBSLEITUNG;
    private static final String AUDITOR = Benutzer.AUDITOR;

    private final Partnerverwaltung partner;
    private final JsonMapper json;
    private final Zeit zeit;

    public PartnerController(Partnerverwaltung partner, JsonMapper json, Zeit zeit) {
        this.partner = partner;
        this.json = json;
        this.zeit = zeit;
    }

    private JsonNode rumpf(JsonNode body) {
        return body == null || !body.isObject() ? json.createObjectNode() : body;
    }

    /** Kataloge des Partnermanagements, Partnertypen, Partnerbetreuung und die eigene Rolle. */
    @NurRolle({BETREUUNG, COMPLIANCE, LEITUNG, AUDITOR})
    @GetMapping("/api/vertrieb/partner/kataloge")
    public Map<String, Object> kataloge(Anfragekontext k) {
        Benutzer b = k.angemeldet();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", Partnerregeln.STATUS);
        m.put("aktionen", Partnerregeln.AKTIONEN);
        m.put("nachweise", Partnerregeln.NACHWEISE);
        m.put("kategorien", Partnerregeln.KATEGORIEN);
        m.put("vermittlertypen", Partnerregeln.VERMITTLERTYPEN);
        m.put("betreuungsarten", Partnerregeln.BETREUUNGSARTEN);
        m.put("vertragsstatus", Partnerregeln.VERTRAGSSTATUS);
        m.put("vertragsstatusPartner", Partnerregeln.VERTRAGSSTATUS_PARTNER);
        Map<String, String> gebiete = new LinkedHashMap<>();
        for (String g : Vertriebsgebiete.ALLE) gebiete.put(g, Vertriebsgebiete.NAMEN.get(g));
        m.put("regionen", gebiete);
        m.put("typen", partner.typen());
        m.put("betreuung", partner.partnerbetreuung().stream().map(p -> {
            ObjectNode o = json.createObjectNode().put("id", p.id).put("name", p.vorname + " " + p.nachname);
            o.set("gebiete", p.profil.path("gebiete").isArray() ? p.profil.path("gebiete") : json.createArrayNode());
            return o;
        }).toList());
        ObjectNode ich = json.createObjectNode().put("id", b.id).put("rolle", b.rolle).put("name", b.vollerName());
        ich.set("gebiete", b.profil.path("gebiete").isArray() ? b.profil.path("gebiete") : json.createArrayNode());
        m.put("ich", ich);
        m.put("heute", zeit.heute().toString());
        return m;
    }

    /** Partnerliste mit Suche und Filtern: Typ, Status, Region, Betreuung, Vertragsablauf in den nächsten {@code ablaufTage} Tagen. */
    @NurRolle({BETREUUNG, COMPLIANCE, LEITUNG})
    @GetMapping("/api/vertrieb/partner")
    public List<ObjectNode> liste(@RequestParam(required = false) String typ, @RequestParam(required = false) String status,
                                  @RequestParam(required = false) String region, @RequestParam(required = false) String betreuer,
                                  @RequestParam(required = false) Integer ablaufTage, @RequestParam(required = false) String suche, Anfragekontext k) {
        String s = suche == null ? "" : suche.strip().toLowerCase(Locale.ROOT);
        return partner.sichtbarePartner(k.angemeldet()).stream()
                .filter(p -> leer(typ) || typ.equals(p.path("typ").asString()))
                .filter(p -> leer(status) || List.of(status.split(",")).contains(p.path("status").asString()))
                .filter(p -> leer(region) || region.equals(p.path("region").asString("")))
                .filter(p -> leer(betreuer) || ("ohne".equals(betreuer) ? p.path("betreuerId").asString("").isEmpty() : betreuer.equals(p.path("betreuerId").asString(""))))
                .filter(p -> s.isEmpty() || treffer(p, s))
                .map(partner::anzeige)
                .filter(p -> ablaufTage == null || (p.has("vertragsendeInTagen") && p.path("vertragsendeInTagen").asLong() >= 0
                        && p.path("vertragsendeInTagen").asLong() <= ablaufTage))
                .toList();
    }

    private static boolean leer(String s) {
        return s == null || s.isBlank();
    }

    private static boolean treffer(JsonNode p, String s) {
        for (String f : List.of("id", "name", "email", "telefon")) if (p.path(f).asString("").toLowerCase(Locale.ROOT).contains(s)) return true;
        return p.path("anschrift").path("ort").asString("").toLowerCase(Locale.ROOT).contains(s)
                || p.path("anschrift").path("plz").asString("").startsWith(s);
    }

    @NurRolle({BETREUUNG, COMPLIANCE, LEITUNG})
    @GetMapping("/api/vertrieb/partner/dashboard")
    public Map<String, Object> dashboard(Anfragekontext k) {
        return partner.dashboard(k.angemeldet());
    }

    @NurRolle({BETREUUNG, COMPLIANCE, LEITUNG})
    @GetMapping("/api/vertrieb/partner/{id}")
    public ObjectNode detail(@PathVariable String id, Anfragekontext k) {
        return partner.detail(id, k.angemeldet());
    }

    @NurRolle({BETREUUNG, LEITUNG})
    @PostMapping("/api/vertrieb/partner")
    @Transactional(noRollbackFor = ApiFehler.class)
    public ObjectNode anlegen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return partner.anzeige(partner.partnerAnlegen(rumpf(body), k.angemeldet()));
    }

    @NurRolle({BETREUUNG, LEITUNG})
    @PutMapping("/api/vertrieb/partner/{id}")
    @Transactional(noRollbackFor = ApiFehler.class)
    public ObjectNode aendern(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return partner.anzeige(partner.partnerAendern(id, rumpf(body), k.angemeldet()));
    }

    /** Lebenszyklus: {@code aktion} (Registrierung, Prüfung mit {@code ergebnis}, Freigabe, Sperre …) und ggf. {@code grund}. */
    @NurRolle({BETREUUNG, COMPLIANCE, LEITUNG})
    @PostMapping("/api/vertrieb/partner/{id}/status")
    @Transactional(noRollbackFor = ApiFehler.class)
    public ObjectNode status(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return partner.anzeige(partner.partnerAktion(id, rumpf(body), k.angemeldet()));
    }

    @NurRolle({BETREUUNG, LEITUNG})
    @PostMapping("/api/vertrieb/partner/{id}/nachweise")
    @Transactional(noRollbackFor = ApiFehler.class)
    public ObjectNode nachweis(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return partner.anzeige(partner.nachweisErfassen("PARTNER", id, rumpf(body), k.angemeldet()));
    }

    @NurRolle({BETREUUNG, LEITUNG})
    @PostMapping("/api/vertrieb/partner/{id}/vertraege")
    @Transactional(noRollbackFor = ApiFehler.class)
    public ObjectNode vertrag(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return partner.anzeige(partner.vertragAnlegen(id, rumpf(body), k.angemeldet()));
    }

    /** Vertragsversion: {@code aktion} EINREICHEN, FREIGEBEN, ABLEHNEN oder KUENDIGEN. */
    @NurRolle({BETREUUNG, COMPLIANCE, LEITUNG})
    @PostMapping("/api/vertrieb/partner/{id}/vertraege/{vertrag}")
    @Transactional(noRollbackFor = ApiFehler.class)
    public ObjectNode vertragAktion(@PathVariable String id, @PathVariable String vertrag, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return partner.anzeige(partner.vertragAktion(id, vertrag, rumpf(body), k.angemeldet()));
    }

    @NurRolle({BETREUUNG, COMPLIANCE, LEITUNG})
    @PostMapping("/api/vertrieb/partner/{id}/betreuung")
    @Transactional(noRollbackFor = ApiFehler.class)
    public ObjectNode betreuung(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return partner.betreuungErfassen(id, rumpf(body), k.angemeldet());
    }

    @NurRolle({BETREUUNG, COMPLIANCE, LEITUNG})
    @PostMapping("/api/vertrieb/partner/{id}/betreuung/{nr}/erledigt")
    @Transactional(noRollbackFor = ApiFehler.class)
    public ObjectNode erledigt(@PathVariable String id, @PathVariable long nr, Anfragekontext k) {
        return partner.betreuungErledigen(id, nr, k.angemeldet());
    }

    // ------------------------------------------------------------------ Vermittler

    @NurRolle({BETREUUNG, LEITUNG})
    @PostMapping("/api/vertrieb/partner/{id}/vermittler")
    @Transactional(noRollbackFor = ApiFehler.class)
    public ObjectNode vermittlerAnlegen(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        ObjectNode v = partner.vermittlerAnlegen(id, rumpf(body), k.angemeldet());
        return partner.vermittlerDetail(v.path("id").asString(), k.angemeldet());
    }

    @NurRolle({BETREUUNG, COMPLIANCE, LEITUNG})
    @GetMapping("/api/vertrieb/vermittler/{id}")
    public ObjectNode vermittler(@PathVariable String id, Anfragekontext k) {
        return partner.vermittlerDetail(id, k.angemeldet());
    }

    @NurRolle({BETREUUNG, LEITUNG})
    @PutMapping("/api/vertrieb/vermittler/{id}")
    @Transactional(noRollbackFor = ApiFehler.class)
    public ObjectNode vermittlerAendern(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        partner.vermittlerAendern(id, rumpf(body), k.angemeldet());
        return partner.vermittlerDetail(id, k.angemeldet());
    }

    @NurRolle({BETREUUNG, COMPLIANCE, LEITUNG})
    @PostMapping("/api/vertrieb/vermittler/{id}/status")
    @Transactional(noRollbackFor = ApiFehler.class)
    public ObjectNode vermittlerStatus(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        partner.vermittlerAktion(id, rumpf(body), k.angemeldet());
        return partner.vermittlerDetail(id, k.angemeldet());
    }

    @NurRolle({BETREUUNG, LEITUNG})
    @PostMapping("/api/vertrieb/vermittler/{id}/nachweise")
    @Transactional(noRollbackFor = ApiFehler.class)
    public ObjectNode vermittlerNachweis(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        partner.nachweisErfassen("VERMITTLER", id, rumpf(body), k.angemeldet());
        return partner.vermittlerDetail(id, k.angemeldet());
    }

    /** Auswahl der Vermittler für das Lead-Formular (Vertrieb): mit Partner und Zulässigkeit, ohne weitere Angaben. */
    @NurRolle({Benutzer.VERTRIEB, Benutzer.AUSSENDIENST, LEITUNG})
    @GetMapping("/api/vertrieb/vermittlerauswahl")
    public List<ObjectNode> vermittlerauswahl() {
        return partner.vermittlerauswahl();
    }

    // ------------------------------------------------------------------ Partnertypen

    @NurRolle({BETREUUNG, COMPLIANCE, LEITUNG, AUDITOR})
    @GetMapping("/api/vertrieb/partnertypen")
    public List<ObjectNode> partnertypen() {
        return partner.typen();
    }

    @NurRolle({COMPLIANCE, LEITUNG})
    @PostMapping("/api/vertrieb/partnertypen")
    @Transactional(noRollbackFor = ApiFehler.class)
    public ObjectNode partnertypAnlegen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        JsonNode d = rumpf(body);
        return partner.typSpeichern(d.path("schluessel").asString("").strip(), d, k.angemeldet(), true);
    }

    @NurRolle({COMPLIANCE, LEITUNG})
    @PutMapping("/api/vertrieb/partnertypen/{schluessel}")
    @Transactional(noRollbackFor = ApiFehler.class)
    public ObjectNode partnertypAendern(@PathVariable String schluessel, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return partner.typSpeichern(schluessel, rumpf(body), k.angemeldet(), false);
    }

    // ------------------------------------------------------------------ Protokoll

    /** Revisionsprotokoll (nur lesen): Revision, Compliance und Vertriebsleitung. */
    @NurRolle({AUDITOR, COMPLIANCE, LEITUNG})
    @GetMapping("/api/vertrieb/protokoll")
    public List<ObjectNode> protokoll(@RequestParam(required = false) String partner, @RequestParam(required = false) String objekt,
                                      @RequestParam(required = false) String aktion, @RequestParam(required = false) String von,
                                      @RequestParam(required = false) String bis) {
        return this.partner.protokoll(partner, objekt, aktion, von, bis);
    }

    @NurRolle({AUDITOR, COMPLIANCE, LEITUNG})
    @GetMapping("/api/vertrieb/protokoll/pruefung")
    public Map<String, Object> kettePruefen() {
        return partner.kettePruefen();
    }
}
