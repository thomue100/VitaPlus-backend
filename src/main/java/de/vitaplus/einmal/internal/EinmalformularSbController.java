package de.vitaplus.einmal.internal;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.einmal.Einmalformulare;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.formulare.Formularkatalog;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Eingabe;
import de.vitaplus.gemeinsam.Kalender;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.NurRolle;
import tools.jackson.databind.JsonNode;

/** Sachbearbeitung: Fragebögen anstoßen, Übersicht mit Fristenampel, PIN sperren oder widerrufen, neuen Brief erzeugen. */
@RestController
@RequestMapping("/api/sb/einmalformulare")
public class EinmalformularSbController {

    /** Ampel GELB, wenn bis zur Frist höchstens so viele Arbeitstage bleiben */
    static final int GELB_ARBEITSTAGE = 3;

    private final Einmalformulare einmal;
    private final BenutzerRepository benutzer;
    private final Formularkatalog katalog;
    private final Zeit zeit;

    public EinmalformularSbController(Einmalformulare einmal, BenutzerRepository benutzer, Formularkatalog katalog, Zeit zeit) {
        this.einmal = einmal;
        this.benutzer = benutzer;
        this.katalog = katalog;
        this.zeit = zeit;
    }

    private String ampel(Einmalformulare.Eintrag e, Benutzer b) {
        if (!Einmalformulare.OFFEN.contains(e.status())) return null;
        LocalDate heute = zeit.heute();
        if (heute.isAfter(e.gueltigBis())) return "ROT";
        String land = b == null ? null : Kalender.bundesland(b);
        int tage = 0;
        for (LocalDate d = heute.plusDays(1); !d.isAfter(e.gueltigBis()) && tage <= GELB_ARBEITSTAGE; d = d.plusDays(1)) {
            if (Kalender.istArbeitstag(d, land)) tage++;
        }
        return tage <= GELB_ARBEITSTAGE ? "GELB" : "GRUEN";
    }

    @NurRolle("SACHBEARBEITER")
    @GetMapping
    @Transactional
    public Map<String, Object> liste(@RequestParam(required = false) String status, @RequestParam(required = false) String typ,
                                     @RequestParam(required = false) String q) {
        einmal.nachholenAlle();
        String suche = q == null ? "" : q.trim().toLowerCase(java.util.Locale.ROOT);
        List<Map<String, Object>> l = new ArrayList<>();
        for (Einmalformulare.Eintrag e : einmal.alle()) {
            if (status != null && !status.isBlank() && !("OFFEN".equals(status) ? Einmalformulare.OFFEN.contains(e.status()) : status.equals(e.status()))) continue;
            if (typ != null && !typ.isBlank() && !typ.equals(e.typ())) continue;
            Benutzer b = benutzer.nachId(e.benutzerId()).orElse(null);
            String name = b == null ? "" : b.vollerName();
            String vnr = b == null ? "" : b.versichertennummer;
            if (!suche.isEmpty() && !(name.toLowerCase(java.util.Locale.ROOT).contains(suche) || String.valueOf(vnr).toLowerCase(java.util.Locale.ROOT).contains(suche)
                    || e.kennung().toLowerCase(java.util.Locale.ROOT).contains(suche))) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", e.id());
            m.put("kennung", e.kennung());
            m.put("typ", e.typ());
            m.put("titel", einmal.definition(e.typ()).path("kurz").asString());
            m.put("name", name);
            m.put("versichertennummer", vnr);
            m.put("onlineKonto", b != null && "AKTIV".equals(b.konto));
            m.put("anlass", e.anlass());
            m.put("status", e.status());
            m.put("versendet", e.versendet().toString());
            m.put("frist", e.gueltigBis().toString());
            m.put("erinnert", e.erinnert() == null ? null : e.erinnert().toString());
            m.put("fehlversuche", e.fehlversuche());
            m.put("weg", e.weg());
            m.put("vorgangId", e.vorgangId());
            m.put("von", e.von());
            m.put("ampel", ampel(e, b));
            l.add(m);
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("eintraege", l);
        r.put("typen", katalog.alleEinmalformulare().stream().map(d -> Map.of("code", d.path("code").asString(), "titel", d.path("titel").asString())).toList());
        return r;
    }

    @NurRolle("SACHBEARBEITER")
    @PostMapping
    @Transactional
    public Einmalformulare.Angestossen anstossen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Eingabe e = Eingabe.von(body);
        String vnr = e.getrimmt("versichertennummer").toUpperCase(java.util.Locale.ROOT);
        if (vnr.isEmpty()) throw new ApiFehler(400, "Bitte geben Sie die Versichertennummer an.", "versichertennummer");
        Benutzer b = benutzer.nachVersichertennummer(vnr).filter(Benutzer::istVersicherter)
                .orElseThrow(() -> new ApiFehler(404, "Zu dieser Versichertennummer gibt es keine versicherte Person.", "versichertennummer"));
        String typ = e.getrimmt("typ");
        if (typ.isEmpty()) throw new ApiFehler(400, "Bitte wählen Sie einen Fragebogen.", "typ");
        String anlass = e.getrimmt("anlass");
        if (anlass.length() < 5) throw new ApiFehler(400, "Bitte geben Sie den Anlass an (wird im Brief genannt).", "anlass");
        return einmal.anstossen(b, typ, anlass, k.angemeldet().vollerName());
    }

    private Einmalformulare.Eintrag eintrag(String id) {
        return einmal.nachId(id).orElseThrow(() -> new ApiFehler(404, "Fragebogen nicht gefunden."));
    }

    /** PIN sperren (Missbrauchsverdacht) oder Fragebogen widerrufen (versehentlich angestoßen, erledigt) */
    @NurRolle("SACHBEARBEITER")
    @PostMapping("/{id}/sperren")
    @Transactional
    public Map<String, Boolean> sperren(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        String art = body == null ? "GESPERRT" : body.path("art").asString("GESPERRT");
        if (!"GESPERRT".equals(art) && !"WIDERRUFEN".equals(art)) throw new ApiFehler(400, "Unbekannte Aktion.", "art");
        einmal.sperren(eintrag(id), art, k.angemeldet().vollerName());
        return Map.of("ok", true);
    }

    /** Neuen Brief mit neuer PIN erzeugen (offen oder gesperrt) */
    @NurRolle("SACHBEARBEITER")
    @PostMapping("/{id}/neuer-brief")
    @Transactional
    public Map<String, Object> neuerBrief(@PathVariable String id, Anfragekontext k) {
        Einmalformulare.Eintrag e = eintrag(id);
        if (!Einmalformulare.OFFEN.contains(e.status()) && !"GESPERRT".equals(e.status())) {
            throw new ApiFehler(409, "Für einen abgesendeten, abgelaufenen oder widerrufenen Fragebogen gibt es keinen neuen Brief. Stoßen Sie ihn neu an.");
        }
        LocalDate gueltig = einmal.neuePin(e, false, null);
        return Map.of("ok", true, "gueltigBis", gueltig.toString());
    }
}
