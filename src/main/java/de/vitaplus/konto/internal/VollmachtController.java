package de.vitaplus.konto.internal;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.gemeinsam.Pruefregeln;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.familie.FamilieRepository;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.Postfach;
import de.vitaplus.kommunikation.Protokoll;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.NurRolle;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Vollmachten & Vertretung sowie die elektronische Patientenakte – wie {@code handler-konto.ts} und {@code handler-versicherung.ts}. */
@RestController
@RequestMapping("/api")
public class VollmachtController {

    static final List<String> UMFAENGE = List.of("POSTFACH", "ANTRAEGE", "AUSKUNFT", "PFLEGE", "BEITRAEGE", "EPA", "ALLES");

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;
    private final BenutzerRepository benutzer;
    private final FamilieRepository familie;
    private final Postfach postfach;
    private final Protokoll protokoll;
    private final de.vitaplus.ausweis.Identitaetsanbieter identitaet;
    private final de.vitaplus.gemeinsam.VitaPlusEigenschaften eigenschaften;

    private final de.vitaplus.kommunikation.NachrichtRepository nachrichtenRepo;
    private final de.vitaplus.vorgaenge.VorgangRepository vorgaengeRepo;
    private final de.vitaplus.versicherung.Bestaende bestaende;

    public VollmachtController(JdbcClient jdbc, JsonMapper json, Zeit zeit, BenutzerRepository benutzer, FamilieRepository familie, Postfach postfach,
                               Protokoll protokoll, de.vitaplus.ausweis.Identitaetsanbieter identitaet, de.vitaplus.gemeinsam.VitaPlusEigenschaften eigenschaften,
                               de.vitaplus.kommunikation.NachrichtRepository nachrichtenRepo, de.vitaplus.vorgaenge.VorgangRepository vorgaengeRepo,
                               de.vitaplus.versicherung.Bestaende bestaende) {
        this.nachrichtenRepo = nachrichtenRepo;
        this.vorgaengeRepo = vorgaengeRepo;
        this.bestaende = bestaende;
        this.identitaet = identitaet;
        this.eigenschaften = eigenschaften;
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
        this.benutzer = benutzer;
        this.familie = familie;
        this.postfach = postfach;
        this.protokoll = protokoll;
    }

    // ------------------------------------------------------------------ Bestand

    private List<ObjectNode> alle(String sqlBedingung, Object... parameter) {
        return jdbc.sql("select daten from vollmacht where " + sqlBedingung + " order by nr").params(parameter)
                .query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).list();
    }

    private void speichern(ObjectNode v) {
        jdbc.sql("""
                        insert into vollmacht (id, benutzer_id, email, status, online_zugriff, daten) values (?, ?, ?, ?, ?, cast(? as jsonb))
                        on conflict (id) do update set email = excluded.email, status = excluded.status, online_zugriff = excluded.online_zugriff, daten = excluded.daten""")
                .params(v.path("id").asString(), v.path("benutzerId").asString(), v.path("email").asString(""), v.path("status").asString(),
                        v.path("onlineZugriff").asBoolean(false), json.writeValueAsString(v))
                .update();
    }

    /** Ist die angemeldete Person die bevollmächtigte (gleicher Name, gleiches Geburtsdatum)? */
    private static boolean fuer(JsonNode v, Benutzer b) {
        return (v.path("vorname").asString("") + " " + v.path("nachname").asString("")).toLowerCase(Locale.ROOT)
                .equals((b.vorname + " " + b.nachname).toLowerCase(Locale.ROOT)) && b.geburtsdatum.toString().equals(v.path("geburtsdatum").asString(""));
    }

    private ObjectNode mitGeber(ObjectNode v) {
        ObjectNode o = v.deepCopy();
        o.put("vollmachtgeber", benutzer.nachId(v.path("benutzerId").asString()).map(Benutzer::vollerName).orElse(""));
        return o;
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/vollmachten")
    @Transactional
    public Map<String, Object> vollmachten(Anfragekontext k) {
        Benutzer b = k.angemeldet();
        for (ObjectNode v : alle("benutzer_id = ? and status = 'AKTIV'", b.id)) {
            String bis = v.path("gueltigBis").asString("");
            if (!bis.isEmpty() && Datum.parse(bis).isBefore(zeit.heute())) {
                v.put("status", "ABGELAUFEN");
                speichern(v);
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("erteilt", alle("benutzer_id = ?", b.id));
        m.put("erhalten", alle("status = 'AKTIV'").stream().filter(v -> fuer(v, b)).map(this::mitGeber).toList());
        List<Map<String, Object>> gesetzlich = new ArrayList<>();
        for (ObjectNode f : familie.aktive(b.id)) {
            String geb = f.path("geburtsdatum").asString();
            int alter = Datum.alterAm(geb, zeit.heute());
            if (alter >= 18) continue;
            int jahr = Integer.parseInt(geb.substring(0, 4));
            Map<String, Object> g = new LinkedHashMap<>();
            g.put("id", f.path("id").asString());
            g.put("name", f.path("vorname").asString() + " " + f.path("nachname").asString());
            g.put("alter", alter);
            g.put("endetAm", (jahr + 18) + geb.substring(4));
            g.put("eigenerZugangAb", (jahr + 15) + geb.substring(4));
            gesetzlich.add(g);
        }
        m.put("gesetzlich", gesetzlich);
        m.put("umfaenge", UMFAENGE);
        return m;
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/vollmachten/einladungen")
    public List<ObjectNode> einladungen(Anfragekontext k) {
        Benutzer b = k.angemeldet();
        return alle("status = 'AUSSTEHEND'").stream().filter(v -> fuer(v, b)).map(this::mitGeber).toList();
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/vollmachten")
    @Transactional
    public ObjectNode erteilen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        JsonNode d = body == null ? json.createObjectNode() : body;
        for (String f : List.of("vorname", "nachname", "geburtsdatum", "beziehung")) {
            JsonNode n = d.path(f);
            if (n.isMissingNode() || n.isNull() || (n.isString() && n.stringValue().isBlank())) throw new ApiFehler(400, "Pflichtfeld", f, "PFLICHTFELD");
        }
        JsonNode umfang = d.path("umfang");
        boolean umfangOk = umfang.isArray() && !umfang.isEmpty();
        if (umfangOk) for (JsonNode u : umfang) if (!UMFAENGE.contains(JsWerte.text(u))) umfangOk = false;
        if (!umfangOk) throw new ApiFehler(400, "Bitte wählen Sie den Umfang der Vollmacht.", "umfang");
        String geburtsdatum = JsWerte.text(d.path("geburtsdatum"));
        if (Datum.alterAm(geburtsdatum, zeit.heute()) < 18) throw new ApiFehler(422, "Bevollmächtigte Personen müssen volljährig sein.", "geburtsdatum");
        boolean online = JsWerte.wahr(d.path("onlineZugriff"));
        String email = d.path("email").isValueNode() && !d.path("email").isNull() ? JsWerte.text(d.path("email")) : null;
        if (online && (email == null || !Pruefregeln.istEmailGueltig(email.strip()))) {
            throw new ApiFehler(400, "Für den Online-Zugriff benötigen wir die E-Mail-Adresse der bevollmächtigten Person.", "email");
        }
        String bis = JsWerte.wahr(d.path("gueltigBis")) ? JsWerte.text(d.path("gueltigBis")) : null;
        if (bis != null && !Datum.parse(bis).isAfter(zeit.heute())) throw new ApiFehler(400, "Das Ende der Vollmacht muss in der Zukunft liegen.", "gueltigBis");
        String art = JsWerte.wahr(d.path("art")) ? JsWerte.text(d.path("art")) : "VOLLMACHT";
        if (List.of("BETREUUNG", "VORSORGEVOLLMACHT").contains(art) && !JsWerte.wahr(d.path("nachweis"))) {
            throw new ApiFehler(400, "Bitte laden Sie die Betreuungsurkunde bzw. Vorsorgevollmacht hoch.", "nachweis");
        }
        List<ObjectNode> aktive = alle("benutzer_id = ? and status not in ('WIDERRUFEN', 'ABGELAUFEN')", b.id);
        if (aktive.size() >= 3) throw new ApiFehler(409, "Sie können höchstens 3 Personen gleichzeitig bevollmächtigen.");
        String vorname = JsWerte.text(d.path("vorname")), nachname = JsWerte.text(d.path("nachname"));
        boolean doppelt = aktive.stream().anyMatch(v -> v.path("vorname").asString("").equalsIgnoreCase(vorname)
                && v.path("nachname").asString("").equalsIgnoreCase(nachname) && v.path("geburtsdatum").asString("").equals(geburtsdatum));
        if (doppelt) throw new ApiFehler(409, "Für diese Person besteht bereits eine Vollmacht. Bitte widerrufen Sie diese zuerst, um sie zu ändern.");

        ObjectNode v = json.createObjectNode();
        v.put("id", Ids.neu("vm"));
        v.put("benutzerId", b.id);
        v.put("vorname", vorname.strip());
        v.put("nachname", nachname.strip());
        v.put("geburtsdatum", geburtsdatum);
        if (email != null) v.put("email", email);
        v.set("beziehung", d.path("beziehung"));
        ArrayNode u = v.putArray("umfang");
        boolean alles = false;
        for (JsonNode x : umfang) if ("ALLES".equals(JsWerte.text(x))) alles = true;
        if (alles) u.add("ALLES");
        else umfang.forEach(x -> u.add(JsWerte.text(x)));
        v.put("gueltigAb", JsWerte.wahr(d.path("gueltigAb")) ? JsWerte.text(d.path("gueltigAb")) : zeit.heute().toString());
        if (bis != null) v.put("gueltigBis", bis);
        v.put("onlineZugriff", online);
        v.put("status", online ? "AUSSTEHEND" : "AKTIV");
        v.put("erteiltAm", zeit.jetztIso());
        v.put("art", art);
        speichern(v);
        List<String> umfaenge = new ArrayList<>();
        u.forEach(x -> umfaenge.add(x.asString()));
        protokoll.eintragen(b.id, b.id, "VOLLMACHT_ERTEILT", "Vollmacht für " + v.path("vorname").asString() + " " + v.path("nachname").asString()
                + " (" + String.join(", ", umfaenge) + ")", k.geraet(), Protokoll.Stufe.WARNUNG);
        postfach.nachricht(b, "Bestätigung Ihrer Vollmacht", Postfach.anrede(b) + ",\n\nSie haben " + v.path("vorname").asString() + " "
                        + v.path("nachname").asString() + " bevollmächtigt. "
                        + (online ? "Wir haben eine Einladung an " + email + " gesendet. Die Vollmacht wird wirksam, sobald die Person die Einladung bestätigt."
                        : "Die Vollmacht ist ab sofort wirksam.")
                        + "\n\nSie können die Vollmacht jederzeit widerrufen.\n\nIhre VitaPlus",
                Postfach.Optionen.von("MITGLIEDSCHAFT", null));
        return v;
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/vollmachten/{id}/widerrufen")
    @Transactional
    public ObjectNode widerrufen(@PathVariable String id, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        ObjectNode v = alle("id = ? and benutzer_id = ?", id, b.id).stream().findFirst().orElseThrow(() -> new ApiFehler(404, "Vollmacht nicht gefunden."));
        if ("WIDERRUFEN".equals(v.path("status").asString())) throw new ApiFehler(409, "Die Vollmacht wurde bereits widerrufen.");
        if ("BETREUUNG".equals(v.path("art").asString())) throw new ApiFehler(409, "Eine gerichtliche Betreuung kann nur durch das Betreuungsgericht aufgehoben werden.");
        v.put("status", "WIDERRUFEN");
        v.put("widerrufenAm", zeit.jetztIso());
        speichern(v);
        protokoll.eintragen(b.id, b.id, "VOLLMACHT_WIDERRUFEN", "Vollmacht für " + v.path("vorname").asString() + " " + v.path("nachname").asString() + " widerrufen",
                k.geraet(), Protokoll.Stufe.WARNUNG);
        return v;
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/vollmachten/{id}/annehmen")
    @Transactional
    public ObjectNode annehmen(@PathVariable String id, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        ObjectNode v = alle("id = ? and status = 'AUSSTEHEND'", id).stream().findFirst().orElseThrow(() -> new ApiFehler(404, "Keine offene Einladung gefunden."));
        if (!fuer(v, b)) throw new ApiFehler(403, "Diese Einladung ist nicht für Sie bestimmt.");
        v.put("status", "AKTIV");
        speichern(v);
        return v;
    }

    /** Zugriff als bevollmächtigte Person: liefert die freigegebenen Daten des Vollmachtgebers. */
    @NurRolle("VERSICHERTER")
    @GetMapping("/vollmachten/{id}/ansicht")
    @Transactional
    public ObjectNode ansicht(@PathVariable String id, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        ObjectNode v = alle("id = ? and status = 'AKTIV' and online_zugriff", id).stream().filter(x -> fuer(x, b)).findFirst()
                .orElseThrow(() -> new ApiFehler(403, "Sie sind für diese Person nicht (mehr) bevollmächtigt."));
        Benutzer geber = benutzer.nachId(v.path("benutzerId").asString()).orElseThrow(() -> new ApiFehler(403, "Sie sind für diese Person nicht (mehr) bevollmächtigt."));
        List<String> umfang = new ArrayList<>();
        v.path("umfang").forEach(x -> umfang.add(x.asString()));
        java.util.function.Predicate<String> darf = x -> umfang.contains("ALLES") || umfang.contains(x);
        protokoll.eintragen(geber.id, b.id, "DATENZUGRIFF", "Zugriff durch bevollmächtigte Person " + b.vollerName(), k.geraet(), Protokoll.Stufe.INFO);
        ObjectNode m = json.createObjectNode();
        m.put("vollmachtgeber", geber.vollerName());
        m.set("umfang", json.valueToTree(umfang));
        m.set("nachrichten", darf.test("POSTFACH") ? json.valueToTree(nachrichtenRepo.posteingang(geber.id, 20)) : null);
        m.set("vorgaenge", darf.test("ANTRAEGE") || darf.test("AUSKUNFT")
                ? json.valueToTree(vorgaengeRepo.eingereichteVon(geber.id).stream().map(x ->
                json.createObjectNode().put("vorgangsnummer", x.path("vorgangsnummer").asString()).put("titel", x.path("titel").asString())
                        .put("status", x.path("status").asString()).put("geaendertAm", x.path("geaendertAm").asString())).toList()) : null);
        m.set("epa", darf.test("EPA") ? akte(geber) : null);
        m.set("pflege", darf.test("PFLEGE") ? bestaende.pflegeakte(geber.id).orElse(null) : null);
        return m;
    }

    // ------------------------------------------------------------------ Elektronische Patientenakte

    private ObjectNode akte(Benutzer b) {
        Optional<ObjectNode> e = jdbc.sql("select daten from epa_akte where benutzer_id = ?").param(b.id)
                .query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).optional();
        if (e.isPresent()) return e.get();
        ObjectNode n = json.createObjectNode();
        n.put("benutzerId", b.id);
        n.put("status", "AKTIV");
        n.put("appGekoppelt", false);
        n.put("gesundheitsId", "KEINE");
        n.put("widerspruchMedikation", false);
        n.put("widerspruchForschung", false);
        n.putArray("berechtigungen");
        n.putArray("zugriffe");
        aktenSpeichern(n);
        return n;
    }

    private void aktenSpeichern(ObjectNode e) {
        jdbc.sql("""
                        insert into epa_akte (benutzer_id, gesundheits_id, daten) values (?, ?, cast(? as jsonb))
                        on conflict (benutzer_id) do update set gesundheits_id = excluded.gesundheits_id, daten = excluded.daten""")
                .params(e.path("benutzerId").asString(), e.path("gesundheitsId").asString("KEINE"), json.writeValueAsString(e)).update();
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/epa")
    @Transactional
    public ObjectNode epa(Anfragekontext k) {
        ObjectNode e = akte(k.angemeldet());
        boolean geaendert = false;
        for (JsonNode x : e.path("berechtigungen")) {
            if (x.path("aktiv").asBoolean(false) && Datum.parse(x.path("bis").asString()).isBefore(zeit.heute())) {
                ((ObjectNode) x).put("aktiv", false);
                geaendert = true;
            }
        }
        if (geaendert) aktenSpeichern(e);
        return e;
    }

    /**
     * GesundheitsID einrichten: Identifizierung mit dem Online-Ausweis (Code des Identitätsanbieters, Zweck GESUNDHEITSID)
     * und Einwilligung. Der Ausweis muss zur angemeldeten Person gehören.
     */
    @NurRolle("VERSICHERTER")
    @PostMapping("/epa/gesundheitsid")
    @Transactional
    public ObjectNode gesundheitsIdEinrichten(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        if (!eigenschaften.demo()) throw new ApiFehler(503, "Die Einrichtung der GesundheitsID ist derzeit nicht verfügbar.", null, "VERFAHREN_NICHT_VERFUEGBAR");
        Benutzer b = k.angemeldet();
        JsonNode d = body == null ? json.createObjectNode() : body;
        if (!d.path("einwilligung").asBoolean(false)) {
            throw new ApiFehler(400, "Bitte willigen Sie in die Einrichtung und Nutzung der GesundheitsID ein.", "einwilligung", "PFLICHTFELD");
        }
        ObjectNode e = akte(b);
        if ("AKTIV".equals(e.path("gesundheitsId").asString())) throw new ApiFehler(409, "Ihre GesundheitsID ist bereits eingerichtet.");
        de.vitaplus.ausweis.Identitaetsanbieter.Identitaet id = identitaet.einloesen(d.path("code").asString(""), "GESUNDHEITSID");
        if (!b.id.equals(id.benutzerId())) {
            protokoll.eintragen(b.id, b.id, "GESUNDHEITSID_ABGELEHNT", "Identifizierung mit fremdem Ausweis", k.geraet(), Protokoll.Stufe.WARNUNG);
            throw new ApiFehler(403, "Der Ausweis gehört nicht zu Ihrem Konto. Die GesundheitsID kann nur die versicherte Person selbst einrichten.", null, "FREMDER_AUSWEIS");
        }
        String jetzt = zeit.jetztIso();
        e.put("gesundheitsId", "AKTIV");
        ObjectNode g = e.putObject("gesundheitsIdDaten");
        g.put("kennung", "GID-" + b.versichertennummer);
        g.put("eingerichtetAm", jetzt);
        g.put("identifizierung", "Online-Ausweis (" + id.daten().path("dokument").asString() + ")");
        g.put("einwilligungAm", jetzt);
        g.put("einwilligungText", EINWILLIGUNG_GESUNDHEITSID);
        aktenSpeichern(e);
        protokoll.eintragen(b.id, b.id, "GESUNDHEITSID_EINGERICHTET", "GesundheitsID mit Online-Ausweis eingerichtet", k.geraet(), Protokoll.Stufe.INFO);
        postfach.nachricht(b, "Ihre GesundheitsID ist eingerichtet", Postfach.anrede(b) + ",\n\nSie haben Ihre GesundheitsID am "
                        + Datum.format(jetzt) + " mit Ihrem Online-Ausweis eingerichtet. Damit melden Sie sich bei der Online-Geschäftsstelle und in der ePA-App an.\n\n"
                        + "Sie können Ihre Einwilligung jederzeit widerrufen – unter „Elektronische Patientenakte“ → „GesundheitsID“. "
                        + "Haben Sie die GesundheitsID nicht selbst eingerichtet, melden Sie sich bitte sofort bei uns.\n\nIhre VitaPlus",
                Postfach.Optionen.von("SICHERHEIT", "VitaPlus Kundenservice").alsWichtig());
        return e;
    }

    /** Einwilligung widerrufen: GesundheitsID löschen, ePA-App entkoppeln */
    @NurRolle("VERSICHERTER")
    @org.springframework.web.bind.annotation.DeleteMapping("/epa/gesundheitsid")
    @Transactional
    public ObjectNode gesundheitsIdWiderrufen(Anfragekontext k) {
        Benutzer b = k.angemeldet();
        ObjectNode e = akte(b);
        if (!"AKTIV".equals(e.path("gesundheitsId").asString())) throw new ApiFehler(409, "Es ist keine GesundheitsID eingerichtet.");
        e.put("gesundheitsId", "KEINE");
        e.put("appGekoppelt", false);
        ObjectNode alt = (ObjectNode) e.path("gesundheitsIdDaten");
        e.remove("gesundheitsIdDaten");
        e.putArray("gesundheitsIdVerlauf").addObject().put("eingerichtetAm", alt.path("eingerichtetAm").asString("")).put("widerrufenAm", zeit.jetztIso());
        aktenSpeichern(e);
        protokoll.eintragen(b.id, b.id, "GESUNDHEITSID_WIDERRUFEN", "Einwilligung zur GesundheitsID widerrufen", k.geraet(), Protokoll.Stufe.INFO);
        postfach.nachricht(b, "Ihre GesundheitsID wurde gelöscht", Postfach.anrede(b) + ",\n\nSie haben Ihre Einwilligung widerrufen. "
                        + "Ihre GesundheitsID ist gelöscht, die ePA-App ist abgemeldet. Ihre elektronische Patientenakte bleibt bestehen. "
                        + "Sie können die GesundheitsID jederzeit neu einrichten.\n\nIhre VitaPlus",
                Postfach.Optionen.von("SICHERHEIT", "VitaPlus Kundenservice"));
        return e;
    }

    static final String EINWILLIGUNG_GESUNDHEITSID = "Ich willige ein, dass die VitaPlus für mich eine GesundheitsID (digitale Identität nach § 291 Abs. 8 SGB V) "
            + "einrichtet und meine Identität dafür mit meinem Online-Ausweis prüft. Meine Einwilligung kann ich jederzeit widerrufen; die GesundheitsID wird dann gelöscht.";

    @NurRolle("VERSICHERTER")
    @PostMapping("/epa")
    @Transactional
    public ObjectNode epaAendern(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return epaAktion(k.angemeldet(), body, k, null);
    }

    /** Aktionen, die Bevollmächtigte mit dem Umfang „ePA“ für die vertretene Person ausführen dürfen */
    static final List<String> EPA_VERTRETUNG = List.of("WIDERSPRECHEN", "WIDERSPRUCH_ZURUECK", "WIDERSPRUCH_MEDIKATION", "WIDERSPRUCH_FORSCHUNG",
            "BERECHTIGUNG_ERTEILEN", "BERECHTIGUNG_ENTZIEHEN", "BERECHTIGUNG_VERLAENGERN");

    /** Vertretung in der ePA durch eine bevollmächtigte Person (Umfang „ePA“ oder „Alles“) */
    @NurRolle("VERSICHERTER")
    @PostMapping("/vollmachten/{id}/epa")
    @Transactional
    public ObjectNode epaVertretung(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        ObjectNode v = alle("id = ? and status = 'AKTIV' and online_zugriff", id).stream().filter(x -> fuer(x, b)).findFirst()
                .orElseThrow(() -> new ApiFehler(403, "Sie sind für diese Person nicht (mehr) bevollmächtigt."));
        boolean epa = false;
        for (JsonNode u : v.path("umfang")) if ("EPA".equals(u.asString()) || "ALLES".equals(u.asString())) epa = true;
        if (!epa) throw new ApiFehler(403, "Ihre Vollmacht umfasst die elektronische Patientenakte nicht.");
        String aktion = body == null ? "" : body.path("aktion").asString("");
        if (!EPA_VERTRETUNG.contains(aktion)) throw new ApiFehler(400, "Diese Aktion kann nur die versicherte Person selbst ausführen.", "aktion");
        Benutzer geber = benutzer.nachId(v.path("benutzerId").asString()).orElseThrow(() -> new ApiFehler(403, "Sie sind für diese Person nicht (mehr) bevollmächtigt."));
        return epaAktion(geber, body, k, b);
    }

    private ObjectNode epaAktion(Benutzer b, JsonNode body, Anfragekontext k, Benutzer vertreter) {
        ObjectNode e = akte(b);
        JsonNode d = body == null ? json.createObjectNode() : body;
        String aktion = JsWerte.wahr(d.path("aktion")) ? JsWerte.text(d.path("aktion")) : "";
        String berechtigungId = JsWerte.text(d.path("berechtigungId"));
        ArrayNode berechtigungen = (ArrayNode) e.path("berechtigungen");
        LocalDate heute = zeit.heute();
        switch (aktion) {
            case "WIDERSPRECHEN" -> {
                if ("WIDERSPROCHEN".equals(e.path("status").asString())) throw new ApiFehler(409, "Sie haben der ePA bereits widersprochen.");
                e.put("status", "WIDERSPROCHEN");
                e.putArray("berechtigungen");
                e.put("appGekoppelt", false);
                postfach.nachricht(b, "Ihr Widerspruch gegen die ePA", Postfach.anrede(b)
                                + ",\n\nwir haben Ihren Widerspruch gegen die elektronische Patientenakte erhalten. Ihre ePA und alle darin gespeicherten Daten werden gelöscht. "
                                + "Sie können die ePA jederzeit wieder einrichten lassen.\n\nIhre VitaPlus",
                        Postfach.Optionen.von("ALLGEMEIN", null));
            }
            case "WIDERSPRUCH_ZURUECK" -> {
                if (!"WIDERSPROCHEN".equals(e.path("status").asString())) throw new ApiFehler(409, "Es liegt kein Widerspruch vor.");
                e.put("status", "AKTIV");
            }
            case "WIDERSPRUCH_MEDIKATION" -> e.put("widerspruchMedikation", !e.path("widerspruchMedikation").asBoolean(false));
            case "WIDERSPRUCH_FORSCHUNG" -> e.put("widerspruchForschung", !e.path("widerspruchForschung").asBoolean(false));
            case "BERECHTIGUNG_ENTZIEHEN" -> berechtigung(berechtigungen, berechtigungId).put("aktiv", false);
            case "BERECHTIGUNG_VERLAENGERN" -> {
                if (!e.path("appGekoppelt").asBoolean(false)) {
                    throw new ApiFehler(409, "Berechtigungen können Sie nur über die ePA-App verwalten. Bitte koppeln Sie zuerst die App.");
                }
                ObjectNode x = berechtigung(berechtigungen, berechtigungId);
                String bis = JsWerte.wahr(d.path("bis")) ? JsWerte.text(d.path("bis")) : null;
                if (bis == null || !Datum.parse(bis).isAfter(heute) || Datum.parse(bis).isAfter(Datum.plusMonate(heute, 36))) {
                    throw new ApiFehler(400, "Die Berechtigung kann bis zu 3 Jahre im Voraus erteilt werden.", "bis");
                }
                x.put("bis", bis);
                x.put("aktiv", true);
                x.put("quelle", "APP");
            }
            case "BERECHTIGUNG_ERTEILEN" -> {
                if (vertreter == null && !e.path("appGekoppelt").asBoolean(false)) throw new ApiFehler(409, "Bitte koppeln Sie zuerst die ePA-App.");
                JsonNode einrichtung = d.path("einrichtung");
                if (einrichtung.isMissingNode() || einrichtung.isNull() || (einrichtung.isString() && einrichtung.stringValue().isBlank())) {
                    throw new ApiFehler(400, "Pflichtfeld", "einrichtung", "PFLICHTFELD");
                }
                ObjectNode x = berechtigungen.addObject();
                x.put("id", Ids.neu("e"));
                x.set("einrichtung", einrichtung);
                x.put("art", "Praxis");
                x.put("bis", JsWerte.wahr(d.path("bis")) ? JsWerte.text(d.path("bis")) : heute.plusDays(90).toString());
                x.put("quelle", "APP");
                x.put("aktiv", true);
            }
            case "GESUNDHEITSID_BEANTRAGEN", "GESUNDHEITSID_AKTIVIEREN" ->
                // Ohne Identifizierung keine GesundheitsID: Einrichtung über den Online-Ausweis (POST /api/epa/gesundheitsid)
                    throw new ApiFehler(410, "Bitte richten Sie die GesundheitsID mit Ihrem Online-Ausweis ein.", null, "VERFAHREN_ERSETZT");
            case "APP_KOPPELN" -> {
                if (!"AKTIV".equals(e.path("status").asString())) throw new ApiFehler(409, "Die ePA ist nicht aktiv.");
                if (!"AKTIV".equals(e.path("gesundheitsId").asString())) throw new ApiFehler(409, "Für die ePA-App benötigen Sie eine aktive GesundheitsID.");
                e.put("appGekoppelt", true);
            }
            default -> throw new ApiFehler(400, "Unbekannte Aktion");
        }
        aktenSpeichern(e);
        protokoll.eintragen(b.id, vertreter == null ? b.id : vertreter.id, "EPA_" + aktion,
                "ePA: " + aktion + (vertreter == null ? "" : " (durch bevollmächtigte Person " + vertreter.vollerName() + ")"), k.geraet(), Protokoll.Stufe.INFO);
        if (vertreter != null) {
            ((ArrayNode) e.withArray("zugriffe")).insert(0, json.createObjectNode().put("zeitpunkt", zeit.jetztIso()).put("einrichtung", vertreter.vollerName() + " (Vertretung)")
                    .put("aktion", "Einstellung geändert: " + aktion));
            aktenSpeichern(e);
        }
        return e;
    }

    private static ObjectNode berechtigung(ArrayNode liste, String id) {
        for (JsonNode x : liste) if (x.path("id").asString("").equals(id)) return (ObjectNode) x;
        throw new ApiFehler(404, "Berechtigung nicht gefunden.");
    }
}
