package de.vitaplus.antraege.internal;

import java.util.ArrayList;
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

import de.vitaplus.formulare.Formularpruefung;
import de.vitaplus.formulare.Formularkatalog;
import de.vitaplus.formulare.Formularbeschreibung;
import de.vitaplus.antraege.internal.AntragService;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.familie.FamilieRepository;
import de.vitaplus.formulare.Formularbeschreibung.Auswahlkontext;
import de.vitaplus.formulare.Formularbeschreibung.VorgangOption;
import de.vitaplus.formulare.Formularpruefung.FeldFehler;
import de.vitaplus.formulare.Formularpruefung.Option;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.vorgaenge.VorgangRepository;
import de.vitaplus.vorgaenge.Vorgaenge;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.NurRolle;
import de.vitaplus.zugang.Zugang.Begrenzt;
import de.vitaplus.zugang.Zugang.Oeffentlich;
import de.vitaplus.zugang.Zugang.StoerungBetroffen;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Formular-Service und Anträge: Liste der Online-Formulare, JSON Schema samt UI Schema für JSON Forms, Vorabprüfung
 * einzelner Schritte sowie Einreichen (mit Konto und über die Website).
 */
@RestController
@RequestMapping("/api")
public class FormularController {

    private final Formularkatalog katalog;
    private final AntragService antraege;
    private final FamilieRepository familie;
    private final VorgangRepository vorgaenge;
    private final JsonMapper json;
    private final Zeit zeit;
    private final de.vitaplus.familie.Familienkontext familienkontext;

    public FormularController(Formularkatalog katalog, AntragService antraege, FamilieRepository familie, VorgangRepository vorgaenge, JsonMapper json,
                              Zeit zeit, de.vitaplus.familie.Familienkontext familienkontext) {
        this.familienkontext = familienkontext;
        this.katalog = katalog;
        this.antraege = antraege;
        this.familie = familie;
        this.vorgaenge = vorgaenge;
        this.json = json;
        this.zeit = zeit;
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/formulare")
    public List<Map<String, Object>> liste(Anfragekontext k) {
        String beschaeftigung = String.valueOf(k.angemeldet().profilText("beschaeftigung"));
        List<Map<String, Object>> l = new ArrayList<>();
        for (JsonNode f : katalog.alle()) {
            if (f.path("oeffentlich").asBoolean(false) && !"TODESFALL".equals(f.path("code").asString())) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", f.path("code").asString());
            m.put("titel", f.path("titel").asString());
            m.put("kurz", f.path("kurz").asString());
            m.put("kategorie", f.path("kategorie").asString());
            m.put("lebenslagen", f.path("lebenslagen"));
            m.put("suchbegriffe", f.path("suchbegriffe"));
            m.put("verfuegbar", !f.path("nurFuer").isArray() || Formularkatalog.enthaelt(f.path("nurFuer"), beschaeftigung));
            m.put("bearbeitungTage", f.path("bearbeitungTage").asInt());
            l.add(m);
        }
        return l;
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/formulare/{code}/definition")
    public ObjectNode definition(@PathVariable String code, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        JsonNode def = laden(code, false, b);
        ObjectNode o = new Formularbeschreibung(zeit.heute(), kontext(b)).beschreiben(def);
        antragsteller(b, def, o);
        return o;
    }

    @Oeffentlich
    @GetMapping("/oeffentlich/formulare/{code}/definition")
    public ObjectNode oeffentlicheDefinition(@PathVariable String code) {
        return new Formularbeschreibung(zeit.heute(), Auswahlkontext.leer()).beschreiben(laden(code, true, null));
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/formulare/{code}/pruefung")
    public Map<String, Object> pruefung(@PathVariable String code, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return schrittPruefen(code, body, false, k.angemeldet());
    }

    @Oeffentlich
    @Begrenzt(anzahl = 60)
    @PostMapping("/oeffentlich/formulare/{code}/pruefung")
    public Map<String, Object> oeffentlichePruefung(@PathVariable String code, @RequestBody(required = false) JsonNode body) {
        return schrittPruefen(code, body, true, null);
    }

    @NurRolle("VERSICHERTER")
    @StoerungBetroffen
    @PostMapping("/antraege")
    @Transactional
    public ObjectNode anlegen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return antraege.anlegen(k.angemeldet(), body);
    }

    @NurRolle("VERSICHERTER")
    @StoerungBetroffen
    @PutMapping("/antraege/{id}")
    @Transactional
    public ObjectNode entwurf(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return antraege.entwurfAktualisieren(k.angemeldet(), id, body);
    }

    @Oeffentlich
    @StoerungBetroffen
    @Begrenzt(anzahl = 5)
    @PostMapping("/oeffentlich/formulare/{code}")
    @Transactional
    public Map<String, Object> oeffentlichEinreichen(@PathVariable String code, @RequestBody(required = false) JsonNode body) {
        return antraege.oeffentlichEinreichen(code, body);
    }

    private JsonNode laden(String code, boolean oeffentlich, Benutzer b) {
        JsonNode def = katalog.formular(code).orElse(null);
        boolean istOeffentlich = def != null && def.path("oeffentlich").asBoolean(false);
        if (def == null || (oeffentlich ? !istOeffentlich : (istOeffentlich && !"TODESFALL".equals(code)))) {
            throw new ApiFehler(404, "Dieses Formular ist nicht verfügbar.");
        }
        if (!oeffentlich && def.path("nurFuer").isArray() && !Formularkatalog.enthaelt(def.path("nurFuer"), String.valueOf(b.profilText("beschaeftigung")))) {
            throw new ApiFehler(403, "Dieser Antrag steht für Ihre Versicherungsart nicht zur Verfügung.");
        }
        return def;
    }

    private Auswahlkontext kontext(Benutzer b) {
        List<Option> angehoerige = familie.aktive(b.id).stream()
                .map(f -> new Option(f.path("id").asString(), f.path("vorname").asString() + " " + f.path("nachname").asString())).toList();
        List<Option> personen = new ArrayList<>();
        personen.add(new Option("SELBST", b.vorname + " " + b.nachname + " (ich)"));
        personen.addAll(angehoerige);
        List<VorgangOption> eigene = vorgaenge.vonBenutzer(b.id).stream().filter(v -> !"ENTWURF".equals(v.path("status").asString()))
                .map(v -> new VorgangOption(v.path("id").asString(), v.path("vorgangsnummer").asString() + " – " + v.path("titel").asString(),
                        v.path("status").asString(), v.path("typ").asString(), Vorgaenge.widerspruchsfaehig(v)))
                .toList();
        return new Auswahlkontext(personen, angehoerige, eigene, familienkontext.formular(b));
    }

    /** Angaben aus dem Versichertenkonto, mit denen Formulare vorbelegt bzw. Anträge gekennzeichnet werden. */
    private void antragsteller(Benutzer b, JsonNode def, ObjectNode o) {
        List<String> felder = new ArrayList<>();
        for (JsonNode s : def.path("schritte")) for (JsonNode f : s.path("felder")) felder.add(f.path("name").asString());
        JsonNode adresse = b.profil.path("adresse");
        JsonNode bank = b.profil.path("bank");
        String mobil = b.profilText("mobil");
        Map<String, String> quelle = new LinkedHashMap<>();
        quelle.put("telefon", mobil != null && !mobil.isEmpty() ? mobil : b.profilText("telefon"));
        quelle.put("email", b.email);
        quelle.put("iban", wert(bank, "iban"));
        quelle.put("kontoinhaber", wert(bank, "kontoinhaber"));
        quelle.put("strasse", (text(adresse, "strasse") + " " + text(adresse, "hausnummer")).strip());
        quelle.put("plz", wert(adresse, "plz"));
        quelle.put("ort", wert(adresse, "ort"));
        ObjectNode vorbelegung = o.putObject("vorbelegung");
        quelle.forEach((name, wert) -> {
            if (wert != null && !wert.isEmpty() && felder.contains(name)) vorbelegung.put(name, wert);
        });
        ObjectNode a = o.putObject("antragsteller");
        String titel = b.profilText("titel");
        a.put("name", (titel != null && !titel.isEmpty() ? titel + " " : "") + b.vorname + " " + b.nachname);
        if (b.versichertennummer != null) a.put("versichertennummer", b.versichertennummer);
        a.put("anschrift", text(adresse, "strasse") + " " + text(adresse, "hausnummer") + ", " + text(adresse, "plz") + " " + text(adresse, "ort"));
        a.put("geburtsdatum", b.geburtsdatum.toString());
    }

    /** Wert oder {@code null}. */
    private static String wert(JsonNode o, String feld) {
        JsonNode n = o.path(feld);
        return n.isMissingNode() || n.isNull() ? null : n.asString();
    }

    /** Wie ein Template-String in JavaScript: fehlende Werte werden zu „undefined“. */
    private static String text(JsonNode o, String feld) {
        String w = wert(o, feld);
        return w == null ? "undefined" : w;
    }

    /**
     * Vorabprüfung eines Schritts: formale Prüfung aller Felder bis einschließlich des Schritts. Beim letzten Schritt
     * zusätzlich ein Probelauf der fachlichen Prüfung, damit Fehler vor dem Absenden auffallen.
     */
    private Map<String, Object> schrittPruefen(String code, JsonNode body, boolean oeffentlich, Benutzer b) {
        JsonNode def = laden(code, oeffentlich, b);
        JsonNode rohDaten = body == null ? null : body.get("daten");
        ObjectNode daten = rohDaten != null && rohDaten.isObject() ? (ObjectNode) rohDaten : json.createObjectNode();
        int letzter = def.path("schritte").size() - 1;
        JsonNode s = body == null ? null : body.get("schritt");
        double gewuenscht = s == null || s.isNull() ? letzter : JsWerte.zahl(s);
        int schritt = Double.isNaN(gewuenscht) ? letzter : (int) Math.min(gewuenscht, letzter);
        List<FeldFehler> fehler = new ArrayList<>();
        JsonNode kontext = b == null ? null : familienkontext.formular(b);
        for (int i = 0; i <= schritt; i++) fehler.addAll(Formularpruefung.pruefeFormular(def, daten, i, zeit.heute(), kontext));
        if (!fehler.isEmpty()) return antwort(false, fehler, List.of(), null);
        if (schritt < letzter) {
            // Fachliche Regeln, die sich nur auf bereits erfasste Angaben beziehen, schon jetzt melden
            if (oeffentlich && "MITGLIEDSANTRAG".equals(code)) {
                List<String> bisher = new ArrayList<>();
                for (int i = 0; i <= schritt; i++) for (JsonNode f : def.path("schritte").get(i).path("felder")) bisher.add(f.path("name").asString());
                try {
                    antraege.mitgliedsantragPruefen(daten);
                } catch (ApiFehler e) {
                    if (e.feld() != null && bisher.contains(e.feld())) return antwort(false, List.of(new FeldFehler(e.feld(), e.getMessage())), List.of(), null);
                }
            }
            return antwort(true, List.of(), List.of(), null);
        }
        List<String> dateiFelder = Formularkatalog.alleFelder(def).stream().filter(f -> "datei".equals(f.path("typ").asString()))
                .map(f -> f.path("name").asString()).toList();
        ArrayNode anhaenge = json.createArrayNode();
        ObjectNode ohneDateien = json.createObjectNode();
        daten.properties().forEach(e -> {
            if (dateiFelder.contains(e.getKey())) {
                // Zuordnung zum Dateifeld bleibt erhalten (mehrere Nachweisfelder je Formular)
                if (e.getValue().isArray()) for (JsonNode a : e.getValue()) if (a.isObject()) anhaenge.add(((ObjectNode) a.deepCopy()).put("feld", e.getKey()));
            } else {
                ohneDateien.set(e.getKey(), e.getValue());
            }
        });
        try {
            if (oeffentlich) {
                return antwort(true, List.of(), "MITGLIEDSANTRAG".equals(code) ? antraege.mitgliedsantragPruefen(ohneDateien) : List.of(), null);
            }
            AntragService.Ergebnis e = antraege.verarbeiten(b, code, ohneDateien, anhaenge, false, true);
            return antwort(true, List.of(), e.hinweise, e.betrag);
        } catch (ApiFehler e) {
            if (e.status() >= 500) throw e;
            if (e.details() instanceof List<?> details) return antwort(false, details, List.of(), null);
            return antwort(false, List.of(new FeldFehler(e.feld() == null ? "" : e.feld(), e.getMessage())), List.of(), null);
        }
    }

    private static Map<String, Object> antwort(boolean gueltig, List<?> fehler, List<String> hinweise, Double betrag) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("gueltig", gueltig);
        m.put("fehler", fehler);
        m.put("hinweise", hinweise);
        if (betrag != null) m.put("betrag", betrag);
        return m;
    }
}
