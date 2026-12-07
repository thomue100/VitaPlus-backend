package de.vitaplus.einmal.internal;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.einmal.Einmalformulare;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.NurRolle;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Dieselben Fragebögen im Online-Konto („Für Sie zu erledigen“). Es ist dasselbe Einmalformular wie beim Brief-Weg:
 * Zwischenstände gelten auf beiden Wegen, und wer auf einem Weg absendet, für den ist der andere erledigt (PIN ungültig).
 */
@RestController
@RequestMapping("/api/einmalformulare")
public class EinmalformularKontoController {

    private final Einmalformulare einmal;

    public EinmalformularKontoController(Einmalformulare einmal) {
        this.einmal = einmal;
    }

    private Einmalformulare.Eintrag eigenes(Benutzer b, String kennung) {
        einmal.nachholen(b.id);
        return einmal.nachKennung(kennung == null ? "" : kennung.toUpperCase(java.util.Locale.ROOT))
                .filter(e -> e.benutzerId().equals(b.id) && Einmalformulare.OFFEN.contains(e.status()))
                .orElseThrow(() -> new ApiFehler(404, "Dieser Fragebogen ist nicht (mehr) offen."));
    }

    /** Offene Fragebögen der angemeldeten Person */
    @NurRolle("VERSICHERTER")
    @GetMapping
    @Transactional
    public List<Map<String, Object>> offene(Anfragekontext k) {
        Benutzer b = k.angemeldet();
        einmal.nachholen(b.id);
        return einmal.vonBenutzer(b.id).stream().filter(e -> Einmalformulare.OFFEN.contains(e.status())).map(e -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("kennung", e.kennung());
            m.put("typ", e.typ());
            m.put("titel", einmal.definition(e.typ()).path("titel").asString());
            m.put("anlass", e.anlass());
            m.put("frist", e.gueltigBis().toString());
            m.put("status", e.status());
            return m;
        }).toList();
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/{kennung}")
    @Transactional
    public Map<String, Object> ansicht(@PathVariable String kennung, Anfragekontext k) {
        return einmal.ansicht(eigenes(k.angemeldet(), kennung));
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/{kennung}/definition")
    @Transactional
    public ObjectNode definition(@PathVariable String kennung, Anfragekontext k) {
        return einmal.beschreibung(eigenes(k.angemeldet(), kennung));
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/{kennung}/pruefung")
    @Transactional
    public Map<String, Object> pruefung(@PathVariable String kennung, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return einmal.pruefung(eigenes(k.angemeldet(), kennung), body);
    }

    @NurRolle("VERSICHERTER")
    @PutMapping("/{kennung}/zwischenstand")
    @Transactional
    public Map<String, Boolean> zwischenspeichern(@PathVariable String kennung, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        einmal.zwischenspeichern(eigenes(k.angemeldet(), kennung), body == null ? null : body.path("daten"));
        return Map.of("ok", true);
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/{kennung}/absenden")
    @Transactional
    public Einmalformulare.Eingang absenden(@PathVariable String kennung, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return einmal.absenden(eigenes(k.angemeldet(), kennung), body == null ? null : body.path("daten"), "KONTO", k.geraet());
    }
}
