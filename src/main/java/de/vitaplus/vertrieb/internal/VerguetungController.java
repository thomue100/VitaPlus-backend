package de.vitaplus.vertrieb.internal;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
import de.vitaplus.vertrieb.Partnerverwaltung;
import de.vitaplus.vertrieb.Verguetung;
import de.vitaplus.vertrieb.Verguetungsregeln;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.NurRolle;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * VitaSale: Schnittstelle der Vergütung. Abrechnung, Compliance und Vertriebsleitung; was jede Rolle darf, prüft {@link Verguetung}.
 * Die Partnerbetreuung sieht die Vergütung ihrer Partner im Partner-Detail. Alle anderen erhalten 403.
 */
@RestController
public class VerguetungController {

    private static final String ABRECHNUNG = Benutzer.ABRECHNUNG;
    private static final String COMPLIANCE = Benutzer.COMPLIANCE;
    private static final String LEITUNG = Benutzer.VERTRIEBSLEITUNG;

    private final Verguetung verguetung;
    private final Partnerverwaltung partner;
    private final JsonMapper json;

    public VerguetungController(Verguetung verguetung, Partnerverwaltung partner, JsonMapper json) {
        this.verguetung = verguetung;
        this.partner = partner;
        this.json = json;
    }

    private JsonNode rumpf(JsonNode body) {
        return body == null || !body.isObject() ? json.createObjectNode() : body;
    }

    @NurRolle({ABRECHNUNG, COMPLIANCE, LEITUNG})
    @GetMapping("/api/vertrieb/verguetung/kataloge")
    public Map<String, Object> kataloge(Anfragekontext k) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("vermittlungsstatus", Verguetungsregeln.VERMITTLUNGSSTATUS);
        m.put("abrechnungsstatus", Verguetungsregeln.ABRECHNUNGSSTATUS);
        m.put("buchungsarten", Verguetungsregeln.BUCHUNGSARTEN);
        m.put("buchungsstatus", Verguetungsregeln.BUCHUNGSSTATUS);
        m.put("regelstatus", Verguetungsregeln.REGELSTATUS);
        m.put("abrechnungswege", Verguetungsregeln.ABRECHNUNGSWEGE);
        m.put("klassen", Verguetungsregeln.KLASSEN);
        m.put("rolle", k.angemeldet().rolle);
        m.put("ich", k.angemeldet().id);
        return m;
    }

    // ------------------------------------------------------------------ Vermittlungen

    @NurRolle({ABRECHNUNG, COMPLIANCE, LEITUNG})
    @GetMapping("/api/vertrieb/verguetung/vermittlungen")
    public List<ObjectNode> vermittlungen(Anfragekontext k) {
        return verguetung.vermittlungen(k.angemeldet());
    }

    @NurRolle({ABRECHNUNG, COMPLIANCE, LEITUNG})
    @GetMapping("/api/vertrieb/verguetung/vermittlungen/{id}")
    public ObjectNode vermittlung(@PathVariable String id, Anfragekontext k) {
        return verguetung.vermittlung(id, k.angemeldet());
    }

    @NurRolle({ABRECHNUNG, COMPLIANCE})
    @PostMapping("/api/vertrieb/verguetung/vermittlungen/{id}/aktion")
    @Transactional
    public ObjectNode aktion(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return verguetung.aktion(id, rumpf(body), k.angemeldet());
    }

    @NurRolle({COMPLIANCE})
    @PostMapping("/api/vertrieb/verguetung/vermittlungen/{id}/zuordnung")
    @Transactional
    public ObjectNode zuordnung(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return verguetung.zuordnung(id, rumpf(body), k.angemeldet());
    }

    @NurRolle({ABRECHNUNG, COMPLIANCE})
    @PostMapping("/api/vertrieb/verguetung/vermittlungen/{id}/bewerten")
    @Transactional
    public ObjectNode bewerten(@PathVariable String id, Anfragekontext k) {
        return verguetung.neuBewerten(id, k.angemeldet());
    }

    // ------------------------------------------------------------------ Regelwerk

    @NurRolle({ABRECHNUNG, COMPLIANCE, LEITUNG})
    @GetMapping("/api/vertrieb/verguetung/regelwerk")
    public ObjectNode regelwerk(Anfragekontext k) {
        return verguetung.regelwerk(k.angemeldet());
    }

    @NurRolle({ABRECHNUNG, LEITUNG})
    @PostMapping("/api/vertrieb/verguetung/modelle")
    @Transactional
    public ObjectNode modellBeantragen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return verguetung.modellBeantragen(rumpf(body), k.angemeldet());
    }

    @NurRolle({ABRECHNUNG, COMPLIANCE, LEITUNG})
    @PostMapping("/api/vertrieb/verguetung/modelle/{id}/entscheidung")
    @Transactional
    public ObjectNode modellEntscheiden(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return verguetung.modellEntscheiden(id, rumpf(body), k.angemeldet());
    }

    // ------------------------------------------------------------------ Buchungen

    @NurRolle({ABRECHNUNG, COMPLIANCE, LEITUNG})
    @GetMapping("/api/vertrieb/verguetung/buchungen")
    public List<ObjectNode> buchungen(Anfragekontext k) {
        return verguetung.buchungen(k.angemeldet());
    }

    @NurRolle({ABRECHNUNG})
    @PostMapping("/api/vertrieb/verguetung/korrekturen")
    @Transactional
    public ObjectNode korrektur(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return verguetung.korrekturBeantragen(rumpf(body), k.angemeldet());
    }

    @NurRolle({ABRECHNUNG, COMPLIANCE})
    @PostMapping("/api/vertrieb/verguetung/korrekturen/{nr}/entscheidung")
    @Transactional
    public ObjectNode korrekturEntscheiden(@PathVariable long nr, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return verguetung.korrekturEntscheiden(nr, rumpf(body), k.angemeldet());
    }

    // ------------------------------------------------------------------ Abrechnungen

    @NurRolle({ABRECHNUNG, COMPLIANCE, LEITUNG})
    @GetMapping("/api/vertrieb/verguetung/abrechnungen")
    public List<ObjectNode> abrechnungen(Anfragekontext k) {
        return verguetung.abrechnungen(k.angemeldet());
    }

    @NurRolle({ABRECHNUNG, COMPLIANCE, LEITUNG})
    @GetMapping("/api/vertrieb/verguetung/abrechnungen/{id}")
    public ObjectNode abrechnung(@PathVariable String id, Anfragekontext k) {
        return verguetung.abrechnung(id, k.angemeldet());
    }

    @NurRolle({ABRECHNUNG})
    @PostMapping("/api/vertrieb/verguetung/abrechnungen/{id}/schritt")
    @Transactional
    public ObjectNode schritt(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return verguetung.abrechnungSchritt(id, rumpf(body), k.angemeldet());
    }

    @NurRolle({ABRECHNUNG, COMPLIANCE, LEITUNG})
    @GetMapping("/api/vertrieb/verguetung/bankfreigaben")
    public List<ObjectNode> bankfreigaben(Anfragekontext k) {
        return verguetung.offeneBankfreigaben(k.angemeldet());
    }

    @NurRolle({ABRECHNUNG})
    @PostMapping("/api/vertrieb/verguetung/bankfreigaben/{partnerId}")
    @Transactional
    public ObjectNode bankFreigeben(@PathVariable String partnerId, Anfragekontext k) {
        return verguetung.bankFreigeben(partnerId, k.angemeldet());
    }

    @NurRolle({ABRECHNUNG})
    @GetMapping("/api/vertrieb/verguetung/export")
    @Transactional
    public ResponseEntity<byte[]> export(@RequestParam(defaultValue = "") String periode, Anfragekontext k) {
        byte[] csv = verguetung.export(periode, k.angemeldet()).getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok().contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"verguetung-" + periode + ".csv\"").body(csv);
    }

    // ------------------------------------------------------------------ Compliance-Kontrollen

    @NurRolle({ABRECHNUNG, COMPLIANCE, LEITUNG})
    @GetMapping("/api/vertrieb/verguetung/kontrollen")
    public ObjectNode kontrollen(Anfragekontext k) {
        return verguetung.kontrollen(k.angemeldet());
    }

    @NurRolle({COMPLIANCE})
    @PostMapping("/api/vertrieb/verguetung/kontrollen")
    @Transactional
    public ObjectNode kontrolle(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return verguetung.kontrolleDokumentieren(rumpf(body), k.angemeldet());
    }

    @NurRolle({COMPLIANCE})
    @PutMapping("/api/vertrieb/verguetung/werbebudget")
    @Transactional
    public ObjectNode werbebudget(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return verguetung.mitgliederSetzen(rumpf(body), k.angemeldet());
    }

    // ------------------------------------------------------------------ Partner-Detail

    /** Vergütung eines Partners für das Partner-Detail (die Partnerbetreuung nur für eigene Partner). */
    @NurRolle({Benutzer.PARTNERBETREUER, COMPLIANCE, LEITUNG, ABRECHNUNG})
    @GetMapping("/api/vertrieb/partner/{id}/verguetung")
    public ObjectNode fuerPartner(@PathVariable String id, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        if (!ABRECHNUNG.equals(b.rolle)) partner.sichtbarerPartner(id, b);
        return verguetung.fuerPartner(id);
    }
}
