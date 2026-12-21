package de.vitaplus.anmeldung.internal;

import java.util.List;
import java.util.Map;

import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.anmeldung.internal.AnmeldungService;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.kommunikation.Benachrichtigungen;
import de.vitaplus.kommunikation.Protokoll;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.Begrenzt;
import de.vitaplus.zugang.Zugang.Oeffentlich;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;

/** Passkeys verwalten (angemeldet) und mit Passkey anmelden (öffentlich). */
@RestController
@RequestMapping("/api")
public class PasskeyController {

    private final Passkeys passkeys;
    private final AnmeldungService anmeldung;
    private final Protokoll protokoll;
    private final Benachrichtigungen benachrichtigungen;

    public PasskeyController(Passkeys passkeys, AnmeldungService anmeldung, Protokoll protokoll, Benachrichtigungen benachrichtigungen) {
        this.passkeys = passkeys;
        this.anmeldung = anmeldung;
        this.protokoll = protokoll;
        this.benachrichtigungen = benachrichtigungen;
    }

    private static JsonNode koerper(JsonNode body) {
        return body == null ? JsonNodeFactory.instance.objectNode() : body;
    }

    @PostMapping("/konto/passkeys/optionen")
    @Transactional
    public Map<String, Object> registrierungsoptionen(Anfragekontext k) {
        return passkeys.registrierungsoptionen(k.angemeldet());
    }

    @PostMapping("/konto/passkeys")
    @Transactional
    public Passkeys.Registrierung registrieren(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        JsonNode d = koerper(body);
        Passkeys.Registrierung r = passkeys.registrieren(b, d.path("credential"), d.path("name").asString(""));
        protokoll.eintragen(b.id, b.id, "PASSKEY_HINZUGEFUEGT", "Passkey „" + r.name() + "“ hinzugefügt", k.geraet(), Protokoll.Stufe.WARNUNG);
        benachrichtigungen.benachrichtigen(b, "SICHERHEIT", "Neuer Passkey", "Der Passkey „" + r.name() + "“ wurde hinzugefügt. Waren Sie das nicht? Entfernen Sie ihn sofort.",
                "/einstellungen/sicherheit");
        return r;
    }

    @GetMapping("/konto/passkeys")
    public List<Map<String, Object>> liste(Anfragekontext k) {
        return passkeys.liste(k.angemeldet());
    }

    @DeleteMapping("/konto/passkeys/{id}")
    @Transactional
    public Map<String, Boolean> entfernen(@PathVariable String id, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        passkeys.entfernen(b, id);
        protokoll.eintragen(b.id, b.id, "PASSKEY_ENTFERNT", "Passkey entfernt", k.geraet(), Protokoll.Stufe.INFO);
        return Map.of("ok", true);
    }

    @Oeffentlich
    @Begrenzt(anzahl = 20)
    @PostMapping("/auth/passkey/optionen")
    @Transactional
    public Map<String, Object> anmeldeoptionen() {
        return passkeys.anmeldeoptionen();
    }

    @Oeffentlich
    @Begrenzt(anzahl = 10)
    @PostMapping("/auth/passkey")
    @Transactional
    public AnmeldungService.Anmeldeergebnis anmelden(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        JsonNode d = koerper(body);
        String benutzerId = passkeys.anmelden(d.path("credential"));
        return anmeldung.mitPasskey(benutzerId, d.path("einstieg").asString(null), k.geraet());
    }
}
