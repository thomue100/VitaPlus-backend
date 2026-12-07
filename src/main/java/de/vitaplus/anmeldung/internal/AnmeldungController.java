package de.vitaplus.anmeldung.internal;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.anmeldung.internal.AnmeldungService.Anmeldeergebnis;
import de.vitaplus.anmeldung.internal.PasswortService.Vergessenergebnis;
import de.vitaplus.anmeldung.internal.RegistrierungService.Registrierungsergebnis;
import de.vitaplus.gemeinsam.Eingabe;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.Begrenzt;
import de.vitaplus.zugang.Zugang.Oeffentlich;
import de.vitaplus.zugang.Zugang.ZweiFaktorEinrichtung;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Bereich „Anmeldung &amp; Registrierung“ des API-Vertrags. */
@RestController
@RequestMapping("/api")
public class AnmeldungController {

    private static final Map<String, Boolean> OK = Map.of("ok", true);

    private final AnmeldungService anmeldung;
    private final RegistrierungService registrierung;
    private final PasswortService passwort;

    public AnmeldungController(AnmeldungService anmeldung, RegistrierungService registrierung, PasswortService passwort) {
        this.anmeldung = anmeldung;
        this.registrierung = registrierung;
        this.passwort = passwort;
    }

    @Oeffentlich
    @Begrenzt(anzahl = 20)
    @PostMapping("/auth/login")
    public Anmeldeergebnis login(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return anmeldung.login(Eingabe.von(body), k.geraet());
    }

    @Oeffentlich
    @Begrenzt(anzahl = 20)
    @PostMapping("/auth/zwei-faktor")
    public Anmeldeergebnis zweiFaktor(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return anmeldung.zweiFaktor(Eingabe.von(body), k.geraet());
    }

    @Oeffentlich
    @Begrenzt(anzahl = 10)
    @PostMapping("/auth/extern")
    public Anmeldeergebnis extern(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return anmeldung.extern(Eingabe.von(body), k.geraet());
    }

    /** Gesperrten Zugang mit dem Code aus dem Brief entsperren */
    @Oeffentlich
    @Begrenzt(anzahl = 10)
    @PostMapping("/auth/entsperren")
    @org.springframework.transaction.annotation.Transactional
    public java.util.Map<String, Object> entsperren(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return anmeldung.entsperren(Eingabe.von(body), k.geraet());
    }

    /** Anmeldung mit dem Code des Identitätsanbieters (Online-Ausweis bzw. GesundheitsID) */
    @Oeffentlich
    @Begrenzt(anzahl = 10)
    @PostMapping("/auth/ausweis")
    @org.springframework.transaction.annotation.Transactional
    public Anmeldeergebnis ausweis(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return anmeldung.mitAusweis(Eingabe.von(body), k.geraet());
    }

    @Oeffentlich
    @PostMapping("/auth/logout")
    public Map<String, Boolean> logout(Anfragekontext k) {
        anmeldung.logout(k);
        return OK;
    }

    @ZweiFaktorEinrichtung
    @GetMapping("/auth/ich")
    public ObjectNode ich(Anfragekontext k) {
        return k.angemeldet().alsAntwort();
    }

    @Oeffentlich
    @Begrenzt(anzahl = 10)
    @PostMapping("/registrierung/pruefen")
    public Map<String, Object> registrierungPruefen(@RequestBody(required = false) JsonNode body) {
        return registrierung.pruefen(Eingabe.von(body));
    }

    @Oeffentlich
    @Begrenzt(anzahl = 5)
    @PostMapping("/registrierung")
    public Registrierungsergebnis registrieren(@RequestBody(required = false) JsonNode body) {
        return registrierung.registrieren(Eingabe.von(body));
    }

    @Oeffentlich
    @Begrenzt(anzahl = 10)
    @PostMapping("/registrierung/aktivieren")
    public Map<String, Boolean> aktivieren(@RequestBody(required = false) JsonNode body) {
        registrierung.aktivieren(Eingabe.von(body));
        return OK;
    }

    @Oeffentlich
    @Begrenzt(anzahl = 5)
    @PostMapping("/passwort/vergessen")
    public Vergessenergebnis passwortVergessen(@RequestBody(required = false) JsonNode body) {
        return passwort.vergessen(Eingabe.von(body));
    }

    @Oeffentlich
    @Begrenzt(anzahl = 30)
    @GetMapping("/passwort/token")
    public Map<String, Boolean> passwortTokenPruefen(@RequestParam(required = false) String token) {
        passwort.tokenPruefen(token);
        return Map.of("gueltig", true);
    }

    @Oeffentlich
    @Begrenzt(anzahl = 10)
    @PostMapping("/passwort/neu")
    public Map<String, Boolean> passwortZuruecksetzen(@RequestBody(required = false) JsonNode body) {
        passwort.zuruecksetzen(Eingabe.von(body));
        return OK;
    }
}
