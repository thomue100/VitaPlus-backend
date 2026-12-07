package de.vitaplus.betrieb.internal;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.betrieb.internal.Assistent;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.Begrenzt;
import de.vitaplus.zugang.Zugang.Oeffentlich;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Service-Chat: digitaler Assistent und Live-Chat. Angemeldete Personen müssen der automatisierten Auswertung zustimmen. */
@RestController
@RequestMapping("/api/chat")
public class ChatController {

    private final Assistent assistent;
    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;

    private final de.vitaplus.konto.Einwilligungen einwilligungen;

    public ChatController(Assistent assistent, JdbcClient jdbc, JsonMapper json, Zeit zeit, de.vitaplus.konto.Einwilligungen einwilligungen) {
        this.einwilligungen = einwilligungen;
        this.assistent = assistent;
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
    }

    @Oeffentlich
    @Begrenzt(anzahl = 30)
    @PostMapping
    @Transactional
    public ObjectNode chat(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        JsonNode d = body == null ? json.createObjectNode() : body;
        String text = JsWerte.wahr(d.path("text")) ? JsWerte.text(d.path("text")).strip() : "";
        if (text.isEmpty()) throw new ApiFehler(400, "Bitte geben Sie eine Frage ein.", "text");
        if (text.length() > 500) throw new ApiFehler(400, "Ihre Nachricht ist zu lang.", "text");
        Benutzer b = k.benutzer().orElse(null);
        if (b != null) {
            boolean erteilt = einwilligungen.erteilt(b.id, "DIGITALER_ASSISTENT");
            if (!erteilt && !JsWerte.wahr(d.path("einwilligung"))) {
                throw new ApiFehler(428, "Für die Nutzung des digitalen Assistenten benötigen wir Ihre Einwilligung.", null, "EINWILLIGUNG_FEHLT");
            }
            if (!erteilt) einwilligungen.setzen(b.id, "DIGITALER_ASSISTENT", true, "Chat");
        }
        if (JsWerte.wahr(d.path("live"))) return assistent.liveOffen(b) ? assistent.liveAntwort(text, b) : assistent.liveGeschlossen(b);
        return assistent.antworten(text, d.get("kontext"), b);
    }

    @Oeffentlich
    @GetMapping("/begruessung")
    public ObjectNode begruessung(Anfragekontext k) {
        return assistent.begruessung(k.benutzer().orElse(null));
    }
}
