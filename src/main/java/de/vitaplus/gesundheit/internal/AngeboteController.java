package de.vitaplus.gesundheit.internal;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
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

import de.vitaplus.gesundheit.Kataloge;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.VitaPlusEigenschaften;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.Postfach;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.NurRolle;
import de.vitaplus.zugang.Zugang.Oeffentlich;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Beratungstermine, Gesundheitskurse sowie Ziele & Challenges. */
@RestController
@RequestMapping("/api")
public class AngeboteController {


    record Challenge(String id, String titel, int zielwert, String einheit, int punkte, String bis) {
    }

    static final List<Challenge> CHALLENGES = List.of(new Challenge("C1", "30 Tage Treppe statt Aufzug", 30, "Tage", 50, "2026-12-31"),
            new Challenge("C2", "Winter-Schrittchallenge: 300.000 Schritte", 300000, "Schritte", 80, "2027-02-28"),
            new Challenge("C3", "Trink-Challenge: 2 Liter täglich", 21, "Tage", 30, "2026-12-20"));

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;
    private final Kataloge kataloge;
    private final Postfach postfach;
    private final de.vitaplus.gesundheit.Beratungstermine termine;
    private final ZoneId zone;

    public AngeboteController(JdbcClient jdbc, JsonMapper json, Zeit zeit, Kataloge kataloge, Postfach postfach, VitaPlusEigenschaften eigenschaften,
                              de.vitaplus.gesundheit.Beratungstermine termine) {
        this.termine = termine;
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
        this.kataloge = kataloge;
        this.postfach = postfach;
        this.zone = ZoneId.of(eigenschaften.zeitzone());
    }

    private List<ObjectNode> dokumente(String sql, Object... parameter) {
        return jdbc.sql(sql).params(parameter).query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).list();
    }

    // ------------------------------------------------------------------ Termine

    @NurRolle("VERSICHERTER")
    @GetMapping("/termine")
    public List<ObjectNode> termine(Anfragekontext k) {
        return dokumente("select daten from termin where benutzer_id = ?", k.angemeldet().id).stream()
                .sorted(Comparator.comparing((ObjectNode t) -> t.path("datum").asString() + t.path("uhrzeit").asString()).reversed()).toList();
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/termine/tage")
    public List<String> tage() {
        return termine.tage();
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/termine/slots")
    public List<Map<String, Object>> slots(@RequestParam(required = false) String datum, @RequestParam(required = false) String kanal,
                                           @RequestParam(required = false) String filiale) {
        return termine.slots(datum, kanal, filiale);
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/termine")
    @Transactional
    public ObjectNode terminBuchen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return termine.buchen(k.angemeldet(), body, null);
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/termine/{id}/stornieren")
    @Transactional
    public ObjectNode terminStornieren(@PathVariable String id, Anfragekontext k) {
        ObjectNode t = dokumente("select daten from termin where id = ? and benutzer_id = ?", id, k.angemeldet().id).stream().findFirst()
                .orElseThrow(() -> new ApiFehler(404, "Termin nicht gefunden."));
        if (!"GEBUCHT".equals(t.path("status").asString())) throw new ApiFehler(409, "Dieser Termin kann nicht storniert werden.");
        LocalDateTime beginn = LocalDateTime.parse(t.path("datum").asString() + "T" + t.path("uhrzeit").asString() + ":00");
        if (beginn.atZone(zone).toInstant().toEpochMilli() - zeit.jetzt().toEpochMilli() < 24 * 3600000L) {
            throw new ApiFehler(422, "Termine können nur bis 24 Stunden vor Beginn online storniert werden. Bitte rufen Sie uns an.");
        }
        t.put("status", "STORNIERT");
        jdbc.sql("update termin set daten = cast(? as jsonb) where id = ?").params(json.writeValueAsString(t), id).update();
        return t;
    }

    // ------------------------------------------------------------------ Kurse

    private long zusaetzlichGebucht(String kursId) {
        return jdbc.sql("select count(*) from kursbuchung where kurs_id = ? and daten ->> 'status' = 'GEBUCHT' and id <> 'kb1'").param(kursId).query(Long.class).single();
    }

    @Oeffentlich
    @GetMapping("/kurse")
    public List<ObjectNode> kurse(@RequestParam(required = false) String kategorie, @RequestParam(required = false) String ort,
                                  @RequestParam(required = false) String online, @RequestParam(required = false) String zertifiziert, Anfragekontext k) {
        return kursliste(kategorie, ort, "true".equals(online), "true".equals(zertifiziert), k.benutzer().orElse(null));
    }

    private List<ObjectNode> kursliste(String kategorie, String ort, boolean online, boolean nurZertifiziert, Benutzer b) {
        String o = ort == null ? "" : ort.toLowerCase(Locale.ROOT);
        List<String> gebucht = b == null ? List.of()
                : jdbc.sql("select kurs_id from kursbuchung where benutzer_id = ? and daten ->> 'status' = 'GEBUCHT'").param(b.id).query(String.class).list();
        List<ObjectNode> l = new ArrayList<>();
        for (ObjectNode kurs : kataloge.kurse()) {
            if (kategorie != null && !kategorie.isEmpty() && !kategorie.equals(kurs.path("kategorie").asString())) continue;
            if (!o.isEmpty() && !kurs.path("plz").asString().startsWith(o) && !kurs.path("ort").asString().toLowerCase(Locale.ROOT).contains(o)) continue;
            if (online && !kurs.path("online").asBoolean(false)) continue;
            if (nurZertifiziert && !kurs.path("zertifiziert").asBoolean(false)) continue;
            ObjectNode x = kurs.deepCopy();
            long belegt = kurs.path("belegt").asLong() + zusaetzlichGebucht(kurs.path("id").asString());
            x.put("belegt", belegt);
            x.put("frei", Math.max(0, kurs.path("plaetze").asLong() - belegt));
            x.put("gebucht", gebucht.contains(kurs.path("id").asString()));
            x.put("zuschussMoeglich", kurs.path("zertifiziert").asBoolean(false) && kurs.path("preis").asDouble() > 0);
            l.add(x);
        }
        return l;
    }

    private ObjectNode kurs(String id) {
        return kataloge.kurse().stream().filter(x -> id.equals(x.path("id").asString())).findFirst().orElse(null);
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/kurse/{id}/buchen")
    @Transactional
    public List<ObjectNode> kursBuchen(@PathVariable String id, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        ObjectNode kurs = kurs(id);
        if (kurs == null) throw new ApiFehler(404, "Kurs nicht gefunden.");
        if (!Datum.parse(kurs.path("start").asString()).isAfter(zeit.heute())) throw new ApiFehler(409, "Der Kurs hat bereits begonnen.");
        if (kurs.path("belegt").asLong() + zusaetzlichGebucht(id) >= kurs.path("plaetze").asLong()) throw new ApiFehler(409, "Der Kurs ist ausgebucht.");
        List<ObjectNode> eigene = dokumente("select daten from kursbuchung where benutzer_id = ? and daten ->> 'status' = 'GEBUCHT'", b.id);
        if (eigene.stream().anyMatch(x -> id.equals(x.path("kursId").asString()))) throw new ApiFehler(409, "Sie haben diesen Kurs bereits gebucht.");
        String jahr = kurs.path("start").asString().substring(0, 4);
        long imJahr = eigene.stream().map(x -> kurs(x.path("kursId").asString()))
                .filter(x -> x != null && x.path("start").asString().startsWith(jahr) && !"PFLEGE".equals(x.path("kategorie").asString())).count();
        if (imJahr >= 2 && !"PFLEGE".equals(kurs.path("kategorie").asString())) {
            throw new ApiFehler(422, "Pro Kalenderjahr können Sie höchstens 2 Präventionskurse über die VitaPlus buchen.");
        }
        ObjectNode buchung = json.createObjectNode().put("id", Ids.neu("kb")).put("benutzerId", b.id).put("kursId", id).put("gebuchtAm", zeit.jetztIso())
                .put("status", "GEBUCHT");
        jdbc.sql("insert into kursbuchung (id, benutzer_id, kurs_id, daten) values (?, ?, ?, cast(? as jsonb))")
                .params(buchung.path("id").asString(), b.id, id, json.writeValueAsString(buchung)).update();
        boolean zuschuss = kurs.path("zertifiziert").asBoolean(false) && kurs.path("preis").asDouble() > 0;
        postfach.nachricht(b, "Kursbuchung: " + kurs.path("titel").asString(), Postfach.anrede(b) + ",\n\nSie sind für „" + kurs.path("titel").asString() + "“ ("
                        + kurs.path("anbieter").asString() + ") ab " + Datum.format(kurs.path("start").asString()) + " angemeldet."
                        + (zuschuss ? " Nach Kursende erstatten wir Ihnen bis zu 80 % der Kursgebühr – reichen Sie dazu die Teilnahmebescheinigung ein." : "") + "\n\nIhre VitaPlus",
                Postfach.Optionen.von("BONUS", null));
        return kursliste(null, null, false, false, b);
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/kurse/{id}/stornieren")
    @Transactional
    public List<ObjectNode> kursStornieren(@PathVariable String id, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        ObjectNode buchung = dokumente("select daten from kursbuchung where kurs_id = ? and benutzer_id = ? and daten ->> 'status' = 'GEBUCHT'", id, b.id).stream()
                .findFirst().orElseThrow(() -> new ApiFehler(404, "Buchung nicht gefunden."));
        ObjectNode kurs = kurs(id);
        if (kurs != null && zeit.heute().plusDays(7).isAfter(Datum.parse(kurs.path("start").asString()))) {
            throw new ApiFehler(422, "Eine Stornierung ist nur bis 7 Tage vor Kursbeginn möglich.");
        }
        buchung.put("status", "STORNIERT");
        jdbc.sql("update kursbuchung set daten = cast(? as jsonb) where id = ?").params(json.writeValueAsString(buchung), buchung.path("id").asString()).update();
        return kursliste(null, null, false, false, b);
    }

    // ------------------------------------------------------------------ Ziele & Challenges

    private Map<String, Object> ziele(Benutzer b) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ziele", dokumente("select daten from gesundheitsziel where benutzer_id = ? order by nr", b.id));
        List<ObjectNode> teilnahmen = dokumente("select daten from challengeteilnahme where benutzer_id = ?", b.id);
        List<ObjectNode> challenges = new ArrayList<>();
        for (Challenge c : CHALLENGES) {
            ObjectNode o = json.valueToTree(c);
            Optional<ObjectNode> t = teilnahmen.stream().filter(x -> c.id().equals(x.path("challengeId").asString())).findFirst();
            if (t.isPresent()) o.set("teilnahme", t.get());
            else o.putNull("teilnahme");
            challenges.add(o);
        }
        m.put("challenges", challenges);
        return m;
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/ziele")
    public Map<String, Object> ziele(Anfragekontext k) {
        return ziele(k.angemeldet());
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/ziele")
    @Transactional
    public Map<String, Object> zielAnlegen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        JsonNode d = body == null ? json.createObjectNode() : body;
        JsonNode titel = d.path("titel");
        if (titel.isMissingNode() || titel.isNull() || (titel.isString() && titel.stringValue().isBlank())) throw new ApiFehler(400, "Pflichtfeld", "titel", "PFLICHTFELD");
        double zielwert = JsWerte.zahl(d.path("zielwert"));
        if (!(zielwert > 0)) throw new ApiFehler(400, "Bitte geben Sie einen Zielwert an.", "zielwert");
        String bis = JsWerte.wahr(d.path("bis")) ? JsWerte.text(d.path("bis")) : null;
        if (bis == null || !Datum.parse(bis).isAfter(zeit.heute())) throw new ApiFehler(400, "Das Zieldatum muss in der Zukunft liegen.", "bis");
        long offen = dokumente("select daten from gesundheitsziel where benutzer_id = ?", b.id).stream().filter(z -> !z.path("erreicht").asBoolean(false)).count();
        if (offen >= 5) throw new ApiFehler(409, "Sie können höchstens 5 offene Ziele verfolgen.");
        ObjectNode z = json.createObjectNode();
        z.put("id", Ids.neu("gz"));
        z.put("benutzerId", b.id);
        z.set("titel", titel);
        z.put("kategorie", JsWerte.wahr(d.path("kategorie")) ? JsWerte.text(d.path("kategorie")) : "SONSTIGES");
        z.put("zielwert", zielwert);
        z.put("einheit", JsWerte.wahr(d.path("einheit")) ? JsWerte.text(d.path("einheit")) : "");
        z.put("aktuell", 0);
        z.put("bis", bis);
        z.put("erreicht", false);
        jdbc.sql("insert into gesundheitsziel (id, benutzer_id, daten) values (?, ?, cast(? as jsonb))").params(z.path("id").asString(), b.id, json.writeValueAsString(z)).update();
        return ziele(b);
    }

    @NurRolle("VERSICHERTER")
    @PutMapping("/ziele/{id}")
    @Transactional
    public Map<String, Object> zielFortschritt(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        ObjectNode z = dokumente("select daten from gesundheitsziel where id = ? and benutzer_id = ?", id, b.id).stream().findFirst()
                .orElseThrow(() -> new ApiFehler(404, "Ziel nicht gefunden."));
        double wert = body == null ? Double.NaN : JsWerte.zahl(body.path("aktuell"));
        if (Double.isNaN(wert) || wert < 0) throw new ApiFehler(400, "Ungültiger Wert", "aktuell");
        z.put("aktuell", wert);
        z.put("erreicht", wert >= z.path("zielwert").asDouble());
        jdbc.sql("update gesundheitsziel set daten = cast(? as jsonb) where id = ?").params(json.writeValueAsString(z), id).update();
        return ziele(b);
    }

    private Map<String, Object> challenge(String id, JsonNode body, String methode, Benutzer b) {
        Challenge c = CHALLENGES.stream().filter(x -> x.id().equals(id)).findFirst().orElseThrow(() -> new ApiFehler(404, "Challenge nicht gefunden."));
        if (Datum.parse(c.bis()).isBefore(zeit.heute())) throw new ApiFehler(409, "Die Challenge ist beendet.");
        Optional<ObjectNode> t = dokumente("select daten from challengeteilnahme where benutzer_id = ? and challenge_id = ?", b.id, id).stream().findFirst();
        if (body != null && body.has("fortschritt")) {
            ObjectNode x = t.orElseThrow(() -> new ApiFehler(409, "Sie nehmen an dieser Challenge nicht teil."));
            x.put("fortschritt", Math.min(c.zielwert(), Math.max(0, JsWerte.zahl(body.path("fortschritt")))));
            jdbc.sql("update challengeteilnahme set daten = cast(? as jsonb) where benutzer_id = ? and challenge_id = ?").params(json.writeValueAsString(x), b.id, id).update();
        } else if ("DELETE".equals(methode)) {
            jdbc.sql("delete from challengeteilnahme where benutzer_id = ? and challenge_id = ?").params(b.id, id).update();
        } else {
            if (t.isPresent()) throw new ApiFehler(409, "Sie nehmen bereits teil.");
            ObjectNode n = json.createObjectNode().put("benutzerId", b.id).put("challengeId", id).put("seit", zeit.heute().toString()).put("fortschritt", 0);
            jdbc.sql("insert into challengeteilnahme (benutzer_id, challenge_id, daten) values (?, ?, cast(? as jsonb))").params(b.id, id, json.writeValueAsString(n)).update();
        }
        return ziele(b);
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/challenges/{id}")
    @Transactional
    public Map<String, Object> challengePost(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return challenge(id, body, "POST", k.angemeldet());
    }

    @NurRolle("VERSICHERTER")
    @PutMapping("/challenges/{id}")
    @Transactional
    public Map<String, Object> challengePut(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return challenge(id, body, "PUT", k.angemeldet());
    }

    @NurRolle("VERSICHERTER")
    @DeleteMapping("/challenges/{id}")
    @Transactional
    public Map<String, Object> challengeDelete(@PathVariable String id, Anfragekontext k) {
        return challenge(id, null, "DELETE", k.angemeldet());
    }
}
