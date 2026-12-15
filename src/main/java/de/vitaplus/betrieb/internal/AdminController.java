package de.vitaplus.betrieb.internal;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.gemeinsam.Pruefregeln;
import de.vitaplus.regelwerk.Fachwerte;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.benutzer.Profilvorgaben;
import de.vitaplus.formulare.Formularkatalog;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.Protokoll;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.SitzungRepository;
import de.vitaplus.zugang.Systemzustand;
import de.vitaplus.zugang.Zugang.NurRolle;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Administration: Mitarbeitende und Rechte, Protokoll, Monitoring, Fehler, Kennzahlen, Feedback, Inhalte, Systemzustand, Löschlauf. */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

    static final List<String> TEAMS = List.of("Leistungen", "Mitgliedschaft & Beiträge", "Pflegekasse", "Kundenservice", "Datenschutz");
    private static final List<String> ABGESCHLOSSEN = List.of("GENEHMIGT", "TEILWEISE_GENEHMIGT", "ABGELEHNT", "AUSGEZAHLT", "VERSENDET");

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;
    private final BenutzerRepository benutzer;
    private final SitzungRepository sitzungen;
    private final Protokoll protokoll;
    private final PasswordEncoder passwoerter;
    private final Systemzustand system;
    private final Betriebsdaten betrieb;
    private final Formularkatalog formulare;
    private final InhalteController inhalte;
    private final de.vitaplus.vorgaenge.VorgangRepository vorgaenge;
    private final de.vitaplus.kommunikation.NachrichtRepository nachrichtenRepo;
    private final de.vitaplus.anmeldung.Kontopflege kontopflege;

    public AdminController(JdbcClient jdbc, JsonMapper json, Zeit zeit, BenutzerRepository benutzer, SitzungRepository sitzungen, Protokoll protokoll,
                           PasswordEncoder passwoerter, Systemzustand system, Betriebsdaten betrieb, Formularkatalog formulare, InhalteController inhalte,
                           de.vitaplus.vorgaenge.VorgangRepository vorgaenge, de.vitaplus.kommunikation.NachrichtRepository nachrichtenRepo,
                           de.vitaplus.anmeldung.Kontopflege kontopflege) {
        this.vorgaenge = vorgaenge;
        this.nachrichtenRepo = nachrichtenRepo;
        this.kontopflege = kontopflege;
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
        this.benutzer = benutzer;
        this.sitzungen = sitzungen;
        this.protokoll = protokoll;
        this.passwoerter = passwoerter;
        this.system = system;
        this.betrieb = betrieb;
        this.formulare = formulare;
        this.inhalte = inhalte;
    }

    /** Protokolleintrag als Antwort; leere Angaben fallen weg */
    static Map<String, Object> alsMap(Protokoll.Eintrag e) {
        Map<String, Object> m = new LinkedHashMap<>();
        String[][] felder = {{"id", e.id()}, {"benutzerId", e.benutzerId()}, {"akteurId", e.akteurId()}, {"zeitpunkt", e.zeitpunkt()},
                {"ereignis", e.ereignis()}, {"details", e.details()}, {"geraet", e.geraet()}, {"stufe", e.stufe()}};
        for (String[] f : felder) if (f[1] != null) m.put(f[0], f[1]);
        return m;
    }

    private static void pflicht(JsonNode d, String f) {
        JsonNode n = d.path(f);
        if (n.isMissingNode() || n.isNull() || (n.isString() && n.stringValue().isBlank())) throw new ApiFehler(400, "Pflichtfeld", f, "PFLICHTFELD");
    }

    private static JsonNode rumpf(JsonNode body) {
        return body == null || !body.isObject() ? tools.jackson.databind.node.JsonNodeFactory.instance.objectNode() : body;
    }

    private List<Benutzer> mitarbeitendeListe() {
        List<Benutzer> l = new ArrayList<>();
        for (String r : Benutzer.MITARBEITERROLLEN) l.addAll(benutzer.mitRolle(r));
        l.sort(Comparator.comparing(b -> b.id));
        return l;
    }

    private static String rechte(Benutzer b) {
        return b.rolle + "/" + b.profilText("team") + "/" + gebieteText(b) + "/" + JsWerte.text(b.profil.path("freigabeLimit")) + "/" + JsWerte.text(b.profil.path("teamleitung")) + "/" + b.gesperrt;
    }

    private static String gebieteText(Benutzer b) {
        List<String> g = new ArrayList<>();
        b.profil.path("gebiete").forEach(x -> g.add(x.asString()));
        return String.join(",", g);
    }

    /** Vertriebsgebiete für Innendienst und Außendienst (mindestens eines); die Vertriebsleitung sieht alle Gebiete. */
    private static List<String> gebiete(JsonNode d, String rolle) {
        List<String> g = new ArrayList<>();
        d.path("gebiete").forEach(x -> g.add(x.asString("")));
        if (!g.stream().allMatch(de.vitaplus.vertrieb.Vertriebsgebiete.ALLE::contains)) throw new ApiFehler(400, "Ungültiges Vertriebsgebiet", "gebiete");
        if (List.of(Benutzer.VERTRIEB, Benutzer.AUSSENDIENST).contains(rolle) && g.isEmpty()) {
            throw new ApiFehler(400, "Bitte wählen Sie mindestens ein Vertriebsgebiet.", "gebiete");
        }
        return g;
    }

    // ------------------------------------------------------------------ Mitarbeitende

    @NurRolle("ADMIN")
    @GetMapping("/mitarbeitende")
    public List<ObjectNode> mitarbeitende() {
        return mitarbeitendeListe().stream().map(b -> b.alsAntwort().put("aktiveSitzungen", sitzungen.fuer(b.id).size())).toList();
    }

    @NurRolle("ADMIN")
    @PostMapping("/mitarbeitende")
    @Transactional
    public ObjectNode anlegen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        JsonNode d = rumpf(body);
        pflicht(d, "vorname");
        pflicht(d, "nachname");
        String email = JsWerte.wahr(d.path("email")) ? JsWerte.text(d.path("email")).strip() : "";
        if (!Pruefregeln.istEmailGueltig(email) || !email.toLowerCase(Locale.ROOT).endsWith("@vitaplus.de")) {
            throw new ApiFehler(400, "Bitte verwenden Sie eine dienstliche E-Mail-Adresse (@vitaplus.de).", "email");
        }
        if (benutzer.emailVergeben(email)) throw new ApiFehler(409, "Diese E-Mail-Adresse ist bereits vergeben.", "email");
        String rolle = d.path("rolle").asString("");
        if (!Benutzer.MITARBEITERROLLEN.contains(rolle)) throw new ApiFehler(400, "Bitte wählen Sie eine Rolle.", "rolle");
        List<String> gebiete = Benutzer.VERTRIEBSROLLEN.contains(rolle) ? gebiete(d, rolle) : List.of();
        String team = d.path("team").asString(null);
        if ("SACHBEARBEITER".equals(rolle) && !TEAMS.contains(String.valueOf(team))) throw new ApiFehler(400, "Bitte wählen Sie ein Team.", "team");
        String start = "Start-" + Ids.zufall(6) + "!9A";
        Benutzer b = new Benutzer();
        b.id = Ids.neu("s");
        b.rolle = rolle;
        b.email = email.toLowerCase(Locale.ROOT);
        b.passwortHash = passwoerter.encode(start);
        b.vorname = JsWerte.text(d.path("vorname"));
        b.nachname = JsWerte.text(d.path("nachname"));
        b.geburtsdatum = LocalDate.of(1990, 1, 1);
        ObjectNode p = Profilvorgaben.standard(json);
        p.put("anrede", JsWerte.wahr(d.path("anrede")) ? JsWerte.text(d.path("anrede")) : "DIVERS");
        p.putObject("adresse").put("strasse", "Hauptverwaltung").put("hausnummer", "1").put("plz", "10117").put("ort", "Berlin").put("land", "Deutschland");
        p.put("tarif", "BASIS");
        p.put("beschaeftigung", "ANGESTELLT");
        p.put("mitgliedSeit", zeit.heute().toString());
        if (team != null && !Benutzer.VERTRIEBSROLLEN.contains(rolle)) p.put("team", team);
        if (Benutzer.VERTRIEBSROLLEN.contains(rolle)) gebiete.forEach(p.putArray("gebiete")::add);
        p.put("teamleitung", JsWerte.wahr(d.path("teamleitung")));
        double limit = JsWerte.zahl(d.path("freigabeLimit"));
        p.put("freigabeLimit", Double.isNaN(limit) || limit == 0 ? 1000 : limit);
        b.profil = p;
        benutzer.anlegen(b);
        protokoll.eintragen(null, k.angemeldet().id, "MITARBEITER_ANGELEGT", b.vollerName() + " (" + b.rolle + (team != null ? ", " + team : "") + ") angelegt",
                k.geraet(), Protokoll.Stufe.WARNUNG);
        ObjectNode o = b.alsAntwort();
        o.put("startpasswort", start);
        return o;
    }

    @NurRolle("ADMIN")
    @PutMapping("/mitarbeitende/{id}")
    @Transactional
    public ObjectNode aendern(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer admin = k.angemeldet();
        Benutzer b = benutzer.nachId(id).filter(x -> !x.istVersicherter()).orElseThrow(() -> new ApiFehler(404, "Mitarbeiter/in nicht gefunden."));
        JsonNode d = rumpf(body);
        String rolle = JsWerte.wahr(d.path("rolle")) ? JsWerte.text(d.path("rolle")) : null;
        if (b.id.equals(admin.id) && (JsWerte.wahr(d.path("gesperrt")) || (rolle != null && !"ADMIN".equals(rolle)))) {
            throw new ApiFehler(409, "Sie können Ihre eigene Administrationsrolle nicht entziehen oder sich selbst sperren.");
        }
        if (rolle != null && !Benutzer.MITARBEITERROLLEN.contains(rolle)) throw new ApiFehler(400, "Ungültige Rolle", "rolle");
        String neueRolle = rolle != null ? rolle : b.rolle;
        List<String> neueGebiete = d.has("gebiete") || (rolle != null && Benutzer.VERTRIEBSROLLEN.contains(rolle) && !b.profil.has("gebiete"))
                ? gebiete(d, neueRolle) : null;
        if (d.has("team") && JsWerte.wahr(d.path("team")) && !TEAMS.contains(JsWerte.text(d.path("team")))) throw new ApiFehler(400, "Ungültiges Team", "team");
        if (d.has("freigabeLimit")) {
            double l = JsWerte.zahl(d.path("freigabeLimit"));
            if (!(l >= 0 && l <= 1_000_000)) throw new ApiFehler(400, "Ungültiges Freigabelimit", "freigabeLimit");
        }
        String vorher = rechte(b);
        if (rolle != null) b.rolle = rolle;
        if (d.has("team")) {
            if (JsWerte.wahr(d.path("team"))) b.profil.put("team", JsWerte.text(d.path("team")));
            else b.profil.remove("team");
        }
        if (d.has("freigabeLimit")) b.profil.put("freigabeLimit", JsWerte.zahl(d.path("freigabeLimit")));
        if (neueGebiete != null) {
            b.profil.remove("gebiete");
            if (Benutzer.VERTRIEBSROLLEN.contains(neueRolle)) neueGebiete.forEach(b.profil.putArray("gebiete")::add);
        }
        if (d.has("teamleitung")) b.profil.put("teamleitung", JsWerte.wahr(d.path("teamleitung")));
        if (d.has("gesperrt")) {
            b.gesperrt = JsWerte.wahr(d.path("gesperrt"));
            if (b.gesperrt) sitzungen.alleEntfernenFuer(b.id);
        }
        benutzer.speichern(b);
        protokoll.eintragen(null, admin.id, "BERECHTIGUNG_GEAENDERT", b.vollerName() + ": " + vorher + " → " + rechte(b), k.geraet(), Protokoll.Stufe.WARNUNG);
        return b.alsAntwort();
    }

    // ------------------------------------------------------------------ Protokoll, Monitoring, Fehler

    @NurRolle("ADMIN")
    @GetMapping("/protokoll")
    public List<Map<String, Object>> protokoll(@RequestParam(required = false) String stufe, @RequestParam(required = false) String ereignis,
                                               @RequestParam(required = false) String suche) {
        String q = suche == null ? "" : suche.toLowerCase(Locale.ROOT);
        Map<String, String> emails = benutzer.emails();
        return protokoll.alle().stream().map(AdminController::alsMap)
                .filter(p -> stufe == null || stufe.isEmpty() || stufe.equals(p.get("stufe")))
                .filter(p -> ereignis == null || ereignis.isEmpty() || ereignis.equals(p.get("ereignis")))
                .filter(p -> q.isEmpty() || String.valueOf(p.get("details")).toLowerCase(Locale.ROOT).contains(q))
                .limit(300)
                .peek(p -> {
                    String be = emails.get(String.valueOf(p.get("benutzerId")));
                    String ak = emails.get(String.valueOf(p.get("akteurId")));
                    if (be != null) p.put("benutzer", be);
                    if (ak != null) p.put("akteur", ak);
                }).toList();
    }

    @NurRolle("ADMIN")
    @GetMapping("/monitoring")
    public Map<String, Object> monitoring() {
        List<Betriebsdaten.Messpunkt> m = betrieb.messpunkte();
        long jetzt = System.currentTimeMillis();
        long letzteStunde = m.stream().filter(x -> jetzt - x.zeitpunkt() < 3_600_000).count();
        List<Long> dauer = m.stream().map(Betriebsdaten.Messpunkt::dauerMs).sorted().toList();
        java.util.function.DoubleFunction<Long> p = q -> dauer.isEmpty() ? 0L : dauer.get(Math.min(dauer.size() - 1, (int) Math.floor(dauer.size() * q)));
        Map<String, long[]> proPfad = new LinkedHashMap<>();
        for (Betriebsdaten.Messpunkt x : m) {
            long[] w = proPfad.computeIfAbsent(x.methode() + " " + x.pfad(), z -> new long[3]);
            w[0]++;
            w[2] += x.dauerMs();
            if (x.status() >= 500) w[1]++;
        }
        long fehler5xx = m.stream().filter(x -> x.status() >= 500).count();
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("anfragen", m.size());
        o.put("anfragenLetzteStunde", letzteStunde);
        o.put("p50", p.apply(0.5));
        o.put("p95", p.apply(0.95));
        o.put("p99", p.apply(0.99));
        o.put("fehlerquote", m.isEmpty() ? 0 : Math.round(fehler5xx * 1000.0 / m.size()) / 10.0);
        o.put("verfuegbarkeit", m.isEmpty() ? 100 : Math.round((1 - fehler5xx / (double) m.size()) * 10000) / 100.0);
        o.put("endpunkte", proPfad.entrySet().stream().map(e -> {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("endpunkt", e.getKey());
            x.put("anzahl", e.getValue()[0]);
            x.put("fehler", e.getValue()[1]);
            x.put("mittelMs", Math.round(e.getValue()[2] / (double) e.getValue()[0]));
            return x;
        }).sorted(Comparator.comparingLong((Map<String, Object> x) -> (long) x.get("anzahl")).reversed()).limit(25).toList());
        List<Map<String, Object>> verlauf = new ArrayList<>();
        for (int i = 11; i >= 0; i--) {
            long bis = jetzt - i * 300_000L;
            List<Betriebsdaten.Messpunkt> fenster = m.stream().filter(x -> x.zeitpunkt() <= bis && x.zeitpunkt() > bis - 300_000).toList();
            Map<String, Object> f = new LinkedHashMap<>();
            f.put("bis", Instant.ofEpochMilli(bis).toString());
            f.put("anzahl", fenster.size());
            f.put("mittelMs", fenster.isEmpty() ? 0 : Math.round(fenster.stream().mapToLong(Betriebsdaten.Messpunkt::dauerMs).sum() / (double) fenster.size()));
            verlauf.add(f);
        }
        o.put("verlauf", verlauf);
        o.put("dienste", List.of(
                Map.of("name", "Online-Geschäftsstelle (API)", "status", fehler5xx > 5 ? "GESTOERT" : "OK"),
                Map.of("name", "Kernsystem Mitglieder (Simulation)", "status", "OK"),
                Map.of("name", "Leistungssystem (Simulation)", "status", "OK"),
                Map.of("name", "Dokumentenmanagement (Simulation)", "status", "OK"),
                Map.of("name", "E-Mail-/Push-Dienst (Simulation)", "status", "OK"),
                Map.of("name", "ePA-Aktensystem (Simulation)", "status", "WARTUNG")));
        return o;
    }

    @NurRolle("ADMIN")
    @GetMapping("/fehler")
    public List<Map<String, Object>> fehler() {
        return jdbc.sql("select * from fehlereintrag order by id desc").query((rs, n) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("zeitpunkt", rs.getString("zeitpunkt"));
            m.put("quelle", rs.getString("quelle"));
            m.put("meldung", rs.getString("meldung"));
            if (rs.getString("details") != null) m.put("details", rs.getString("details"));
            if (rs.getString("pfad") != null) m.put("pfad", rs.getString("pfad"));
            return m;
        }).list();
    }

    // ------------------------------------------------------------------ Kennzahlen & Feedback

    @NurRolle("ADMIN")
    @GetMapping("/kennzahlen")
    public Map<String, Object> kennzahlen() {
        List<JsonNode> alle = new java.util.ArrayList<>(vorgaenge.alle());
        Map<String, long[]> proTyp = new LinkedHashMap<>();
        for (JsonNode v : alle) {
            if (!ABGESCHLOSSEN.contains(v.path("status").asString()) || "extern".equals(v.path("benutzerId").asString())) continue;
            String eingang = v.path("erstelltAm").asString(), entscheidung = v.path("geaendertAm").asString();
            boolean e1 = false, e2 = false;
            for (JsonNode h : v.path("historie")) {
                String st = h.path("status").asString();
                if (!e1 && "EINGEREICHT".equals(st)) {
                    eingang = h.path("zeitpunkt").asString();
                    e1 = true;
                }
                if (!e2 && List.of("GENEHMIGT", "TEILWEISE_GENEHMIGT", "ABGELEHNT", "VERSENDET").contains(st)) {
                    entscheidung = h.path("zeitpunkt").asString();
                    e2 = true;
                }
            }
            long tage = Math.max(0, Datum.tageZwischen(eingang.substring(0, 10), entscheidung.substring(0, 10)));
            String typ = v.path("typ").asString();
            long[] t = proTyp.computeIfAbsent(typ, x -> new long[4]);
            t[0]++;
            t[1] += tage;
            if (!"ABGELEHNT".equals(v.path("status").asString())) t[2]++;
            int frist = formulare.formular(typ).map(f -> f.path("bearbeitungTage").asInt()).orElse(10);
            if (tage <= frist) t[3]++;
        }
        List<JsonNode> offen = alle.stream().filter(v -> List.of("EINGEREICHT", "IN_BEARBEITUNG", "RUECKFRAGE").contains(v.path("status").asString())).toList();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("offenGesamt", offen.size());
        m.put("offenNachTeam", TEAMS.stream().map(t -> Map.of("team", t, "anzahl", offen.stream().filter(v -> t.equals(v.path("zustaendig").asString(null))).count())).toList());
        m.put("nachTyp", proTyp.entrySet().stream().map(e -> {
            long[] t = e.getValue();
            String bez = Fachwerte.VORGANG_TYP_TEXT.getOrDefault(e.getKey(), formulare.formular(e.getKey()).map(f -> f.path("kurz").asString()).orElse(e.getKey()));
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("typ", e.getKey());
            x.put("bezeichnung", bez);
            x.put("anzahl", t[0]);
            x.put("mittlereTage", Math.round(t[1] * 10.0 / t[0]) / 10.0);
            x.put("genehmigungsquote", Math.round(t[2] * 100.0 / t[0]));
            x.put("fristquote", Math.round(t[3] * 100.0 / t[0]));
            return x;
        }).toList());
        m.put("registrierteNutzer", benutzer.mitRolle("VERSICHERTER").stream().filter(b -> !"GELOESCHT".equals(b.konto)).count());
        m.put("aktiveSitzungen", sitzungen.aktiveAnzahl());
        m.put("nutzungsanalyse", jdbc.sql("select seite, count(*) from seitenaufruf group by seite order by count(*) desc, min(id) limit 15")
                .query((rs, n) -> Map.of("seite", rs.getString(1), "anzahl", rs.getLong(2))).list());
        return m;
    }

    @NurRolle("ADMIN")
    @GetMapping("/feedback")
    public Map<String, Object> feedback() {
        List<JsonNode> l = jdbc.sql("select daten from feedback order by nr").query((rs, n) -> json.readTree(rs.getString(1))).list();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("anzahl", l.size());
        m.put("durchschnitt", l.isEmpty() ? 0 : Math.round(l.stream().mapToDouble(f -> f.path("bewertung").asDouble()).sum() / l.size() * 10) / 10.0);
        List<Map<String, Object>> verteilung = new ArrayList<>();
        for (int s = 1; s <= 5; s++) {
            int sterne = s;
            verteilung.add(Map.of("sterne", s, "anzahl", l.stream().filter(f -> f.path("bewertung").asDouble() == sterne).count()));
        }
        m.put("verteilung", verteilung);
        m.put("nachArt", List.of("SERVICE", "BARRIERE", "ALLGEMEIN").stream()
                .map(a -> Map.of("art", a, "anzahl", l.stream().filter(f -> a.equals(f.path("art").asString())).count())).toList());
        m.put("eintraege", l.stream().sorted(Comparator.comparing((JsonNode f) -> f.path("zeitpunkt").asString()).reversed()).toList());
        m.put("faq", inhalte.faqAlle().stream().map(f -> {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("id", f.path("id").asString());
            x.put("frage", f.path("frage").asString());
            x.put("hilfreich", f.path("hilfreich").asInt());
            x.put("nichtHilfreich", f.path("nichtHilfreich").asInt());
            return x;
        }).sorted(Comparator.comparingInt((Map<String, Object> x) -> (int) x.get("nichtHilfreich")).reversed()).limit(10).toList());
        return m;
    }

    // ------------------------------------------------------------------ Inhalte

    private ObjectNode faqSpeichern(String id, JsonNode body, Anfragekontext k) {
        JsonNode d = rumpf(body);
        pflicht(d, "frage");
        pflicht(d, "antwort");
        pflicht(d, "kategorie");
        if (JsWerte.text(d.path("frage")).length() > 200) throw new ApiFehler(400, "Die Frage darf höchstens 200 Zeichen lang sein.", "frage");
        if (JsWerte.text(d.path("antwort")).length() < 20) throw new ApiFehler(400, "Die Antwort ist zu kurz.", "antwort");
        if (id != null) {
            ObjectNode f = jdbc.sql("select daten from faq where id = ?").param(id).query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).optional()
                    .orElseThrow(() -> new ApiFehler(404, "Eintrag nicht gefunden."));
            f.set("frage", d.path("frage"));
            f.set("antwort", d.path("antwort"));
            f.set("kategorie", d.path("kategorie"));
            f.put("sichtbar", JsWerte.wahr(d.path("sichtbar")));
            double r = JsWerte.zahl(d.path("reihenfolge"));
            if (!Double.isNaN(r) && r != 0) f.put("reihenfolge", r);
            jdbc.sql("update faq set daten = cast(? as jsonb) where id = ?").params(json.writeValueAsString(f), id).update();
            return f;
        }
        long anzahl = jdbc.sql("select count(*) from faq").query(Long.class).single();
        ObjectNode f = json.createObjectNode().put("id", Ids.neu("faq"));
        f.set("frage", d.path("frage"));
        f.set("antwort", d.path("antwort"));
        f.set("kategorie", d.path("kategorie"));
        f.put("sichtbar", !(d.path("sichtbar").isBoolean() && !d.path("sichtbar").booleanValue()));
        f.put("reihenfolge", anzahl + 1);
        f.put("hilfreich", 0);
        f.put("nichtHilfreich", 0);
        jdbc.sql("insert into faq (id, daten) values (?, cast(? as jsonb))").params(f.path("id").asString(), json.writeValueAsString(f)).update();
        protokoll.eintragen(null, k.angemeldet().id, "INHALT_GEAENDERT", "FAQ angelegt: " + f.path("frage").asString(), k.geraet(), Protokoll.Stufe.INFO);
        return f;
    }

    @NurRolle("ADMIN")
    @PostMapping("/faq")
    @Transactional
    public ObjectNode faqAnlegen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return faqSpeichern(null, body, k);
    }

    @NurRolle("ADMIN")
    @PutMapping("/faq/{id}")
    @Transactional
    public ObjectNode faqAendern(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return faqSpeichern(id, body, k);
    }

    @NurRolle("ADMIN")
    @DeleteMapping("/faq/{id}")
    @Transactional
    public Map<String, Boolean> faqLoeschen(@PathVariable String id) {
        if (jdbc.sql("delete from faq where id = ?").param(id).update() == 0) throw new ApiFehler(404, "Eintrag nicht gefunden.");
        return Map.of("ok", true);
    }

    private ObjectNode meldungSpeichern(String id, JsonNode body, Anfragekontext k) {
        JsonNode d = rumpf(body);
        for (String f : List.of("titel", "text", "aktivVon", "aktivBis")) pflicht(d, f);
        if (Datum.parse(JsWerte.text(d.path("aktivBis"))).isBefore(Datum.parse(JsWerte.text(d.path("aktivVon"))))) {
            throw new ApiFehler(400, "Das Ende darf nicht vor dem Beginn liegen.", "aktivBis");
        }
        if (!List.of("INFO", "WARNUNG", "STOERUNG").contains(d.path("typ").asString(""))) throw new ApiFehler(400, "Ungültiger Typ", "typ");
        ObjectNode werte = json.createObjectNode();
        for (String f : List.of("titel", "text", "typ", "aktivVon", "aktivBis")) werte.set(f, d.path(f));
        werte.put("zielgruppe", JsWerte.wahr(d.path("zielgruppe")) ? JsWerte.text(d.path("zielgruppe")) : "ALLE");
        if (id != null) {
            ObjectNode m = jdbc.sql("select daten from meldung where id = ?").param(id).query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).optional()
                    .orElseThrow(() -> new ApiFehler(404, "Meldung nicht gefunden."));
            m.setAll(werte);
            jdbc.sql("update meldung set daten = cast(? as jsonb) where id = ?").params(json.writeValueAsString(m), id).update();
            return m;
        }
        ObjectNode m = json.createObjectNode().put("id", Ids.neu("m"));
        m.setAll(werte);
        jdbc.sql("insert into meldung (id, daten) values (?, cast(? as jsonb))").params(m.path("id").asString(), json.writeValueAsString(m)).update();
        protokoll.eintragen(null, k.angemeldet().id, "INHALT_GEAENDERT", "Meldung veröffentlicht: " + m.path("titel").asString(), k.geraet(), Protokoll.Stufe.INFO);
        return m;
    }

    @NurRolle("ADMIN")
    @PostMapping("/meldungen")
    @Transactional
    public ObjectNode meldungAnlegen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return meldungSpeichern(null, body, k);
    }

    @NurRolle("ADMIN")
    @PutMapping("/meldungen/{id}")
    @Transactional
    public ObjectNode meldungAendern(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        return meldungSpeichern(id, body, k);
    }

    @NurRolle("ADMIN")
    @DeleteMapping("/meldungen/{id}")
    @Transactional
    public Map<String, Boolean> meldungLoeschen(@PathVariable String id) {
        jdbc.sql("delete from meldung where id = ?").param(id).update();
        return Map.of("ok", true);
    }

    // ------------------------------------------------------------------ System

    private Map<String, Object> systemAntwort() {
        Systemzustand.Zustand z = system.lesen();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("wartungsmodus", z.wartungsmodus());
        m.put("wartungstext", z.wartungstext());
        m.put("version", z.version());
        m.put("stoerung", z.stoerung());
        m.put("speicherKb", jdbc.sql("select pg_database_size(current_database()) / 1024").query(Long.class).single());
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("benutzer", benutzer.anzahl());
        d.put("vorgaenge", vorgaenge.anzahl());
        d.put("nachrichten", nachrichtenRepo.anzahl());
        d.put("protokoll", protokoll.anzahl());
        m.put("datensaetze", d);
        return m;
    }

    @NurRolle("ADMIN")
    @GetMapping("/system")
    public Map<String, Object> system() {
        return systemAntwort();
    }

    @NurRolle("ADMIN")
    @PutMapping("/system")
    @Transactional
    public Map<String, Object> systemAendern(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        JsonNode d = rumpf(body);
        String admin = k.angemeldet().id;
        if (d.has("stoerung") && !d.get("stoerung").isNull()) {
            boolean an = JsWerte.wahr(d.path("stoerung"));
            system.stoerungSetzen(an);
            protokoll.eintragen(null, admin, "STOERUNG", an ? "Störung der Antragsannahme simuliert" : "Störungssimulation beendet", k.geraet(), Protokoll.Stufe.WARNUNG);
        }
        if (d.has("wartungsmodus") && !d.get("wartungsmodus").isNull()) {
            boolean an = JsWerte.wahr(d.path("wartungsmodus"));
            String text = JsWerte.wahr(d.path("wartungstext")) ? JsWerte.text(d.path("wartungstext")) : null;
            if (an && (text == null || text.strip().length() < 10)) throw new ApiFehler(400, "Bitte geben Sie einen Hinweistext an.", "wartungstext");
            system.wartungsmodusSetzen(an, text);
            // Versicherte abmelden, Mitarbeitende bleiben angemeldet
            if (an) sitzungen.alleEntfernenFuer(benutzer.mitRolle("VERSICHERTER").stream().map(x -> x.id).toList());
            protokoll.eintragen(null, admin, "WARTUNGSMODUS", an ? "Wartungsmodus aktiviert" : "Wartungsmodus beendet", k.geraet(), Protokoll.Stufe.KRITISCH);
        }
        return systemAntwort();
    }

    @NurRolle("ADMIN")
    @PostMapping("/loeschlauf")
    @Transactional
    public Map<String, Object> loeschlauf(Anfragekontext k) {
        String grenze = zeit.heute().minusDays(30).toString();
        // Beitragsbescheide bleiben wie beim automatischen Aufräumen erhalten (Aufbewahrungspflicht)
        int nachrichten = nachrichtenRepo.papierkorbAufraeumen(grenze + "T00:00:00");
        int tokens = kontopflege.abgelaufeneRuecksetzLinksLoeschen();
        protokoll.eintragen(null, k.angemeldet().id, "LOESCHLAUF", "Löschlauf: " + nachrichten + " Nachrichten, " + tokens + " Tokens entfernt", k.geraet(), Protokoll.Stufe.INFO);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("nachrichten", nachrichten);
        m.put("tokens", tokens);
        return m;
    }
}
