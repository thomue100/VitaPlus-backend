package de.vitaplus.demo.internal;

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
import de.vitaplus.gemeinsam.Mandant;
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
    private final de.vitaplus.krankengeld.Arbeitsunfaehigkeiten arbeitsunfaehigkeiten;
    private final de.vitaplus.krankengeld.Krankengeldfaelle krankengeld;
    private final de.vitaplus.versicherung.FreiwilligeVersicherung freiwillig;
    private final de.vitaplus.einmal.Einmalformulare einmal;
    private final de.vitaplus.benutzer.BenutzerRepository benutzerRepo;

    public DemoController(JdbcClient jdbc, JsonMapper json, Zeit zeit, Protokoll protokoll, VitaPlusEigenschaften eigenschaften, Verarbeitung verarbeitung,
                          DemoSzenarien szenarien, MandantVerwaltung mandanten, de.vitaplus.familie.Familienfristen fristen,
                          de.vitaplus.krankengeld.Arbeitsunfaehigkeiten arbeitsunfaehigkeiten, de.vitaplus.krankengeld.Krankengeldfaelle krankengeld,
                          de.vitaplus.versicherung.FreiwilligeVersicherung freiwillig, de.vitaplus.einmal.Einmalformulare einmal,
                          de.vitaplus.benutzer.BenutzerRepository benutzerRepo) {
        this.benutzerRepo = benutzerRepo;
        this.freiwillig = freiwillig;
        this.einmal = einmal;
        this.fristen = fristen;
        this.arbeitsunfaehigkeiten = arbeitsunfaehigkeiten;
        this.krankengeld = krankengeld;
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
        java.util.Optional<String> ausserhalb = verarbeitung.ausserhalbServicezeit();
        int schritte = verarbeitung.zeitraffer();
        // Außerhalb der Servicezeit springt der Zeitraffer zum nächsten Arbeitsbeginn der Sachbearbeitung
        return ausserhalb.<Map<String, Object>>map(n -> Map.of("ok", true, "schritte", schritte, "hinweis",
                "Außerhalb der Servicezeit (Mo–Fr 8–20 Uhr, ohne Feiertage) – vorgespult bis " + n + ".")).orElse(Map.of("ok", true, "schritte", schritte));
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
        k.benutzer().ifPresent(krankengeld::nachholen);
        k.benutzer().ifPresent(freiwillig::nachholen);
        // Personen ohne Online-Konto fragen nie selbst an: Jährliches (Bestandsprüfung, Einkommensanfrage) für sie mit nachholen
        for (de.vitaplus.benutzer.Benutzer p : benutzerRepo.mitRolle("VERSICHERTER")) {
            if ("AKTIV".equals(p.konto)) continue;
            fristen.nachholen(p);
            freiwillig.nachholen(p);
        }
        // Fragebögen aller Personen im Testbestand (auch ohne Online-Konto)
        einmal.nachholenAlle();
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

    private static final List<String> DEMO_PRAXEN = List.of("Demo-Praxis Dr. Sommer (Allgemeinmedizin)", "Demo-Praxis Dr. Aydın (Innere Medizin)",
            "Demo-Praxis Dr. Lehmann (Orthopädie)");

    /**
     * Demo: Eine Arztpraxis übermittelt eine eAU. Erstbescheinigung ab heute, Folgebescheinigung lückenlos an die letzte –
     * frühestens drei Tage vor deren Beginn (sonst Demo-Datum vorstellen).
     */
    @de.vitaplus.zugang.Zugang.NurRolle("VERSICHERTER")
    @PostMapping("/eau")
    @org.springframework.transaction.annotation.Transactional
    public tools.jackson.databind.node.ObjectNode eau(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        demoPruefen();
        nurImTestbestand("Die eAU einer Praxis");
        de.vitaplus.benutzer.Benutzer b = k.angemeldet();
        boolean folge = body != null && "FOLGE".equals(body.path("art").asString(""));
        int tage = body == null ? 14 : body.path("tage").asInt(14);
        if (tage < 1 || tage > 28) throw new ApiFehler(400, "Eine Bescheinigung umfasst in der Demo 1 bis 28 Tage.", "tage");
        java.time.LocalDate von = zeit.heute();
        tools.jackson.databind.node.ObjectNode d = json.createObjectNode();
        String praxis = DEMO_PRAXEN.get(Math.floorMod(b.id.hashCode(), DEMO_PRAXEN.size()));
        if (folge) {
            tools.jackson.databind.node.ObjectNode letzte = arbeitsunfaehigkeiten.letzte(b.id)
                    .orElseThrow(() -> new ApiFehler(409, "Es gibt keine Bescheinigung, an die eine Folgebescheinigung anschließen kann.", "art"));
            von = de.vitaplus.gemeinsam.Datum.parse(letzte.path("daten").path("bis").asString()).plusDays(1);
            if (von.isAfter(zeit.heute().plusDays(3))) {
                throw new ApiFehler(409, "Die laufende Bescheinigung gilt noch bis " + de.vitaplus.gemeinsam.Datum.format(letzte.path("daten").path("bis").asString())
                        + ". Eine Folgebescheinigung stellt die Praxis erst gegen Ende aus – verschieben Sie das Demo-Datum.", "art");
            }
            d.put("vorgaengerId", letzte.path("id").asString());
            praxis = letzte.path("daten").path("arzt").asString(praxis);
        }
        d.put("erstbescheinigung", !folge).put("von", von.toString()).put("bis", von.plusDays(tage - 1L).toString()).put("arzt", praxis);
        return arbeitsunfaehigkeiten.erfassen(b, d, true);
    }

    /** Demo: Der Arbeitgeber übermittelt die Entgeltbescheinigung zum offenen Krankengeldfall (Brutto aus den Stammdaten, Netto geschätzt). */
    @de.vitaplus.zugang.Zugang.NurRolle("VERSICHERTER")
    @PostMapping("/entgeltbescheinigung")
    @org.springframework.transaction.annotation.Transactional
    public Map<String, Object> entgeltbescheinigung(Anfragekontext k) {
        demoPruefen();
        nurImTestbestand("Die Entgeltbescheinigung des Arbeitgebers");
        de.vitaplus.benutzer.Benutzer b = k.angemeldet();
        tools.jackson.databind.node.ObjectNode fall = krankengeld.offenerFall(b.id)
                .orElseThrow(() -> new ApiFehler(409, "Kein Krankengeldfall wartet auf eine Entgeltbescheinigung. Dafür muss die Arbeitsunfähigkeit länger als sechs Wochen dauern."));
        double brutto = b.profil.path("bruttoMonat").asDouble(0);
        if (brutto <= 0) brutto = 3000;
        double netto = demoNetto(brutto, b.profil.path("kinderAnzahl").asInt(0));
        krankengeld.bewilligen(b, fall, brutto, netto, "Entgeltbescheinigung des Arbeitgebers (Demo, simuliert)");
        return Map.of("vorgangId", fall.path("id").asString(), "brutto", brutto, "netto", netto);
    }

    /** Grobe Schätzung des Nettoentgelts (Steuerklasse I) – nur für die simulierte Entgeltbescheinigung */
    static double demoNetto(double brutto, int kinder) {
        double sv = Math.min(brutto, de.vitaplus.regelwerk.Fachwerte.BEMESSUNGSGRENZE_MONAT) * (7.3 + 1.245 + 9.3 + 1.3 + (kinder == 0 ? 2.4 : 1.8)) / 100;
        double steuer = Math.max(0, (brutto - 1300) * 0.19);
        return Math.round((brutto - sv - steuer) * 100) / 100.0;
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
