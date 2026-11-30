package de.vitaplus.gesundheit;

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

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.VitaPlusEigenschaften;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.NachrichtController;
import de.vitaplus.kommunikation.Postfach;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.NurRolle;
import de.vitaplus.zugang.Zugang.Oeffentlich;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Beratungstermine, Gesundheitskurse, Ziele & Challenges und Arztsuche – wie {@code handler-bonus-termine.ts}, {@code handler-versicherung.ts}, {@code handler-postfach-dokumente.ts}. */
@RestController
@RequestMapping("/api")
public class AngeboteController {

    static final List<String> FILIALEN = List.of("Berlin-Mitte, Friedrichstraße 112", "Hamburg-Altona, Große Bergstraße 45", "München-Schwabing, Leopoldstraße 78",
            "Köln-Innenstadt, Hohe Straße 21", "Frankfurt, Zeil 90", "Leipzig, Petersstraße 15");
    static final List<String> THEMEN = List.of("Mitgliedschaft & Versicherungsschutz", "Beiträge & Zahlungen", "Familienversicherung", "Krankengeld", "Zahnersatz",
            "Pflege", "Bonusprogramm", "Auslandsaufenthalt", "Sonstiges");
    static final int MAX_OFFENE_TERMINE = 3;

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
    private final ZoneId zone;

    public AngeboteController(JdbcClient jdbc, JsonMapper json, Zeit zeit, Kataloge kataloge, Postfach postfach, VitaPlusEigenschaften eigenschaften) {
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

    private List<Map<String, Object>> slotsFuer(String datum, String kanal, String filiale) {
        LocalDate d = Datum.parse(datum);
        boolean freitag = d.getDayOfWeek() == java.time.DayOfWeek.FRIDAY;
        int start = "VIDEO".equals(kanal) ? 9 * 60 : 8 * 60;
        int ende = freitag ? 14 * 60 : "VIDEO".equals(kanal) ? 16 * 60 : 18 * 60;
        List<ObjectNode> gebucht = dokumente("select daten from termin where daten ->> 'datum' = ? and daten ->> 'status' = 'GEBUCHT' and daten ->> 'kanal' = ?", datum, kanal)
                .stream().filter(t -> !"FILIALE".equals(kanal) || String.valueOf(filiale).equals(t.path("filiale").asString(null))).toList();
        List<Map<String, Object>> slots = new ArrayList<>();
        for (int m = start; m < ende; m += 30) {
            if (m >= 12 * 60 && m < 13 * 60 && "FILIALE".equals(kanal)) continue; // Mittagspause
            String uhrzeit = "%02d:%02d".formatted(m / 60, m % 60);
            int saat = (d.getDayOfMonth() * 31 + (d.getMonthValue() - 1) * 7 + m + (filiale != null ? filiale.length() : kanal.length())) % 10;
            boolean frei = saat > 3 && gebucht.stream().noneMatch(t -> uhrzeit.equals(t.path("uhrzeit").asString()));
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("uhrzeit", uhrzeit);
            s.put("frei", frei);
            slots.add(s);
        }
        return slots;
    }

    private void terminDatumPruefen(String datum) {
        LocalDate d = Datum.parse(datum.isEmpty() ? "0000-01-01" : datum);
        if (!d.isAfter(zeit.heute())) throw new ApiFehler(400, "Termine können frühestens für morgen gebucht werden.", "datum");
        if (d.isAfter(zeit.heute().plusDays(60))) throw new ApiFehler(400, "Termine können höchstens 60 Tage im Voraus gebucht werden.", "datum");
        if (Datum.istWochenende(d) || Datum.istFeiertag(d)) throw new ApiFehler(400, "An Wochenenden und Feiertagen sind keine Termine möglich.", "datum");
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/termine")
    public List<ObjectNode> termine(Anfragekontext k) {
        return dokumente("select daten from termin where benutzer_id = ?", k.angemeldet().id).stream()
                .sorted(Comparator.comparing((ObjectNode t) -> t.path("datum").asString() + t.path("uhrzeit").asString()).reversed()).toList();
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/termine/tage")
    public List<String> tage() {
        List<String> l = new ArrayList<>();
        for (int i = 1; i <= 60; i++) {
            LocalDate d = zeit.heute().plusDays(i);
            if (!Datum.istWochenende(d) && !Datum.istFeiertag(d)) l.add(d.toString());
        }
        return l;
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/termine/slots")
    public List<Map<String, Object>> slots(@RequestParam(required = false) String datum, @RequestParam(required = false) String kanal,
                                           @RequestParam(required = false) String filiale) {
        String k = kanal == null || kanal.isEmpty() ? "TELEFON" : kanal;
        String dt = datum == null ? "" : datum;
        terminDatumPruefen(dt);
        if ("FILIALE".equals(k) && (filiale == null || filiale.isEmpty())) throw new ApiFehler(400, "Bitte wählen Sie eine Filiale.", "filiale");
        return slotsFuer(dt, k, filiale == null || filiale.isEmpty() ? null : filiale);
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/termine")
    @Transactional
    public ObjectNode terminBuchen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        JsonNode d = body == null ? json.createObjectNode() : body;
        String thema = d.path("thema").asString(""), kanal = d.path("kanal").asString(""), filiale = d.path("filiale").asString(null);
        if (!THEMEN.contains(thema)) throw new ApiFehler(400, "Bitte wählen Sie ein Thema.", "thema");
        if (!List.of("FILIALE", "TELEFON", "VIDEO").contains(kanal)) throw new ApiFehler(400, "Bitte wählen Sie, wie die Beratung stattfinden soll.", "kanal");
        if ("FILIALE".equals(kanal) && !FILIALEN.contains(String.valueOf(filiale))) throw new ApiFehler(400, "Bitte wählen Sie eine Filiale.", "filiale");
        String telefon = JsWerte.wahr(d.path("telefon")) ? JsWerte.text(d.path("telefon")) : null;
        if ("TELEFON".equals(kanal) && telefon == null) throw new ApiFehler(400, "Bitte geben Sie an, unter welcher Nummer wir Sie erreichen.", "telefon");
        String anmerkung = JsWerte.wahr(d.path("anmerkung")) ? JsWerte.text(d.path("anmerkung")) : null;
        if (anmerkung != null && anmerkung.length() > 500) throw new ApiFehler(400, "Die Anmerkung darf höchstens 500 Zeichen lang sein.", "anmerkung");
        for (String f : List.of("datum", "uhrzeit")) {
            JsonNode n = d.path(f);
            if (n.isMissingNode() || n.isNull() || (n.isString() && n.stringValue().isBlank())) throw new ApiFehler(400, "Pflichtfeld", f, "PFLICHTFELD");
        }
        String datum = JsWerte.text(d.path("datum")), uhrzeit = JsWerte.text(d.path("uhrzeit"));
        terminDatumPruefen(datum);
        List<ObjectNode> offen = dokumente("select daten from termin where benutzer_id = ? and daten ->> 'status' = 'GEBUCHT'", b.id);
        if (offen.size() >= MAX_OFFENE_TERMINE) throw new ApiFehler(409, "Sie können höchstens " + MAX_OFFENE_TERMINE + " offene Termine gleichzeitig haben.");
        if (offen.stream().anyMatch(t -> datum.equals(t.path("datum").asString()))) throw new ApiFehler(409, "Sie haben an diesem Tag bereits einen Termin.", "datum");
        if (offen.stream().anyMatch(t -> thema.equals(t.path("thema").asString()) && !"Sonstiges".equals(thema))) {
            throw new ApiFehler(409, "Zu diesem Thema ist bereits ein Termin gebucht.", "thema");
        }
        Optional<Map<String, Object>> slot = slotsFuer(datum, kanal, filiale).stream()
                .filter(s -> uhrzeit.equals(s.get("uhrzeit"))).findFirst();
        if (slot.isEmpty() || !Boolean.TRUE.equals(slot.get().get("frei"))) {
            throw new ApiFehler(409, "Dieser Termin wurde inzwischen vergeben. Bitte wählen Sie einen anderen.", "uhrzeit");
        }
        ObjectNode t = json.createObjectNode();
        t.put("id", Ids.neu("t"));
        t.put("benutzerId", b.id);
        t.put("thema", thema);
        t.put("kanal", kanal);
        if ("FILIALE".equals(kanal)) t.put("filiale", filiale);
        t.put("datum", datum);
        t.put("uhrzeit", uhrzeit);
        if ("TELEFON".equals(kanal)) t.put("telefon", telefon);
        if (anmerkung != null) t.put("anmerkung", anmerkung);
        t.put("status", "GEBUCHT");
        t.put("gebuchtAm", zeit.jetztIso());
        jdbc.sql("insert into termin (id, benutzer_id, daten) values (?, ?, cast(? as jsonb))").params(t.path("id").asString(), b.id, json.writeValueAsString(t)).update();
        String wie = "FILIALE".equals(kanal) ? "in unserer Filiale " + filiale : "TELEFON".equals(kanal) ? "telefonisch unter " + telefon
                : "per Video (den Link erhalten Sie am Vortag)";
        postfach.nachricht(b, "Terminbestätigung " + Datum.format(datum) + " " + uhrzeit + " Uhr", NachrichtController.anrede(b)
                        + ",\n\nvielen Dank für Ihre Terminbuchung zum Thema „" + thema + "“. Wir beraten Sie am " + Datum.format(datum) + " um " + uhrzeit + " Uhr " + wie
                        + ".\n\nIhre VitaPlus",
                Postfach.Optionen.von("ALLGEMEIN", null));
        return t;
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
        postfach.nachricht(b, "Kursbuchung: " + kurs.path("titel").asString(), NachrichtController.anrede(b) + ",\n\nSie sind für „" + kurs.path("titel").asString() + "“ ("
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

    // ------------------------------------------------------------------ Arztsuche

    private List<String> favoriten(String benutzerId) {
        return jdbc.sql("select arzt_id from arztfavorit where benutzer_id = ? order by position").param(benutzerId).query(String.class).list();
    }

    @Oeffentlich
    @GetMapping("/aerzte")
    public Map<String, Object> aerzte(@RequestParam Map<String, String> q, Anfragekontext k) {
        String fach = q.get("fachrichtung"), sprache = q.get("sprache");
        String ort = q.getOrDefault("ort", "").strip().toLowerCase(Locale.ROOT), name = q.getOrDefault("name", "").strip().toLowerCase(Locale.ROOT);
        double s = JsWerte.zahl(q.getOrDefault("seite", ""));
        int seite = (int) Math.max(1, Double.isNaN(s) || s == 0 ? 1 : s);
        List<ObjectNode> l = kataloge.aerzte().stream()
                .filter(x -> fach == null || fach.isEmpty() || fach.equals(x.path("fachrichtung").asString()))
                .filter(x -> ort.isEmpty() || x.path("plz").asString().startsWith(ort) || x.path("ort").asString().toLowerCase(Locale.ROOT).contains(ort))
                .filter(x -> name.isEmpty() || (x.path("vorname").asString() + " " + x.path("nachname").asString()).toLowerCase(Locale.ROOT).contains(name)
                        || x.path("nachname").asString().toLowerCase(Locale.ROOT).startsWith(name))
                .filter(x -> !"true".equals(q.get("barrierefrei")) || x.path("barrierefrei").asBoolean(false))
                .filter(x -> !"true".equals(q.get("onlineTermin")) || x.path("onlineTermin").asBoolean(false))
                .filter(x -> !"true".equals(q.get("neuePatienten")) || x.path("neuePatienten").asBoolean(false))
                .filter(x -> sprache == null || sprache.isEmpty() || enthaelt(x.path("sprachen"), sprache))
                .sorted("PLZ".equals(q.getOrDefault("sortierung", "NAME"))
                        ? Comparator.comparing((ObjectNode x) -> x.path("plz").asString()).thenComparing(x -> x.path("nachname").asString())
                        : Comparator.comparing((ObjectNode x) -> x.path("nachname").asString(), java.text.Collator.getInstance(Locale.GERMAN)))
                .toList();
        List<String> fav = k.benutzer().map(b -> favoriten(b.id)).orElse(List.of());
        int proSeite = 10;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("treffer", l.size());
        m.put("seite", seite);
        m.put("seiten", Math.max(1, (int) Math.ceil(l.size() / (double) proSeite)));
        m.put("ergebnisse", l.stream().skip((long) (seite - 1) * proSeite).limit(proSeite).map(x -> {
            ObjectNode o = x.deepCopy();
            o.put("favorit", fav.contains(x.path("id").asString()));
            return o;
        }).toList());
        return m;
    }

    private static boolean enthaelt(JsonNode liste, String wert) {
        for (JsonNode n : liste) if (wert.equals(n.asString())) return true;
        return false;
    }

    @GetMapping("/aerzte/favoriten")
    public List<ObjectNode> favoriten(Anfragekontext k) {
        List<String> ids = favoriten(k.angemeldet().id);
        return kataloge.aerzte().stream().filter(x -> ids.contains(x.path("id").asString())).map(x -> {
            ObjectNode o = x.deepCopy();
            o.put("favorit", true);
            return o;
        }).toList();
    }

    @PostMapping("/aerzte/{id}/favorit")
    @Transactional
    public Map<String, Boolean> favoritSetzen(@PathVariable String id, Anfragekontext k) {
        String b = k.angemeldet().id;
        if (kataloge.aerzte().stream().noneMatch(x -> id.equals(x.path("id").asString()))) throw new ApiFehler(404, "Arzt nicht gefunden.");
        List<String> l = favoriten(b);
        if (l.size() >= 10) throw new ApiFehler(409, "Sie können höchstens 10 Favoriten speichern.");
        if (!l.contains(id)) jdbc.sql("insert into arztfavorit (benutzer_id, arzt_id, position) values (?, ?, ?)").params(b, id, l.size()).update();
        return Map.of("ok", true);
    }

    @DeleteMapping("/aerzte/{id}/favorit")
    @Transactional
    public Map<String, Boolean> favoritEntfernen(@PathVariable String id, Anfragekontext k) {
        if (kataloge.aerzte().stream().noneMatch(x -> id.equals(x.path("id").asString()))) throw new ApiFehler(404, "Arzt nicht gefunden.");
        jdbc.sql("delete from arztfavorit where benutzer_id = ? and arzt_id = ?").params(k.angemeldet().id, id).update();
        return Map.of("ok", true);
    }
}
