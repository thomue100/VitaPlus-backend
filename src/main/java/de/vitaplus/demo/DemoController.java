package de.vitaplus.demo;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.bearbeitung.Verarbeitung;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.VitaPlusEigenschaften;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.Protokoll;
import de.vitaplus.mandant.Mandant;
import de.vitaplus.mandant.MandantVerwaltung;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.Oeffentlich;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Werkzeuge der Demo- und Testumgebung (nicht Teil des Produktivbetriebs): simulierter Postausgang und Störung der
 * Antragsannahme. Nur verfügbar, wenn {@code vitaplus.demo} eingeschaltet ist.
 */
@RestController
@RequestMapping("/api/demo")
public class DemoController {

    public record AusgehendeNachricht(String id, String kanal, String an, String betreff, String text, String zeitpunkt, JsonNode link,
                                      boolean gelesen, String empfaengerId, Boolean ohneAnmeldung) {
    }

    /** @param heute Datum der Demo-Zeit, @param zeitVersatzTage Versatz gegenüber dem echten Datum */
    public record Status(boolean stoerung, int inVerarbeitung, int auszahlungOffen, boolean angemeldet, String rolle, String heute, int zeitVersatzTage) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;
    private final Protokoll protokoll;
    private final VitaPlusEigenschaften eigenschaften;
    private final Verarbeitung verarbeitung;
    private final DemoSzenarien szenarien;
    private final MandantVerwaltung mandanten;
    private final de.vitaplus.familie.Familienfristen fristen;

    public DemoController(JdbcClient jdbc, JsonMapper json, Zeit zeit, Protokoll protokoll, VitaPlusEigenschaften eigenschaften, Verarbeitung verarbeitung,
                          DemoSzenarien szenarien, MandantVerwaltung mandanten, de.vitaplus.familie.Familienfristen fristen) {
        this.fristen = fristen;
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
        this.protokoll = protokoll;
        this.eigenschaften = eigenschaften;
        this.verarbeitung = verarbeitung;
        this.szenarien = szenarien;
        this.mandanten = mandanten;
    }

    /**
     * Testdaten zurücksetzen: löscht den eigenen Testbestand; die nächste Anfrage legt ihn mit den Startdaten neu an.
     * Der gemeinsame Bestand (ohne {@code X-VP-Sandbox}) lässt sich nicht zurücksetzen, weil er allen gehört.
     */
    @Oeffentlich
    @PostMapping("/zuruecksetzen")
    public Map<String, Object> zuruecksetzen(@RequestHeader(name = Mandant.HEADER, required = false) String kennung) {
        demoPruefen();
        if (!Mandant.istSandbox() || !Mandant.gueltig(kennung)) {
            throw new ApiFehler(409, "Zurücksetzen ist nur für einen eigenen Testbestand möglich.", null, "KEIN_TESTBESTAND");
        }
        mandanten.entfernen(kennung);
        return Map.of("ok", true);
    }

    /** Zeitraffer: lässt die Hintergrundverarbeitung so laufen, als wäre viermal eine Stunde vergangen. */
    @Oeffentlich
    @PostMapping("/zeitraffer")
    public Map<String, Object> zeitraffer() {
        demoPruefen();
        nurImTestbestand("Der Zeitraffer");
        return Map.of("ok", true, "schritte", verarbeitung.zeitraffer());
    }

    /**
     * Demo-Zeit verschieben (nur im eigenen Testbestand): {@code tage} relativ zur Demo-Zeit, {@code bis} auf ein Datum,
     * {@code zuruecksetzen} auf das echte Datum. Fälliges (Altersgrenzen, Ausbildungsende, Fragebogen) wird bei den
     * nächsten Anfragen nachgeholt.
     */
    @Oeffentlich
    @PostMapping("/zeit")
    public Status demoZeit(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        demoPruefen();
        nurImTestbestand("Die Demo-Zeit");
        java.time.LocalDate echt = java.time.LocalDate.now(java.time.ZoneId.of(eigenschaften.zeitzone()));
        int neu;
        if (body != null && body.path("zuruecksetzen").asBoolean(false)) neu = 0;
        else if (body != null && body.hasNonNull("bis")) neu = (int) java.time.temporal.ChronoUnit.DAYS.between(echt, de.vitaplus.gemeinsam.Datum.parse(body.path("bis").asString()));
        else neu = zeit.versatzTage() + (body == null ? 0 : body.path("tage").asInt(0));
        if (neu < 0) throw new ApiFehler(400, "Die Demo-Zeit kann nicht vor das heutige Datum gestellt werden.", "tage");
        if (neu > 3660) throw new ApiFehler(400, "Höchstens zehn Jahre in die Zukunft.", "tage");
        zeit.versatzSetzen(neu);
        k.benutzer().ifPresent(fristen::nachholen);
        return status(k);
    }

    /** Bereitet für die angemeldete versicherte Person einen typischen Testfall vor. */
    @Oeffentlich
    @PostMapping("/szenario")
    public Map<String, Object> szenario(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        demoPruefen();
        Benutzer b = k.benutzer().filter(Benutzer::istVersicherter)
                .orElseThrow(() -> new ApiFehler(401, "Bitte melden Sie sich zuerst als Versicherte/r an."));
        String code = body == null || body.path("code").isMissingNode() || body.path("code").isNull() ? "" : JsWerte.text(body.path("code"));
        return szenarien.vorbereiten(b, code);
    }

    /**
     * Zeigt nur, was bei der Person ankäme, die gerade am Gerät ist: angemeldet nur die eigenen Nachrichten,
     * ohne Anmeldung (auch während der Code-Abfrage) nur Nachrichten aus Abläufen vor oder ohne Konto –
     * Anmeldecodes der letzten 10 Minuten, alles andere aus der letzten Stunde.
     */
    @Oeffentlich
    @GetMapping("/postausgang")
    public List<AusgehendeNachricht> postausgang(Anfragekontext k) {
        demoPruefen();
        return sichtbar(k, 40);
    }

    @Oeffentlich
    @PostMapping("/postausgang/gelesen")
    @Transactional
    public Map<String, Boolean> gelesen(Anfragekontext k) {
        demoPruefen();
        List<String> ids = sichtbar(k, Integer.MAX_VALUE).stream().map(AusgehendeNachricht::id).toList();
        if (!ids.isEmpty()) jdbc.sql("update ausgehende_nachricht set gelesen = true where id in (:ids)").param("ids", ids).update();
        return Map.of("ok", true);
    }

    @Oeffentlich
    @GetMapping("/status")
    public Status status(Anfragekontext k) {
        demoPruefen();
        boolean stoerung = jdbc.sql("select stoerung from systemzustand where id = 1").query(Boolean.class).optional().orElse(false);
        return new Status(stoerung, (int) verarbeitung.inVerarbeitungAnzahl(), (int) verarbeitung.auszahlungOffenAnzahl(), k.benutzer().isPresent(),
                k.benutzer().map(b -> b.rolle).orElse(null), zeit.heute().toString(), zeit.versatzTage());
    }

    @Oeffentlich
    @PostMapping("/stoerung")
    @Transactional
    public Status stoerung(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        demoPruefen();
        nurImTestbestand("Eine Störung");
        boolean aktiv = body != null && body.path("aktiv").asBoolean(false);
        jdbc.sql("update systemzustand set stoerung = ? where id = 1").param(aktiv).update();
        protokoll.eintragen(null, null, "STOERUNG", aktiv ? "Störung der Antragsannahme simuliert (Demo)" : "Störungssimulation beendet (Demo)",
                null, Protokoll.Stufe.WARNUNG);
        return status(k);
    }

    private List<AusgehendeNachricht> sichtbar(Anfragekontext k, int max) {
        var basis = "select * from ausgehende_nachricht where ";
        var sortierung = " order by erstellt desc, id desc limit " + max;
        if (k.benutzer().isPresent()) {
            Benutzer b = k.benutzer().get();
            return jdbc.sql(basis + "empfaenger_id = ?" + sortierung).param(b.id).query(this::zeile).list();
        }
        // Ohne Anmeldung sind die Nachrichten niemandem sicher zuzuordnen (SMS-Codes, Rücksetz-Links). Im eigenen Testbestand
        // stammen sie von der Testerin bzw. dem Tester selbst; im gemeinsamen Bestand bekäme sie jeder zu sehen.
        if (!Mandant.istSandbox()) return List.of();
        var jetzt = zeit.jetzt();
        return jdbc.sql(basis + "(empfaenger_id is null or ohne_anmeldung) and erstellt >= case when kanal = 'SMS' then cast(? as timestamptz) else cast(? as timestamptz) end" + sortierung)
                .params(Timestamp.from(jetzt.minus(Duration.ofMinutes(10))), Timestamp.from(jetzt.minus(Duration.ofMinutes(60))))
                .query(this::zeile).list();
    }

    private AusgehendeNachricht zeile(ResultSet rs, int nr) throws SQLException {
        String link = rs.getString("link");
        boolean ohneAnmeldung = rs.getBoolean("ohne_anmeldung");
        return new AusgehendeNachricht(rs.getString("id"), rs.getString("kanal"), rs.getString("an"), rs.getString("betreff"), rs.getString("text"),
                rs.getString("zeitpunkt"), link == null ? null : json.readTree(link), rs.getBoolean("gelesen"), rs.getString("empfaenger_id"),
                ohneAnmeldung ? Boolean.TRUE : null);
    }

    private void demoPruefen() {
        if (!eigenschaften.demo()) throw new ApiFehler(404, "Die angeforderte Ressource wurde nicht gefunden.");
    }

    /** Werkzeuge, die den ganzen Bestand betreffen, nur im eigenen Testbestand – im gemeinsamen träfen sie alle anderen mit. */
    private static void nurImTestbestand(String was) {
        if (!Mandant.istSandbox()) {
            throw new ApiFehler(409, was + " lässt sich nur im eigenen Testbestand auslösen.", null, "KEIN_TESTBESTAND");
        }
    }
}
