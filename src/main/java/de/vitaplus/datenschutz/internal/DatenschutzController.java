package de.vitaplus.datenschutz.internal;

import java.nio.charset.StandardCharsets;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.datenschutz.Berechtigungskonzept;
import de.vitaplus.datenschutz.Betroffenenanfragen;
import de.vitaplus.datenschutz.Loeschkonzept;
import de.vitaplus.datenschutz.Zugriffsueberwachung;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.NurRolle;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * VitaSale Modul 10: Datenschutz. Löschkonzept und Berechtigungskonzept für Datenschutz und Revision (lesend), das
 * Berechtigungskonzept auch für die CRM-Administration; den Löschlauf startet nur der Datenschutz. Anfragen von Betroffenen
 * bearbeitet nur der Datenschutz; die Revision sieht die Liste mit Fristen, aber keine Auskunft zur Person.
 */
@RestController
public class DatenschutzController {

    private static final String DS = Benutzer.DATENSCHUTZ, AU = Benutzer.AUDITOR, CA = Benutzer.CRM_ADMINISTRATOR;

    private final Loeschkonzept loeschkonzept;
    private final Berechtigungskonzept berechtigungen;
    private final Betroffenenanfragen anfragen;
    private final Zugriffsueberwachung zugriffe;

    DatenschutzController(Loeschkonzept loeschkonzept, Berechtigungskonzept berechtigungen, Betroffenenanfragen anfragen, Zugriffsueberwachung zugriffe) {
        this.loeschkonzept = loeschkonzept;
        this.berechtigungen = berechtigungen;
        this.anfragen = anfragen;
        this.zugriffe = zugriffe;
    }

    @NurRolle({DS, AU})
    @GetMapping("/api/datenschutz/zugriffe")
    public ObjectNode zugriffe(Anfragekontext k) {
        return zugriffe.liste(k.angemeldet());
    }

    @NurRolle({DS, AU})
    @GetMapping("/api/datenschutz/zugriffe/{id}")
    public ObjectNode zugriffsmeldung(@PathVariable String id, Anfragekontext k) {
        return zugriffe.detail(id, k.angemeldet());
    }

    @NurRolle(DS)
    @PostMapping("/api/datenschutz/zugriffe/{id}/bewertung")
    public ObjectNode bewerten(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return zugriffe.bewerten(id, body, k.angemeldet());
    }

    @NurRolle(DS)
    @PostMapping("/api/datenschutz/schutzvermerke")
    public ObjectNode schutzvermerk(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return zugriffe.vermerkSetzen(body, k.angemeldet());
    }

    @NurRolle(DS)
    @DeleteMapping("/api/datenschutz/schutzvermerke/{kundenId}")
    public ObjectNode schutzvermerkEntfernen(@PathVariable String kundenId, Anfragekontext k) {
        return zugriffe.vermerkEntfernen(kundenId, k.angemeldet());
    }

    @NurRolle({DS, AU})
    @GetMapping("/api/datenschutz/anfragen")
    public ObjectNode anfragen(Anfragekontext k) {
        return anfragen.liste(k.angemeldet());
    }

    @NurRolle(DS)
    @PostMapping("/api/datenschutz/anfragen")
    public ObjectNode anfrageAnlegen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return anfragen.anlegen(body, k.angemeldet());
    }

    @NurRolle({DS, AU})
    @GetMapping("/api/datenschutz/anfragen/{id}")
    public ObjectNode anfrage(@PathVariable String id, Anfragekontext k) {
        return anfragen.detail(id, k.angemeldet());
    }

    @NurRolle(DS)
    @PostMapping("/api/datenschutz/anfragen/{id}/art")
    public ObjectNode art(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return anfragen.artAendern(id, body, k.angemeldet());
    }

    @NurRolle(DS)
    @PostMapping("/api/datenschutz/anfragen/{id}/identitaet")
    public ObjectNode identitaet(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return anfragen.identitaet(id, body, k.angemeldet());
    }

    @NurRolle(DS)
    @PostMapping("/api/datenschutz/anfragen/{id}/verlaengern")
    public ObjectNode verlaengern(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return anfragen.verlaengern(id, body, k.angemeldet());
    }

    @NurRolle(DS)
    @PostMapping("/api/datenschutz/anfragen/{id}/abschliessen")
    public ObjectNode abschliessen(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return anfragen.abschliessen(id, body, k.angemeldet());
    }

    @NurRolle(DS)
    @GetMapping("/api/datenschutz/anfragen/{id}/schreiben")
    public ResponseEntity<byte[]> schreiben(@PathVariable String id, Anfragekontext k) {
        byte[] pdf = anfragen.schreiben(id, k.angemeldet());
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename("Datenschutz-" + id + ".pdf", StandardCharsets.UTF_8).build().toString())
                .header("X-Content-Type-Options", "nosniff").body(pdf);
    }

    @NurRolle({DS, AU})
    @GetMapping("/api/datenschutz/loeschkonzept")
    public ObjectNode loeschkonzept(Anfragekontext k) {
        return loeschkonzept.uebersicht(k.angemeldet());
    }

    @NurRolle(DS)
    @PostMapping("/api/datenschutz/loeschlauf")
    public ObjectNode loeschlauf(Anfragekontext k) {
        return loeschkonzept.jetztAusfuehren(k.angemeldet());
    }

    @NurRolle({DS, AU, CA})
    @GetMapping("/api/datenschutz/berechtigungskonzept")
    public ObjectNode berechtigungskonzept() {
        return berechtigungen.ansicht();
    }
}
