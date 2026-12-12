package de.vitaplus.vorgaenge.internal;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.vorgaenge.VorgangRepository;
import de.vitaplus.vorgaenge.VorgangZurueckgezogen;
import de.vitaplus.vorgaenge.Vorgaenge;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Eingabe;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.NurRolle;
import de.vitaplus.zugang.Zugang.StoerungBetroffen;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Bereich „Meine Vorgänge“: Übersicht, Details, Zurückziehen, Nachreichen und Archivieren. */
@RestController
@RequestMapping("/api/vorgaenge")
public class VorgangController {

    private final VorgangRepository repo;
    private final Vorgaenge vorgaenge;
    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;
    private final org.springframework.context.ApplicationEventPublisher ereignisse;
    private final de.vitaplus.benutzer.BenutzerRepository benutzer;

    public VorgangController(VorgangRepository repo, Vorgaenge vorgaenge, JdbcClient jdbc, JsonMapper json, Zeit zeit,
                             org.springframework.context.ApplicationEventPublisher ereignisse, de.vitaplus.benutzer.BenutzerRepository benutzer) {
        this.benutzer = benutzer;
        this.ereignisse = ereignisse;
        this.repo = repo;
        this.vorgaenge = vorgaenge;
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
    }

    @NurRolle("VERSICHERTER")
    @GetMapping
    public List<ObjectNode> liste(@RequestParam(required = false) String typ, @RequestParam(required = false) String status,
                                  @RequestParam(required = false) String jahr, Anfragekontext k) {
        return repo.vonBenutzer(k.angemeldet().id).stream()
                .filter(v -> blank(typ) || typ.equals(v.path("typ").asString()))
                .filter(v -> blank(status) || switch (status) {
                    case "OFFEN" -> Vorgaenge.offen(v) || "ENTWURF".equals(v.path("status").asString());
                    case "ABGESCHLOSSEN" -> !Vorgaenge.offen(v) && !"ENTWURF".equals(v.path("status").asString());
                    default -> status.equals(v.path("status").asString());
                })
                .filter(v -> blank(jahr) || v.path("erstelltAm").asString().startsWith(jahr))
                .toList();
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/uebersicht")
    public Map<String, Object> uebersicht(Anfragekontext k) {
        List<ObjectNode> eigene = repo.vonBenutzer(k.angemeldet().id);
        String jahr = String.valueOf(zeit.heute().getYear());
        List<ObjectNode> rueckfragen = eigene.stream().filter(v -> "RUECKFRAGE".equals(v.path("status").asString())).toList();
        ArrayNode offeneRueckfragen = json.createArrayNode();
        for (ObjectNode v : rueckfragen) {
            ObjectNode r = offeneRueckfragen.addObject();
            r.put("id", v.path("id").asString());
            r.put("vorgangsnummer", v.path("vorgangsnummer").asString());
            r.put("titel", v.path("titel").asString());
            if (v.hasNonNull("rueckfrageFrist")) r.put("frist", v.path("rueckfrageFrist").asString());
        }
        double erstattet = eigene.stream().filter(v -> "KOSTENERSTATTUNG".equals(v.path("typ").asString()) && v.path("erstelltAm").asString().startsWith(jahr))
                .mapToDouble(v -> v.path("betragErstattet").asDouble(0)).sum();
        return Map.of(
                "offen", eigene.stream().filter(Vorgaenge::offen).count(),
                "rueckfragen", rueckfragen.size(),
                "offeneRueckfragen", offeneRueckfragen,
                "entwuerfe", eigene.stream().filter(v -> "ENTWURF".equals(v.path("status").asString())).count(),
                "erstattetImJahr", erstattet,
                "letzte", eigene.stream().filter(v -> !"ENTWURF".equals(v.path("status").asString()))
                        .sorted(Comparator.comparing((ObjectNode v) -> v.path("geaendertAm").asString()).reversed()).limit(5).toList());
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/{id}")
    public ObjectNode detail(@PathVariable String id, Anfragekontext k) {
        return vorgaenge.eigener(id, k.angemeldet());
    }

    @NurRolle("VERSICHERTER")
    @DeleteMapping("/{id}")
    @Transactional
    public Map<String, Boolean> loeschen(@PathVariable String id, Anfragekontext k) {
        ObjectNode v = vorgaenge.eigener(id, k.angemeldet());
        if (!"ENTWURF".equals(v.path("status").asString())) {
            throw new ApiFehler(409, "Eingereichte Vorgänge können nicht gelöscht, sondern nur zurückgezogen werden.");
        }
        repo.loeschen(id);
        return Map.of("ok", true);
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/{id}/stornieren")
    @Transactional
    public ObjectNode stornieren(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        ObjectNode v = vorgaenge.eigener(id, b);
        String status = v.path("status").asString();
        if (!"EINGEREICHT".equals(status) && !"RUECKFRAGE".equals(status)) {
            throw new ApiFehler(409, "Der Vorgang befindet sich bereits in Bearbeitung und kann online nicht mehr zurückgezogen werden.");
        }
        if ("ARBEITSUNFAEHIGKEIT".equals(v.path("typ").asString())) {
            throw new ApiFehler(409, "Krankmeldungen können nicht zurückgezogen werden. Bitte wenden Sie sich an den Kundenservice.");
        }
        Eingabe e = Eingabe.von(body);
        String grund = e.text("grund");
        vorgaenge.statusSetzen(v, "STORNIERT", grund != null && !grund.isEmpty() ? "Zurückgezogen: " + grund : "Vom Versicherten zurückgezogen", b.vollerName());
        repo.speichern(v);
        // Vorgemerktes (z. B. beantragte Angehörige im Modul familie) räumen die Bereiche selbst auf
        ereignisse.publishEvent(new VorgangZurueckgezogen(id, v.path("typ").asString(), b.id));
        return v;
    }

    @NurRolle("VERSICHERTER")
    @StoerungBetroffen
    @PostMapping("/{id}/nachreichen")
    @Transactional
    public ObjectNode nachreichen(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        ObjectNode v = vorgaenge.eigener(id, b);
        Eingabe e = Eingabe.von(body);
        String text = e.text("text");
        JsonNode roh = body == null ? null : body.get("anhaenge");
        boolean mitDateien = roh != null && roh.isArray() && !roh.isEmpty();
        // Kündigung ohne neue gesetzliche Mitgliedschaft: Nachweis der anderweitigen Absicherung bis zur Frist auch ohne Rückfrage
        String nachweisBis = v.path("daten").path("nachweisBis").asString("");
        boolean kuendigungsnachweis = "KUENDIGUNG".equals(v.path("typ").asString()) && !nachweisBis.isEmpty() && mitDateien
                && !de.vitaplus.gemeinsam.JsWerte.wahr(v.path("daten").path("unwirksam"))
                && !List.of("ABGELEHNT", "STORNIERT", "ENTWURF").contains(v.path("status").asString())
                && !de.vitaplus.gemeinsam.Datum.parse(nachweisBis).isBefore(zeit.heute());
        if (!"RUECKFRAGE".equals(v.path("status").asString()) && !kuendigungsnachweis) {
            throw new ApiFehler(409, "Zu diesem Vorgang besteht keine offene Rückfrage.");
        }
        if (!mitDateien && !(text != null && text.trim().length() >= 10)) {
            throw new ApiFehler(400, "Bitte laden Sie ein Dokument hoch oder beantworten Sie die Rückfrage (mindestens 10 Zeichen).");
        }
        ArrayNode neu = vorgaenge.anhaengePruefen(roh, false, 5);
        ArrayNode alle = (ArrayNode) v.path("anhaenge");
        if (alle.size() + neu.size() > 10) throw new ApiFehler(400, "Zu einem Vorgang können höchstens 10 Dateien gespeichert werden.");
        alle.addAll(neu);
        ObjectNode daten = (ObjectNode) v.path("daten");
        if (text != null) daten.put("antwortRueckfrage", text);
        else daten.remove("antwortRueckfrage");
        if (kuendigungsnachweis && !"RUECKFRAGE".equals(v.path("status").asString())) {
            // Bearbeitungsstand bleibt; ist die Kündigung schon bestätigt, endet die Mitgliedschaft jetzt zum Kündigungstermin
            if ("GENEHMIGT".equals(v.path("status").asString()) && daten.path("nachweisOffen").asBoolean(false)) {
                b.profil.set("mitgliedBis", daten.path("endeZum"));
                benutzer.speichern(b);
            }
            daten.remove("nachweisOffen");
            vorgaenge.statusSetzen(v, v.path("status").asString(), "Nachweis der anderweitigen Absicherung eingereicht", b.vollerName());
            repo.speichern(v);
            return v;
        }
        v.remove("rueckfrageFrist");
        vorgaenge.statusSetzen(v, "IN_BEARBEITUNG",
                "Unterlagen nachgereicht" + (text != null && !text.isEmpty() ? ": " + text.substring(0, Math.min(80, text.length())) : ""), b.vollerName());
        v.remove("rueckfrage");
        repo.speichern(v);
        return v;
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/{id}/archivieren")
    @Transactional
    public ObjectNode archivieren(@PathVariable String id, Anfragekontext k) {
        ObjectNode v = vorgaenge.eigener(id, k.angemeldet());
        if (Vorgaenge.offen(v) || "ENTWURF".equals(v.path("status").asString())) {
            throw new ApiFehler(409, "Nur abgeschlossene Vorgänge können archiviert werden.");
        }
        v.put("archiviert", !v.path("archiviert").asBoolean(false));
        repo.speichern(v);
        return v;
    }

    private static boolean blank(String s) {
        return s == null || s.isEmpty();
    }
}
