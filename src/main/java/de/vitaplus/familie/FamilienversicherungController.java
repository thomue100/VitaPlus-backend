package de.vitaplus.familie;

import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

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

    private final FamilieRepository familie;
    private final JsonMapper json;
    private final Zeit zeit;

    public FamilienversicherungController(FamilieRepository familie, JsonMapper json, Zeit zeit) {
        this.familie = familie;
        this.json = json;
        this.zeit = zeit;
    }

    @Oeffentlich
    @GetMapping("/grenzwerte")
    public ObjectNode grenzwerte() {
        ObjectNode o = json.createObjectNode();
        ArrayNode jahre = o.putArray("jahre");
        for (Grenzwerte.Jahreswerte w : Grenzwerte.tabelle()) {
            jahre.addObject().put("jahr", w.jahr()).put("gesamteinkommen", w.gesamteinkommen()).put("minijob", w.minijob())
                    .put("jahresarbeitsentgeltgrenze", w.jahresarbeitsentgeltgrenze()).put("jahresarbeitsentgeltgrenzeMonat", w.jahresarbeitsentgeltgrenzeMonat())
                    .put("endgueltig", w.endgueltig());
        }
        o.put("aktuellesJahr", Grenzwerte.fuer(zeit.heute()).jahr());
        o.put("fortgeschrieben", Grenzwerte.fortgeschrieben(zeit.heute()));
        return o;
    }

    /** Rahmen der Prüfung aus Konto und gespeicherten Angehörigen. */
    public Familienregeln.Kontext kontext(Benutzer b, String ohneId) {
        List<ObjectNode> laufend = familie.alle(b.id).stream()
                .filter(f -> !List.of("ABGELEHNT", "BEENDET").contains(f.path("status").asString()))
                .filter(f -> ohneId == null || !ohneId.equals(f.path("id").asString())).toList();
        boolean partner = laufend.stream().anyMatch(f -> Familienregeln.PARTNER.contains(f.path("beziehung").asString()));
        return new Familienregeln.Kontext(zeit.heute(), b.profil.path("bruttoMonat").asDouble(0),
                "FAMILIENVERSICHERT".equals(b.profilText("versicherungsart")), partner);
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/familie/vorpruefung")
    public Map<String, Object> vorpruefung(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        JsonNode person = body == null ? json.createObjectNode() : body;
        return Map.of("ergebnis", Familienregeln.pruefen(person, kontext(b, null)).alsJson(json));
    }
}
