package de.vitaplus.reporting.internal;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.reporting.Berichtsregeln.Zeitraum;
import de.vitaplus.reporting.Reporting;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.NurRolle;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * VitaSale Modul 9: Reporting. Vertriebscontrolling sieht alle Berichte, Teamleitung, Marketing, Vertriebsleitung und
 * Beschwerdemanagement ihre (Prüfung je Bericht im Dienst); persönliche Dashboards, Berichtsabos und Ablage je Person.
 */
@RestController
public class ReportingController {

    private static final String VC = Benutzer.VERTRIEBSCONTROLLING, TL = Benutzer.TEAMLEITER, MK = Benutzer.MARKETING, VL = Benutzer.VERTRIEBSLEITUNG,
            BM = Benutzer.BESCHWERDEMANAGEMENT;

    private final Reporting reporting;

    public ReportingController(Reporting reporting) {
        this.reporting = reporting;
    }

    private static JsonNode koerper(JsonNode body) {
        if (body == null || !body.isObject()) throw new ApiFehler(400, "Die Anfrage ist unvollständig.");
        return body;
    }

    private static ResponseEntity<byte[]> csv(String inhalt, String name) {
        return ResponseEntity.ok().contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + ".csv\"").body(inhalt.getBytes(StandardCharsets.UTF_8));
    }

    @NurRolle({VC, TL, MK, VL, BM})
    @GetMapping("/api/berichte")
    public ObjectNode katalog(Anfragekontext k) {
        return reporting.katalog(k.angemeldet());
    }

    // ------------------------------------------------------------------ Dashboard

    @NurRolle({VC, TL, MK, VL, BM})
    @GetMapping("/api/berichte/dashboard")
    public ObjectNode dashboard(Anfragekontext k) {
        return reporting.dashboard(k.angemeldet());
    }

    @NurRolle({VC, TL, MK, VL, BM})
    @PutMapping("/api/berichte/dashboard")
    public ObjectNode dashboardSpeichern(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return reporting.dashboardSpeichern(koerper(body), k.angemeldet());
    }

    @NurRolle({VC, TL, MK, VL, BM})
    @DeleteMapping("/api/berichte/dashboard")
    public ObjectNode dashboardZuruecksetzen(Anfragekontext k) {
        return reporting.dashboardZuruecksetzen(k.angemeldet());
    }

    // ------------------------------------------------------------------ Abos und Ablage

    @NurRolle({VC, TL, MK, VL, BM})
    @GetMapping("/api/berichte/abos")
    public List<ObjectNode> abos(Anfragekontext k) {
        return reporting.abos(k.angemeldet());
    }

    @NurRolle({VC, TL, MK, VL, BM})
    @PostMapping("/api/berichte/abos")
    public ResponseEntity<ObjectNode> aboAnlegen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return ResponseEntity.status(201).body(reporting.aboAnlegen(koerper(body), k.angemeldet()));
    }

    @NurRolle({VC, TL, MK, VL, BM})
    @DeleteMapping("/api/berichte/abos/{id}")
    public Map<String, Boolean> aboLoeschen(@PathVariable String id, Anfragekontext k) {
        reporting.aboLoeschen(id, k.angemeldet());
        return Map.of("ok", true);
    }

    @NurRolle({VC, TL, MK, VL, BM})
    @PostMapping("/api/berichte/abos/{id}/lauf")
    public ResponseEntity<ObjectNode> aboJetzt(@PathVariable String id, Anfragekontext k) {
        return ResponseEntity.status(201).body(reporting.aboJetzt(id, k.angemeldet()));
    }

    @NurRolle({VC, TL, MK, VL, BM})
    @GetMapping("/api/berichte/ablage")
    public List<ObjectNode> ablage(Anfragekontext k) {
        return reporting.ablage(k.angemeldet());
    }

    @NurRolle({VC, TL, MK, VL, BM})
    @GetMapping("/api/berichte/ablage/{id}")
    public ObjectNode stand(@PathVariable String id, Anfragekontext k) {
        return reporting.stand(id, k.angemeldet());
    }

    @NurRolle({VC, TL, MK, VL, BM})
    @GetMapping("/api/berichte/ablage/{id}/export")
    public ResponseEntity<byte[]> standExport(@PathVariable String id, Anfragekontext k) {
        return csv(reporting.standExport(id, k.angemeldet()), "bericht-" + id.replaceAll("[^A-Za-z0-9-]", ""));
    }

    // ------------------------------------------------------------------ Berichte

    @NurRolle({VC, TL, MK, VL, BM})
    @GetMapping("/api/berichte/{code}")
    public ObjectNode auswertung(@PathVariable String code, @RequestParam(required = false) String zeitraum, @RequestParam(required = false) String von,
                                 @RequestParam(required = false) String bis, @RequestParam MultiValueMap<String, String> parameter,
                                 @RequestParam(required = false) String nach, Anfragekontext k) {
        Zeitraum z = reporting.zeitraum(zeitraum, von, bis);
        return reporting.auswertung(code, z, parameter.get("filter"), nach, k.angemeldet());
    }

    @NurRolle({VC, TL, MK, VL, BM})
    @GetMapping("/api/berichte/{code}/export")
    public ResponseEntity<byte[]> export(@PathVariable String code, @RequestParam(required = false) String zeitraum, @RequestParam(required = false) String von,
                                         @RequestParam(required = false) String bis, @RequestParam MultiValueMap<String, String> parameter,
                                         @RequestParam(required = false) String nach, Anfragekontext k) {
        Zeitraum z = reporting.zeitraum(zeitraum, von, bis);
        String csv = reporting.export(code, z, parameter.get("filter"), nach, k.angemeldet());
        return csv(csv, "bericht-" + code.toLowerCase().replaceAll("[^a-z0-9-]", "") + "-" + z.von() + "-" + z.bis());
    }
}
