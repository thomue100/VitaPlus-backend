package de.vitaplus.betrieb.internal;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.betrieb.internal.Betriebsdaten;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.formulare.Formularkatalog;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.gesundheit.Kataloge;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Systemzustand;
import de.vitaplus.zugang.Zugang.Begrenzt;
import de.vitaplus.zugang.Zugang.Oeffentlich;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Öffentliche Inhalte und Service: FAQ, Meldungen, Glossar, Leistungen A–Z, Suche, Leistungsfinder, Kontakt, Feedback, Analyse, Fehlermeldungen. */
@RestController
@RequestMapping("/api")
public class InhalteController {

    private record Seite(String titel, String route, List<String> begriffe) {
    }

    private static final List<Seite> SEITEN = List.of(
            new Seite("Fragebogen mit Brief-PIN beantworten", "/fragebogen", List.of("fragebogen", "brief-pin", "einmal-pin", "pin aus dem brief", "unfallfragebogen",
                    "bestandsprüfung", "einkommensanfrage")),
            new Seite("Persönliche Daten", "/profil", List.of("adresse", "umzug", "telefon", "e-mail", "bank", "iban", "name", "steuer")),
            new Seite("Gesundheitskarte", "/gesundheitskarte", List.of("karte", "egk", "verloren", "foto", "pin", "ersatzbescheinigung")),
            new Seite("Postfach", "/postfach", List.of("nachricht", "post", "brief", "bescheid")),
            new Seite("Meine Vorgänge", "/vorgaenge", List.of("status", "antrag", "bearbeitung", "nachreichen")),
            new Seite("Dokumente & Bescheinigungen", "/dokumente", List.of("bescheinigung", "mitgliedsbescheinigung", "download", "pdf")),
            new Seite("Beiträge", "/beitraege", List.of("beitrag", "zusatzbeitrag", "zahlung", "mahnung", "sepa", "lastschrift")),
            new Seite("Beitragsrechner", "/rechner/beitrag", List.of("rechner", "beitrag berechnen")),
            new Seite("Termine & Rückruf", "/termine", List.of("termin", "beratung", "rückruf", "filiale", "video")),
            new Seite("Arztsuche", "/arztsuche", List.of("arzt", "praxis", "zahnarzt", "facharzt")),
            new Seite("Datenschutz-Center", "/datenschutz-center", List.of("datenschutz", "einwilligung", "auskunft", "dsgvo")),
            new Seite("Vollmachten", "/vollmachten", List.of("vollmacht", "vertretung", "betreuung", "angehörige")),
            new Seite("Einstellungen", "/einstellungen", List.of("passwort", "sicherheit", "zwei-faktor", "schrift", "sprache", "benachrichtigung")),
            new Seite("Kontakt", "/kontakt", List.of("kontakt", "telefon", "hotline", "chat", "beschwerde")));

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;
    private final Kataloge kataloge;
    private final Formularkatalog formulare;
    private final BenutzerRepository benutzer;
    private final Systemzustand system;
    private final Betriebsdaten betrieb;

    private final de.vitaplus.vorgaenge.VorgangRepository vorgaenge;
    private final de.vitaplus.kommunikation.NachrichtRepository nachrichten;

    public InhalteController(JdbcClient jdbc, JsonMapper json, Zeit zeit, Kataloge kataloge, Formularkatalog formulare, BenutzerRepository benutzer,
                             Systemzustand system, Betriebsdaten betrieb, de.vitaplus.vorgaenge.VorgangRepository vorgaenge,
                             de.vitaplus.kommunikation.NachrichtRepository nachrichten) {
        this.vorgaenge = vorgaenge;
        this.nachrichten = nachrichten;
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
        this.kataloge = kataloge;
        this.formulare = formulare;
        this.benutzer = benutzer;
        this.system = system;
        this.betrieb = betrieb;
    }

    List<ObjectNode> faqAlle() {
        return jdbc.sql("select daten from faq").query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).list().stream()
                .sorted(Comparator.comparingDouble((ObjectNode f) -> f.path("reihenfolge").asDouble())).toList();
    }

    private List<ObjectNode> glossarAlle() {
        Collator de = Collator.getInstance(Locale.GERMAN);
        return jdbc.sql("select begriff, erklaerung from glossar").query((rs, n) -> json.createObjectNode().put("begriff", rs.getString(1)).put("erklaerung", rs.getString(2)))
                .list().stream().sorted(Comparator.comparing((ObjectNode g) -> g.path("begriff").asString(), de)).toList();
    }

    @Oeffentlich
    @GetMapping("/inhalte/faq")
    public List<ObjectNode> faq(@RequestParam(required = false) String kategorie, @RequestParam(required = false) String suche) {
        String q = suche == null ? "" : suche.toLowerCase(Locale.ROOT);
        return faqAlle().stream().filter(f -> f.path("sichtbar").asBoolean(false))
                .filter(f -> kategorie == null || kategorie.isEmpty() || kategorie.equals(f.path("kategorie").asString()))
                .filter(f -> q.isEmpty() || f.path("frage").asString().toLowerCase(Locale.ROOT).contains(q) || f.path("antwort").asString().toLowerCase(Locale.ROOT).contains(q))
                .toList();
    }

    @Oeffentlich
    @Begrenzt(anzahl = 30)
    @PostMapping("/inhalte/faq/{id}/bewertung")
    @Transactional
    public Map<String, Boolean> bewerten(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        ObjectNode f = jdbc.sql("select daten from faq where id = ?").param(id).query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).optional()
                .orElseThrow(() -> new ApiFehler(404, "Eintrag nicht gefunden."));
        String feld = body != null && JsWerte.wahr(body.path("hilfreich")) ? "hilfreich" : "nichtHilfreich";
        f.put(feld, f.path(feld).asInt(0) + 1);
        jdbc.sql("update faq set daten = cast(? as jsonb) where id = ?").params(json.writeValueAsString(f), id).update();
        return Map.of("ok", true);
    }

    @Oeffentlich
    @GetMapping("/inhalte/meldungen")
    public Map<String, Object> meldungen(Anfragekontext k) {
        String h = zeit.heute().toString();
        String ziel = k.benutzer().map(b -> b.istVersicherter() ? "VERSICHERTE" : "MITARBEITENDE").orElse("VERSICHERTE");
        Systemzustand.Zustand z = system.lesen();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("wartungsmodus", z.wartungsmodus());
        m.put("wartungstext", z.wartungstext());
        m.put("version", z.version());
        m.put("meldungen", jdbc.sql("select daten from meldung order by nr").query((rs, n) -> json.readTree(rs.getString(1))).list().stream()
                .filter(x -> x.path("aktivVon").asString().compareTo(h) <= 0 && x.path("aktivBis").asString().compareTo(h) >= 0)
                .filter(x -> "ALLE".equals(x.path("zielgruppe").asString()) || ziel.equals(x.path("zielgruppe").asString())).toList());
        return m;
    }

    @Oeffentlich
    @GetMapping("/inhalte/glossar")
    public List<ObjectNode> glossar() {
        return glossarAlle();
    }

    @Oeffentlich
    @GetMapping("/inhalte/leistungen")
    public List<ObjectNode> leistungen(Anfragekontext k) {
        String tarif = k.benutzer().map(b -> b.profilText("tarif")).orElse(null);
        return kataloge.leistungen().stream().map(l -> {
            ObjectNode o = l.deepCopy();
            if (tarif != null && l.has("anspruch")) o.put("meinAnspruch", l.path("anspruch").path(tarif).asString("nicht enthalten").isEmpty() ? "nicht enthalten"
                    : l.path("anspruch").path(tarif).asString("nicht enthalten"));
            else o.putNull("meinAnspruch");
            return o;
        }).toList();
    }

    @Oeffentlich
    @GetMapping("/suche")
    public Map<String, Object> suche(@RequestParam(required = false) String q, Anfragekontext k) {
        String s = q == null ? "" : q.strip().toLowerCase(Locale.ROOT);
        if (s.length() < 2) throw new ApiFehler(400, "Bitte geben Sie mindestens 2 Zeichen ein.", "q");
        java.util.function.Function<List<String>, Boolean> passt = texte -> texte.stream().anyMatch(t -> t != null && t.toLowerCase(Locale.ROOT).contains(s));
        List<Map<String, String>> treffer = new ArrayList<>();
        java.util.function.Consumer<String[]> add = t -> treffer.add(Map.of("art", t[0], "titel", t[1], "text", t[2], "ziel", t[3]));
        for (Seite seite : SEITEN) {
            List<String> texte = new ArrayList<>(seite.begriffe());
            texte.add(seite.titel());
            if (passt.apply(texte)) add.accept(new String[]{"FUNKTION", seite.titel(), "Bereich der Online-Geschäftsstelle", seite.route()});
        }
        for (JsonNode f : formulare.alle()) {
            if (f.path("oeffentlich").asBoolean(false)) continue;
            List<String> texte = new ArrayList<>(List.of(f.path("titel").asString(), f.path("kurz").asString()));
            f.path("suchbegriffe").forEach(x -> texte.add(x.asString()));
            if (passt.apply(texte)) add.accept(new String[]{"ANTRAG", f.path("titel").asString(), "Online-Antrag", "/antraege/neu/" + f.path("code").asString()});
        }
        for (JsonNode l : kataloge.leistungen()) {
            List<String> texte = new ArrayList<>(List.of(l.path("titel").asString(), l.path("kurz").asString(), l.path("text").asString()));
            l.path("suchbegriffe").forEach(x -> texte.add(x.asString()));
            if (passt.apply(texte)) add.accept(new String[]{"LEISTUNG", l.path("titel").asString(), l.path("kurz").asString(), "/leistungen/" + l.path("code").asString()});
        }
        for (JsonNode f : faqAlle()) {
            if (!f.path("sichtbar").asBoolean(false)) continue;
            String antwort = f.path("antwort").asString();
            if (passt.apply(List.of(f.path("frage").asString(), antwort))) {
                add.accept(new String[]{"FAQ", f.path("frage").asString(), antwort.substring(0, Math.min(120, antwort.length())) + (antwort.length() > 120 ? "…" : ""),
                        "/hilfe?faq=" + f.path("id").asString()});
            }
        }
        for (JsonNode g : glossarAlle()) {
            if (passt.apply(List.of(g.path("begriff").asString()))) {
                add.accept(new String[]{"GLOSSAR", g.path("begriff").asString(), g.path("erklaerung").asString(),
                        "/hilfe/glossar#" + java.net.URLEncoder.encode(g.path("begriff").asString(), java.nio.charset.StandardCharsets.UTF_8).replace("+", "%20")});
            }
        }
        Optional<Benutzer> b = k.benutzer().filter(Benutzer::istVersicherter);
        if (b.isPresent()) {
            vorgaenge.vonBenutzerChronologisch(b.get().id).stream()
                    .filter(v -> passt.apply(List.of(v.path("vorgangsnummer").asString(), v.path("titel").asString()))).limit(5)
                    .forEach(v -> add.accept(new String[]{"VORGANG", v.path("vorgangsnummer").asString() + " – " + v.path("titel").asString(), "Ihr Vorgang",
                            "/vorgaenge/" + v.path("id").asString()}));
            nachrichten.ohnePapierkorb(b.get().id).stream()
                    .filter(x -> passt.apply(List.of(x.path("betreff").asString()))).limit(5)
                    .forEach(x -> add.accept(new String[]{"NACHRICHT", x.path("betreff").asString(),
                            "Postfach, " + de.vitaplus.gemeinsam.Datum.format(x.path("datum").asString()), "/postfach/" + x.path("id").asString()}));
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("anfrage", s);
        m.put("treffer", treffer.subList(0, Math.min(40, treffer.size())));
        return m;
    }

    @Oeffentlich
    @PostMapping("/leistungsfinder")
    public Map<String, Object> leistungsfinder(@RequestBody(required = false) JsonNode body) {
        JsonNode d = body == null ? json.createObjectNode() : body;
        if (!JsWerte.wahr(d.path("lebenslage"))) throw new ApiFehler(400, "Bitte wählen Sie Ihre Lebenslage.", "lebenslage");
        String lage = JsWerte.text(d.path("lebenslage"));
        double a = JsWerte.zahl(d.path("alter"));
        double alter = Double.isNaN(a) ? 0 : a;
        List<ObjectNode> alle = kataloge.leistungen();
        List<ObjectNode> l = new ArrayList<>(alle.stream().filter(x -> Formularkatalog.enthaelt(x.path("lebenslagen"), lage)).toList());
        if (JsWerte.wahr(d.path("chronisch"))) l.addAll(alle.stream().filter(x -> List.of("DMP", "ZUZAHLUNG").contains(x.path("code").asString())).toList());
        if (JsWerte.wahr(d.path("pflegebeduerftig"))) l.addAll(alle.stream().filter(x -> "PFLEGE".equals(x.path("bereich").asString())).toList());
        if (JsWerte.wahr(d.path("kinder"))) l.addAll(alle.stream().filter(x -> List.of("KINDERKRANKENGELD", "KFO").contains(x.path("code").asString())).toList());
        if (alter >= 35) l.addAll(alle.stream().filter(x -> "KREBSVORSORGE".equals(x.path("code").asString())).toList());
        if (alter > 0 && alter < 18) l.removeIf(x -> List.of("SEHHILFE", "MUTTERSCHAFT").contains(x.path("code").asString()));
        Map<String, ObjectNode> eindeutig = new LinkedHashMap<>();
        for (ObjectNode x : l) eindeutig.put(x.path("code").asString(), x);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("leistungen", new ArrayList<>(eindeutig.values()));
        m.put("antraege", formulare.alle().stream().filter(f -> Formularkatalog.enthaelt(f.path("lebenslagen"), lage) && !f.path("oeffentlich").asBoolean(false))
                .map(f -> Map.of("code", f.path("code").asString(), "titel", f.path("titel").asString())).toList());
        return m;
    }

    @Oeffentlich
    @GetMapping("/kontakt")
    public ObjectNode kontakt(Anfragekontext k) {
        Optional<Benutzer> b = k.benutzer();
        Optional<Benutzer> berater = b.map(x -> x.profilText("kundenberaterId")).flatMap(id -> benutzer.nachId(id));
        ObjectNode o = json.createObjectNode();
        o.putObject("telefon").put("nummer", Kontakt.TELEFON).put("kostenfrei", true).put("offen", Servicezeiten.telefonOffen(zeit.jetztLokal()))
                .put("zeiten", Servicezeiten.telefonText());
        o.putObject("notfall").put("nummer", Kontakt.MEDIZINISCHE_HOTLINE).put("text", "Medizinische Hotline – rund um die Uhr");
        o.putObject("chat").put("offen", Servicezeiten.chatOffen(zeit.jetztLokal())).put("zeiten", Servicezeiten.chatText());
        o.put("ausland", Kontakt.AUSLAND);
        if (berater.isPresent()) {
            Benutzer kb = berater.get();
            String nr = kb.id.substring(1);
            o.putObject("ansprechpartner").put("name", kb.vollerName()).put("team", kb.profilText("team"))
                    .put("telefon", "030 99887-" + (100 + (nr.matches("\\d+") ? Integer.parseInt(nr) : 0))).put("email", kb.email);
        } else {
            o.putNull("ansprechpartner");
        }
        if (b.isPresent()) o.putObject("zustaendig").put("leistungen", "Leistungen").put("beitraege", "Mitgliedschaft & Beiträge").put("pflege", "Pflegekasse");
        else o.putNull("zustaendig");
        var aufsicht = o.putArray("aufsicht");
        aufsicht.addObject().put("name", "Bundesamt für Soziale Sicherung").put("aufgabe", "Aufsicht über bundesunmittelbare Krankenkassen")
                .put("adresse", "Friedrich-Ebert-Allee 38, 53113 Bonn");
        aufsicht.addObject().put("name", "Die Bundesbeauftragte für den Datenschutz und die Informationsfreiheit").put("aufgabe", "Datenschutzaufsicht")
                .put("adresse", "Graurheindorfer Straße 153, 53117 Bonn");
        aufsicht.addObject().put("name", "Unabhängige Patientenberatung Deutschland").put("aufgabe", "Kostenlose, unabhängige Beratung").put("adresse", "Telefon 0800 011 77 22");
        aufsicht.addObject().put("name", "Ombudsperson der VitaPlus").put("aufgabe", "Schlichtung bei Konflikten").put("adresse", Kontakt.OMBUDSSTELLE_EMAIL);
        return o;
    }

    @Oeffentlich
    @Begrenzt(anzahl = 10)
    @PostMapping("/feedback")
    @Transactional
    public Map<String, Boolean> feedback(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        JsonNode d = body == null ? json.createObjectNode() : body;
        double n = JsWerte.zahl(d.path("bewertung"));
        if (!(n >= 1 && n <= 5)) throw new ApiFehler(400, "Bitte vergeben Sie 1 bis 5 Sterne.", "bewertung");
        String text = JsWerte.wahr(d.path("text")) ? JsWerte.text(d.path("text")) : null;
        String art = d.path("art").asString("");
        if (text != null && text.length() > 1000) throw new ApiFehler(400, "Ihr Feedback darf höchstens 1.000 Zeichen lang sein.", "text");
        if ("BARRIERE".equals(art) && (text == null || text.strip().length() < 10)) {
            throw new ApiFehler(400, "Bitte beschreiben Sie die Barriere (mindestens 10 Zeichen).", "text");
        }
        ObjectNode f = json.createObjectNode().put("id", Ids.neu("fb"));
        k.benutzer().ifPresent(b -> f.put("benutzerId", b.id));
        f.put("zeitpunkt", zeit.jetztIso());
        f.put("bewertung", n);
        if (text != null) f.put("text", text);
        f.put("seite", JsWerte.wahr(d.path("seite")) ? JsWerte.text(d.path("seite")) : "/");
        f.put("art", List.of("SERVICE", "BARRIERE", "ALLGEMEIN").contains(art) ? art : "ALLGEMEIN");
        jdbc.sql("insert into feedback (id, daten) values (?, cast(? as jsonb))").params(f.path("id").asString(), json.writeValueAsString(f)).update();
        return Map.of("ok", true);
    }

    /** Nutzungsanalyse nur mit Einwilligung; Kennungen am Pfadende werden zu „:id“. */
    @Oeffentlich
    @Begrenzt(anzahl = 120)
    @PostMapping("/analyse")
    @Transactional
    public Map<String, Boolean> analyse(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        boolean erlaubt = k.benutzer().map(b -> b.profil.path("datenschutzPraeferenzen").path("nutzungsanalyse").asBoolean(false)).orElse(false);
        if (erlaubt) {
            String seite = body != null && JsWerte.wahr(body.path("seite")) ? JsWerte.text(body.path("seite")) : "/";
            jdbc.sql("insert into seitenaufruf (seite, zeitpunkt) values (?, ?)").params(seite.replaceAll("(?i)/[a-z]\\w{6,}$", "/:id"), zeit.jetztIso()).update();
            jdbc.sql("delete from seitenaufruf where id <= (select max(id) - 5000 from seitenaufruf)").update();
        }
        return Map.of("ok", true);
    }

    @Oeffentlich
    @Begrenzt(anzahl = 30)
    @PostMapping("/fehler")
    public Map<String, Boolean> fehler(@RequestBody(required = false) JsonNode body) {
        JsonNode d = body == null ? json.createObjectNode() : body;
        betrieb.fehler("FRONTEND", JsWerte.wahr(d.path("meldung")) ? JsWerte.text(d.path("meldung")) : "Unbekannter Fehler",
                JsWerte.wahr(d.path("stack")) ? JsWerte.text(d.path("stack")) : "", d.path("seite").isValueNode() ? JsWerte.text(d.path("seite")) : null);
        return Map.of("ok", true);
    }
}
