package de.vitaplus.einmal.internal;

import java.util.Map;

import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.einmal.Einmalformulare;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Eingabe;
import de.vitaplus.gemeinsam.VitaPlusEigenschaften;
import de.vitaplus.gemeinsam.Mandant;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.Begrenzt;
import de.vitaplus.zugang.Zugang.Oeffentlich;
import tools.jackson.databind.JsonNode;

/**
 * Fragebogen mit Brief-PIN beantworten – ohne Benutzerkonto. Der Zugang nach der Freischaltung kommt im Kopf
 * {@value #KOPF}, nicht als Anmeldung: Andere Endpunkte werten ihn nicht aus, er öffnet also nur diesen Fragebogen.
 */
@RestController
@RequestMapping("/api")
public class EinmalformularController {

    public static final String KOPF = "X-VP-Einmal";

    private final Einmalformulare einmal;
    private final BenutzerRepository benutzer;
    private final VitaPlusEigenschaften eigenschaften;
    private final de.vitaplus.gemeinsam.Zeit zeit;

    public EinmalformularController(Einmalformulare einmal, BenutzerRepository benutzer, VitaPlusEigenschaften eigenschaften, de.vitaplus.gemeinsam.Zeit zeit) {
        this.zeit = zeit;
        this.einmal = einmal;
        this.benutzer = benutzer;
        this.eigenschaften = eigenschaften;
    }

    /** Freischalten mit Versichertennummer und Einmal-PIN (Vorgangskennung aus dem Brief optional) */
    @Oeffentlich
    @Begrenzt(anzahl = 10)
    @PostMapping("/einmalformular/freischalten")
    @Transactional(noRollbackFor = ApiFehler.class)
    public Einmalformulare.Freischaltung freischalten(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Eingabe e = Eingabe.von(body);
        return einmal.freischalten(e.getrimmt("versichertennummer"), e.getrimmt("kennung"), e.getrimmt("pin"), k.geraet());
    }

    @Oeffentlich
    @Begrenzt(anzahl = 120)
    @GetMapping("/einmalformular")
    @Transactional(noRollbackFor = ApiFehler.class)
    public Map<String, Object> ansicht(@RequestHeader(value = KOPF, required = false) String token) {
        return einmal.ansicht(einmal.zugang(token));
    }

    @Oeffentlich
    @Begrenzt(anzahl = 120)
    @GetMapping("/einmalformular/definition")
    @Transactional(noRollbackFor = ApiFehler.class)
    public tools.jackson.databind.node.ObjectNode definition(@RequestHeader(value = KOPF, required = false) String token) {
        return einmal.beschreibung(einmal.zugang(token));
    }

    @Oeffentlich
    @Begrenzt(anzahl = 120)
    @PostMapping("/einmalformular/pruefung")
    @Transactional(noRollbackFor = ApiFehler.class)
    public Map<String, Object> pruefung(@RequestHeader(value = KOPF, required = false) String token, @RequestBody(required = false) JsonNode body) {
        return einmal.pruefung(einmal.zugang(token), body);
    }

    @Oeffentlich
    @Begrenzt(anzahl = 60)
    @PutMapping("/einmalformular/zwischenstand")
    @Transactional(noRollbackFor = ApiFehler.class)
    public Map<String, Boolean> zwischenspeichern(@RequestHeader(value = KOPF, required = false) String token, @RequestBody(required = false) JsonNode body) {
        einmal.zwischenspeichern(einmal.zugang(token), body == null ? null : body.path("daten"));
        return Map.of("ok", true);
    }

    @Oeffentlich
    @Begrenzt(anzahl = 20)
    @PostMapping("/einmalformular/absenden")
    @Transactional(noRollbackFor = ApiFehler.class)
    public Einmalformulare.Eingang absenden(@RequestHeader(value = KOPF, required = false) String token, @RequestBody(required = false) JsonNode body,
                                           Anfragekontext k) {
        return einmal.absenden(einmal.zugang(token), body == null ? null : body.path("daten"), "BRIEF", k.geraet());
    }

    /** Neuen Brief anfordern (PIN verloren, abgelaufen oder gesperrt) – Antwort immer gleich */
    @Oeffentlich
    @Begrenzt(anzahl = 5)
    @PostMapping("/einmalformular/neuer-brief")
    @Transactional
    public Map<String, Object> neuerBrief(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Eingabe e = Eingabe.von(body);
        einmal.neuerBriefAnfordern(e.getrimmt("versichertennummer"), e.getrimmt("geburtsdatum"), e.getrimmt("kennung"), k.geraet());
        return Map.of("ok", true, "hinweis", "Wenn Ihre Angaben zu einem offenen Fragebogen passen, schicken wir Ihnen einen neuen Brief mit neuer PIN. "
                + "Die bisherige PIN gilt dann nicht mehr.");
    }

    @Oeffentlich
    @PostMapping("/einmalformular/abmelden")
    @Transactional
    public Map<String, Boolean> abmelden(@RequestHeader(value = KOPF, required = false) String token) {
        einmal.abmelden(token);
        return Map.of("ok", true);
    }

    /** Demo: Fragebogen an eine Person anstoßen (nur im eigenen Testbestand) */
    @Oeffentlich
    @PostMapping("/demo/einmalformulare")
    @Transactional
    public Einmalformulare.Angestossen demoAnstossen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        if (!eigenschaften.demo()) throw new ApiFehler(404, "Die angeforderte Ressource wurde nicht gefunden.");
        if (!Mandant.istSandbox()) throw new ApiFehler(409, "Fragebögen lassen sich nur im eigenen Testbestand anstoßen.", null, "KEIN_TESTBESTAND");
        Eingabe e = Eingabe.von(body);
        Benutzer b = k.benutzer().filter(Benutzer::istVersicherter)
                .or(() -> benutzer.nachVersichertennummer(e.getrimmt("versichertennummer").toUpperCase(java.util.Locale.ROOT)))
                .orElseThrow(() -> new ApiFehler(404, "Versicherte Person nicht gefunden.", "versichertennummer"));
        String typ = e.getrimmt("typ");
        // Statusklärung nach Abmeldung bzw. Ende des Leistungsbezugs: Ende der bisherigen Versicherung ist gestern
        tools.jackson.databind.node.ObjectNode vorbelegung = "STATUSKLAERUNG".equals(typ)
                ? tools.jackson.databind.node.JsonNodeFactory.instance.objectNode().put("endeDatum", zeit.heute().minusDays(1).toString()) : null;
        return einmal.anstossen(b, typ, e.getrimmt("anlass"), "Demo", null, vorbelegung);
    }
}
