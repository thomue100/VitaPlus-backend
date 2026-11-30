package de.vitaplus.kommunikation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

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
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.vorgaenge.VorgangRepository;
import de.vitaplus.vorgaenge.Vorgaenge;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.NurRolle;
import de.vitaplus.zugang.Zugang.StoerungBetroffen;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Postfach der Online-Geschäftsstelle: Ordner, Lesen, Verschieben, Löschen und Senden – wie {@code handler-postfach-dokumente.ts}. */
@RestController
@RequestMapping("/api/nachrichten")
public class NachrichtController {

    private static final List<String> ORDNER = List.of("EINGANG", "GESENDET", "ARCHIV", "PAPIERKORB");

    static final Map<String, String> AUTO_ANTWORT = Map.of(
            "ALLGEMEIN", "Wir beantworten Ihre Anfrage in der Regel innerhalb von 3 Werktagen.",
            "LEISTUNG", "Unsere Leistungsabteilung meldet sich innerhalb von 5 Werktagen bei Ihnen.",
            "BEITRAG", "Unsere Beitragsabteilung meldet sich innerhalb von 5 Werktagen bei Ihnen.",
            "MITGLIEDSCHAFT", "Wir beantworten Ihre Anfrage in der Regel innerhalb von 3 Werktagen.",
            "BONUS", "Unser Bonusteam meldet sich innerhalb von 3 Werktagen.",
            "BESCHWERDE", "Ihr Anliegen wurde an unser Beschwerdemanagement weitergeleitet. Sie erhalten innerhalb von 2 Werktagen eine persönliche Rückmeldung.");

    private final NachrichtRepository repo;
    private final Postfach postfach;
    private final VorgangRepository vorgaengeRepo;
    private final Vorgaenge vorgaenge;
    private final JsonMapper json;
    private final Zeit zeit;

    public NachrichtController(NachrichtRepository repo, Postfach postfach, VorgangRepository vorgaengeRepo, Vorgaenge vorgaenge, JsonMapper json, Zeit zeit) {
        this.repo = repo;
        this.postfach = postfach;
        this.vorgaengeRepo = vorgaengeRepo;
        this.vorgaenge = vorgaenge;
        this.json = json;
        this.zeit = zeit;
    }

    @NurRolle("VERSICHERTER")
    @GetMapping
    public List<ObjectNode> liste(@RequestParam(required = false) String ordner, @RequestParam(required = false) String suche,
                                  @RequestParam(required = false) String ungelesen, Anfragekontext k) {
        String o = ordner == null || ordner.isEmpty() ? "EINGANG" : ordner;
        String s = suche == null ? "" : suche.toLowerCase(Locale.ROOT);
        boolean nurUngelesen = "true".equals(ungelesen);
        return repo.vonBenutzer(k.angemeldet().id).stream()
                .filter(n -> o.equals(n.path("ordner").asString()))
                .filter(n -> s.isEmpty() || klein(n, "betreff").contains(s) || klein(n, "text").contains(s) || klein(n, "absender").contains(s))
                .filter(n -> !nurUngelesen || !n.path("gelesen").asBoolean())
                .map(n -> {
                    String text = n.path("text").asString();
                    return n.put("text", text.length() > 140 ? text.substring(0, 140) : text);
                })
                .toList();
    }

    private static String klein(JsonNode n, String feld) {
        return n.path(feld).asString("").toLowerCase(Locale.ROOT);
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/zaehler")
    public Map<String, Long> zaehler(Anfragekontext k) {
        List<ObjectNode> eigene = repo.vonBenutzer(k.angemeldet().id);
        Map<String, Long> m = new LinkedHashMap<>();
        m.put("ungelesen", eigene.stream().filter(n -> "EINGANG".equals(n.path("ordner").asString()) && !n.path("gelesen").asBoolean()).count());
        for (String o : ORDNER) m.put(o, eigene.stream().filter(n -> o.equals(n.path("ordner").asString())).count());
        return m;
    }

    @NurRolle("VERSICHERTER")
    @DeleteMapping("/papierkorb")
    @Transactional
    public Map<String, Long> papierkorbLeeren(Anfragekontext k) {
        long geloescht = 0;
        for (ObjectNode n : repo.vonBenutzer(k.angemeldet().id)) {
            if (!"PAPIERKORB".equals(n.path("ordner").asString())) continue;
            repo.loeschen(n.path("id").asString());
            geloescht++;
        }
        return Map.of("geloescht", geloescht);
    }

    private ObjectNode eigene(String id, Benutzer b) {
        return repo.eigene(id, b.id).orElseThrow(() -> new ApiFehler(404, "Nachricht nicht gefunden."));
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/{id}")
    @Transactional
    public ObjectNode nachricht(@PathVariable String id, Anfragekontext k) {
        ObjectNode n = eigene(id, k.angemeldet());
        n.put("gelesen", true);
        repo.speichern(n);
        ArrayNode verlauf = json.createArrayNode();
        String vorher = n.hasNonNull("antwortAufId") ? n.path("antwortAufId").asString() : null;
        List<String> gesehen = new ArrayList<>();
        while (vorher != null && !vorher.isEmpty() && !gesehen.contains(vorher)) {
            gesehen.add(vorher);
            ObjectNode v = repo.finden(vorher).orElse(null);
            if (v == null) break;
            verlauf.add(v);
            vorher = v.hasNonNull("antwortAufId") ? v.path("antwortAufId").asString() : null;
        }
        ObjectNode antwort = n.deepCopy();
        antwort.set("verlauf", verlauf);
        return antwort;
    }

    @NurRolle("VERSICHERTER")
    @PutMapping("/{id}")
    @Transactional
    public ObjectNode aendern(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        ObjectNode n = eigene(id, b);
        JsonNode d = body == null ? json.createObjectNode() : body;
        if (d.has("gelesen") && !d.get("gelesen").isNull()) n.put("gelesen", JsWerte.wahr(d.get("gelesen")));
        if (d.has("wichtig") && !d.get("wichtig").isNull()) n.put("wichtig", JsWerte.wahr(d.get("wichtig")));
        if (JsWerte.wahr(d.path("ordner"))) {
            String ordner = JsWerte.text(d.path("ordner"));
            if (!ORDNER.contains(ordner)) throw new ApiFehler(400, "Unbekannter Ordner");
            boolean eigeneGesendet = b.vollerName().equals(n.path("absender").asString());
            if ("EINGANG".equals(ordner) && eigeneGesendet) throw new ApiFehler(400, "Gesendete Nachrichten können nicht in den Posteingang verschoben werden.");
            if ("GESENDET".equals(ordner) && !eigeneGesendet) throw new ApiFehler(400, "Empfangene Nachrichten können nicht in „Gesendet“ verschoben werden.");
            n.put("ordner", ordner);
        }
        repo.speichern(n);
        return n;
    }

    @NurRolle("VERSICHERTER")
    @DeleteMapping("/{id}")
    @Transactional
    public Map<String, Boolean> loeschen(@PathVariable String id, Anfragekontext k) {
        ObjectNode n = eigene(id, k.angemeldet());
        if (!"PAPIERKORB".equals(n.path("ordner").asString())) {
            if (n.path("wichtig").asBoolean() && "BEITRAG".equals(n.path("kategorie").asString())) {
                throw new ApiFehler(409, "Beitragsbescheide müssen aufbewahrt werden und können nur archiviert werden.");
            }
            n.put("ordner", "PAPIERKORB");
            repo.speichern(n);
            return Map.of("verschoben", true);
        }
        repo.loeschen(id);
        return Map.of("geloescht", true);
    }

    @NurRolle("VERSICHERTER")
    @StoerungBetroffen
    @PostMapping
    @Transactional
    public ObjectNode senden(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        JsonNode d = body == null || !body.isObject() ? json.createObjectNode() : body;
        pflicht(d.path("betreff"), "betreff");
        pflicht(d.path("text"), "text");
        String betreff = JsWerte.text(d.path("betreff")), text = JsWerte.text(d.path("text"));
        if (betreff.strip().length() < 5 || betreff.length() > 100) throw new ApiFehler(400, "Der Betreff muss zwischen 5 und 100 Zeichen lang sein.", "betreff");
        if (text.strip().length() < 20) throw new ApiFehler(400, "Bitte beschreiben Sie Ihr Anliegen mit mindestens 20 Zeichen.", "text");
        if (text.length() > 2000) throw new ApiFehler(400, "Die Nachricht darf höchstens 2.000 Zeichen lang sein.", "text");
        String kategorie = JsWerte.wahr(d.path("kategorie")) ? JsWerte.text(d.path("kategorie")) : null;
        if (kategorie == null || !AUTO_ANTWORT.containsKey(kategorie)) throw new ApiFehler(400, "Bitte wählen Sie ein Thema.", "kategorie");
        ArrayNode anhaenge = vorgaenge.anhaengePruefen(d.path("anhaenge"), false, 3);
        String antwortAufId = JsWerte.wahr(d.path("antwortAufId")) ? JsWerte.text(d.path("antwortAufId")) : null;
        if (antwortAufId != null) {
            ObjectNode ursprung = repo.eigene(antwortAufId, b.id).orElseThrow(() -> new ApiFehler(404, "Die ursprüngliche Nachricht wurde nicht gefunden."));
            if ("SYSTEM".equals(ursprung.path("kategorie").asString())) throw new ApiFehler(422, "Auf Systemnachrichten kann nicht geantwortet werden.");
        }
        ObjectNode bezug = null;
        if (JsWerte.wahr(d.path("vorgangId"))) {
            bezug = vorgaengeRepo.eigener(JsWerte.text(d.path("vorgangId")), b.id)
                    .orElseThrow(() -> new ApiFehler(404, "Der Vorgang wurde nicht gefunden.", "vorgangId"));
        }
        String heute = zeit.heute().toString();
        long heuteGesendet = repo.vonBenutzer(b.id).stream()
                .filter(n -> "GESENDET".equals(n.path("ordner").asString()) && n.path("datum").asString().startsWith(heute)).count();
        if (heuteGesendet >= 10) {
            throw new ApiFehler(429, "Sie haben heute bereits 10 Nachrichten gesendet. Bitte versuchen Sie es morgen erneut oder rufen Sie uns an.");
        }
        ObjectNode n = json.createObjectNode();
        n.put("id", Ids.neu("n"));
        n.put("benutzerId", b.id);
        n.put("ordner", "GESENDET");
        n.put("betreff", betreff.strip());
        n.put("text", text.strip());
        n.put("absender", b.vollerName());
        n.put("empfaenger", "VitaPlus Kundenservice");
        n.put("datum", zeit.jetztIso());
        n.put("gelesen", true);
        n.put("kategorie", kategorie);
        n.set("anhaenge", anhaenge);
        if (antwortAufId != null) n.put("antwortAufId", antwortAufId);
        n.put("wichtig", "BESCHWERDE".equals(kategorie));
        if (bezug != null) n.put("vorgangId", bezug.path("id").asString());
        if (bezug != null) {
            ((ArrayNode) bezug.path("historie")).addObject().put("zeitpunkt", zeit.jetztIso()).put("status", bezug.path("status").asString())
                    .put("text", "Nachricht des Versicherten: " + n.path("betreff").asString()).put("von", b.vollerName());
            vorgaengeRepo.speichern(bezug);
        }
        repo.anlegen(n);
        Postfach.Optionen o = Postfach.Optionen.von("SYSTEM", "VitaPlus Kundenservice").alsAntwortAuf(n.path("id").asString());
        postfach.nachricht(b, "Eingangsbestätigung: " + n.path("betreff").asString(),
                anrede(b) + ",\n\nvielen Dank für Ihre Nachricht. " + AUTO_ANTWORT.get(kategorie) + "\n\nIhre VitaPlus",
                bezug != null ? o.zumVorgang(bezug.path("id").asString()) : o);
        return n;
    }

    private static void pflicht(JsonNode w, String feld) {
        if (w == null || w.isMissingNode() || w.isNull() || (w.isString() && w.stringValue().isBlank())) {
            throw new ApiFehler(400, "Pflichtfeld", feld, "PFLICHTFELD");
        }
    }

    /** Briefanrede wie {@code anrede()} der Simulation. */
    public static String anrede(Benutzer b) {
        String titel = b.profilText("titel");
        String t = titel != null && !titel.isEmpty() ? titel + " " : "";
        String anrede = b.profilText("anrede");
        if ("FRAU".equals(anrede)) return "Sehr geehrte Frau " + t + b.nachname;
        if ("HERR".equals(anrede)) return "Sehr geehrter Herr " + t + b.nachname;
        return "Guten Tag " + b.vorname + " " + b.nachname;
    }
}
