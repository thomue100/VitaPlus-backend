package de.vitaplus.vertrieb.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.transaction.annotation.Transactional;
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
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.vertrieb.Leadregeln;
import de.vitaplus.vertrieb.Vertriebsgebiete;
import de.vitaplus.vertrieb.Vertriebstrichter;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.Begrenzt;
import de.vitaplus.zugang.Zugang.NurRolle;
import de.vitaplus.zugang.Zugang.Oeffentlich;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** VitaSale: Schnittstelle des Vertriebs. Nur für die Vertriebsrollen; alle anderen erhalten 403. */
@RestController
public class VertriebController {

    private final Vertriebstrichter trichter;
    private final JsonMapper json;
    private final Zeit zeit;

    public VertriebController(Vertriebstrichter trichter, JsonMapper json, Zeit zeit) {
        this.trichter = trichter;
        this.json = json;
        this.zeit = zeit;
    }

    private JsonNode rumpf(JsonNode body) {
        return body == null || !body.isObject() ? json.createObjectNode() : body;
    }

    /** Kataloge, Mitarbeitende des Vertriebs und die eigene Rolle mit Gebieten. */
    @NurRolle({Benutzer.VERTRIEB, Benutzer.AUSSENDIENST, Benutzer.VERTRIEBSLEITUNG})
    @GetMapping("/api/vertrieb/kataloge")
    public Map<String, Object> kataloge(Anfragekontext k) {
        Benutzer b = k.angemeldet();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("quellen", Leadregeln.QUELLEN);
        m.put("kanaele", Leadregeln.KANAELE);
        m.put("status", Leadregeln.STATUS);
        m.put("verlustgruende", Leadregeln.VERLUSTGRUENDE);
        m.put("automatischeVerlustgruende", Leadregeln.AUTOMATISCHE_VERLUSTGRUENDE);
        m.put("einwilligung", Leadregeln.EINWILLIGUNG);
        m.put("rechtsgrundlagen", Leadregeln.RECHTSGRUNDLAGEN);
        m.put("kontaktarten", Leadregeln.KONTAKTARTEN);
        Map<String, String> gebiete = new LinkedHashMap<>();
        for (String g : Vertriebsgebiete.ALLE) gebiete.put(g, Vertriebsgebiete.NAMEN.get(g));
        m.put("gebiete", gebiete);
        List<ObjectNode> personen = new ArrayList<>();
        for (Benutzer p : trichter.vertriebsmitarbeitende()) {
            ObjectNode o = json.createObjectNode().put("id", p.id).put("name", p.vorname + " " + p.nachname).put("rolle", p.rolle);
            o.set("gebiete", p.profil.path("gebiete").isArray() ? p.profil.path("gebiete") : json.createArrayNode());
            personen.add(o);
        }
        m.put("mitarbeitende", personen);
        ObjectNode ich = json.createObjectNode().put("id", b.id).put("rolle", b.rolle).put("name", b.vorname + " " + b.nachname);
        ich.set("gebiete", b.profil.path("gebiete").isArray() ? b.profil.path("gebiete") : json.createArrayNode());
        m.put("ich", ich);
        m.put("heute", zeit.heute().toString());
        return m;
    }

    /**
     * Sichtbare Leads mit Filtern: Status, Quelle, Zuständige (Kennung oder „ohne“), Gebiet, Zeitraum der Anlage, Einwilligung und
     * Suche (Name, Nummer, E-Mail, Telefon, Ort).
     */
    @NurRolle({Benutzer.VERTRIEB, Benutzer.AUSSENDIENST, Benutzer.VERTRIEBSLEITUNG})
    @GetMapping("/api/vertrieb/leads")
    public List<ObjectNode> leads(@RequestParam(required = false) String status, @RequestParam(required = false) String quelle,
                                  @RequestParam(required = false) String zustaendig, @RequestParam(required = false) String gebiet,
                                  @RequestParam(required = false) String von, @RequestParam(required = false) String bis,
                                  @RequestParam(required = false) String einwilligung, @RequestParam(required = false) String suche, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        String s = suche == null ? "" : suche.strip().toLowerCase(Locale.ROOT);
        return trichter.sichtbareLeads(b).stream()
                .filter(l -> leer(status) || List.of(status.split(",")).contains(l.path("status").asString()))
                .filter(l -> leer(quelle) || quelle.equals(l.path("quelle").asString()))
                .filter(l -> leer(zustaendig) || ("ohne".equals(zustaendig) ? l.path("zustaendigId").asString("").isEmpty() : zustaendig.equals(l.path("zustaendigId").asString(""))))
                .filter(l -> leer(gebiet) || gebiet.equals(l.path("gebiet").asString("")))
                .filter(l -> leer(von) || l.path("erstelltAm").asString("").substring(0, 10).compareTo(von) >= 0)
                .filter(l -> leer(bis) || l.path("erstelltAm").asString("").substring(0, 10).compareTo(bis) <= 0)
                .filter(l -> leer(einwilligung) || einwilligung.equals(l.path("einwilligung").asString("")))
                .filter(l -> s.isEmpty() || treffer(l, s))
                .map(trichter::anzeige).toList();
    }

    private static boolean leer(String s) {
        return s == null || s.isBlank();
    }

    private static boolean treffer(JsonNode l, String s) {
        for (String f : List.of("vorname", "nachname", "nummer", "email", "telefon", "ort", "plz", "vorgangsnummer")) {
            if (l.path(f).asString("").toLowerCase(Locale.ROOT).contains(s)) return true;
        }
        return (l.path("vorname").asString("") + " " + l.path("nachname").asString("")).toLowerCase(Locale.ROOT).contains(s);
    }

    @NurRolle({Benutzer.VERTRIEB, Benutzer.AUSSENDIENST, Benutzer.VERTRIEBSLEITUNG})
    @GetMapping("/api/vertrieb/leads/{id}")
    public ObjectNode lead(@PathVariable String id, Anfragekontext k) {
        ObjectNode l = trichter.sichtbarerLead(id, k.angemeldet());
        ObjectNode o = trichter.anzeige(l);
        trichter.historie(id).forEach(o.putArray("historie")::add);
        return o;
    }

    @NurRolle({Benutzer.VERTRIEB, Benutzer.AUSSENDIENST, Benutzer.VERTRIEBSLEITUNG})
    @PostMapping("/api/vertrieb/leads")
    @Transactional(noRollbackFor = ApiFehler.class)
    public ObjectNode anlegen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return trichter.anzeige(trichter.anlegen(rumpf(body), k.angemeldet()));
    }

    @NurRolle({Benutzer.VERTRIEB, Benutzer.AUSSENDIENST, Benutzer.VERTRIEBSLEITUNG})
    @PutMapping("/api/vertrieb/leads/{id}")
    @Transactional(noRollbackFor = ApiFehler.class)
    public ObjectNode aendern(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return trichter.anzeige(trichter.aendern(id, rumpf(body), k.angemeldet()));
    }

    @NurRolle({Benutzer.VERTRIEB, Benutzer.AUSSENDIENST, Benutzer.VERTRIEBSLEITUNG})
    @PostMapping("/api/vertrieb/leads/{id}/status")
    @Transactional(noRollbackFor = ApiFehler.class)
    public ObjectNode status(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return trichter.anzeige(trichter.statusSetzen(id, rumpf(body), k.angemeldet()));
    }

    @NurRolle({Benutzer.VERTRIEB, Benutzer.AUSSENDIENST, Benutzer.VERTRIEBSLEITUNG})
    @PostMapping("/api/vertrieb/leads/{id}/kontakte")
    @Transactional(noRollbackFor = ApiFehler.class)
    public ObjectNode kontakt(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return trichter.anzeige(trichter.kontaktErfassen(id, rumpf(body), k.angemeldet()));
    }

    @NurRolle({Benutzer.VERTRIEB, Benutzer.AUSSENDIENST, Benutzer.VERTRIEBSLEITUNG})
    @PostMapping("/api/vertrieb/leads/{id}/notizen")
    @Transactional(noRollbackFor = ApiFehler.class)
    public ObjectNode notiz(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return trichter.anzeige(trichter.notizHinzufuegen(id, rumpf(body), k.angemeldet()));
    }

    @NurRolle({Benutzer.VERTRIEB, Benutzer.AUSSENDIENST, Benutzer.VERTRIEBSLEITUNG})
    @PutMapping("/api/vertrieb/leads/{id}/wiedervorlage")
    @Transactional(noRollbackFor = ApiFehler.class)
    public ObjectNode wiedervorlage(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return trichter.anzeige(trichter.wiedervorlageSetzen(id, rumpf(body), k.angemeldet()));
    }

    /** Antrag verknüpfen ({@code vorgangsnummer}) oder die Person zum Antrag einladen ({@code einladen: true}). */
    @NurRolle({Benutzer.VERTRIEB, Benutzer.AUSSENDIENST, Benutzer.VERTRIEBSLEITUNG})
    @PostMapping("/api/vertrieb/leads/{id}/antrag")
    @Transactional(noRollbackFor = ApiFehler.class)
    public ObjectNode antrag(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        JsonNode d = rumpf(body);
        Benutzer b = k.angemeldet();
        return trichter.anzeige(d.path("einladen").asBoolean(false) ? trichter.einladen(id, b) : trichter.antragVerknuepfen(id, d, b));
    }

    @NurRolle({Benutzer.VERTRIEB, Benutzer.AUSSENDIENST, Benutzer.VERTRIEBSLEITUNG})
    @GetMapping("/api/vertrieb/cockpit")
    public Map<String, Object> cockpit(Anfragekontext k) {
        return trichter.cockpit(k.angemeldet());
    }

    /** Öffentlich: Vorbelegung des Mitgliedsantrags aus einer Einladung des Vertriebs. */
    @Oeffentlich
    @Begrenzt(anzahl = 20)
    @GetMapping("/api/oeffentlich/einladung/{token}")
    public ObjectNode einladung(@PathVariable String token) {
        return trichter.einladung(token);
    }
}
