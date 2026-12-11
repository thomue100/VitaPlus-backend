package de.vitaplus.familie.internal;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.familie.Familienantrag;
import de.vitaplus.familie.Familienkontext;
import de.vitaplus.regelwerk.Grenzwerte;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.NurRolle;
import de.vitaplus.zugang.Zugang.Oeffentlich;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Grenzwerte und Vorprüfung der Familienversicherung. */
@RestController
@RequestMapping("/api")
public class FamilienversicherungController {

    private final Familienkontext familienkontext;
    private final JsonMapper json;
    private final Zeit zeit;

    public FamilienversicherungController(Familienkontext familienkontext, JsonMapper json, Zeit zeit) {
        this.familienkontext = familienkontext;
        this.json = json;
        this.zeit = zeit;
    }

    @Oeffentlich
    @GetMapping("/grenzwerte")
    public ObjectNode grenzwerte() {
        ObjectNode o = json.createObjectNode();
        ArrayNode jahre = o.putArray("jahre");
        for (Grenzwerte.Jahreswerte w : Grenzwerte.tabelle()) {
            ObjectNode j = jahre.addObject().put("jahr", w.jahr()).put("gesamteinkommen", w.gesamteinkommen()).put("minijob", w.minijob())
                    .put("jahresarbeitsentgeltgrenze", w.jahresarbeitsentgeltgrenze()).put("jahresarbeitsentgeltgrenzeMonat", w.jahresarbeitsentgeltgrenzeMonat())
                    .put("beitragsbemessungsgrenze", w.beitragsbemessungsgrenze());
            Grenzwerte.Kinderkrankengeld kkg = w.kinderkrankengeld();
            j.putObject("kinderkrankengeld").put("tageJeKind", kkg.tageJeKind()).put("tageJeKindAlleinerziehend", kkg.tageJeKindAlleinerziehend())
                    .put("tageGesamt", kkg.tageGesamt()).put("tageGesamtAlleinerziehend", kkg.tageGesamtAlleinerziehend())
                    .put("hoechstbetragTag", w.kinderkrankengeldHoechstbetragTag());
            j.put("endgueltig", w.endgueltig());
        }
        o.put("aktuellesJahr", Grenzwerte.fuer(zeit.heute()).jahr());
        o.put("fortgeschrieben", Grenzwerte.fortgeschrieben(zeit.heute()));
        return o;
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/familie/vorpruefung")
    public Map<String, Object> vorpruefung(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        JsonNode person = body == null || !body.isObject() ? json.createObjectNode() : body;
        // Ganzer Antrag ({"personen": [...]}): Ergebnis je Person wie beim Absenden, auch für Doppelungen und Partner im Antrag
        if (person.path("personen").isArray()) {
            Familienantrag.Pruefung p = Familienantrag.pruefen(person, familienkontext.regeln(b, null), familienkontext.laufend(b, null));
            ArrayNode personen = json.createArrayNode();
            for (Familienantrag.PersonErgebnis pe : p.personen()) {
                ObjectNode o = personen.addObject().put("index", pe.index()).put("vorname", pe.vorname()).put("nachname", pe.nachname());
                o.set("ergebnis", pe.ergebnis().alsJson(json));
            }
            return Map.of("personen", personen);
        }
        // Eine Person: dieselbe Prüfung wie beim Absenden des Antrags: Regeln, Abgleich mit gespeicherten Angehörigen, Einkommen des Mitglieds
        ObjectNode antrag = json.createObjectNode();
        antrag.putArray("personen").add(person);
        if (person.has("mitgliedEinkommen")) antrag.set("mitgliedEinkommen", person.path("mitgliedEinkommen"));
        Familienantrag.Pruefung p = Familienantrag.pruefen(antrag, familienkontext.regeln(b, null), familienkontext.laufend(b, null));
        return Map.of("ergebnis", p.personen().get(0).ergebnis().alsJson(json));
    }
}
