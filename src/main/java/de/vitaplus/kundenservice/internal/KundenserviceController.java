package de.vitaplus.kundenservice.internal;

import java.util.List;
import java.util.Map;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.VitaPlusEigenschaften;
import de.vitaplus.kundenservice.Kontaktcenter;
import de.vitaplus.kundenservice.Versichertenuebersicht;
import de.vitaplus.kundenservice.Verlaufszusammenfassung;
import de.vitaplus.kundenservice.Vorgangsmanagement;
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
    private static final String TL = Benutzer.TEAMLEITER;

    private final Versichertenuebersicht uebersicht;
    private final Kontaktcenter kontakte;
    private final Vorgangsmanagement vorgaenge;
    private final VitaPlusEigenschaften eigenschaften;
    private final Verlaufszusammenfassung zusammenfassung;

    public KundenserviceController(Versichertenuebersicht uebersicht, Kontaktcenter kontakte, Vorgangsmanagement vorgaenge, VitaPlusEigenschaften eigenschaften,
                                   Verlaufszusammenfassung zusammenfassung) {
        this.zusammenfassung = zusammenfassung;
        this.uebersicht = uebersicht;
        this.kontakte = kontakte;
        this.vorgaenge = vorgaenge;
        this.eigenschaften = eigenschaften;
    }

    private void nurDemo() {
        if (!eigenschaften.demo()) throw new ApiFehler(404, "Die angeforderte Ressource wurde nicht gefunden.");
    }

    // ------------------------------------------------------------------ Kontaktcenter (Omnichannel)

    @NurRolle({KB, SC, TL})
    @GetMapping("/api/kundenservice/kataloge")
    public ObjectNode kataloge(Anfragekontext k) {
        return kontakte.kataloge(k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @GetMapping("/api/kundenservice/kontakte")
    public Map<String, Object> kontakte(@RequestParam(name = "status", required = false) String status, @RequestParam(name = "kanal", required = false) String kanal,
                                        @RequestParam(name = "q", required = false) String q, Anfragekontext k) {
        return kontakte.liste(status, kanal, q, k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @PostMapping("/api/kundenservice/kontakte")
    public ObjectNode erfassen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return kontakte.erfassen(body, k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @GetMapping("/api/kundenservice/kontakte/{id}")
    public ObjectNode kontakt(@PathVariable String id, Anfragekontext k) {
        return kontakte.detail(id, k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @PostMapping("/api/kundenservice/kontakte/{id}/zuordnung")
    public ObjectNode zuordnen(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return kontakte.zuordnen(id, body, k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @PutMapping("/api/kundenservice/kontakte/{id}/anliegen")
    public ObjectNode anliegen(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return kontakte.anliegenAendern(id, body, k.angemeldet());
    }

    /** KI-Vorschlag zum Kontakt übernehmen, ändern oder ablehnen */
    @NurRolle({KB, SC, TL})
    @PostMapping("/api/kundenservice/kontakte/{id}/ki")
    public ObjectNode kiEntscheiden(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return kontakte.kiEntscheiden(id, body, k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @PostMapping(path = "/api/kundenservice/kontakte/{id}/dokumente", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ObjectNode dokumentHochladen(@PathVariable String id, @RequestParam(name = "datei", required = false) MultipartFile datei, Anfragekontext k) throws IOException {
        if (datei == null) throw new ApiFehler(400, "Bitte wählen Sie eine Datei.", "datei", "DATEI_FEHLT");
        if (datei.getSize() > 5L * 1024 * 1024) throw new ApiFehler(413, "Die Datei ist größer als 5 MB.", "datei", "DATEI_ZU_GROSS");
        return kontakte.dokumentHochladen(id, datei.getOriginalFilename(), datei.getContentType(), datei.getBytes(), k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @GetMapping("/api/kundenservice/kontakte/{id}/dokumente/{dokumentId}/inhalt")
    public ResponseEntity<byte[]> dokumentInhalt(@PathVariable String id, @PathVariable String dokumentId, Anfragekontext k) {
        Kontaktcenter.Dokumentinhalt d = kontakte.dokumentInhalt(id, dokumentId, k.angemeldet());
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(d.mimeType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline().filename(d.name(), StandardCharsets.UTF_8).build().toString())
                .header("X-Content-Type-Options", "nosniff").body(d.inhalt());
    }

    @NurRolle({KB, SC, TL})
    @PostMapping("/api/kundenservice/kontakte/{id}/dokumente/{dokumentId}/ki")
    public ObjectNode dokumentTyp(@PathVariable String id, @PathVariable String dokumentId, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return kontakte.dokumentTypEntscheiden(id, dokumentId, body, k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @PostMapping("/api/kundenservice/kontakte/{id}/dokumente/{dokumentId}/angaben/{feld}")
    public ObjectNode dokumentAngabe(@PathVariable String id, @PathVariable String dokumentId, @PathVariable String feld, @RequestBody(required = false) JsonNode body,
                                     Anfragekontext k) {
        return kontakte.angabeEntscheiden(id, dokumentId, feld, body, k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @PostMapping("/api/kundenservice/kontakte/{id}/notizen")
    public ObjectNode notiz(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return kontakte.notiz(id, body, k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @PostMapping("/api/kundenservice/kontakte/{id}/weiterleitung")
    public ObjectNode weiterleiten(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return kontakte.weiterleiten(id, body, k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @PostMapping("/api/kundenservice/kontakte/{id}/status")
    public ObjectNode status(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return kontakte.statusSetzen(id, body, k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @PostMapping("/api/kundenservice/kontakte/{id}/verknuepfung")
    public ObjectNode verknuepfen(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return kontakte.verknuepfen(id, body, k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @PostMapping("/api/kundenservice/kontakte/{id}/kein-doppel")
    public ObjectNode keinDoppel(@PathVariable String id, Anfragekontext k) {
        return kontakte.keinDoppel(id, k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @PostMapping("/api/kundenservice/kontakte/{id}/eingangsbestaetigung")
    public ObjectNode eingangsbestaetigung(@PathVariable String id, Anfragekontext k) {
        return kontakte.eingangsbestaetigung(id, k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @PostMapping("/api/kundenservice/kontakte/{id}/identifizierung")
    public ObjectNode identifizieren(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return kontakte.identifizieren(id, body, k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @PostMapping("/api/kundenservice/kontakte/{id}/ende")
    public ObjectNode beenden(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return kontakte.beenden(id, body, k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @GetMapping("/api/kundenservice/telefonie")
    public ObjectNode telefonie(Anfragekontext k) {
        return kontakte.telefonie(k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @PostMapping("/api/kundenservice/telefonie/annehmen")
    public ObjectNode annehmen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return kontakte.annehmen(body, k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @GetMapping("/api/kundenservice/statistik")
    public ObjectNode statistik(@RequestParam(name = "tage", required = false, defaultValue = "7") int tage) {
        return kontakte.statistik(tage);
    }

    @NurRolle({KB, SC, TL})
    @GetMapping("/api/kundenservice/kunden/{kundenId}/vorlagen/{code}")
    public ObjectNode vorlage(@PathVariable String kundenId, @PathVariable String code, @RequestParam(name = "vorgangId", required = false) String vorgangId,
                              @RequestParam(name = "kontaktId", required = false) String kontaktId, Anfragekontext k) {
        return kontakte.vorlage(kundenId, code, vorgangId, kontaktId, k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @PostMapping("/api/kundenservice/kunden/{kundenId}/nachrichten")
    public ObjectNode nachricht(@PathVariable String kundenId, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return kontakte.nachrichtSenden(kundenId, body, k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @GetMapping("/api/kundenservice/rueckrufe")
    public List<ObjectNode> rueckrufe(@RequestParam(name = "alle", required = false) String alle, Anfragekontext k) {
        return kontakte.rueckrufe("true".equals(alle), k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @PostMapping("/api/kundenservice/kunden/{kundenId}/rueckrufe")
    public ObjectNode rueckruf(@PathVariable String kundenId, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return kontakte.rueckrufAnlegen(kundenId, body, k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @PostMapping("/api/kundenservice/rueckrufe/{id}/versuch")
    public ObjectNode rueckrufVersuch(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return kontakte.rueckrufVersuch(id, body, k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @GetMapping("/api/kundenservice/termine/tage")
    public List<String> termintage() {
        return kontakte.termintage();
    }

    @NurRolle({KB, SC, TL})
    @GetMapping("/api/kundenservice/termine/slots")
    public List<Map<String, Object>> terminslots(@RequestParam(required = false) String datum, @RequestParam(required = false) String kanal,
                                                 @RequestParam(required = false) String filiale) {
        return kontakte.terminslots(datum, kanal, filiale);
    }

    @NurRolle({KB, SC, TL})
    @PostMapping("/api/kundenservice/kunden/{kundenId}/termine")
    public ObjectNode termin(@PathVariable String kundenId, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return kontakte.terminBuchen(kundenId, body, k.angemeldet());
    }

    /** Demo-Werkzeug: eingehenden Anruf simulieren (statt CTI-Schnittstelle). */
    @NurRolle({KB, SC, TL})
    @PostMapping("/api/kundenservice/demo/anruf")
    public ObjectNode anrufSimulieren(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        nurDemo();
        return kontakte.anrufSimulieren(body, k.angemeldet());
    }

    /** Demo-Werkzeug: Beispiel-Eingang über einen Kanal erzeugen. */
    @NurRolle({KB, SC, TL})
    @PostMapping("/api/kundenservice/demo/eingang")
    public ObjectNode eingangSimulieren(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        nurDemo();
        return kontakte.eingangSimulieren(body, k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @GetMapping("/api/kundenservice/kunden")
    public Map<String, Object> suchen(@RequestParam(name = "q", required = false) String q,
                                      @RequestParam(name = "geburtsdatum", required = false) String geburtsdatum) {
        return uebersicht.suchen(q, geburtsdatum);
    }

    /** KI-Zusammenfassung des Verlaufs einer Person (optional ohne den gerade geöffneten Kontakt) */
    @NurRolle({KB, SC, TL})
    @PostMapping("/api/kundenservice/kunden/{kundenId}/zusammenfassung")
    public ObjectNode zusammenfassen(@PathVariable String kundenId, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return zusammenfassung.erstellen(kundenId, body, k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @PostMapping("/api/kundenservice/kunden/{kundenId}/zusammenfassung/{kiId}")
    public ObjectNode zusammenfassungBewerten(@PathVariable String kundenId, @PathVariable String kiId, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return zusammenfassung.entscheiden(kundenId, kiId, body, k.angemeldet());
    }

    /** KI-Antwortvorschlag zu einem schriftlichen Eingang */
    @NurRolle({KB, SC, TL})
    @PostMapping("/api/kundenservice/kontakte/{id}/antwortvorschlag")
    public ObjectNode antwortvorschlag(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return kontakte.antwortvorschlag(id, body, k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @PostMapping("/api/kundenservice/kontakte/{id}/antwortvorschlag/{kiId}")
    public ObjectNode antwortVerwerfen(@PathVariable String id, @PathVariable String kiId, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return kontakte.antwortVerwerfen(id, kiId, body, k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @GetMapping("/api/kundenservice/kunden/{kundenId}")
    public ObjectNode kunde(@PathVariable String kundenId, Anfragekontext k) {
        return vorgaenge.inUebersicht(uebersicht.uebersicht(kundenId, k.angemeldet()), k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @PutMapping("/api/kundenservice/kunden/{kundenId}/kontakt")
    public ObjectNode kontakt(@PathVariable String kundenId, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return vorgaenge.inUebersicht(uebersicht.kontaktAendern(kundenId, body, k.angemeldet()), k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @PostMapping("/api/kundenservice/kunden/{kundenId}/einwilligungen/{code}/widerruf")
    public ObjectNode widerruf(@PathVariable String kundenId, @PathVariable String code, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return vorgaenge.inUebersicht(uebersicht.widerrufErfassen(kundenId, code, body, k.angemeldet()), k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @PostMapping("/api/kundenservice/kunden/{kundenId}/hinweise")
    public ObjectNode hinweis(@PathVariable String kundenId, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return vorgaenge.inUebersicht(uebersicht.hinweisAnlegen(kundenId, body, k.angemeldet()), k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @PostMapping("/api/kundenservice/kunden/{kundenId}/hinweise/{hinweisId}/erledigt")
    public ObjectNode erledigt(@PathVariable String kundenId, @PathVariable String hinweisId, Anfragekontext k) {
        return vorgaenge.inUebersicht(uebersicht.hinweisErledigen(kundenId, hinweisId, k.angemeldet()), k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @GetMapping("/api/kundenservice/wiedervorlagen")
    public List<ObjectNode> wiedervorlagen(Anfragekontext k) {
        return uebersicht.meineWiedervorlagen(k.angemeldet());
    }

    @NurRolle({KB, SC, TL})
    @GetMapping("/api/kundenservice/mitarbeitende")
    public List<Map<String, Object>> mitarbeitende() {
        return uebersicht.mitarbeitende();
    }

    /** Demo-Werkzeug: Erreichbarkeit des Bestandssystems (führendes System) lesen und umschalten. */
    @NurRolle({KB, SC, TL})
    @GetMapping("/api/kundenservice/demo/bestand")
    public Map<String, Object> bestand() {
        if (!eigenschaften.demo()) throw new ApiFehler(404, "Die angeforderte Ressource wurde nicht gefunden.");
        return Map.of("erreichbar", uebersicht.bestandErreichbar());
    }

    @NurRolle({KB, SC, TL})
    @PutMapping("/api/kundenservice/demo/bestand")
    public Map<String, Object> bestandSetzen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        if (!eigenschaften.demo()) throw new ApiFehler(404, "Die angeforderte Ressource wurde nicht gefunden.");
        return uebersicht.bestandSetzen(body != null && JsWerte.wahr(body.path("erreichbar")), k.angemeldet());
    }
}
