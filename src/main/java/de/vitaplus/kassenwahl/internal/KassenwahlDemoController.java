package de.vitaplus.kassenwahl.internal;

import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Mandant;
import de.vitaplus.gemeinsam.VitaPlusEigenschaften;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kassenwahl.Kassenwahlkontext;
import de.vitaplus.kassenwahl.Meldeverfahren;
import de.vitaplus.regelwerk.Kassenwahlfristen;
import de.vitaplus.zugang.Zugang.Oeffentlich;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Demo-Werkzeuge der simulierten anderen Krankenkasse: Kündigungsbestätigung bzw. Aufnahme bestätigen oder ablehnen,
 * dazu die Erhöhung des Zusatzbeitrags. Nur im eigenen Testbestand – im gemeinsamen träfen sie alle anderen mit.
 */
@RestController
@RequestMapping("/api/demo")
public class KassenwahlDemoController {

    private final Meldeverfahren meldeverfahren;
    private final Kassenwahlkontext kontext;
    private final VitaPlusEigenschaften eigenschaften;
    private final Zeit zeit;

    public KassenwahlDemoController(Meldeverfahren meldeverfahren, Kassenwahlkontext kontext, VitaPlusEigenschaften eigenschaften, Zeit zeit) {
        this.meldeverfahren = meldeverfahren;
        this.kontext = kontext;
        this.eigenschaften = eigenschaften;
        this.zeit = zeit;
    }

    /** Meldungen im Testbestand und der aktuelle Zusatzbeitrag (im gemeinsamen Bestand leer) */
    @Oeffentlich
    @GetMapping("/kassenwahl")
    public Map<String, Object> uebersicht() {
        demoPruefen();
        List<ObjectNode> meldungen = Mandant.istSandbox() ? Meldeverfahren.offeneZuerst(meldeverfahren.alle()) : List.of();
        return Map.of("meldungen", meldungen, "zusatzbeitrag", Kassenwahlfristen.zusatzbeitrag(kontext.verlauf(), zeit.heute()));
    }

    /** Die andere Krankenkasse antwortet auf eine Meldung: {@code {"antwort": "BESTAETIGEN" | "ABLEHNEN"}} */
    @Oeffentlich
    @PostMapping("/kassenwahl/{id}/antwort")
    public ObjectNode antwort(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        demoPruefen();
        nurImTestbestand("Die Antwort der anderen Krankenkasse");
        String antwort = body == null ? "" : body.path("antwort").asString("");
        if (!List.of("BESTAETIGEN", "ABLEHNEN").contains(antwort)) throw new ApiFehler(400, "Antwort ist BESTAETIGEN oder ABLEHNEN.", "antwort");
        return meldeverfahren.antwort(id, "BESTAETIGEN".equals(antwort));
    }

    /** Die VitaPlus erhöht ihren Zusatzbeitrag zum nächsten Monatsersten; Hinweisbriefe an alle Mitglieder */
    @Oeffentlich
    @PostMapping("/zusatzbeitrag")
    public ObjectNode zusatzbeitrag() {
        demoPruefen();
        nurImTestbestand("Die Erhöhung des Zusatzbeitrags");
        return meldeverfahren.zusatzbeitragErhoehen();
    }

    private void demoPruefen() {
        if (!eigenschaften.demo()) throw new ApiFehler(404, "Die angeforderte Ressource wurde nicht gefunden.");
    }

    private static void nurImTestbestand(String was) {
        if (!Mandant.istSandbox()) throw new ApiFehler(409, was + " lässt sich nur im eigenen Testbestand auslösen.", null, "KEIN_TESTBESTAND");
    }
}
