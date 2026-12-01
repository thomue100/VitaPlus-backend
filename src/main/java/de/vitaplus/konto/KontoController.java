package de.vitaplus.konto;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.Protokoll;
import de.vitaplus.vorgaenge.VorgangRepository;
import de.vitaplus.vorgaenge.Vorgaenge;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Sitzung;
import de.vitaplus.zugang.SitzungRepository;
import de.vitaplus.zugang.Zugang.NurRolle;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Konto & Sicherheit: Sitzungen, Geräte, Protokoll, Sperren und Löschen, Einstellungen, Einwilligungen, Datenexport – wie {@code handler-konto.ts}. */
@RestController
@RequestMapping("/api")
public class KontoController {

    record Einwilligungsart(String code, String titel, String text, String pflichtFuer) {
    }

    static final List<Einwilligungsart> EINWILLIGUNGEN = List.of(
            new Einwilligungsart("BONUS_DATEN", "Verarbeitung meiner Daten im Bonusprogramm",
                    "Ich willige ein, dass die VitaPlus die von mir eingereichten Nachweise zur Berechnung meines Bonus verarbeitet.", "BONUS"),
            new Einwilligungsart("PERSONALISIERTE_INFOS", "Individuelle Gesundheitsinformationen",
                    "Die VitaPlus darf meine Abrechnungsdaten auswerten, um mich gezielt über passende Vorsorge- und Versorgungsangebote zu informieren (§ 68b SGB V).", null),
            new Einwilligungsart("WERBUNG_EMAIL", "Angebote per E-Mail", "Ich möchte Informationen zu Zusatzangeboten, Aktionen und Kursen per E-Mail erhalten.", null),
            new Einwilligungsart("WERBUNG_TELEFON", "Telefonische Beratung", "Die VitaPlus darf mich zu Zusatzangeboten telefonisch kontaktieren.", null),
            new Einwilligungsart("KUNDENBEFRAGUNG", "Teilnahme an Kundenbefragungen", "Ich nehme gelegentlich an Befragungen zur Servicequalität teil.", null),
            new Einwilligungsart("DIGITALER_ASSISTENT", "Digitaler Assistent",
                    "Meine Eingaben im Service-Chat dürfen zur Beantwortung automatisiert ausgewertet werden.", "CHAT"));

    private final BenutzerRepository benutzer;
    private final SitzungRepository sitzungen;
    private final VorgangRepository vorgaenge;
    private final Protokoll protokoll;
    private final PasswordEncoder passwoerter;
    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;

    public KontoController(BenutzerRepository benutzer, SitzungRepository sitzungen, VorgangRepository vorgaenge, Protokoll protokoll, PasswordEncoder passwoerter,
                           JdbcClient jdbc, JsonMapper json, Zeit zeit) {
        this.benutzer = benutzer;
        this.sitzungen = sitzungen;
        this.vorgaenge = vorgaenge;
        this.protokoll = protokoll;
        this.passwoerter = passwoerter;
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
    }

    // ------------------------------------------------------------------ Sitzungen & Sicherheit

    @de.vitaplus.zugang.Zugang.ZweiFaktorEinrichtung
    @GetMapping("/konto/sitzungen")
    public List<Map<String, Object>> sitzungen(Anfragekontext k) {
        List<Map<String, Object>> l = new ArrayList<>();
        for (Sitzung s : sitzungen.fuer(k.angemeldet().id)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", s.token.substring(0, 8));
            m.put("geraet", s.geraet);
            m.put("angemeldetSeit", s.erstellt.truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString());
            m.put("letzteAktivitaet", s.letzteAktivitaet.truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString());
            m.put("aktuell", s.token.equals(k.sitzungsschluessel()));
            l.add(m);
        }
        return l;
    }

    @DeleteMapping("/konto/sitzungen/andere")
    @Transactional
    public Map<String, Boolean> andereBeenden(Anfragekontext k) {
        Benutzer b = k.angemeldet();
        sitzungen.alleEntfernenFuerAusser(b.id, k.sitzungsschluessel());
        protokoll.eintragen(b.id, b.id, "SITZUNG_BEENDET", "Alle anderen Sitzungen beendet", k.geraet(), Protokoll.Stufe.INFO);
        return Map.of("ok", true);
    }

    @DeleteMapping("/konto/sitzungen/{id}")
    @Transactional
    public Map<String, Boolean> sitzungBeenden(@PathVariable String id, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        Sitzung ziel = sitzungen.fuer(b.id).stream().filter(s -> s.token.startsWith(id)).findFirst()
                .orElseThrow(() -> new ApiFehler(404, "Sitzung nicht gefunden."));
        if (ziel.token.equals(k.sitzungsschluessel())) throw new ApiFehler(400, "Die aktuelle Sitzung beenden Sie über „Abmelden“.");
        sitzungen.entfernen(ziel.token);
        protokoll.eintragen(b.id, b.id, "SITZUNG_BEENDET", "Sitzung auf " + ziel.geraet + " beendet", k.geraet(), Protokoll.Stufe.INFO);
        return Map.of("ok", true);
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/konto/geraete")
    public List<Map<String, Object>> geraete(Anfragekontext k) {
        return geraete(k.angemeldet());
    }

    private List<Map<String, Object>> geraete(Benutzer b) {
        List<Sitzung> aktiv = sitzungen.fuer(b.id);
        List<Map<String, Object>> l = new ArrayList<>();
        for (String g : b.bekannteGeraete) l.add(Map.of("name", g, "aktiv", aktiv.stream().anyMatch(s -> g.equals(s.geraet))));
        return l;
    }

    @NurRolle("VERSICHERTER")
    @DeleteMapping("/konto/geraete/{name}")
    @Transactional
    public List<Map<String, Object>> geraetEntfernen(@PathVariable String name, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        if (!b.bekannteGeraete.contains(name)) throw new ApiFehler(404, "Gerät nicht gefunden.");
        b.bekannteGeraete.remove(name);
        benutzer.speichern(b);
        sitzungen.fuer(b.id).stream().filter(s -> name.equals(s.geraet) && !s.token.equals(k.sitzungsschluessel())).forEach(s -> sitzungen.entfernen(s.token));
        protokoll.eintragen(b.id, b.id, "GERAET_ENTFERNT", "Gerät „" + name + "“ entfernt und abgemeldet", k.geraet(), Protokoll.Stufe.INFO);
        return geraete(b);
    }

    @GetMapping("/konto/protokoll")
    public List<Map<String, Object>> sicherheitsprotokoll(@RequestParam(required = false) String art, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        boolean nurZugriffe = "ZUGRIFFE".equals(art);
        return jdbc.sql("select * from protokolleintrag where benutzer_id = ? and (not ? or ereignis = 'DATENZUGRIFF') order by zeitpunkt desc, id desc limit 100")
                .params(b.id, nurZugriffe)
                .query((rs, n) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getString("id"));
                    m.put("benutzerId", rs.getString("benutzer_id"));
                    String akteurId = rs.getString("akteur_id");
                    if (akteurId != null) m.put("akteurId", akteurId);
                    m.put("zeitpunkt", rs.getString("zeitpunkt"));
                    m.put("ereignis", rs.getString("ereignis"));
                    m.put("details", rs.getString("details"));
                    if (rs.getString("geraet") != null) m.put("geraet", rs.getString("geraet"));
                    m.put("stufe", rs.getString("stufe"));
                    String akteur = "Sie";
                    if (akteurId != null && !akteurId.equals(b.id)) {
                        akteur = benutzer.nachId(akteurId).filter(Benutzer::istVersicherter).isPresent() ? "Bevollmächtigte Person" : "Mitarbeitende/r der VitaPlus";
                    }
                    m.put("akteur", akteur);
                    return m;
                }).list();
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/konto/sperren")
    @Transactional
    public Map<String, Boolean> selbstSperren(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        if (body == null || !"SPERREN".equals(body.path("bestaetigung").asString(null))) {
            throw new ApiFehler(400, "Bitte geben Sie zur Bestätigung SPERREN ein.", "bestaetigung");
        }
        b.konto = "SELBST_GESPERRT";
        benutzer.speichern(b);
        sitzungen.alleEntfernenFuer(b.id);
        protokoll.eintragen(b.id, b.id, "KONTO_GESPERRT", "Zugang wegen Missbrauchsverdacht selbst gesperrt", k.geraet(), Protokoll.Stufe.KRITISCH);
        return Map.of("ok", true);
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/konto/loeschen")
    @Transactional
    public Map<String, Boolean> loeschen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        JsonNode pw = body == null ? null : body.get("passwort");
        if (pw == null || !pw.isValueNode() || !passwoerter.matches(JsWerte.text(pw), b.passwortHash)) {
            throw new ApiFehler(403, "Das Passwort ist nicht korrekt.", "passwort");
        }
        long offen = vorgaenge.vonBenutzer(b.id).stream().filter(Vorgaenge::offen).count();
        if (offen > 0 && !JsWerte.wahr(body.path("trotzdem"))) {
            throw new ApiFehler(409, "Sie haben noch " + offen + " offene Vorgänge. Antworten erhalten Sie nach der Löschung per Post.", null, "OFFENE_VORGAENGE",
                    Map.of("anzahl", offen));
        }
        b.konto = "GELOESCHT";
        b.email = "geloescht-" + b.id + "@vitaplus.invalid";
        ObjectNode kom = b.profil.path("kommunikation").isObject() ? (ObjectNode) b.profil.path("kommunikation") : b.profil.putObject("kommunikation");
        kom.put("email", false);
        kom.put("post", true);
        benutzer.speichern(b);
        sitzungen.alleEntfernenFuer(b.id);
        jdbc.sql("delete from nachricht where benutzer_id = ? and coalesce(daten ->> 'kategorie', '') <> 'BEITRAG'").param(b.id).update();
        jdbc.sql("delete from benachrichtigung where benutzer_id = ?").param(b.id).update();
        if (b.versichertennummer != null) jdbc.sql("update stammdatensatz set registriert = false where versichertennummer = ?").param(b.versichertennummer).update();
        protokoll.eintragen(b.id, b.id, "KONTO_GELOESCHT", "Online-Konto gelöscht – Mitgliedschaft besteht fort", k.geraet(), Protokoll.Stufe.WARNUNG);
        return Map.of("ok", true);
    }

    // ------------------------------------------------------------------ Einstellungen

    @PutMapping("/konto/darstellung")
    @Transactional
    public ObjectNode darstellung(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        JsonNode d = body == null ? json.createObjectNode() : body;
        String sprache = JsWerte.wahr(d.path("sprache")) ? JsWerte.text(d.path("sprache")) : null;
        String schrift = JsWerte.wahr(d.path("schriftgroesse")) ? JsWerte.text(d.path("schriftgroesse")) : null;
        if (sprache != null && !List.of("de", "en").contains(sprache)) throw new ApiFehler(400, "Sprache wird nicht unterstützt.", "sprache");
        if (schrift != null && !List.of("NORMAL", "GROSS", "SEHR_GROSS").contains(schrift)) throw new ApiFehler(400, "Ungültige Schriftgröße", "schriftgroesse");
        if (sprache != null) b.profil.put("sprache", sprache);
        if (d.has("hoherKontrast")) b.profil.put("hoherKontrast", JsWerte.wahr(d.path("hoherKontrast")));
        if (schrift != null) b.profil.put("schriftgroesse", schrift);
        benutzer.speichern(b);
        return b.alsAntwort();
    }

    @NurRolle("VERSICHERTER")
    @PutMapping("/konto/benachrichtigungen")
    @Transactional
    public ObjectNode benachrichtigungen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        JsonNode e = body == null ? json.createObjectNode() : body;
        boolean ruhezeit = JsWerte.wahr(e.path("ruhezeitAktiv"));
        String von = e.path("ruhezeitVon").asString(""), bis = e.path("ruhezeitBis").asString("");
        if (JsWerte.wahr(e.path("sms")) && b.profilText("mobil") == null) throw new ApiFehler(400, "Für SMS-Benachrichtigungen hinterlegen Sie bitte eine Mobilnummer.", "sms");
        if (ruhezeit && (!von.matches("^\\d{2}:\\d{2}$") || !bis.matches("^\\d{2}:\\d{2}$"))) throw new ApiFehler(400, "Bitte geben Sie gültige Uhrzeiten an.", "ruhezeitVon");
        if (ruhezeit && von.equals(bis)) throw new ApiFehler(400, "Beginn und Ende der Ruhezeit dürfen nicht gleich sein.", "ruhezeitBis");
        if (e.path("kategorien").path("SICHERHEIT").isBoolean() && !e.path("kategorien").path("SICHERHEIT").booleanValue()) {
            throw new ApiFehler(400, "Sicherheitshinweise können nicht deaktiviert werden.", "SICHERHEIT");
        }
        ObjectNode alt = b.profil.path("benachrichtigungen").path("kategorien").isObject()
                ? (ObjectNode) b.profil.path("benachrichtigungen").path("kategorien").deepCopy() : json.createObjectNode();
        if (e.path("kategorien").isObject()) alt.setAll((ObjectNode) e.path("kategorien"));
        alt.put("SICHERHEIT", true);
        ObjectNode n = b.profil.putObject("benachrichtigungen");
        n.put("email", JsWerte.wahr(e.path("email")));
        n.put("push", JsWerte.wahr(e.path("push")));
        n.put("sms", JsWerte.wahr(e.path("sms")));
        n.set("kategorien", alt);
        n.put("ruhezeitAktiv", ruhezeit);
        n.put("ruhezeitVon", von.isEmpty() ? "22:00" : von);
        n.put("ruhezeitBis", bis.isEmpty() ? "07:00" : bis);
        benutzer.speichern(b);
        return b.alsAntwort();
    }

    @PutMapping("/konto/datenschutz")
    @Transactional
    public ObjectNode datenschutz(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        JsonNode d = body == null ? json.createObjectNode() : body;
        b.profil.putObject("datenschutzPraeferenzen").put("nutzungsanalyse", JsWerte.wahr(d.path("nutzungsanalyse")))
                .put("komfortCookies", JsWerte.wahr(d.path("komfortCookies")));
        benutzer.speichern(b);
        return b.alsAntwort();
    }

    @NurRolle("VERSICHERTER")
    @PutMapping("/profil/weitere")
    @Transactional
    public ObjectNode weitere(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        if (body != null && body.has("steuerId")) {
            String n = JsWerte.text(body.get("steuerId")).replaceAll("\\s", "");
            if (body.get("steuerId").isNull()) n = "";
            if (!n.isEmpty() && !steuerIdGueltig(n)) throw new ApiFehler(400, "Die steuerliche Identifikationsnummer ist ungültig.", "steuerId");
            String bisher = b.profilText("steuerId");
            String alt = bisher != null && !bisher.isEmpty() ? "•••••••" + bisher.substring(Math.max(0, bisher.length() - 4)) : "–";
            String neu = !n.isEmpty() ? "•••••••" + n.substring(n.length() - 4) : "–";
            if (!alt.equals(neu)) {
                ObjectNode h = json.createObjectNode().put("id", Ids.neu("ah")).put("benutzerId", b.id).put("zeitpunkt", zeit.jetztIso()).put("bereich", "Steuer-ID")
                        .put("alt", alt).put("neu", neu).put("von", b.vollerName());
                jdbc.sql("insert into aenderungshistorie (id, benutzer_id, zeitpunkt, daten) values (?, ?, ?, cast(? as jsonb))")
                        .params(h.path("id").asString(), b.id, h.path("zeitpunkt").asString(), json.writeValueAsString(h)).update();
            }
            if (n.isEmpty()) b.profil.remove("steuerId");
            else b.profil.put("steuerId", n);
            benutzer.speichern(b);
        }
        return b.alsAntwort();
    }

    /** Steuerliche Identifikationsnummer (11 Ziffern, Prüfziffer nach ISO 7064 MOD 11,10). */
    static boolean steuerIdGueltig(String n) {
        if (!n.matches("^[1-9]\\d{10}$")) return false;
        int[] h = new int[10];
        for (int i = 0; i < 10; i++) h[n.charAt(i) - '0']++;
        int mehrfach = 0, max = 0;
        for (int x : h) if (x > 1) {
            mehrfach++;
            max = Math.max(max, x);
        }
        if (mehrfach != 1 || max > 3) return false;
        int produkt = 10;
        for (int i = 0; i < 10; i++) {
            int summe = (n.charAt(i) - '0' + produkt) % 10;
            if (summe == 0) summe = 10;
            produkt = (summe * 2) % 11;
        }
        int pruefziffer = 11 - produkt;
        if (pruefziffer == 10) pruefziffer = 0;
        return pruefziffer == n.charAt(10) - '0';
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/profil/historie")
    public List<JsonNode> historie(Anfragekontext k) {
        return jdbc.sql("select daten from aenderungshistorie where benutzer_id = ? order by zeitpunkt desc").param(k.angemeldet().id)
                .query((rs, n) -> json.readTree(rs.getString(1))).list();
    }

    // ------------------------------------------------------------------ Einwilligungen & Datenschutz

    @NurRolle("VERSICHERTER")
    @GetMapping("/einwilligungen")
    public List<Map<String, Object>> einwilligungen(Anfragekontext k) {
        return einwilligungen(k.angemeldet());
    }

    private List<Map<String, Object>> einwilligungen(Benutzer b) {
        Map<String, JsonNode> vorhanden = new LinkedHashMap<>();
        jdbc.sql("select code, daten from einwilligung where benutzer_id = ?").param(b.id)
                .query((rs, n) -> vorhanden.put(rs.getString(1), json.readTree(rs.getString(2)))).list();
        List<Map<String, Object>> l = new ArrayList<>();
        for (Einwilligungsart d : EINWILLIGUNGEN) {
            JsonNode e = vorhanden.get(d.code());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", d.code());
            m.put("titel", d.titel());
            m.put("text", d.text());
            if (d.pflichtFuer() != null) m.put("pflichtFuer", d.pflichtFuer());
            m.put("erteilt", e != null && e.path("erteilt").asBoolean(false));
            m.put("zeitpunkt", e == null ? json.nullNode() : e.path("zeitpunkt"));
            m.put("historie", e == null ? json.createArrayNode() : e.path("historie"));
            l.add(m);
        }
        return l;
    }

    @NurRolle("VERSICHERTER")
    @PutMapping("/einwilligungen/{code}")
    @Transactional
    public List<Map<String, Object>> einwilligungSetzen(@PathVariable String code, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        Einwilligungsart def = EINWILLIGUNGEN.stream().filter(x -> x.code().equals(code)).findFirst()
                .orElseThrow(() -> new ApiFehler(404, "Unbekannte Einwilligung"));
        boolean erteilt = body != null && JsWerte.wahr(body.path("erteilt"));
        boolean bonusTeilnahme = JsWerte.wahr(b.profil.path("bonusTeilnahmeSeit"));
        if (!erteilt && "BONUS_DATEN".equals(code) && bonusTeilnahme && !(body != null && JsWerte.wahr(body.path("bonusBeenden")))) {
            throw new ApiFehler(409, "Ohne diese Einwilligung ist keine Teilnahme am Bonusprogramm möglich. Möchten Sie die Teilnahme beenden?", null, "BONUS_TEILNAHME");
        }
        String jetzt = zeit.jetztIso();
        ObjectNode e = jdbc.sql("select daten from einwilligung where benutzer_id = ? and code = ?").params(b.id, code)
                .query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).optional()
                .orElseGet(() -> {
                    ObjectNode n = json.createObjectNode().put("id", Ids.neu("ew")).put("benutzerId", b.id).put("code", code);
                    n.putArray("historie");
                    return n;
                });
        e.put("erteilt", erteilt);
        e.put("zeitpunkt", jetzt);
        ((ArrayNode) e.path("historie")).addObject().put("zeitpunkt", jetzt).put("erteilt", erteilt).put("kanal", "Online");
        jdbc.sql("""
                        insert into einwilligung (id, benutzer_id, code, daten) values (?, ?, ?, cast(? as jsonb))
                        on conflict (benutzer_id, code) do update set daten = excluded.daten""")
                .params(e.path("id").asString(), b.id, code, json.writeValueAsString(e)).update();
        if (!erteilt && "BONUS_DATEN".equals(code)) {
            b.profil.remove("bonusTeilnahmeSeit");
            benutzer.speichern(b);
        }
        protokoll.eintragen(b.id, b.id, erteilt ? "EINWILLIGUNG_ERTEILT" : "EINWILLIGUNG_WIDERRUFEN", def.titel(), k.geraet(), Protokoll.Stufe.INFO);
        return einwilligungen(b);
    }

    private List<JsonNode> dokumente(String tabelle, String spalte, String benutzerId) {
        return jdbc.sql("select daten from " + tabelle + " where " + spalte + " = ? order by nr").param(benutzerId)
                .query((rs, n) -> json.readTree(rs.getString(1))).list();
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/datenschutz/export")
    @Transactional
    public Map<String, Object> datenexport(Anfragekontext k) {
        Benutzer b = k.angemeldet();
        boolean freigegeben = vorgaenge.vonBenutzerUndTyp(b.id, "DATENSCHUTZANFRAGE").stream()
                .anyMatch(v -> "GENEHMIGT".equals(v.path("status").asString()) && List.of("AUSKUNFT", "UEBERTRAGBARKEIT").contains(v.path("daten").path("recht").asString("")));
        if (!freigegeben) throw new ApiFehler(403, "Bitte beantragen Sie zuerst eine Datenauskunft.", null, "KEINE_AUSKUNFT");
        protokoll.eintragen(b.id, b.id, "DATENEXPORT", "Kopie der gespeicherten Daten heruntergeladen", k.geraet(), Protokoll.Stufe.WARNUNG);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("erstelltAm", zeit.jetztIso());
        m.put("stammdaten", b.alsAntwort());
        m.put("familie", dokumente("familienmitglied", "hauptversicherter_id", b.id));
        List<JsonNode> vs = new ArrayList<>();
        for (ObjectNode v : vorgaenge.vonBenutzer(b.id)) {
            ArrayNode namen = json.createArrayNode();
            v.path("anhaenge").forEach(a -> namen.add(a.path("name").asString("")));
            v.set("anhaenge", namen);
            vs.add(v);
        }
        m.put("vorgaenge", vs);
        m.put("nachrichten", jdbc.sql("select daten from nachricht where benutzer_id = ? order by datum").param(b.id).query((rs, n) -> {
            JsonNode d = json.readTree(rs.getString(1));
            return json.createObjectNode().put("datum", d.path("datum").asString()).put("betreff", d.path("betreff").asString()).put("absender", d.path("absender").asString());
        }).list());
        for (String[] bereich : Datenexport.WEITERE) m.put(bereich[0], dokumente(bereich[1], "benutzer_id", b.id));
        m.put("protokoll", jdbc.sql("select * from protokolleintrag where benutzer_id = ? order by zeitpunkt").param(b.id).query((rs, n) -> {
            Map<String, Object> p = new LinkedHashMap<>();
            for (String[] s : new String[][]{{"id", "id"}, {"benutzerId", "benutzer_id"}, {"akteurId", "akteur_id"}, {"zeitpunkt", "zeitpunkt"},
                    {"ereignis", "ereignis"}, {"details", "details"}, {"geraet", "geraet"}, {"stufe", "stufe"}}) {
                if (rs.getString(s[1]) != null) p.put(s[0], rs.getString(s[1]));
            }
            return p;
        }).list());
        return m;
    }
}
