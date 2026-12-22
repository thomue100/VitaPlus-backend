package de.vitaplus.kundenservice;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kundenservice.internal.KundenRepository;
import de.vitaplus.kundenservice.internal.KundenRepository.Tageswert;
import de.vitaplus.vertrieb.Partnerverwaltung;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * VitaSale Modul 4: Servicecenter und Mitarbeiterverwaltung – Teams mit Standort und Abteilung, Mitarbeiterprofile (Skills,
 * Sprachen, Anwesenheit), Service-Dashboard mit Service-Level-Zielen, Aufgabenverteilung, eng begrenzte mitarbeiterbezogene
 * Auswertungen und Stichproben-Coaching (siehe {@link Servicecenterregeln}).
 *
 * Kennzahlen: Vergangene Tage werden beim ersten Abruf aus den Kontakten festgeschrieben (Tabelle servicekennzahl), der heutige
 * Tag wird laufend berechnet. Tageswerte älter als {@value Servicecenterregeln#AUSWERTUNG_MAX_TAGE} Tage werden gelöscht.
 */
@Service
public class Servicecenter {

    private static final String OBJEKT = "SERVICECENTER";
    private static final String EINSTELLUNG = "servicecenter";
    private static final String GESAMT = "GESAMT";
    private static final Map<String, String> ROLLEN = Map.of(Benutzer.KUNDENBERATER, "Kundenberatung", Benutzer.SERVICECENTER, "Servicecenter",
            Benutzer.TEAMLEITER, "Teamleitung Kundenservice");
    static final String HINWEIS_AUSWERTUNG = "Persönliche Kennzahlen dienen der eigenen Orientierung und dem Gespräch mit der Teamleitung – nicht der "
            + "Leistungs- oder Verhaltenskontrolle. Grundlage ist die Dienstvereinbarung mit dem Personalrat (§ 26 BDSG): Einzelwerte sehen nur Sie und "
            + "Ihre Teamleitung, es gibt keine Rangliste, Werte erst ab " + Servicecenterregeln.MINDEST_KONTAKTE + " Kontakten und für höchstens "
            + Servicecenterregeln.AUSWERTUNG_MAX_TAGE + " Tage. Jeder Abruf durch die Teamleitung wird protokolliert.";
    static final String HINWEIS_BEWERTUNG = "Stichproben-Coaching nach festem Kriterienkatalog. Gespräche werden nicht aufgezeichnet; bewertet wird "
            + "anhand der Dokumentation und gemeinsam besprochener Gespräche. Sie sehen jede Bewertung und können Stellung nehmen. Bewertungen werden nach "
            + Servicecenterregeln.BEWERTUNG_AUFBEWAHRUNG_MONATE + " Monaten gelöscht.";

    private final KundenRepository repo;
    private final BenutzerRepository benutzer;
    private final Vorgangsmanagement vorgaenge;
    private final Wissensmanagement wissen;
    private final Partnerverwaltung revision;
    private final JsonMapper json;
    private final Zeit zeit;

    public Servicecenter(KundenRepository repo, BenutzerRepository benutzer, Vorgangsmanagement vorgaenge, Wissensmanagement wissen,
                         Partnerverwaltung revision, JsonMapper json, Zeit zeit) {
        this.repo = repo;
        this.benutzer = benutzer;
        this.vorgaenge = vorgaenge;
        this.wissen = wissen;
        this.revision = revision;
        this.json = json;
        this.zeit = zeit;
    }

    private static String t(JsonNode n, String feld) {
        JsonNode x = n.path(feld);
        return x.isString() ? x.asString().strip() : "";
    }

    private void protokoll(String id, String aktion, Benutzer b, String text) {
        revision.revisionEintragen(OBJEKT, id, aktion, b, text, null);
    }

    private static boolean admin(Benutzer b) {
        return Benutzer.CRM_ADMINISTRATOR.equals(b.rolle);
    }

    private static boolean teamleitung(Benutzer b) {
        return Benutzer.TEAMLEITER.equals(b.rolle);
    }

    Servicecenterregeln.Ziele ziele() {
        return Servicecenterregeln.ziele(repo.einstellung(EINSTELLUNG).orElse(null));
    }

    // ------------------------------------------------------------------ Teams und Profile

    private Map<String, ObjectNode> teams() {
        Map<String, ObjectNode> m = new java.util.LinkedHashMap<>();
        for (ObjectNode x : repo.serviceteams()) m.put(t(x, "id"), x);
        return m;
    }

    /** Aktive Mitarbeitende des Kundenservice (Rollen mit Profil), nach Namen. */
    List<Benutzer> mitarbeitende() {
        List<Benutzer> l = new ArrayList<>();
        for (String r : List.of(Benutzer.KUNDENBERATER, Benutzer.SERVICECENTER, Benutzer.TEAMLEITER)) {
            for (Benutzer x : benutzer.mitRolle(r)) if (!x.gesperrt) l.add(x);
        }
        l.sort(Comparator.comparing(Benutzer::vollerName));
        return l;
    }

    /** Profil mit Standardwerten, wenn noch keines angelegt ist. */
    private ObjectNode profil(Benutzer x) {
        return repo.mitarbeiterprofil(x.id).orElseGet(() -> {
            ObjectNode p = json.createObjectNode().put("benutzerId", x.id).put("teamId", "").put("durchwahl", "").put("anwesenheit", "VERFUEGBAR");
            ArrayNode s = p.putArray("skills");
            for (String w : Kontaktregeln.WARTESCHLANGEN.keySet()) if (Servicecenterregeln.skillErlaubt(x.rolle, w)) s.add(w);
            p.putArray("sprachen").add("de");
            return p;
        });
    }

    /** Teams, die die Person leitet. */
    private Set<String> geleiteteTeams(Benutzer b) {
        Set<String> s = new LinkedHashSet<>();
        if (!teamleitung(b)) return s;
        for (ObjectNode x : repo.serviceteams()) if (b.id.equals(t(x, "leitungId"))) s.add(t(x, "id"));
        return s;
    }

    /** Eigene Teamleitung: Leitung des Teams, dem die Person angehört. */
    private boolean istEigeneTeamleitung(Benutzer tl, String mitarbeiterId) {
        if (!teamleitung(tl) || tl.id.equals(mitarbeiterId)) return false;
        String team = repo.mitarbeiterprofil(mitarbeiterId).map(p -> t(p, "teamId")).orElse("");
        return !team.isEmpty() && geleiteteTeams(tl).contains(team);
    }

    private Benutzer mitarbeiterOderFehler(String id) {
        Benutzer x = benutzer.nachId(id).orElseThrow(() -> new ApiFehler(404, "Diese Person gibt es nicht.", null, "NICHT_GEFUNDEN"));
        if (!Servicecenterregeln.PROFILROLLEN.contains(x.rolle)) throw new ApiFehler(404, "Diese Person gehört nicht zum Kundenservice.", null, "NICHT_GEFUNDEN");
        return x;
    }

    private String name(String id) {
        if (id == null || id.isEmpty()) return "";
        return benutzer.nachId(id).map(Benutzer::vollerName).orElse("");
    }

    private ObjectNode profilAnsicht(Benutzer x, ObjectNode p, Map<String, ObjectNode> teams, Benutzer b) {
        ObjectNode o = json.createObjectNode();
        o.put("id", x.id).put("name", x.vollerName()).put("email", x.email == null ? "" : x.email).put("rolle", x.rolle)
                .put("rolleText", ROLLEN.getOrDefault(x.rolle, x.rolle));
        String team = t(p, "teamId");
        ObjectNode tm = teams.get(team);
        o.put("teamId", team).put("teamName", tm == null ? "" : t(tm, "name"));
        o.put("standort", tm == null ? "" : t(tm, "standort")).put("standortText", tm == null ? "" : Servicecenterregeln.STANDORTE.getOrDefault(t(tm, "standort"), ""));
        o.put("abteilung", tm == null ? "" : t(tm, "abteilung")).put("abteilungText", tm == null ? "" : Kontaktregeln.ABTEILUNGEN.getOrDefault(t(tm, "abteilung"), ""));
        o.put("teamleitung", tm == null ? "" : name(t(tm, "leitungId")));
        o.set("skills", p.path("skills").isArray() ? p.path("skills").deepCopy() : json.createArrayNode());
        o.set("sprachen", p.path("sprachen").isArray() ? p.path("sprachen").deepCopy() : json.createArrayNode());
        o.put("durchwahl", t(p, "durchwahl"));
        String anw = t(p, "anwesenheit").isEmpty() ? "VERFUEGBAR" : t(p, "anwesenheit");
        o.put("anwesenheit", anw).put("anwesenheitText", Servicecenterregeln.ANWESENHEIT.getOrDefault(anw, anw));
        if (!t(p, "anwesenheitSeit").isEmpty()) o.put("anwesenheitSeit", t(p, "anwesenheitSeit"));
        o.put("leistungsbezug", Kundenregeln.leistungsbezug(x));
        boolean eigeneTl = istEigeneTeamleitung(b, x.id);
        o.put("bearbeitbar", admin(b) || eigeneTl);
        o.put("auswertbar", b.id.equals(x.id) || eigeneTl);
        o.put("ich", b.id.equals(x.id));
        return o;
    }

    private ObjectNode teamAnsicht(ObjectNode tm, List<ObjectNode> mitglieder) {
        ObjectNode o = tm.deepCopy();
        o.put("standortText", Servicecenterregeln.STANDORTE.getOrDefault(t(tm, "standort"), ""));
        o.put("abteilungText", Kontaktregeln.ABTEILUNGEN.getOrDefault(t(tm, "abteilung"), ""));
        o.put("leitung", name(t(tm, "leitungId")));
        o.put("mitglieder", mitglieder.size());
        o.put("aktiv", tm.path("aktiv").asBoolean(true));
        return o;
    }

    /** Einstieg: Rechte, Kataloge, eigenes Profil, Ziele und Hinweise. */
    public ObjectNode uebersicht(Benutzer b) {
        ObjectNode o = json.createObjectNode();
        boolean mitarbeiter = Servicecenterregeln.PROFILROLLEN.contains(b.rolle);
        ObjectNode r = o.putObject("rechte");
        r.put("teamsPflegen", admin(b)).put("zielePflegen", admin(b)).put("profilePflegen", admin(b) || !geleiteteTeams(b).isEmpty())
                .put("aufgabenverteilung", teamleitung(b)).put("prognose", teamleitung(b) || admin(b)).put("bewerten", teamleitung(b)).put("anwesenheit", mitarbeiter)
                .put("eigeneWerte", mitarbeiter).put("bewertungenSehen", mitarbeiter);
        ObjectNode k = o.putObject("kataloge");
        k.set("standorte", json.valueToTree(Servicecenterregeln.STANDORTE));
        k.set("anwesenheit", json.valueToTree(Servicecenterregeln.ANWESENHEIT));
        k.set("loesungen", json.valueToTree(Servicecenterregeln.LOESUNGEN));
        k.set("kriterien", json.valueToTree(Servicecenterregeln.KRITERIEN));
        k.set("skala", json.valueToTree(new TreeMap<>(Servicecenterregeln.SKALA)));
        k.set("sprachen", json.valueToTree(Servicecenterregeln.SPRACHEN));
        k.set("warteschlangen", json.valueToTree(Kontaktregeln.WARTESCHLANGEN));
        k.set("abteilungen", json.valueToTree(Kontaktregeln.ABTEILUNGEN));
        k.set("rollen", json.valueToTree(ROLLEN));
        Servicecenterregeln.Ziele z = ziele();
        o.putObject("ziele").put("slProzent", z.slProzent()).put("slSekunden", z.slSekunden()).put("erstloesungZiel", z.erstloesungZiel())
                .put("wiederkontaktTage", z.wiederkontaktTage());
        ObjectNode g = o.putObject("grenzen");
        g.put("mindestKontakte", Servicecenterregeln.MINDEST_KONTAKTE).put("maxTage", Servicecenterregeln.AUSWERTUNG_MAX_TAGE)
                .put("mindestTeamgroesse", Servicecenterregeln.MINDEST_TEAMGROESSE).put("stichprobeTage", Servicecenterregeln.STICHPROBE_TAGE)
                .put("aufbewahrungMonate", Servicecenterregeln.BEWERTUNG_AUFBEWAHRUNG_MONATE);
        o.put("hinweisAuswertung", HINWEIS_AUSWERTUNG).put("hinweisBewertung", HINWEIS_BEWERTUNG);
        if (mitarbeiter) o.set("ich", profilAnsicht(b, profil(b), teams(), b));
        return o;
    }

    /** Teams und Mitarbeitende (Mitarbeiterprofile, Rollen nur zur Anzeige). */
    public ObjectNode personal(Benutzer b) {
        Map<String, ObjectNode> teams = teams();
        Map<String, List<ObjectNode>> mitglieder = new HashMap<>();
        ArrayNode ma = json.createArrayNode();
        for (Benutzer x : mitarbeitende()) {
            ObjectNode p = profil(x);
            mitglieder.computeIfAbsent(t(p, "teamId"), k -> new ArrayList<>()).add(p);
            ma.add(profilAnsicht(x, p, teams, b));
        }
        ObjectNode o = json.createObjectNode();
        ArrayNode tl = o.putArray("teams");
        for (ObjectNode tm : teams.values()) tl.add(teamAnsicht(tm, mitglieder.getOrDefault(t(tm, "id"), List.of())));
        o.set("mitarbeitende", ma);
        ArrayNode leitungen = o.putArray("leitungen");
        for (Benutzer x : benutzer.mitRolle(Benutzer.TEAMLEITER)) if (!x.gesperrt) leitungen.addObject().put("id", x.id).put("name", x.vollerName());
        return o;
    }

    private ObjectNode teamDaten(JsonNode d, ObjectNode tm) {
        String name = t(d, "name");
        if (name.length() < 3 || name.length() > Servicecenterregeln.MAX_TEAMNAME) {
            throw new ApiFehler(400, "Bitte geben Sie einen Teamnamen mit 3 bis " + Servicecenterregeln.MAX_TEAMNAME + " Zeichen an.", "name");
        }
        for (ObjectNode x : repo.serviceteams()) {
            if (!t(x, "id").equals(t(tm, "id")) && t(x, "name").equalsIgnoreCase(name)) throw new ApiFehler(409, "Ein Team mit diesem Namen gibt es schon.", "name", "DOPPELT");
        }
        String standort = t(d, "standort");
        if (!Servicecenterregeln.STANDORTE.containsKey(standort)) throw new ApiFehler(400, "Bitte wählen Sie den Standort.", "standort");
        String abteilung = t(d, "abteilung");
        if (!Kontaktregeln.ABTEILUNGEN.containsKey(abteilung)) throw new ApiFehler(400, "Bitte wählen Sie die Abteilung.", "abteilung");
        String leitung = t(d, "leitungId");
        Benutzer l = benutzer.nachId(leitung).filter(x -> Benutzer.TEAMLEITER.equals(x.rolle) && !x.gesperrt)
                .orElseThrow(() -> new ApiFehler(400, "Bitte wählen Sie die Teamleitung.", "leitungId"));
        tm.put("name", name).put("standort", standort).put("abteilung", abteilung).put("leitungId", l.id);
        return tm;
    }

    @Transactional
    public ObjectNode teamAnlegen(JsonNode d, Benutzer b) {
        ObjectNode tm = json.createObjectNode().put("id", repo.naechsteTeamnummer()).put("aktiv", true).put("angelegt", zeit.jetztIso());
        teamDaten(d, tm);
        repo.serviceteamSpeichern(tm);
        protokoll(t(tm, "id"), "TEAM_ANGELEGT", b, "Team angelegt: " + t(tm, "name"));
        return personal(b);
    }

    @Transactional
    public ObjectNode teamAendern(String id, JsonNode d, Benutzer b) {
        ObjectNode tm = repo.serviceteam(id).orElseThrow(() -> new ApiFehler(404, "Dieses Team gibt es nicht.", null, "NICHT_GEFUNDEN"));
        teamDaten(d, tm);
        boolean aktiv = !d.has("aktiv") || d.path("aktiv").asBoolean(true);
        if (!aktiv && tm.path("aktiv").asBoolean(true)) {
            for (ObjectNode p : repo.mitarbeiterprofile()) {
                if (id.equals(t(p, "teamId"))) throw new ApiFehler(409, "Das Team hat noch Mitglieder. Bitte ordnen Sie sie zuerst anderen Teams zu.", "aktiv", "TEAM_BELEGT");
            }
        }
        tm.put("aktiv", aktiv);
        repo.serviceteamSpeichern(tm);
        protokoll(id, "TEAM_GEAENDERT", b, "Team geändert: " + t(tm, "name") + (aktiv ? "" : " (aufgelöst)"));
        return personal(b);
    }

    /** Profil ändern: CRM-Administration alles, eigene Teamleitung Skills, Sprachen und Durchwahl. */
    @Transactional
    public ObjectNode profilAendern(String id, JsonNode d, Benutzer b) {
        Benutzer x = mitarbeiterOderFehler(id);
        boolean eigeneTl = istEigeneTeamleitung(b, id);
        if (!admin(b) && !eigeneTl) throw new ApiFehler(403, "Profile pflegen die CRM-Administration und die eigene Teamleitung.", null, "KEIN_RECHT");
        ObjectNode p = profil(x);
        List<String> teile = new ArrayList<>();
        if (d.has("teamId") && !t(d, "teamId").equals(t(p, "teamId"))) {
            if (!admin(b)) throw new ApiFehler(403, "Die Teamzuordnung ändert die CRM-Administration.", "teamId", "KEIN_RECHT");
            String team = t(d, "teamId");
            if (!team.isEmpty()) {
                ObjectNode tm = repo.serviceteam(team).filter(z -> z.path("aktiv").asBoolean(true))
                        .orElseThrow(() -> new ApiFehler(400, "Bitte wählen Sie ein aktives Team.", "teamId"));
                teile.add("Team " + t(tm, "name"));
            } else teile.add("ohne Team");
            p.put("teamId", team);
        }
        if (d.has("skills")) {
            Set<String> s = new LinkedHashSet<>();
            for (JsonNode w : d.path("skills")) {
                String c = w.asString("");
                if (!Kontaktregeln.WARTESCHLANGEN.containsKey(c)) throw new ApiFehler(400, "Unbekannte Warteschlange.", "skills");
                if (!Servicecenterregeln.skillErlaubt(x.rolle, c)) throw new ApiFehler(400, "Anrufe zu Leistungen nimmt nur die Kundenberatung an.", "skills");
                s.add(c);
            }
            p.set("skills", json.valueToTree(s));
            teile.add("Skills");
        }
        if (d.has("sprachen")) {
            Set<String> s = new LinkedHashSet<>();
            for (JsonNode w : d.path("sprachen")) {
                if (!Servicecenterregeln.SPRACHEN.containsKey(w.asString(""))) throw new ApiFehler(400, "Unbekannte Sprache.", "sprachen");
                s.add(w.asString());
            }
            if (s.isEmpty()) throw new ApiFehler(400, "Bitte wählen Sie mindestens eine Sprache.", "sprachen");
            p.set("sprachen", json.valueToTree(s));
            teile.add("Sprachen");
        }
        if (d.has("durchwahl")) {
            String dw = t(d, "durchwahl");
            if (!dw.matches("[0-9 ]{0," + Servicecenterregeln.MAX_DURCHWAHL + "}")) throw new ApiFehler(400, "Die Durchwahl besteht aus Ziffern.", "durchwahl");
            p.put("durchwahl", dw);
            teile.add("Durchwahl");
        }
        if (teile.isEmpty()) throw new ApiFehler(400, "Es gibt keine Änderung.", null);
        repo.mitarbeiterprofilSpeichern(id, p);
        protokoll(id, "PROFIL_GEAENDERT", b, "Profil " + x.vollerName() + ": " + String.join(", ", teile));
        return personal(b);
    }

    /** Eigene Anwesenheit setzen (Anrufe nimmt nur an, wer verfügbar ist). */
    @Transactional
    public ObjectNode anwesenheitSetzen(JsonNode d, Benutzer b) {
        String a = t(d, "anwesenheit");
        if (!Servicecenterregeln.ANWESENHEIT.containsKey(a)) throw new ApiFehler(400, "Bitte wählen Sie Ihren Status.", "anwesenheit");
        ObjectNode p = profil(b);
        p.put("anwesenheit", a).put("anwesenheitSeit", zeit.jetztIso());
        repo.mitarbeiterprofilSpeichern(b.id, p);
        return profilAnsicht(b, p, teams(), b);
    }

    @Transactional
    public ObjectNode zieleSetzen(JsonNode d, Benutzer b) {
        Servicecenterregeln.Ziele z = Servicecenterregeln.zielePruefen(d);
        ObjectNode e = json.createObjectNode().put("slProzent", z.slProzent()).put("slSekunden", z.slSekunden()).put("erstloesungZiel", z.erstloesungZiel())
                .put("wiederkontaktTage", z.wiederkontaktTage()).put("geaendert", zeit.jetztIso()).put("geaendertVon", b.vollerName());
        repo.einstellungSetzen(EINSTELLUNG, e);
        protokoll(EINSTELLUNG, "ZIELE_GEAENDERT", b, "Service-Level " + z.slProzent() + " % in " + z.slSekunden() + " s, Erstlösung " + z.erstloesungZiel()
                + " %, Wiederkontakt " + z.wiederkontaktTage() + " Tage");
        return uebersicht(b);
    }

    // ------------------------------------------------------------------ Kennzahlen

    private static String tag(JsonNode c) {
        String e = t(c, "eingang");
        return e.length() >= 10 ? e.substring(0, 10) : "";
    }

    private static boolean eingehend(JsonNode c) {
        return !"AUS".equals(t(c, "richtung"));
    }

    /** Tageswerte eines Tages aus den Kontakten: GESAMT und je bearbeitender Person. */
    private Map<String, ObjectNode> berechnen(LocalDate tag, List<ObjectNode> alle, Servicecenterregeln.Ziele z) {
        String d = tag.toString();
        Map<String, ObjectNode> m = new TreeMap<>();
        ObjectNode g = json.createObjectNode();
        m.put(GESAMT, g);
        for (ObjectNode c : alle) {
            if (!d.equals(tag(c))) continue;
            boolean ein = eingehend(c);
            JsonNode a = c.path("anruf");
            boolean telefon = "TELEFON".equals(t(c, "kanal")) && ein;
            boolean angenommen = a.isObject() && a.path("wartezeitSek").isNumber();
            boolean gespraech = a.isObject() && a.path("dauerSek").isNumber();
            if (ein) {
                inc(g, "eingegangen", 1);
                ObjectNode k = g.withObject("kanaele");
                k.put(t(c, "kanal"), k.path(t(c, "kanal")).asLong(0) + 1);
            }
            if (telefon) {
                inc(g, "anrufe", 1);
                if (!Kontaktregeln.WARTEND.equals(t(c, "status"))) inc(g, "angeboten", 1);
            }
            if (angenommen) {
                long w = a.path("wartezeitSek").asLong();
                inc(g, "angenommen", 1);
                inc(g, "wartezeitSek", w);
                if (w <= z.slSekunden()) inc(g, "imServicelevel", 1);
                g.put("wartezeitMaxSek", Math.max(g.path("wartezeitMaxSek").asLong(0), w));
            }
            if (gespraech) {
                inc(g, "gespraeche", 1);
                inc(g, "gespraechszeitSek", a.path("dauerSek").asLong());
            }
            boolean erledigt = Kontaktregeln.ERLEDIGT.equals(t(c, "status"));
            if (erledigt) inc(g, "bearbeitet", 1);
            if (!t(c, "loesung").isEmpty()) {
                inc(g, "kategorisiert", 1);
                if ("ERSTLOESUNG".equals(t(c, "loesung"))) inc(g, "erstloesung", 1);
            }
            if (ein && !t(c, "kundenId").isEmpty()) {
                inc(g, "mitPerson", 1);
                if (wiederkontakt(c, alle, z.wiederkontaktTage())) inc(g, "wiederkontakt", 1);
            }
            String bid = t(c, "bearbeiterId");
            if (!bid.isEmpty()) {
                ObjectNode p = m.computeIfAbsent(bid, k -> json.createObjectNode());
                inc(p, "kontakte", 1);
                if (erledigt) inc(p, "bearbeitet", 1);
                if (angenommen) inc(p, "angenommen", 1);
                if (gespraech) {
                    inc(p, "gespraeche", 1);
                    inc(p, "gespraechszeitSek", a.path("dauerSek").asLong());
                }
                if (!t(c, "loesung").isEmpty()) {
                    inc(p, "kategorisiert", 1);
                    if ("ERSTLOESUNG".equals(t(c, "loesung"))) inc(p, "erstloesung", 1);
                }
            }
        }
        return m;
    }

    private static void inc(ObjectNode o, String feld, long n) {
        o.put(feld, o.path(feld).asLong(0) + n);
    }

    /** Wiederkontakt: dieselbe Person hat sich in den Tagen davor schon einmal gemeldet (eingehender Kontakt). */
    private static boolean wiederkontakt(JsonNode c, List<ObjectNode> alle, int tage) {
        String kunde = t(c, "kundenId"), eingang = t(c, "eingang");
        LocalDateTime jetzt;
        try {
            jetzt = LocalDateTime.parse(eingang.substring(0, Math.min(19, eingang.length())));
        } catch (RuntimeException e) {
            return false;
        }
        String ab = jetzt.minusDays(tage).toString();
        for (ObjectNode x : alle) {
            if (x == c || !kunde.equals(t(x, "kundenId")) || !eingehend(x)) continue;
            String e = t(x, "eingang");
            if (e.compareTo(eingang) < 0 && e.compareTo(ab) >= 0) return true;
        }
        return false;
    }

    /**
     * Tageswerte im Zeitraum: vergangene Tage festgeschrieben (fehlende werden jetzt aus den Kontakten berechnet und gespeichert),
     * heute laufend. Löscht zuerst Tageswerte außerhalb der Aufbewahrungsfrist.
     */
    private Map<LocalDate, Map<String, ObjectNode>> tageswerte(LocalDate von, LocalDate bis) {
        LocalDate heute = zeit.heute();
        repo.kennzahlenVorLoeschen(Servicecenterregeln.aufbewahrungAb(heute), Servicecenterregeln.gesamtAufbewahrungAb(heute));
        Map<LocalDate, Map<String, ObjectNode>> m = new TreeMap<>();
        for (Tageswert w : repo.kennzahlen(von, bis.isAfter(heute.minusDays(1)) ? heute.minusDays(1) : bis)) {
            m.computeIfAbsent(w.tag(), k -> new TreeMap<>()).put(w.schluessel(), w.daten());
        }
        List<ObjectNode> kontakte = null;
        Servicecenterregeln.Ziele z = ziele();
        for (LocalDate d = von; !d.isAfter(bis) && !d.isAfter(heute); d = d.plusDays(1)) {
            boolean heuteTag = d.equals(heute);
            if (!heuteTag && m.containsKey(d) && m.get(d).containsKey(GESAMT)) continue;
            if (kontakte == null) kontakte = repo.kontakte();
            Map<String, ObjectNode> w = berechnen(d, kontakte, z);
            LocalDate fest = d;
            if (!heuteTag) w.forEach((k, v) -> repo.kennzahlSpeichern(fest, k, v));
            m.put(d, w);
        }
        return m;
    }

    /**
     * Reporting: Gesamtwerte je Tag (ohne Personenbezug) im Zeitraum. Ältere Tage aus dem Speicher (24 Monate), die letzten
     * {@value Servicecenterregeln#AUSWERTUNG_MAX_TAGE} Tage wie im Dashboard (fehlende berechnet, heute laufend).
     */
    Map<LocalDate, ObjectNode> gesamtwerte(LocalDate von, LocalDate bis) {
        LocalDate heute = zeit.heute(), fenster = Servicecenterregeln.aufbewahrungAb(heute);
        LocalDate ab = von.isBefore(Servicecenterregeln.gesamtAufbewahrungAb(heute)) ? Servicecenterregeln.gesamtAufbewahrungAb(heute) : von;
        Map<LocalDate, ObjectNode> m = new TreeMap<>();
        if (ab.isAfter(bis)) return m;
        if (ab.isBefore(fenster)) {
            LocalDate ende = bis.isBefore(fenster) ? bis : fenster.minusDays(1);
            for (Tageswert w : repo.kennzahlen(ab, ende)) if (GESAMT.equals(w.schluessel())) m.put(w.tag(), w.daten());
        }
        LocalDate start = ab.isBefore(fenster) ? fenster : ab;
        if (!start.isAfter(bis)) tageswerte(start, bis).forEach((d, w) -> { if (w.containsKey(GESAMT)) m.put(d, w.get(GESAMT)); });
        return m;
    }

    /** Reporting: Tageswerte je Person, nur innerhalb der Aufbewahrungsfrist; Schlüssel ist die Benutzerkennung (nie nach außen). */
    Map<LocalDate, Map<String, ObjectNode>> personenwerte(LocalDate von, LocalDate bis) {
        LocalDate fenster = Servicecenterregeln.aufbewahrungAb(zeit.heute());
        LocalDate start = von.isBefore(fenster) ? fenster : von;
        Map<LocalDate, Map<String, ObjectNode>> m = new TreeMap<>();
        if (start.isAfter(bis)) return m;
        tageswerte(start, bis).forEach((d, w) -> {
            Map<String, ObjectNode> p = new TreeMap<>(w);
            p.remove(GESAMT);
            m.put(d, p);
        });
        return m;
    }

    private record Zeitraum(LocalDate von, LocalDate bis, String text) {
    }

    private Zeitraum zeitraum(String code) {
        LocalDate heute = zeit.heute();
        return switch (code == null || code.isEmpty() ? "HEUTE" : code) {
            case "HEUTE" -> new Zeitraum(heute, heute, "Heute");
            case "7" -> new Zeitraum(heute.minusDays(6), heute, "Letzte 7 Tage");
            case "30" -> new Zeitraum(heute.minusDays(29), heute, "Letzte 30 Tage");
            case "90" -> new Zeitraum(heute.minusDays(89), heute, "Letzte 90 Tage");
            default -> throw new ApiFehler(400, "Unbekannter Zeitraum.", "zeitraum");
        };
    }

    /** Service-Dashboard (Pflichtenheft 6.3) mit Livestand der Warteschlangen, Vorgängen, Verlauf und Teamwerten. */
    @Transactional
    public ObjectNode dashboard(Benutzer b, String zeitraumCode) {
        Zeitraum zr = zeitraum(zeitraumCode);
        Servicecenterregeln.Ziele z = ziele();
        Map<LocalDate, Map<String, ObjectNode>> werte = tageswerte(zr.von(), zr.bis());
        ObjectNode summe = json.createObjectNode();
        ArrayNode verlauf = json.createArrayNode();
        for (var e : werte.entrySet()) {
            ObjectNode g = e.getValue().getOrDefault(GESAMT, json.createObjectNode());
            Servicecenterregeln.addieren(summe, g);
            ObjectNode v = verlauf.addObject().put("tag", e.getKey().toString());
            Servicecenterregeln.auswerten(v, g, z);
            v.remove("kanaele");
        }
        ObjectNode o = json.createObjectNode();
        o.put("zeitraum", zeitraumCode == null || zeitraumCode.isEmpty() ? "HEUTE" : zeitraumCode).put("zeitraumText", zr.text())
                .put("von", zr.von().toString()).put("bis", zr.bis().toString());
        ObjectNode k = o.putObject("kennzahlen");
        Servicecenterregeln.auswerten(k, summe, z);
        o.set("verlauf", verlauf);
        o.putObject("ziele").put("slProzent", z.slProzent()).put("slSekunden", z.slSekunden()).put("erstloesungZiel", z.erstloesungZiel())
                .put("wiederkontaktTage", z.wiederkontaktTage());

        // Vorgänge (Arbeitsvorrat aller für die Person sichtbaren Vorgänge)
        List<ObjectNode> vg = vorgaenge.kurzansichten(b);
        ObjectNode vo = o.putObject("vorgaenge");
        vo.put("offen", vg.stream().filter(x -> x.path("offen").asBoolean()).count());
        vo.put("ueberfaellig", vg.stream().filter(x -> x.path("ueberfaellig").asBoolean()).count());
        vo.put("unzugewiesen", vg.stream().filter(x -> x.path("offen").asBoolean() && t(x, "bearbeiterId").isEmpty()).count());
        vo.put("eskaliert", vg.stream().filter(x -> x.path("eskalationOffen").asBoolean()).count());

        // Livestand: wartende Anrufe und verfügbare Mitarbeitende je Warteschlange
        Map<String, ObjectNode> profile = new HashMap<>();
        List<Benutzer> ma = mitarbeitende();
        for (Benutzer x : ma) profile.put(x.id, profil(x));
        ArrayNode ws = o.putArray("warteschlangen");
        List<ObjectNode> wartend = repo.wartendeAnrufe();
        LocalDateTime jetzt = zeit.jetztLokal();
        for (var w : Kontaktregeln.WARTESCHLANGEN.entrySet()) {
            ObjectNode q = ws.addObject().put("code", w.getKey()).put("text", w.getValue());
            long n = 0, laengste = 0;
            for (ObjectNode c : wartend) {
                if (!w.getKey().equals(t(c.path("anruf"), "warteschlange"))) continue;
                n++;
                try {
                    laengste = Math.max(laengste, java.time.Duration.between(LocalDateTime.parse(t(c.path("anruf"), "eingereiht").substring(0, 19)), jetzt).getSeconds());
                } catch (RuntimeException ex) {
                    // ohne Zeitstempel keine Wartezeit
                }
            }
            long verfuegbar = 0;
            for (Benutzer x : ma) {
                ObjectNode p = profile.get(x.id);
                boolean skill = false;
                for (JsonNode s : p.path("skills")) if (w.getKey().equals(s.asString(""))) skill = true;
                if (skill && "VERFUEGBAR".equals(t(p, "anwesenheit").isEmpty() ? "VERFUEGBAR" : t(p, "anwesenheit"))) verfuegbar++;
            }
            q.put("wartend", n).put("laengsteWartezeitSek", laengste).put("verfuegbar", verfuegbar);
        }
        ObjectNode anw = o.putObject("anwesenheit");
        for (String a : Servicecenterregeln.ANWESENHEIT.keySet()) anw.put(a, 0);
        for (ObjectNode p : profile.values()) {
            String a = t(p, "anwesenheit").isEmpty() ? "VERFUEGBAR" : t(p, "anwesenheit");
            anw.put(a, anw.path(a).asLong(0) + 1);
        }

        // Teamwerte: Summe der Tageswerte der heutigen Mitglieder, erst ab der Mindestgröße
        ArrayNode tw = o.putArray("teams");
        for (ObjectNode tm : teams().values()) {
            if (!tm.path("aktiv").asBoolean(true)) continue;
            List<String> mitglieder = profile.entrySet().stream().filter(e -> t(tm, "id").equals(t(e.getValue(), "teamId"))).map(Map.Entry::getKey).toList();
            ObjectNode x = tw.addObject().put("id", t(tm, "id")).put("name", t(tm, "name"))
                    .put("standortText", Servicecenterregeln.STANDORTE.getOrDefault(t(tm, "standort"), "")).put("mitglieder", mitglieder.size());
            if (mitglieder.size() < Servicecenterregeln.MINDEST_TEAMGROESSE) {
                x.put("zuKlein", true);
                continue;
            }
            ObjectNode s = json.createObjectNode();
            for (Map<String, ObjectNode> tagWerte : werte.values()) for (String id : mitglieder) if (tagWerte.containsKey(id)) Servicecenterregeln.addieren(s, tagWerte.get(id));
            x.put("zuKlein", false);
            Servicecenterregeln.auswerten(x, s, z);
            for (String f : List.of("eingegangen", "anrufe", "wartezeitSek", "wartezeitMaxSek", "servicelevel", "annahmequote", "wiederkontaktquote",
                    "servicelevelErfuellt", "kanaele")) x.remove(f);
        }
        return o;
    }

    // ------------------------------------------------------------------ Mitarbeiterbezogene Auswertung

    /** Eigene Werte oder (nur für die eigene Teamleitung) Werte einer Person aus dem Team – ohne Rangliste, mit Mindestzahl. */
    @Transactional
    public ObjectNode auswertung(String mitarbeiterId, String von, String bis, Benutzer b) {
        String id = mitarbeiterId == null || mitarbeiterId.isEmpty() ? b.id : mitarbeiterId;
        Benutzer x = mitarbeiterOderFehler(id);
        boolean selbst = b.id.equals(id);
        if (!selbst && !istEigeneTeamleitung(b, id)) {
            throw new ApiFehler(403, "Persönliche Kennzahlen sehen nur die Person selbst und ihre eigene Teamleitung.", null, "KEIN_RECHT");
        }
        LocalDate heute = zeit.heute();
        LocalDate ende = datum(bis, heute, "bis");
        LocalDate anfang = datum(von, heute.minusDays(29), "von");
        LocalDate fruehest = Servicecenterregeln.aufbewahrungAb(heute);
        if (ende.isAfter(heute)) throw new ApiFehler(400, "Das Ende liegt in der Zukunft.", "bis");
        if (anfang.isAfter(ende)) throw new ApiFehler(400, "Der Beginn liegt nach dem Ende.", "von");
        if (anfang.isBefore(fruehest)) {
            throw new ApiFehler(400, "Persönliche Werte gibt es nur für die letzten " + Servicecenterregeln.AUSWERTUNG_MAX_TAGE + " Tage (ab "
                    + de.vitaplus.gemeinsam.Datum.format(fruehest) + ").", "von");
        }
        Servicecenterregeln.Ziele z = ziele();
        ObjectNode s = json.createObjectNode();
        for (Map<String, ObjectNode> w : tageswerte(anfang, ende).values()) if (w.containsKey(id)) Servicecenterregeln.addieren(s, w.get(id));
        long kontakte = s.path("kontakte").asLong(0);
        ObjectNode o = json.createObjectNode();
        o.put("id", id).put("name", x.vollerName()).put("selbst", selbst).put("von", anfang.toString()).put("bis", ende.toString())
                .put("fruehestens", fruehest.toString()).put("kontakte", kontakte).put("mindestKontakte", Servicecenterregeln.MINDEST_KONTAKTE)
                .put("hinweis", HINWEIS_AUSWERTUNG);
        boolean genug = kontakte >= Servicecenterregeln.MINDEST_KONTAKTE;
        o.put("ausreichend", genug);
        if (genug) {
            ObjectNode k = o.putObject("kennzahlen");
            Servicecenterregeln.auswerten(k, s, z);
            for (String f : List.of("eingegangen", "anrufe", "wartezeitSek", "wartezeitMaxSek", "servicelevel", "annahmequote", "wiederkontaktquote",
                    "servicelevelErfuellt", "kanaele")) k.remove(f);
            o.putObject("ziele").put("erstloesungZiel", z.erstloesungZiel());
        }
        if (!selbst) protokoll(id, "AUSWERTUNG_ABGERUFEN", b, "Persönliche Kennzahlen " + x.vollerName() + " abgerufen ("
                + de.vitaplus.gemeinsam.Datum.format(anfang) + " – " + de.vitaplus.gemeinsam.Datum.format(ende) + ")");
        return o;
    }

    private static LocalDate datum(String s, LocalDate standard, String feld) {
        if (s == null || s.isBlank()) return standard;
        try {
            return LocalDate.parse(s.strip());
        } catch (RuntimeException e) {
            throw new ApiFehler(400, "Bitte geben Sie ein gültiges Datum an.", feld);
        }
    }

    // ------------------------------------------------------------------ Aufgabenverteilung

    /**
     * Arbeitsvorrat der eigenen Teams: offene Vorgänge je Mitglied und nicht zugewiesene offene Vorgänge (die der Teamabteilungen
     * zuerst) mit einem Vorschlag für die Zuweisung.
     */
    @Transactional
    public ObjectNode aufgabenverteilung(Benutzer b) {
        Set<String> eigene = geleiteteTeams(b);
        Map<String, ObjectNode> teams = teams();
        List<ObjectNode> vg = vorgaenge.kurzansichten(b);
        Set<String> abteilungen = new LinkedHashSet<>();
        for (String t : eigene) if (teams.containsKey(t)) abteilungen.add(t(teams.get(t), "abteilung"));
        ObjectNode o = json.createObjectNode();
        ArrayNode ml = o.putArray("mitglieder");
        List<ObjectNode> kandidaten = new ArrayList<>();
        for (Benutzer x : mitarbeitende()) {
            ObjectNode p = profil(x);
            if (!eigene.contains(t(p, "teamId"))) continue;
            long offen = vg.stream().filter(v -> v.path("offen").asBoolean() && x.id.equals(t(v, "bearbeiterId"))).count();
            long ueber = vg.stream().filter(v -> v.path("ueberfaellig").asBoolean() && x.id.equals(t(v, "bearbeiterId"))).count();
            long aufgaben = vg.stream().filter(v -> x.id.equals(t(v, "bearbeiterId"))).mapToLong(v -> v.path("offeneAufgaben").asLong(0)).sum();
            String anw = t(p, "anwesenheit").isEmpty() ? "VERFUEGBAR" : t(p, "anwesenheit");
            ObjectNode m = ml.addObject().put("id", x.id).put("name", x.vollerName()).put("rolleText", ROLLEN.getOrDefault(x.rolle, x.rolle))
                    .put("teamName", teams.containsKey(t(p, "teamId")) ? t(teams.get(t(p, "teamId")), "name") : "")
                    .put("anwesenheit", anw).put("anwesenheitText", Servicecenterregeln.ANWESENHEIT.get(anw))
                    .put("offen", offen).put("ueberfaellig", ueber).put("offeneAufgaben", aufgaben).put("leistungsbezug", Kundenregeln.leistungsbezug(x));
            kandidaten.add(m);
        }
        ArrayNode ul = o.putArray("unzugewiesen");
        vg.stream().filter(v -> v.path("offen").asBoolean() && t(v, "bearbeiterId").isEmpty())
                .sorted(Comparator.comparing((ObjectNode v) -> !abteilungen.contains(t(v, "abteilung")))
                        .thenComparing(v -> !v.path("ueberfaellig").asBoolean())
                        .thenComparing(v -> t(v, "frist").isEmpty() ? "9999" : t(v, "frist")))
                .limit(50)
                .forEach(v -> {
                    ObjectNode u = ul.addObject().put("eigeneAbteilung", abteilungen.contains(t(v, "abteilung")));
                    for (String f : List.of("id", "nummer", "titel", "artText", "prioritaet", "prioritaetText", "abteilungText", "frist", "ueberfaellig", "kundenName",
                            "leistungsbezug")) if (v.has(f)) u.set(f, v.get(f));
                    boolean leistung = v.path("leistungsbezug").asBoolean(false);
                    // Vorschlag: anwesend, passende Berechtigung, geringster Arbeitsvorrat
                    kandidaten.stream().filter(m -> !leistung || m.path("leistungsbezug").asBoolean())
                            .filter(m -> !"ABWESEND".equals(t(m, "anwesenheit")))
                            .min(Comparator.comparingLong((ObjectNode m) -> m.path("offen").asLong()).thenComparing(m -> t(m, "name")))
                            .ifPresent(m -> u.put("vorschlagId", t(m, "id")).put("vorschlag", t(m, "name")));
                });
        o.put("teams", eigene.size());
        o.set("abteilungen", json.valueToTree(abteilungen.stream().map(a -> Kontaktregeln.ABTEILUNGEN.getOrDefault(a, a)).toList()));
        return o;
    }

    // ------------------------------------------------------------------ Gesprächsleitfäden

    public ArrayNode leitfaeden(Benutzer b, String anliegen) {
        ArrayNode l = wissen.leitfaeden(b, anliegen);
        List<JsonNode> s = new ArrayList<>();
        l.forEach(s::add);
        s.sort(Comparator.comparing((JsonNode x) -> !x.path("passend").asBoolean()).thenComparing(x -> t(x, "titel")));
        ArrayNode o = json.createArrayNode();
        s.forEach(o::add);
        return o;
    }

    // ------------------------------------------------------------------ Stichproben-Coaching

    private ObjectNode bewertungAnsicht(ObjectNode q, Benutzer b) {
        ObjectNode o = q.deepCopy();
        o.remove("bewerterId");
        o.put("eigene", b.id.equals(t(q, "mitarbeiterId")));
        o.put("kannStellungNehmen", b.id.equals(t(q, "mitarbeiterId")) && !q.path("kenntnisnahme").isObject());
        ArrayNode k = o.putArray("kriterienListe");
        for (var e : Servicecenterregeln.KRITERIEN.entrySet()) {
            JsonNode w = q.path("kriterien").path(e.getKey());
            ObjectNode x = k.addObject().put("code", e.getKey()).put("text", e.getValue());
            if (w.isIntegralNumber()) x.put("wert", w.asInt()).put("wertText", Servicecenterregeln.SKALA.get(w.asInt()));
            else x.putNull("wert").put("wertText", "nicht beurteilbar");
        }
        return o;
    }

    /** Eigene Bewertungen und (Teamleitung) die der eigenen Teams; abgelaufene werden vorher gelöscht. */
    @Transactional
    public ObjectNode bewertungen(Benutzer b) {
        repo.abgelaufeneBewertungenLoeschen(zeit.heute());
        ObjectNode o = json.createObjectNode();
        ArrayNode meine = o.putArray("meine");
        ArrayNode team = o.putArray("team");
        Set<String> mitglieder = new LinkedHashSet<>();
        if (teamleitung(b)) {
            Set<String> eigene = geleiteteTeams(b);
            for (ObjectNode p : repo.mitarbeiterprofile()) if (eigene.contains(t(p, "teamId")) && !b.id.equals(t(p, "benutzerId"))) mitglieder.add(t(p, "benutzerId"));
        }
        for (ObjectNode q : repo.gespraechsbewertungen()) {
            if (b.id.equals(t(q, "mitarbeiterId"))) meine.add(bewertungAnsicht(q, b));
            else if (mitglieder.contains(t(q, "mitarbeiterId")) || b.id.equals(t(q, "bewerterId"))) team.add(bewertungAnsicht(q, b));
        }
        o.put("hinweis", HINWEIS_BEWERTUNG);
        return o;
    }

    /** Kontakte der eigenen Teammitglieder aus den letzten Tagen, die sich für eine Stichprobe eignen. */
    public ArrayNode stichprobe(Benutzer b) {
        Set<String> eigene = geleiteteTeams(b);
        Set<String> mitglieder = new LinkedHashSet<>();
        for (ObjectNode p : repo.mitarbeiterprofile()) if (eigene.contains(t(p, "teamId")) && !b.id.equals(t(p, "benutzerId"))) mitglieder.add(t(p, "benutzerId"));
        Set<String> bewertet = new java.util.HashSet<>();
        for (ObjectNode q : repo.gespraechsbewertungen()) bewertet.add(t(q, "kontaktId"));
        String ab = zeit.heute().minusDays(Servicecenterregeln.STICHPROBE_TAGE).toString();
        ArrayNode l = json.createArrayNode();
        for (ObjectNode c : repo.kontakte()) {
            if (!mitglieder.contains(t(c, "bearbeiterId")) || tag(c).compareTo(ab) < 0 || !geeignet(c)) continue;
            l.addObject().put("id", t(c, "id")).put("eingang", t(c, "eingang")).put("kanal", t(c, "kanal"))
                    .put("kanalText", Kontaktregeln.KANAELE.getOrDefault(t(c, "kanal"), t(c, "kanal")))
                    .put("anliegenText", Kontaktregeln.ANLIEGEN.getOrDefault(t(c, "anliegen"), "")).put("mitarbeiterId", t(c, "bearbeiterId"))
                    .put("mitarbeiter", name(t(c, "bearbeiterId"))).put("loesungText", t(c, "loesungText")).put("bewertet", bewertet.contains(t(c, "id")));
            if (l.size() >= 100) break;
        }
        return l;
    }

    private static boolean geeignet(JsonNode c) {
        String s = t(c, "status");
        return !Kontaktregeln.NEU.equals(s) && !Kontaktregeln.WARTEND.equals(s) && !Kontaktregeln.IM_GESPRAECH.equals(s);
    }

    @Transactional
    public ObjectNode bewertungAnlegen(JsonNode d, Benutzer b) {
        String kid = t(d, "kontaktId");
        ObjectNode c = repo.kontakt(kid).orElseThrow(() -> new ApiFehler(400, "Bitte wählen Sie einen Kontakt.", "kontaktId"));
        String mid = t(c, "bearbeiterId");
        if (mid.isEmpty() || !geeignet(c)) throw new ApiFehler(409, "Bewerten lassen sich nur abgeschlossene oder bearbeitete Kontakte.", "kontaktId", "NICHT_BEWERTBAR");
        if (b.id.equals(mid)) throw new ApiFehler(409, "Eigene Kontakte lassen sich nicht bewerten.", "kontaktId", "EIGENER_KONTAKT");
        if (!istEigeneTeamleitung(b, mid)) throw new ApiFehler(403, "Bewerten darf nur die eigene Teamleitung.", "kontaktId", "KEIN_RECHT");
        if (tag(c).compareTo(zeit.heute().minusDays(Servicecenterregeln.STICHPROBE_TAGE).toString()) < 0) {
            throw new ApiFehler(409, "Stichproben gibt es nur aus den letzten " + Servicecenterregeln.STICHPROBE_TAGE + " Tagen.", "kontaktId", "ZU_ALT");
        }
        for (ObjectNode q : repo.gespraechsbewertungen()) {
            if (kid.equals(t(q, "kontaktId"))) throw new ApiFehler(409, "Dieser Kontakt ist schon bewertet.", "kontaktId", "SCHON_BEWERTET");
        }
        ObjectNode kriterien = json.createObjectNode();
        int beurteilt = 0;
        JsonNode k = d.path("kriterien");
        for (String code : Servicecenterregeln.KRITERIEN.keySet()) {
            JsonNode w = k.path(code);
            if (w.isNull() || w.isMissingNode()) {
                kriterien.putNull(code);
                continue;
            }
            if (!w.isIntegralNumber() || w.asInt() < 1 || w.asInt() > 4) throw new ApiFehler(400, "Bitte bewerten Sie mit 1 bis 4 oder „nicht beurteilbar“.", "kriterien." + code);
            kriterien.put(code, w.asInt());
            beurteilt++;
        }
        if (beurteilt == 0) throw new ApiFehler(400, "Bitte bewerten Sie mindestens ein Kriterium.", "kriterien");
        String staerken = text(d, "staerken"), entwicklung = text(d, "entwicklung");
        Benutzer m = mitarbeiterOderFehler(mid);
        ObjectNode q = json.createObjectNode();
        q.put("id", repo.naechsteBewertungsnummer()).put("kontaktId", kid).put("kontaktEingang", t(c, "eingang"))
                .put("kanalText", Kontaktregeln.KANAELE.getOrDefault(t(c, "kanal"), t(c, "kanal")))
                .put("anliegenText", Kontaktregeln.ANLIEGEN.getOrDefault(t(c, "anliegen"), "")).put("mitarbeiterId", mid).put("mitarbeiter", m.vollerName())
                .put("bewerterId", b.id).put("bewerter", b.vollerName()).put("am", zeit.jetztIso());
        if (c.path("anruf").path("leitfaden").isObject()) {
            JsonNode l = c.path("anruf").path("leitfaden");
            q.put("leitfaden", t(l, "titel") + ": " + l.path("erledigt").size() + " von " + l.path("schritte").asInt() + " Schritten abgehakt");
        }
        q.set("kriterien", kriterien);
        Long prozent = Servicecenterregeln.bewertungProzent(kriterien);
        if (prozent != null) q.put("prozent", prozent);
        q.put("staerken", staerken).put("entwicklung", entwicklung);
        q.put("loeschenAm", zeit.heute().plusMonths(Servicecenterregeln.BEWERTUNG_AUFBEWAHRUNG_MONATE).toString());
        repo.gespraechsbewertungSpeichern(q);
        protokoll(t(q, "id"), "BEWERTUNG_ANGELEGT", b, "Gesprächsbewertung zu " + kid + " für " + m.vollerName());
        return bewertungAnsicht(q, b);
    }

    /** Die bewertete Person nimmt die Bewertung zur Kenntnis, auf Wunsch mit Stellungnahme (einmalig). */
    @Transactional
    public ObjectNode kenntnisnahme(String id, JsonNode d, Benutzer b) {
        ObjectNode q = repo.gespraechsbewertung(id).orElseThrow(() -> new ApiFehler(404, "Diese Bewertung gibt es nicht.", null, "NICHT_GEFUNDEN"));
        if (!b.id.equals(t(q, "mitarbeiterId"))) throw new ApiFehler(403, "Stellung nimmt die bewertete Person.", null, "KEIN_RECHT");
        if (q.path("kenntnisnahme").isObject()) throw new ApiFehler(409, "Sie haben diese Bewertung schon zur Kenntnis genommen.", null, "SCHON_KENNTNIS");
        String s = text(d, "stellungnahme");
        q.putObject("kenntnisnahme").put("am", zeit.jetztIso()).put("stellungnahme", s);
        repo.gespraechsbewertungSpeichern(q);
        protokoll(id, "BEWERTUNG_KENNTNIS", b, s.isEmpty() ? "Bewertung zur Kenntnis genommen" : "Bewertung zur Kenntnis genommen, mit Stellungnahme");
        return bewertungAnsicht(q, b);
    }

    private static String text(JsonNode d, String feld) {
        String s = d == null ? "" : t(d, feld);
        if (s.length() > Servicecenterregeln.MAX_TEXT) throw new ApiFehler(400, "Höchstens " + Servicecenterregeln.MAX_TEXT + " Zeichen.", feld);
        return s;
    }
}
