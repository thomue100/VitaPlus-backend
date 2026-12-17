package de.vitaplus.kundenservice;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Kalender;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kundenservice.Versichertenuebersicht.Person;
import de.vitaplus.kundenservice.internal.KundenRepository;
import de.vitaplus.vertrieb.Partnerverwaltung;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Vorgangs- und Fallmanagement (VitaSale Modul 3, Pflichtenheft Abschnitt 5): CRM-Vorgänge mit Nummer VG-Jahr-Nummer, Kategorie
 * (Vorgangsart), Priorität, Workflow-Schritt, Zuständigkeit (Person und Abteilung), Aufgaben, Fristen, Wiedervorlage, Eskalation,
 * Dokumenten, internen Kommentaren, Historie, Abschluss und Wiedereröffnung. Vorgangsarten, Workflows und Eskalationsregeln pflegt
 * die CRM-Administration.
 *
 * Ein CRM-Vorgang kann auf einen Portal-Antrag („Fachvorgang“, VP-…) verweisen und zeigt dessen Stand nur an – die
 * Leistungsentscheidung trifft die Sachbearbeitung im Fachsystem. Eskalationsregeln werden ohne Zeitgeber bei jeder Abfrage
 * nachgeholt ({@link #pruefen()}); der Zeitraffer der Demo wirkt mit.
 */
@Service
public class Vorgangsmanagement {

    private static final String VORGANG = "VORGANG";
    private static final String KONFIGURATION = "VORGANGSKONFIGURATION";
    private static final String ART = "vorgangsart", WORKFLOW = "vorgangsworkflow", REGEL = "eskalationsregel";

    private final Versichertenuebersicht uebersicht;
    private final KundenRepository repo;
    private final BenutzerRepository benutzer;
    private final Partnerverwaltung revision;
    private final JsonMapper json;
    private final Zeit zeit;
    private final Befragungen befragungen;

    public Vorgangsmanagement(Versichertenuebersicht uebersicht, KundenRepository repo, BenutzerRepository benutzer, Partnerverwaltung revision,
                              JsonMapper json, Zeit zeit, Befragungen befragungen) {
        this.uebersicht = uebersicht;
        this.repo = repo;
        this.benutzer = benutzer;
        this.revision = revision;
        this.json = json;
        this.zeit = zeit;
        this.befragungen = befragungen;
    }

    // ------------------------------------------------------------------ Hilfen

    private static String t(JsonNode n, String feld) {
        JsonNode x = n.path(feld);
        return x.isString() ? x.asString().strip() : "";
    }

    private static String text(JsonNode d, String feld, int max, String bezeichnung) {
        String s = t(d, feld);
        if (s.length() > max) throw new ApiFehler(400, bezeichnung + " darf höchstens " + max + " Zeichen lang sein.", feld);
        return s;
    }

    private static String pflicht(JsonNode d, String feld, int max, String bezeichnung, String fehlt) {
        String s = text(d, feld, max, bezeichnung);
        if (s.isEmpty()) throw new ApiFehler(400, fehlt, feld);
        return s;
    }

    private LocalDate heute() {
        return zeit.heute();
    }

    private static LocalDate datum(String iso) {
        return LocalDate.parse(iso.substring(0, 10));
    }

    void verlauf(ObjectNode v, String text, Benutzer b) {
        v.withArray("verlauf").addObject().put("zeitpunkt", zeit.jetztIso()).put("schritt", t(v, "status")).put("text", text)
                .put("von", b == null ? "System" : b.vollerName());
    }

    /** Bearbeitung durch eine Person: Zeitpunkt der letzten Bearbeitung (für „ohne Bearbeitung seit …“). */
    private void bearbeitet(ObjectNode v) {
        v.put("geaendert", zeit.jetztIso());
    }

    private void protokoll(String id, String aktion, Benutzer b, String text) {
        revision.revisionEintragen(VORGANG, id, aktion, b, text, null);
    }

    private Map<String, ObjectNode> arten() {
        Map<String, ObjectNode> m = new LinkedHashMap<>();
        for (ObjectNode a : repo.konfiguration(ART)) m.put(t(a, "code"), a);
        return m;
    }

    private Map<String, ObjectNode> workflows() {
        Map<String, ObjectNode> m = new LinkedHashMap<>();
        for (ObjectNode w : repo.konfiguration(WORKFLOW)) m.put(t(w, "code"), w);
        return m;
    }

    private ObjectNode workflowVon(ObjectNode v) {
        ObjectNode w = workflows().get(t(v, "workflow"));
        if (w == null) throw new ApiFehler(409, "Der Workflow dieses Vorgangs ist nicht mehr vorhanden.", null, "WORKFLOW_FEHLT");
        return w;
    }

    private static List<JsonNode> schritte(JsonNode w) {
        List<JsonNode> l = new ArrayList<>();
        w.path("schritte").forEach(l::add);
        return l;
    }

    private static int index(JsonNode w, String schritt) {
        List<JsonNode> s = schritte(w);
        for (int i = 0; i < s.size(); i++) if (schritt.equals(t(s.get(i), "code"))) return i;
        return -1;
    }

    private static JsonNode schritt(JsonNode w, String code) {
        int i = index(w, code);
        return i < 0 ? null : schritte(w).get(i);
    }

    private static String schrittTyp(JsonNode w, String code) {
        JsonNode s = schritt(w, code);
        return s == null ? "" : t(s, "typ");
    }

    private static boolean abgeschlossen(ObjectNode v) {
        return v.path("abschluss").isObject();
    }

    private static boolean pausiert(ObjectNode v) {
        return !t(v, "fristPausiertSeit").isEmpty();
    }

    /**
     * Sieht die Person diesen Vorgang? Vorgänge mit Leistungsbezug nur Kundenberatung und Teamleitung; das Beschwerdemanagement sieht
     * nur Beschwerden.
     */
    static boolean sichtbar(ObjectNode v, Benutzer b) {
        if (Beschwerderegeln.beschwerdemanagement(b) && !Beschwerderegeln.istBeschwerde(v)) return false;
        return Vorgangsregeln.bearbeitet(b) && (!v.path("leistungsbezug").asBoolean(false) || Kundenregeln.leistungsbezug(b));
    }

    /** Teamleitung – bei Beschwerden auch das Beschwerdemanagement: Fristen setzen, Eskalationen übernehmen. */
    private static boolean leitet(ObjectNode v, Benutzer b) {
        return Vorgangsregeln.teamleitung(b) || (Beschwerderegeln.beschwerdemanagement(b) && Beschwerderegeln.istBeschwerde(v));
    }

    private ObjectNode vorgangOderFehler(String id, Benutzer b) {
        ObjectNode v = repo.servicevorgang(id).orElseThrow(() -> new ApiFehler(404, "Diesen Vorgang gibt es nicht.", null, "NICHT_GEFUNDEN"));
        if (Beschwerderegeln.beschwerdemanagement(b) && !Beschwerderegeln.istBeschwerde(v)) {
            throw new ApiFehler(403, "Das Beschwerdemanagement bearbeitet nur Beschwerden.", null, "NUR_BESCHWERDEN");
        }
        if (!sichtbar(v, b)) throw new ApiFehler(403, "Vorgänge mit Leistungsbezug bearbeitet die Kundenberatung.", null, "KEIN_LEISTUNGSBEZUG");
        return v;
    }

    private ObjectNode offenerVorgang(String id, Benutzer b) {
        ObjectNode v = vorgangOderFehler(id, b);
        if (abgeschlossen(v)) throw new ApiFehler(409, "Der Vorgang ist abgeschlossen. Bitte öffnen Sie ihn zuerst wieder.", null, "ABGESCHLOSSEN");
        return v;
    }

    private Benutzer zustaendig(String id, boolean leistungsbezug, String feld) {
        return zustaendig(id, leistungsbezug, false, feld);
    }

    private Benutzer zustaendig(String id, boolean leistungsbezug, boolean beschwerde, String feld) {
        Benutzer x = benutzer.nachId(id).orElse(null);
        if (x == null || !Vorgangsregeln.zuweisbar(x, leistungsbezug, beschwerde)) {
            throw new ApiFehler(400, leistungsbezug ? "Vorgänge mit Leistungsbezug lassen sich nur der Kundenberatung oder der Teamleitung zuweisen."
                    : beschwerde ? "Bitte wählen Sie eine Person aus Beschwerdemanagement, Kundenberatung, Servicecenter oder Teamleitung."
                    : "Bitte wählen Sie eine Person aus Kundenberatung, Servicecenter oder Teamleitung.", feld);
        }
        return x;
    }

    /** Zuständigkeit an einem bestehenden Vorgang: eine Beschwerde nie der Person, die sie betrifft. */
    private Benutzer zustaendigFuer(ObjectNode v, String id, String feld) {
        boolean beschwerde = Beschwerderegeln.istBeschwerde(v);
        Benutzer x = zustaendig(id, v.path("leistungsbezug").asBoolean(false), beschwerde, feld);
        if (beschwerde && x.id.equals(t(v.path("beschwerde"), "betroffenId"))) {
            throw new ApiFehler(409, "Diese Beschwerde betrifft die gewählte Person; bitte weisen Sie sie jemand anderem zu.", feld, "BETROFFEN");
        }
        return x;
    }

    private String name(String benutzerId) {
        return benutzerId == null || benutzerId.isEmpty() ? "" : benutzer.nachId(benutzerId).map(Benutzer::vollerName).orElse(benutzerId);
    }

    /** Fristende aus Eingang, Grundfrist der Art, Priorität und angehaltenen Arbeitstagen. */
    private String frist(ObjectNode v, ObjectNode art) {
        int tage = Vorgangsregeln.fristTage(art == null ? 10 : art.path("fristArbeitstage").asInt(10), t(v, "prioritaet"));
        LocalDate start = v.has("wiedereroeffnet") ? datum(t(v, "wiedereroeffnet")) : datum(t(v, "erstellt"));
        return Vorgangsregeln.plusArbeitstage(start, tage + v.path("pausiertTage").asInt(0)).toString();
    }

    // ------------------------------------------------------------------ Beschwerden (Modul 6)

    private static List<String> textListe(JsonNode a) {
        List<String> l = new ArrayList<>();
        a.forEach(x -> l.add(x.asString("")));
        return l;
    }

    /** Beschwerdeangaben beim Anlegen: Kategorie und Kanal (optional, geprüft), Aufsichtsbeschwerde, Bestätigungsfrist, Wiederholung. */
    private ObjectNode beschwerdeErfassen(JsonNode d, String kundenId) {
        String kategorie = t(d, "kategorie"), kanal = t(d, "kanal");
        if (!kategorie.isEmpty() && !Beschwerderegeln.KATEGORIEN.containsKey(kategorie)) throw new ApiFehler(400, "Bitte wählen Sie die Kategorie.", "kategorie");
        if (!kanal.isEmpty() && !Kontaktregeln.KANAELE.containsKey(kanal)) throw new ApiFehler(400, "Bitte wählen Sie den Eingangskanal.", "kanal");
        ObjectNode bs = json.createObjectNode();
        bs.put("kategorie", kategorie).put("kanal", kanal).put("aufsicht", d.path("aufsicht").asBoolean(false))
                .put("bestaetigungsfrist", Beschwerderegeln.bestaetigungsfrist(heute()).toString());
        LocalDate ab = Datum.plusMonate(heute(), -Beschwerderegeln.WIEDERHOLUNG_MONATE);
        ArrayNode fruehere = json.createArrayNode();
        for (ObjectNode x : repo.servicevorgaengeVon(kundenId)) {
            if (Beschwerderegeln.istBeschwerde(x) && !datum(t(x, "erstellt")).isBefore(ab)) fruehere.add(t(x, "nummer"));
        }
        if (!fruehere.isEmpty()) bs.putObject("wiederholung").put("anzahl", fruehere.size()).set("nummern", fruehere);
        return bs;
    }

    /**
     * Beschwerdeangaben für die Anzeige. Die betroffene Person (bei Beschwerden über Mitarbeitende) sieht nur das Beschwerdemanagement
     * und – nach Weitergabe – die benannte Teamleitung.
     */
    ObjectNode beschwerdeAnsicht(ObjectNode v, Benutzer b) {
        JsonNode bs = v.path("beschwerde");
        ObjectNode o = json.createObjectNode();
        bs.properties().forEach(e -> {
            if (Beschwerderegeln.SICHTBARE_FELDER.contains(e.getKey())) o.set(e.getKey(), e.getValue().deepCopy());
        });
        o.put("kategorieText", Beschwerderegeln.KATEGORIEN.getOrDefault(t(bs, "kategorie"), ""));
        o.put("kanalText", Kontaktregeln.KANAELE.getOrDefault(t(bs, "kanal"), ""));
        o.put("ursacheText", Beschwerderegeln.URSACHEN.getOrDefault(t(bs, "ursache"), ""));
        if (bs.path("loesung").isObject()) {
            ((ObjectNode) o.path("loesung")).put("ergebnisText", Beschwerderegeln.ERGEBNISSE.getOrDefault(t(bs.path("loesung"), "ergebnis"), ""));
        }
        if (bs.path("bestaetigung").isObject()) {
            ((ObjectNode) o.path("bestaetigung")).put("wegText", Beschwerderegeln.BESTAETIGUNGSWEGE.getOrDefault(t(bs.path("bestaetigung"), "weg"),
                    Kontaktregeln.VERSANDKANAELE.getOrDefault(t(bs.path("bestaetigung"), "weg"), t(bs.path("bestaetigung"), "weg"))));
        }
        boolean offen = !abgeschlossen(v);
        String frist = t(bs, "bestaetigungsfrist");
        o.put("bestaetigungUeberfaellig", offen && !bs.path("bestaetigung").isObject() && !frist.isEmpty() && heute().isAfter(LocalDate.parse(frist)));
        o.set("fehlt", json.valueToTree(Beschwerderegeln.fehltZumAbschluss(v)));
        String betroffen = t(bs, "betroffenId");
        boolean bm = Beschwerderegeln.beschwerdemanagement(b);
        boolean empfaenger = b != null && b.id.equals(t(bs.path("weitergabe"), "anId"));
        o.put("betrifftPerson", !betroffen.isEmpty());
        if (!betroffen.isEmpty() && (bm || empfaenger)) o.put("betroffenId", betroffen).put("betroffenName", name(betroffen));
        o.putObject("rechte").put("aendern", offen).put("betroffen", bm && offen).put("weitergeben", bm && !betroffen.isEmpty() && !bs.path("weitergabe").isObject());
        return o;
    }

    // ------------------------------------------------------------------ Kataloge

    /** Mitarbeitende, denen Vorgänge zugewiesen werden können; das Beschwerdemanagement nur bei Beschwerden ({@code nurBeschwerden}). */
    private ArrayNode zuweisbare(boolean mitBeschwerdemanagement) {
        ArrayNode a = json.createArrayNode();
        List<String> rollen = mitBeschwerdemanagement ? List.of(Benutzer.BESCHWERDEMANAGEMENT, Benutzer.KUNDENBERATER, Benutzer.SERVICECENTER, Benutzer.TEAMLEITER)
                : List.of(Benutzer.KUNDENBERATER, Benutzer.SERVICECENTER, Benutzer.TEAMLEITER);
        for (String r : rollen) {
            for (Benutzer x : benutzer.mitRolle(r)) {
                if (x.gesperrt) continue;
                a.addObject().put("id", x.id).put("name", x.vollerName()).put("rolle", x.rolle).put("leistungsbezug", Vorgangsregeln.zuweisbar(x, true))
                        .put("nurBeschwerden", Benutzer.BESCHWERDEMANAGEMENT.equals(x.rolle));
            }
        }
        return a;
    }

    /** Kurzansichten aller für die Person sichtbaren Vorgänge (Service-Dashboard, Aufgabenverteilung im Servicecenter). */
    public List<ObjectNode> kurzansichten(Benutzer b) {
        pruefen();
        Map<String, ObjectNode> arten = arten();
        Map<String, ObjectNode> wf = workflows();
        List<ObjectNode> l = new ArrayList<>();
        for (ObjectNode v : repo.servicevorgaenge()) if (sichtbar(v, b)) l.add(kurz(v, arten, wf));
        return l;
    }

    public ObjectNode kataloge(Benutzer b) {
        boolean leistung = Kundenregeln.leistungsbezug(b);
        ObjectNode o = json.createObjectNode();
        ArrayNode arten = o.putArray("arten");
        for (ObjectNode a : arten().values()) {
            if (!leistung && a.path("leistungsbezug").asBoolean(false)) continue;
            if (Beschwerderegeln.beschwerdemanagement(b) && !Beschwerderegeln.ART.equals(t(a, "code"))) continue;
            arten.add(a.deepCopy());
        }
        ArrayNode wf = o.putArray("workflows");
        workflows().values().forEach(w -> wf.add(w.deepCopy()));
        o.set("prioritaeten", json.valueToTree(Vorgangsregeln.PRIORITAETEN));
        o.set("abteilungen", json.valueToTree(Kontaktregeln.ABTEILUNGEN));
        o.set("schritttypen", json.valueToTree(Vorgangsregeln.SCHRITTTYPEN));
        o.set("bedingungen", json.valueToTree(Vorgangsregeln.BEDINGUNGEN));
        o.set("einheiten", json.valueToTree(Vorgangsregeln.EINHEITEN));
        o.set("stufen", json.valueToTree(Vorgangsregeln.STUFEN));
        o.set("mitarbeitende", zuweisbare(true));
        o.putObject("rechte").put("leistungsbezug", leistung).put("teamleitung", Vorgangsregeln.teamleitung(b))
                .put("konfigurieren", b != null && Benutzer.CRM_ADMINISTRATOR.equals(b.rolle)).put("bearbeiten", Vorgangsregeln.bearbeitet(b));
        o.putObject("grenzen").put("titel", Vorgangsregeln.MAX_TITEL).put("text", Vorgangsregeln.MAX_TEXT).put("kommentar", Vorgangsregeln.MAX_KOMMENTAR)
                .put("fristArbeitstage", Vorgangsregeln.MAX_FRIST_ARBEITSTAGE).put("schritteMin", Vorgangsregeln.MIN_SCHRITTE).put("schritteMax", Vorgangsregeln.MAX_SCHRITTE);
        return o;
    }

    // ------------------------------------------------------------------ Ansichten

    private boolean eskalationOffen(ObjectNode v) {
        for (JsonNode e : v.path("eskalationen")) if (e.path("stufe").asInt() >= 1 && !e.path("quittiert").isObject()) return true;
        return false;
    }

    private boolean hinweisOffen(ObjectNode v) {
        int runde = v.path("eskalationsrunde").asInt(0);
        for (JsonNode e : v.path("eskalationen")) if (e.path("stufe").asInt() == 0 && e.path("runde").asInt(0) == runde && !abgeschlossen(v)) return true;
        return false;
    }

    /** Kurzansicht für Listen (Arbeitskorb, Übersicht, Kontakt). */
    ObjectNode kurz(ObjectNode v, Map<String, ObjectNode> arten, Map<String, ObjectNode> workflows) {
        ObjectNode o = json.createObjectNode();
        LocalDate heute = heute();
        for (String f : List.of("id", "nummer", "kundenId", "kundenName", "art", "titel", "prioritaet", "status", "abteilung", "bearbeiterId", "erstellt",
                "geaendert", "frist", "fachvorgangNummer")) {
            if (v.has(f)) o.set(f, v.get(f));
        }
        ObjectNode art = arten.get(t(v, "art"));
        o.put("artText", art == null ? t(v, "art") : t(art, "name"));
        o.put("prioritaetText", Vorgangsregeln.prioritaetText(t(v, "prioritaet")));
        ObjectNode w = workflows.get(t(v, "workflow"));
        JsonNode s = w == null ? null : schritt(w, t(v, "status"));
        o.put("schrittText", s == null ? t(v, "status") : t(s, "name")).put("schrittTyp", s == null ? "" : t(s, "typ"));
        o.put("abteilungText", Kontaktregeln.ABTEILUNGEN.getOrDefault(t(v, "abteilung"), t(v, "abteilung")));
        String bearbeiter = name(t(v, "bearbeiterId"));
        o.put("bearbeiter", bearbeiter);
        o.put("zustaendigText", bearbeiter.isEmpty() ? o.path("abteilungText").asString() + " – nicht zugewiesen" : bearbeiter + " (" + o.path("abteilungText").asString() + ")");
        boolean offen = !abgeschlossen(v);
        o.put("offen", offen).put("leistungsbezug", v.path("leistungsbezug").asBoolean(false));
        o.put("fristPausiert", offen && pausiert(v));
        boolean ueber = offen && !pausiert(v) && !t(v, "frist").isEmpty() && heute.isAfter(LocalDate.parse(t(v, "frist")));
        o.put("ueberfaellig", ueber);
        o.put("ueberfaelligArbeitstage", ueber ? Vorgangsregeln.arbeitstageZwischen(LocalDate.parse(t(v, "frist")), heute) : 0);
        o.put("eskalationsstufe", offen && eskalationOffen(v) ? v.path("eskalationsstufe").asInt(0) : 0);
        o.put("eskalationOffen", offen && eskalationOffen(v)).put("hinweisOffen", hinweisOffen(v));
        if (v.path("wiedervorlage").isObject()) {
            o.set("wiedervorlage", v.get("wiedervorlage"));
            o.put("wiedervorlageFaellig", offen && t(v.path("wiedervorlage"), "datum").compareTo(heute.toString()) <= 0);
        } else o.put("wiedervorlageFaellig", false);
        long auf = 0;
        for (JsonNode a : v.path("aufgaben")) if (!a.path("erledigt").asBoolean(false)) auf++;
        o.put("offeneAufgaben", auf);
        if (abgeschlossen(v)) o.put("abgeschlossenAm", t(v.path("abschluss"), "am"));
        return o;
    }

    // ------------------------------------------------------------------ Eskalation (ohne Zeitgeber, bei jeder Abfrage)

    private boolean regelGreift(ObjectNode regel, ObjectNode v, LocalDate heute, LocalDateTime jetzt) {
        if (!regel.path("aktiv").asBoolean(true)) return false;
        JsonNode arten = regel.path("arten");
        if (arten.isArray() && !arten.isEmpty()) {
            boolean passt = false;
            for (JsonNode a : arten) if (a.asString("").equals(t(v, "art"))) passt = true;
            if (!passt) return false;
        }
        String ab = t(regel, "prioritaetAb");
        if (!ab.isEmpty() && Vorgangsregeln.rang(t(v, "prioritaet")) < Vorgangsregeln.rang(ab)) return false;
        int wert = regel.path("wert").asInt(0);
        String frist = t(v, "frist");
        return switch (t(regel, "bedingung")) {
            case "FRIST_UEBERSCHRITTEN" -> !pausiert(v) && !frist.isEmpty() && heute.isAfter(LocalDate.parse(frist))
                    && Vorgangsregeln.arbeitstageZwischen(LocalDate.parse(frist), heute) >= wert;
            case "FRIST_LAEUFT_AB" -> !pausiert(v) && !frist.isEmpty() && !heute.isAfter(LocalDate.parse(frist))
                    && Vorgangsregeln.arbeitstageZwischen(heute, LocalDate.parse(frist)) <= wert;
            case "NICHT_ZUGEWIESEN" -> t(v, "bearbeiterId").isEmpty()
                    && Duration.between(LocalDateTime.parse(t(v, "erstellt").substring(0, 19)), jetzt).toHours() >= wert;
            case "OHNE_BEARBEITUNG" -> !pausiert(v)
                    && Vorgangsregeln.arbeitstageZwischen(datum(t(v, "geaendert").isEmpty() ? t(v, "erstellt") : t(v, "geaendert")), heute) >= wert;
            default -> false;
        };
    }

    /**
     * Wertet die Eskalationsregeln für alle offenen Vorgänge aus. Jede Regel greift je Vorgang einmal (nach einer Wiedereröffnung
     * erneut). Stufe 0 ist ein Hinweis an die zuständige Person, Stufe 1 und 2 gehen an die Teamleitung und können die Priorität erhöhen.
     */
    @Transactional
    public void pruefen() {
        List<ObjectNode> regeln = repo.konfiguration(REGEL);
        if (regeln.isEmpty()) return;
        LocalDate heute = heute();
        LocalDateTime jetzt = zeit.jetztLokal();
        for (ObjectNode v : repo.servicevorgaenge()) {
            if (abgeschlossen(v)) continue;
            int runde = v.path("eskalationsrunde").asInt(0);
            Set<String> schon = new HashSet<>();
            for (JsonNode e : v.path("eskalationen")) if (e.path("runde").asInt(0) == runde) schon.add(t(e, "regelId"));
            boolean geaendert = false;
            for (ObjectNode r : regeln) {
                String rid = t(r, "id");
                if (schon.contains(rid) || !regelGreift(r, v, heute, jetzt)) continue;
                int stufe = r.path("stufe").asInt(1);
                v.withArray("eskalationen").addObject().put("regelId", rid).put("regel", t(r, "name")).put("stufe", stufe).put("runde", runde)
                        .put("am", zeit.jetztIso());
                String text;
                if (stufe == 0) {
                    text = "Hinweis: " + t(r, "name");
                } else {
                    v.put("eskalationsstufe", Math.max(stufe, v.path("eskalationsstufe").asInt(0)));
                    text = "Eskalation Stufe " + stufe + " an die Teamleitung: " + t(r, "name");
                    if (r.path("prioritaetErhoehen").asBoolean(false) && !"DRINGEND".equals(t(v, "prioritaet"))) {
                        String neu = Vorgangsregeln.hoeher(t(v, "prioritaet"));
                        text += "; Priorität " + Vorgangsregeln.prioritaetText(t(v, "prioritaet")) + " → " + Vorgangsregeln.prioritaetText(neu);
                        v.put("prioritaet", neu);
                    }
                }
                verlauf(v, text, null);
                protokoll(t(v, "id"), stufe == 0 ? "HINWEIS" : "ESKALIERT", null, text);
                geaendert = true;
            }
            if (geaendert) repo.servicevorgangSpeichern(v);
        }
    }

    // ------------------------------------------------------------------ Arbeitskorb

    public static final Map<String, String> ANSICHTEN = Map.of("MEINE", "Meine Vorgänge", "UNZUGEWIESEN", "Nicht zugewiesen", "OFFEN", "Alle offenen",
            "UEBERFAELLIG", "Überfällig", "ESKALIERT", "Eskaliert", "WIEDERVORLAGE", "Wiedervorlage fällig", "ABGESCHLOSSEN", "Abgeschlossen", "ALLE", "Alle");

    @Transactional
    public ObjectNode liste(Benutzer b, String ansicht, String art, String prioritaet, String abteilung, String bearbeiterId, String q) {
        pruefen();
        String a = ansicht == null || ansicht.isEmpty() ? "MEINE" : ansicht;
        if (!ANSICHTEN.containsKey(a)) throw new ApiFehler(400, "Unbekannte Ansicht.", "ansicht");
        Map<String, ObjectNode> arten = arten();
        Map<String, ObjectNode> wf = workflows();
        List<ObjectNode> alle = new ArrayList<>();
        for (ObjectNode v : repo.servicevorgaenge()) if (sichtbar(v, b)) alle.add(v);
        List<ObjectNode> kurz = alle.stream().map(v -> kurz(v, arten, wf)).toList();
        Predicate<ObjectNode> meine = k -> k.path("offen").asBoolean() && b.id.equals(t(k, "bearbeiterId"));
        Map<String, Predicate<ObjectNode>> filter = Map.of(
                "MEINE", meine,
                "UNZUGEWIESEN", k -> k.path("offen").asBoolean() && t(k, "bearbeiterId").isEmpty(),
                "OFFEN", k -> k.path("offen").asBoolean(),
                "UEBERFAELLIG", k -> k.path("ueberfaellig").asBoolean(),
                "ESKALIERT", k -> k.path("eskalationOffen").asBoolean(),
                "WIEDERVORLAGE", k -> k.path("wiedervorlageFaellig").asBoolean(),
                "ABGESCHLOSSEN", k -> !k.path("offen").asBoolean(),
                "ALLE", k -> true);
        String such = q == null ? "" : q.strip().toLowerCase(Locale.ROOT);
        List<ObjectNode> treffer = kurz.stream().filter(filter.get(a))
                .filter(k -> art == null || art.isEmpty() || art.equals(t(k, "art")))
                .filter(k -> prioritaet == null || prioritaet.isEmpty() || prioritaet.equals(t(k, "prioritaet")))
                .filter(k -> abteilung == null || abteilung.isEmpty() || abteilung.equals(t(k, "abteilung")))
                .filter(k -> bearbeiterId == null || bearbeiterId.isEmpty() || bearbeiterId.equals(t(k, "bearbeiterId")))
                .filter(k -> such.isEmpty() || String.join(" ", t(k, "nummer"), t(k, "kundenName"), t(k, "kundenId"), t(k, "titel"), t(k, "fachvorgangNummer"),
                        t(k, "artText")).toLowerCase(Locale.ROOT).contains(such))
                .sorted("ABGESCHLOSSEN".equals(a)
                        ? Comparator.comparing((ObjectNode k) -> t(k, "abgeschlossenAm")).reversed()
                        : Comparator.comparing((ObjectNode k) -> !k.path("eskalationOffen").asBoolean())
                        .thenComparing(k -> t(k, "frist").isEmpty() ? "9999" : t(k, "frist"))
                        .thenComparing(k -> -Vorgangsregeln.rang(t(k, "prioritaet"))))
                .toList();
        ObjectNode o = json.createObjectNode();
        o.put("ansicht", a);
        o.set("vorgaenge", json.valueToTree(treffer));
        ObjectNode z = o.putObject("zaehler");
        filter.forEach((k, p) -> z.put(k, kurz.stream().filter(p).count()));
        // Offene Aufgaben der angemeldeten Person über alle sichtbaren Vorgänge
        ArrayNode auf = o.putArray("aufgaben");
        for (ObjectNode v : alle) {
            if (abgeschlossen(v)) continue;
            for (JsonNode x : v.path("aufgaben")) {
                if (x.path("erledigt").asBoolean(false) || !b.id.equals(t(x, "zustaendigId"))) continue;
                ObjectNode e = ((ObjectNode) x).deepCopy();
                e.put("vorgangId", t(v, "id")).put("nummer", t(v, "nummer")).put("kundenName", t(v, "kundenName"));
                e.put("ueberfaellig", !t(x, "faellig").isEmpty() && t(x, "faellig").compareTo(heute().toString()) < 0);
                auf.add(e);
            }
        }
        return o;
    }

    /** Vorgänge einer Person für die Versichertenübersicht (offen / abgeschlossen) in der Sicht der Rolle. */
    @Transactional
    public ObjectNode vonKunde(String kundenId, Benutzer b) {
        Map<String, ObjectNode> arten = arten();
        Map<String, ObjectNode> wf = workflows();
        ObjectNode o = json.createObjectNode();
        ArrayNode offen = o.putArray("offen"), zu = o.putArray("abgeschlossen");
        int verborgen = 0;
        for (ObjectNode v : repo.servicevorgaengeVon(kundenId)) {
            if (!sichtbar(v, b)) {
                verborgen++;
                continue;
            }
            (abgeschlossen(v) ? zu : offen).add(kurz(v, arten, wf));
        }
        o.put("mitLeistungsbezugAusgeblendet", verborgen);
        return o;
    }

    /** Offene Vorgänge einer Person zur Auswahl in einem Kontakt (Form wie die Vorgangsauswahl im Kontaktcenter). */
    List<ObjectNode> offeneFuerKontakt(String kundenId, Benutzer b) {
        Map<String, ObjectNode> arten = arten();
        Map<String, ObjectNode> wf = workflows();
        List<ObjectNode> l = new ArrayList<>();
        for (ObjectNode v : repo.servicevorgaengeVon(kundenId)) {
            if (abgeschlossen(v) || (b != null && !sichtbar(v, b))) continue;
            ObjectNode k = kurz(v, arten, wf);
            l.add(json.createObjectNode().put("id", t(v, "id")).put("nummer", t(v, "nummer")).put("typText", t(k, "artText")).put("titel", t(v, "titel"))
                    .put("statusText", t(k, "schrittText")).put("offen", true));
        }
        return l;
    }

    /** Offener Vorgang der Person mit dieser Nummer (VG-…) oder mit diesem Fachvorgang (VP-…) – für die automatische Verknüpfung. */
    Optional<ObjectNode> offenerVorgangZuNummer(String kundenId, String nummer) {
        return repo.servicevorgaengeVon(kundenId).stream().filter(v -> !abgeschlossen(v))
                .filter(v -> nummer.equals(t(v, "nummer")) || nummer.equals(t(v, "fachvorgangNummer"))).findFirst();
    }

    /**
     * Ergänzt die Versichertenübersicht um die CRM-Vorgänge, deren offene Aufgaben und Wiedervorlagen sowie die Bearbeitenden als
     * Ansprechpartner. Die Übersicht selbst kennt die CRM-Vorgänge nicht (keine zyklische Abhängigkeit).
     */
    @Transactional
    public ObjectNode inUebersicht(ObjectNode u, Benutzer b) {
        pruefen();
        String kundenId = t(u, "kundenId");
        u.set("servicevorgaenge", vonKunde(kundenId, b));
        // Beschwerdehistorie: Beschwerden des Beschwerdemanagements neben den Beschwerden aus dem Portal
        Map<String, ObjectNode> arten = arten();
        Map<String, ObjectNode> wf = workflows();
        ArrayNode beschwerden = u.withArray("beschwerden");
        for (ObjectNode v : repo.servicevorgaengeVon(kundenId)) {
            if (!Beschwerderegeln.istBeschwerde(v) || !sichtbar(v, b)) continue;
            ObjectNode k = kurz(v, arten, wf);
            String kat = Beschwerderegeln.KATEGORIEN.getOrDefault(t(v.path("beschwerde"), "kategorie"), "");
            ObjectNode e = beschwerden.addObject();
            e.put("id", t(v, "id")).put("nummer", t(v, "nummer")).put("typ", Beschwerderegeln.ART).put("typText", "Beschwerde" + (kat.isEmpty() ? "" : " – " + kat))
                    .put("titel", t(v, "titel")).put("status", t(v, "status")).put("statusText", t(k, "schrittText")).put("offen", k.path("offen").asBoolean())
                    .put("erstelltAm", t(v, "erstellt")).put("geaendertAm", t(v, "geaendert")).put("team", t(k, "abteilungText")).put("geschuetzt", false).put("crm", true);
            if (!t(k, "bearbeiter").isEmpty()) e.put("bearbeiter", t(k, "bearbeiter"));
            if (k.path("offen").asBoolean() && !t(v, "frist").isEmpty()) e.put("frist", t(v, "frist"));
        }
        ArrayNode aufgaben = u.withArray("aufgaben");
        String heute = heute().toString();
        List<String> schon = new ArrayList<>();
        u.path("ansprechpartner").forEach(a -> schon.add(t(a, "name")));
        for (ObjectNode v : repo.servicevorgaengeVon(kundenId)) {
            if (abgeschlossen(v) || !sichtbar(v, b)) continue;
            for (JsonNode a : v.path("aufgaben")) {
                if (a.path("erledigt").asBoolean(false)) continue;
                String f = t(a, "faellig").isEmpty() ? t(v, "frist") : t(a, "faellig");
                aufgaben.addObject().put("art", "AUFGABE").put("datum", f).put("text", t(a, "text") + " (" + t(v, "nummer") + ")")
                        .put("zustaendig", name(t(a, "zustaendigId")).isEmpty() ? "Team" : name(t(a, "zustaendigId"))).put("vorgangId", t(v, "id"))
                        .put("ueberfaellig", !f.isEmpty() && f.compareTo(heute) < 0);
            }
            if (v.path("wiedervorlage").isObject()) {
                JsonNode w = v.path("wiedervorlage");
                aufgaben.addObject().put("art", "WIEDERVORLAGE").put("datum", t(w, "datum")).put("text", t(w, "text") + " (" + t(v, "nummer") + ")")
                        .put("zustaendig", name(t(v, "bearbeiterId")).isEmpty() ? "Team" : name(t(v, "bearbeiterId"))).put("vorgangId", t(v, "id"))
                        .put("ueberfaellig", t(w, "datum").compareTo(heute) < 0);
            }
            String bearb = name(t(v, "bearbeiterId"));
            if (!bearb.isEmpty() && !schon.contains(bearb)) {
                schon.add(bearb);
                u.withArray("ansprechpartner").addObject().put("rolle", "Bearbeitung " + t(v, "nummer")).put("name", bearb).put("team", "Kundenservice");
            }
        }
        List<JsonNode> sortiert = new ArrayList<>();
        aufgaben.forEach(sortiert::add);
        sortiert.sort(Comparator.comparing((JsonNode e) -> t(e, "datum")));
        aufgaben.removeAll();
        sortiert.forEach(aufgaben::add);
        return u;
    }

    // ------------------------------------------------------------------ Detail

    @Transactional
    public ObjectNode detail(String id, Benutzer b) {
        pruefen();
        ObjectNode v = vorgangOderFehler(id, b);
        boolean leistung = Kundenregeln.leistungsbezug(b);
        Map<String, ObjectNode> arten = arten();
        Map<String, ObjectNode> wf = workflows();
        ObjectNode o = kurz(v, arten, wf);
        for (String f : List.of("beschreibung", "workflow", "erstelltVon", "quelle", "fachvorgangId", "abschluss", "fristManuell", "fristPausiertSeit", "pausiertTage")) {
            if (v.has(f)) o.set(f, v.get(f));
        }
        ObjectNode art = arten.get(t(v, "art"));
        if (art != null) o.put("rechtsgrundlage", t(art, "rechtsgrundlage")).put("grundfrist", art.path("fristArbeitstage").asInt());
        ObjectNode w = wf.get(t(v, "workflow"));
        ArrayNode schritte = o.putArray("schritte");
        int akt = w == null ? -1 : index(w, t(v, "status"));
        if (w != null) {
            List<JsonNode> s = schritte(w);
            o.put("workflowText", t(w, "name"));
            for (int i = 0; i < s.size(); i++) {
                ObjectNode x = ((ObjectNode) s.get(i)).deepCopy();
                x.put("zustand", i < akt ? "ERLEDIGT" : i == akt ? "AKTUELL" : "OFFEN");
                schritte.add(x);
            }
            ArrayNode weiter = o.putArray("weiter"), zurueck = o.putArray("zurueck");
            if (!abgeschlossen(v) && akt >= 0) {
                for (int i = akt + 1; i < s.size(); i++) {
                    if ("ABSCHLUSS".equals(t(s.get(i), "typ"))) break;
                    weiter.add(t(s.get(i), "code"));
                    if (!s.get(i).path("optional").asBoolean(false)) break;
                }
                for (int i = 0; i < akt; i++) zurueck.add(t(s.get(i), "code"));
            }
        }
        for (String f : List.of("aufgaben", "kommentare", "dokumente", "verlauf", "eskalationen", "wiedereroeffnungen")) {
            o.set(f, v.has(f) ? v.get(f).deepCopy() : json.createArrayNode());
        }
        for (JsonNode a : o.path("aufgaben")) {
            ((ObjectNode) a).put("zustaendig", name(t(a, "zustaendigId")));
            ((ObjectNode) a).put("ueberfaellig", !a.path("erledigt").asBoolean(false) && !t(a, "faellig").isEmpty() && t(a, "faellig").compareTo(heute().toString()) < 0);
        }
        // Verfügbare Dokumente der Person (noch nicht zugeordnet)
        Set<String> zugeordnet = new HashSet<>();
        v.path("dokumente").forEach(d -> zugeordnet.add(t(d, "ref")));
        ArrayNode verf = o.putArray("verfuegbareDokumente");
        try {
            for (ObjectNode d : uebersicht.dokumenteVon(t(v, "kundenId"), leistung)) if (!zugeordnet.contains(t(d, "ref"))) verf.add(d);
        } catch (ApiFehler e) {
            // Person nicht (mehr) vorhanden: keine Auswahl
        }
        // Fachvorgang (Portal-Antrag) live aus dem Fachsystem, nur anzeigen
        ArrayNode fachAuswahl = o.putArray("fachvorgaenge");
        try {
            for (ObjectNode f : uebersicht.vorgaengeVon(t(v, "kundenId"), leistung)) {
                if (f.path("offen").asBoolean(false) || t(f, "id").equals(t(v, "fachvorgangId"))) fachAuswahl.add(f);
                if (t(f, "id").equals(t(v, "fachvorgangId"))) o.set("fachvorgang", f);
            }
        } catch (ApiFehler e) {
            // ohne Konto keine Portal-Anträge
        }
        // Kontakte zum Vorgang (Kontaktcenter)
        ArrayNode kontakte = o.putArray("kontakte");
        for (ObjectNode c : repo.kontakteZumVorgang(t(v, "id"))) {
            boolean geschuetzt = Kontaktregeln.leistungsbezogen(c) && !leistung;
            kontakte.addObject().put("id", t(c, "id")).put("kanal", t(c, "kanal")).put("kanalText", Kontaktregeln.KANAELE.getOrDefault(t(c, "kanal"), t(c, "kanal")))
                    .put("richtung", t(c, "richtung")).put("eingang", t(c, "eingang")).put("betreff", geschuetzt ? Kontaktregeln.GESCHUETZT : t(c, "betreff"))
                    .put("statusText", Kontaktregeln.STATUS.getOrDefault(t(c, "status"), t(c, "status")));
        }
        boolean offen = !abgeschlossen(v);
        boolean beschwerde = Beschwerderegeln.istBeschwerde(v);
        ArrayNode mit = zuweisbare(beschwerde);
        if (beschwerde) {
            String betroffen = t(v.path("beschwerde"), "betroffenId");
            for (int i = mit.size() - 1; i >= 0; i--) if (betroffen.equals(t(mit.get(i), "id"))) mit.remove(i);
            o.set("beschwerde", beschwerdeAnsicht(v, b));
        }
        o.set("mitarbeitende", mit);
        o.putObject("rechte").put("bearbeiten", offen).put("teamleitung", Vorgangsregeln.teamleitung(b))
                .put("fristAendern", offen && leitet(v, b)).put("quittieren", offen && leitet(v, b) && eskalationOffen(v))
                .put("wiedereroeffnen", !offen);
        revision.revisionEintragen(VORGANG, t(v, "id"), "ANGESEHEN", b, "Vorgang aufgerufen", null);
        return o;
    }

    // ------------------------------------------------------------------ Anlegen

    @Transactional
    public ObjectNode anlegen(JsonNode d, Benutzer b) {
        String kundenId = pflicht(d, "kundenId", 40, "Die Kunden-ID", "Bitte wählen Sie die Person.");
        Person p;
        try {
            p = uebersicht.person(kundenId);
        } catch (ApiFehler e) {
            throw new ApiFehler(400, "Zu dieser Kunden-ID gibt es keinen Eintrag.", "kundenId");
        }
        String artCode = t(d, "art");
        ObjectNode art = arten().get(artCode);
        if (art == null || !art.path("aktiv").asBoolean(true)) throw new ApiFehler(400, "Bitte wählen Sie die Vorgangsart.", "art");
        boolean leistungsbezug = art.path("leistungsbezug").asBoolean(false);
        boolean beschwerde = Beschwerderegeln.ART.equals(artCode);
        if (Beschwerderegeln.beschwerdemanagement(b) && !beschwerde) {
            throw new ApiFehler(403, "Das Beschwerdemanagement legt nur Beschwerden an.", "art", "NUR_BESCHWERDEN");
        }
        if (leistungsbezug && !Kundenregeln.leistungsbezug(b)) {
            throw new ApiFehler(403, "Vorgänge mit Leistungsbezug legt die Kundenberatung an.", "art", "KEIN_LEISTUNGSBEZUG");
        }
        String titel = pflicht(d, "titel", Vorgangsregeln.MAX_TITEL, "Der Titel", "Bitte geben Sie einen Titel an.");
        String beschreibung = text(d, "beschreibung", Vorgangsregeln.MAX_TEXT, "Die Beschreibung");
        String prio = t(d, "prioritaet").isEmpty() ? "NORMAL" : t(d, "prioritaet");
        if (!Vorgangsregeln.PRIORITAETEN.containsKey(prio)) throw new ApiFehler(400, "Bitte wählen Sie die Priorität.", "prioritaet");
        ObjectNode bs = beschwerde ? beschwerdeErfassen(d, p.kundenId()) : null;
        String prioHinweis = "";
        if (bs != null && (bs.path("aufsicht").asBoolean(false) || bs.has("wiederholung")) && Vorgangsregeln.rang(prio) < Vorgangsregeln.rang("HOCH")) {
            prioHinweis = "; Priorität " + Vorgangsregeln.prioritaetText(prio) + " → Hoch (" + (bs.path("aufsicht").asBoolean(false) ? "Aufsichtsbeschwerde" : "Wiederholungsbeschwerde") + ")";
            prio = "HOCH";
        }
        String abteilung = t(d, "abteilung").isEmpty() ? t(art, "abteilung") : t(d, "abteilung");
        if (!Kontaktregeln.ABTEILUNGEN.containsKey(abteilung)) throw new ApiFehler(400, "Bitte wählen Sie die Abteilung.", "abteilung");
        ObjectNode wf = workflows().get(t(art, "workflow"));
        if (wf == null) throw new ApiFehler(409, "Für diese Vorgangsart ist kein Workflow hinterlegt.", "art", "WORKFLOW_FEHLT");

        ObjectNode v = json.createObjectNode();
        String nummer = repo.naechsteVorgangsnummer(heute().getYear());
        v.put("id", nummer).put("nummer", nummer).put("kundenId", p.kundenId()).put("kundenName", p.name()).put("art", artCode).put("titel", titel)
                .put("beschreibung", beschreibung).put("prioritaet", prio).put("abteilung", abteilung).put("workflow", t(wf, "code"))
                .put("status", t(schritte(wf).get(0), "code")).put("leistungsbezug", leistungsbezug).put("erstellt", zeit.jetztIso())
                .put("erstelltVon", b.vollerName()).put("geaendert", zeit.jetztIso()).put("pausiertTage", 0).put("eskalationsrunde", 0);
        v.put("frist", frist(v, art));
        String bid = t(d, "bearbeiterId");
        if (!bid.isEmpty()) v.put("bearbeiterId", zustaendig(bid, leistungsbezug, beschwerde, "bearbeiterId").id);
        if (bs != null) v.set("beschwerde", bs);
        String fid = t(d, "fachvorgangId");
        if (!fid.isEmpty()) fachvorgangSetzen(v, fid, b);
        verlauf(v, "Vorgang angelegt: " + t(art, "name") + ", Priorität " + Vorgangsregeln.prioritaetText(prio) + ", Frist " + Datum.format(t(v, "frist"))
                + (bid.isEmpty() ? "" : ", zugewiesen an " + name(bid)) + prioHinweis, b);
        if (bs != null && bs.has("wiederholung")) {
            verlauf(v, "Wiederholungsbeschwerde: " + bs.path("wiederholung").path("anzahl").asInt() + " frühere Beschwerde(n) in "
                    + Beschwerderegeln.WIEDERHOLUNG_MONATE + " Monaten (" + String.join(", ", textListe(bs.path("wiederholung").path("nummern"))) + ")", null);
        }
        String kontaktId = t(d, "kontaktId");
        if (!kontaktId.isEmpty()) {
            ObjectNode c = repo.kontakt(kontaktId).orElseThrow(() -> new ApiFehler(400, "Diesen Kontakt gibt es nicht.", "kontaktId"));
            if (!p.kundenId().equals(t(c, "kundenId"))) throw new ApiFehler(400, "Der Kontakt gehört zu einer anderen Person.", "kontaktId");
            v.putObject("quelle").put("kontaktId", kontaktId).put("kanal", t(c, "kanal"));
            if (bs != null) {
                if (t(bs, "kanal").isEmpty()) bs.put("kanal", t(c, "kanal"));
                if (c.path("eingangsbestaetigung").isObject()) {
                    JsonNode eb = c.path("eingangsbestaetigung");
                    bs.putObject("bestaetigung").put("am", t(eb, "am")).put("weg", t(eb, "kanal")).put("von", "Kontaktcenter").put("quelle", "Kontakt " + kontaktId);
                }
            }
            c.put("vorgangId", nummer).put("vorgangNummer", nummer);
            c.withArray("verlauf").addObject().put("zeitpunkt", zeit.jetztIso()).put("status", t(c, "status"))
                    .put("text", "Vorgang " + nummer + " angelegt und verknüpft").put("von", b.vollerName());
            repo.kontaktSpeichern(c);
            revision.revisionEintragen("KONTAKT", kontaktId, "ZUGEORDNET", b, "Mit neuem Vorgang " + nummer + " verknüpft", null);
        }
        repo.servicevorgangSpeichern(v);
        protokoll(nummer, "ANGELEGT", b, "Vorgang " + nummer + " angelegt (" + t(art, "name") + ") für " + p.kundenId());
        return detail(nummer, b);
    }

    private void fachvorgangSetzen(ObjectNode v, String fid, Benutzer b) {
        ObjectNode f = uebersicht.vorgaengeVon(t(v, "kundenId"), true).stream().filter(x -> fid.equals(t(x, "id"))).findFirst()
                .orElseThrow(() -> new ApiFehler(400, "Dieser Antrag gehört nicht zu der Person.", "fachvorgangId"));
        v.put("fachvorgangId", fid).put("fachvorgangNummer", t(f, "nummer"));
    }

    // ------------------------------------------------------------------ Bearbeitung

    /** Nächster Workflow-Schritt (optionale Schritte dürfen übersprungen werden) oder zurück zu einem früheren Schritt (mit Begründung). */
    @Transactional
    public ObjectNode schritt(String id, JsonNode d, Benutzer b) {
        ObjectNode v = offenerVorgang(id, b);
        ObjectNode w = workflowVon(v);
        String ziel = t(d, "schritt");
        String begruendung = text(d, "begruendung", Vorgangsregeln.MAX_KOMMENTAR, "Die Begründung");
        int von = index(w, t(v, "status")), nach = index(w, ziel);
        if (nach < 0) throw new ApiFehler(400, "Diesen Schritt gibt es im Workflow nicht.", "schritt");
        if (nach == von) throw new ApiFehler(409, "Der Vorgang steht bereits in diesem Schritt.", "schritt", "SCHON_IM_SCHRITT");
        List<JsonNode> s = schritte(w);
        if ("ABSCHLUSS".equals(t(s.get(nach), "typ"))) {
            throw new ApiFehler(400, "Bitte schließen Sie den Vorgang mit einem Abschlussvermerk ab.", "schritt");
        }
        if (nach > von) {
            for (int i = von + 1; i < nach; i++) {
                if (!s.get(i).path("optional").asBoolean(false)) {
                    throw new ApiFehler(409, "Zuerst ist der Schritt „" + t(s.get(i), "name") + "“ dran.", "schritt", "SCHRITT_FEHLT");
                }
            }
        } else if (begruendung.isEmpty()) {
            throw new ApiFehler(400, "Bitte begründen Sie den Schritt zurück.", "begruendung");
        }
        String alt = t(s.get(von < 0 ? 0 : von), "name");
        // Frist ruht in Warteschritten: beim Verlassen um die angehaltenen Arbeitstage verlängern
        if (pausiert(v)) {
            int tage = Vorgangsregeln.arbeitstageZwischen(datum(t(v, "fristPausiertSeit")), heute());
            v.put("pausiertTage", v.path("pausiertTage").asInt(0) + tage);
            if (!t(v, "frist").isEmpty()) v.put("frist", Vorgangsregeln.plusArbeitstage(LocalDate.parse(t(v, "frist")), tage).toString());
            v.remove("fristPausiertSeit");
            if (tage > 0) verlauf(v, "Frist um " + tage + " Arbeitstag(e) verlängert (ruhte), neu " + Datum.format(t(v, "frist")), b);
        }
        v.put("status", ziel);
        if ("WARTET".equals(t(s.get(nach), "typ"))) v.put("fristPausiertSeit", heute().toString());
        bearbeitet(v);
        verlauf(v, "Schritt: " + alt + " → " + t(s.get(nach), "name") + (begruendung.isEmpty() ? "" : " (" + begruendung + ")"), b);
        repo.servicevorgangSpeichern(v);
        protokoll(id, "SCHRITT", b, alt + " → " + t(s.get(nach), "name"));
        return detail(id, b);
    }

    @Transactional
    public ObjectNode zuweisen(String id, JsonNode d, Benutzer b) {
        ObjectNode v = offenerVorgang(id, b);
        boolean leistung = v.path("leistungsbezug").asBoolean(false);
        List<String> teile = new ArrayList<>();
        if (d.has("abteilung")) {
            String a = t(d, "abteilung");
            if (!Kontaktregeln.ABTEILUNGEN.containsKey(a)) throw new ApiFehler(400, "Bitte wählen Sie die Abteilung.", "abteilung");
            if (!a.equals(t(v, "abteilung"))) {
                v.put("abteilung", a);
                teile.add("Abteilung " + Kontaktregeln.ABTEILUNGEN.get(a));
            }
        }
        if (d.has("bearbeiterId")) {
            String bid = t(d, "bearbeiterId");
            if (bid.isEmpty()) {
                if (!t(v, "bearbeiterId").isEmpty()) {
                    teile.add("Zuweisung an " + name(t(v, "bearbeiterId")) + " aufgehoben");
                    v.remove("bearbeiterId");
                }
            } else if (!bid.equals(t(v, "bearbeiterId"))) {
                Benutzer z = zustaendigFuer(v, bid, "bearbeiterId");
                v.put("bearbeiterId", z.id);
                teile.add("zugewiesen an " + z.vollerName());
            }
        }
        if (teile.isEmpty()) throw new ApiFehler(400, "Bitte wählen Sie eine neue Zuständigkeit.", "bearbeiterId");
        bearbeitet(v);
        String txt = String.join(", ", teile);
        verlauf(v, "Zuständigkeit: " + txt, b);
        repo.servicevorgangSpeichern(v);
        protokoll(id, "ZUGEWIESEN", b, txt);
        return detail(id, b);
    }

    @Transactional
    public ObjectNode prioritaet(String id, JsonNode d, Benutzer b) {
        ObjectNode v = offenerVorgang(id, b);
        String p = t(d, "prioritaet");
        if (!Vorgangsregeln.PRIORITAETEN.containsKey(p)) throw new ApiFehler(400, "Bitte wählen Sie die Priorität.", "prioritaet");
        if (p.equals(t(v, "prioritaet"))) throw new ApiFehler(409, "Der Vorgang hat bereits diese Priorität.", "prioritaet", "UNVERAENDERT");
        String begruendung = text(d, "begruendung", Vorgangsregeln.MAX_KOMMENTAR, "Die Begründung");
        if (Vorgangsregeln.rang(p) < Vorgangsregeln.rang(t(v, "prioritaet")) && begruendung.isEmpty()) {
            throw new ApiFehler(400, "Bitte begründen Sie, warum die Priorität sinkt.", "begruendung");
        }
        String alt = t(v, "prioritaet");
        v.put("prioritaet", p);
        String fristText = "";
        if (!v.path("fristManuell").asBoolean(false)) {
            v.put("frist", frist(v, arten().get(t(v, "art"))));
            fristText = ", Frist neu " + Datum.format(t(v, "frist"));
        }
        bearbeitet(v);
        verlauf(v, "Priorität " + Vorgangsregeln.prioritaetText(alt) + " → " + Vorgangsregeln.prioritaetText(p) + fristText + (begruendung.isEmpty() ? "" : " (" + begruendung + ")"), b);
        repo.servicevorgangSpeichern(v);
        protokoll(id, "PRIORITAET", b, Vorgangsregeln.prioritaetText(alt) + " → " + Vorgangsregeln.prioritaetText(p));
        return detail(id, b);
    }

    /** Frist von Hand setzen – nur die Teamleitung, mit Begründung, auf einen Arbeitstag ab heute. */
    @Transactional
    public ObjectNode frist(String id, JsonNode d, Benutzer b) {
        ObjectNode v = offenerVorgang(id, b);
        if (!leitet(v, b)) throw new ApiFehler(403, "Fristen ändert die Teamleitung.", null, "NUR_TEAMLEITUNG");
        LocalDate f;
        try {
            f = LocalDate.parse(t(d, "frist"));
        } catch (RuntimeException e) {
            throw new ApiFehler(400, "Bitte geben Sie die neue Frist an.", "frist");
        }
        if (f.isBefore(heute())) throw new ApiFehler(400, "Die Frist darf nicht in der Vergangenheit liegen.", "frist");
        if (!Kalender.istArbeitstag(f, Vorgangsregeln.LAND)) throw new ApiFehler(400, "Die Frist muss auf einen Arbeitstag fallen.", "frist");
        String begruendung = pflicht(d, "begruendung", Vorgangsregeln.MAX_KOMMENTAR, "Die Begründung", "Bitte begründen Sie die Friständerung.");
        String alt = t(v, "frist");
        v.put("frist", f.toString()).put("fristManuell", true);
        bearbeitet(v);
        verlauf(v, "Frist " + (alt.isEmpty() ? "–" : Datum.format(alt)) + " → " + Datum.format(f.toString()) + " (" + begruendung + ")", b);
        repo.servicevorgangSpeichern(v);
        protokoll(id, "FRIST", b, "Frist " + alt + " → " + f);
        return detail(id, b);
    }

    @Transactional
    public ObjectNode aufgabe(String id, JsonNode d, Benutzer b) {
        ObjectNode v = offenerVorgang(id, b);
        String txt = pflicht(d, "text", 500, "Die Aufgabe", "Bitte beschreiben Sie die Aufgabe.");
        ObjectNode a = json.createObjectNode();
        a.put("id", "a" + (v.path("aufgaben").size() + 1)).put("text", txt).put("angelegt", zeit.jetztIso()).put("von", b.vollerName()).put("erledigt", false);
        String zid = t(d, "zustaendigId");
        if (!zid.isEmpty()) a.put("zustaendigId", zustaendigFuer(v, zid, "zustaendigId").id);
        String f = t(d, "faellig");
        if (!f.isEmpty()) {
            try {
                if (LocalDate.parse(f).isBefore(heute())) throw new ApiFehler(400, "Das Fälligkeitsdatum darf nicht in der Vergangenheit liegen.", "faellig");
            } catch (java.time.format.DateTimeParseException e) {
                throw new ApiFehler(400, "Bitte geben Sie ein gültiges Datum an.", "faellig");
            }
            a.put("faellig", f);
        }
        v.withArray("aufgaben").add(a);
        bearbeitet(v);
        verlauf(v, "Aufgabe angelegt: " + txt + (zid.isEmpty() ? "" : " – " + name(zid)) + (f.isEmpty() ? "" : ", fällig " + Datum.format(f)), b);
        repo.servicevorgangSpeichern(v);
        protokoll(id, "AUFGABE", b, "Aufgabe angelegt");
        return detail(id, b);
    }

    @Transactional
    public ObjectNode aufgabeErledigt(String id, String aufgabeId, Benutzer b) {
        ObjectNode v = offenerVorgang(id, b);
        ObjectNode a = null;
        for (JsonNode x : v.path("aufgaben")) if (aufgabeId.equals(t(x, "id"))) a = (ObjectNode) x;
        if (a == null) throw new ApiFehler(404, "Diese Aufgabe gibt es nicht.", null, "NICHT_GEFUNDEN");
        if (a.path("erledigt").asBoolean(false)) throw new ApiFehler(409, "Die Aufgabe ist bereits erledigt.", null, "ERLEDIGT");
        a.put("erledigt", true).put("erledigtAm", zeit.jetztIso()).put("erledigtVon", b.vollerName());
        bearbeitet(v);
        verlauf(v, "Aufgabe erledigt: " + t(a, "text"), b);
        repo.servicevorgangSpeichern(v);
        protokoll(id, "AUFGABE", b, "Aufgabe erledigt");
        return detail(id, b);
    }

    @Transactional
    public ObjectNode kommentar(String id, JsonNode d, Benutzer b) {
        ObjectNode v = offenerVorgang(id, b);
        String txt = pflicht(d, "text", Vorgangsregeln.MAX_KOMMENTAR, "Der Kommentar", "Bitte geben Sie einen Kommentar ein.");
        v.withArray("kommentare").addObject().put("zeitpunkt", zeit.jetztIso()).put("von", b.vollerName()).put("text", txt);
        bearbeitet(v);
        verlauf(v, "Interner Kommentar", b);
        repo.servicevorgangSpeichern(v);
        protokoll(id, "KOMMENTAR", b, "Interner Kommentar");
        return detail(id, b);
    }

    @Transactional
    public ObjectNode wiedervorlage(String id, JsonNode d, Benutzer b) {
        ObjectNode v = offenerVorgang(id, b);
        if (d == null || t(d, "datum").isEmpty()) {
            if (!v.path("wiedervorlage").isObject()) throw new ApiFehler(409, "Es gibt keine Wiedervorlage.", null, "KEINE_WIEDERVORLAGE");
            v.remove("wiedervorlage");
            verlauf(v, "Wiedervorlage entfernt", b);
        } else {
            LocalDate dt;
            try {
                dt = LocalDate.parse(t(d, "datum"));
            } catch (RuntimeException e) {
                throw new ApiFehler(400, "Bitte geben Sie ein gültiges Datum an.", "datum");
            }
            if (!dt.isAfter(heute())) throw new ApiFehler(400, "Die Wiedervorlage liegt frühestens morgen.", "datum");
            String txt = pflicht(d, "text", 500, "Der Anlass", "Bitte geben Sie den Anlass der Wiedervorlage an.");
            v.putObject("wiedervorlage").put("datum", dt.toString()).put("text", txt).put("von", b.vollerName());
            verlauf(v, "Wiedervorlage am " + Datum.format(dt.toString()) + ": " + txt, b);
        }
        bearbeitet(v);
        repo.servicevorgangSpeichern(v);
        protokoll(id, "WIEDERVORLAGE", b, v.path("wiedervorlage").isObject() ? "Wiedervorlage " + t(v.path("wiedervorlage"), "datum") : "Wiedervorlage entfernt");
        return detail(id, b);
    }

    @Transactional
    public ObjectNode dokument(String id, JsonNode d, boolean zuordnen, Benutzer b) {
        ObjectNode v = offenerVorgang(id, b);
        String ref = pflicht(d, "ref", 200, "Die Referenz", "Bitte wählen Sie ein Dokument.");
        ArrayNode liste = v.withArray("dokumente");
        int pos = -1;
        for (int i = 0; i < liste.size(); i++) if (ref.equals(t(liste.get(i), "ref"))) pos = i;
        if (zuordnen) {
            if (pos >= 0) throw new ApiFehler(409, "Das Dokument ist bereits zugeordnet.", "ref", "SCHON_ZUGEORDNET");
            ObjectNode doc = uebersicht.dokumenteVon(t(v, "kundenId"), Kundenregeln.leistungsbezug(b)).stream().filter(x -> ref.equals(t(x, "ref"))).findFirst()
                    .orElseThrow(() -> new ApiFehler(400, "Dieses Dokument gehört nicht zu der Person.", "ref"));
            ObjectNode e = doc.deepCopy();
            e.put("zugeordnetAm", zeit.jetztIso()).put("zugeordnetVon", b.vollerName());
            liste.add(e);
            verlauf(v, "Dokument zugeordnet: " + t(doc, "name"), b);
        } else {
            if (pos < 0) throw new ApiFehler(404, "Dieses Dokument ist nicht zugeordnet.", null, "NICHT_GEFUNDEN");
            verlauf(v, "Dokumentzuordnung entfernt: " + t(liste.get(pos), "name"), b);
            liste.remove(pos);
        }
        bearbeitet(v);
        repo.servicevorgangSpeichern(v);
        protokoll(id, "DOKUMENT", b, (zuordnen ? "Dokument zugeordnet: " : "Dokument entfernt: ") + ref);
        return detail(id, b);
    }

    @Transactional
    public ObjectNode fachvorgang(String id, JsonNode d, Benutzer b) {
        ObjectNode v = offenerVorgang(id, b);
        String fid = t(d, "fachvorgangId");
        if (fid.isEmpty()) {
            if (!v.has("fachvorgangId")) throw new ApiFehler(409, "Es ist kein Antrag verknüpft.", null, "KEIN_FACHVORGANG");
            verlauf(v, "Verknüpfung mit Antrag " + t(v, "fachvorgangNummer") + " entfernt", b);
            v.remove(List.of("fachvorgangId", "fachvorgangNummer"));
        } else {
            fachvorgangSetzen(v, fid, b);
            verlauf(v, "Mit Antrag " + t(v, "fachvorgangNummer") + " verknüpft (Entscheidung im Fachsystem)", b);
        }
        bearbeitet(v);
        repo.servicevorgangSpeichern(v);
        protokoll(id, "FACHVORGANG", b, fid.isEmpty() ? "Antrag entfernt" : "Antrag " + t(v, "fachvorgangNummer"));
        return detail(id, b);
    }

    /** Abschluss mit Vermerk; offene Aufgaben müssen erledigt sein. Offene Eskalationen gelten damit als erledigt. */
    @Transactional
    public ObjectNode abschliessen(String id, JsonNode d, Benutzer b) {
        ObjectNode v = offenerVorgang(id, b);
        String vermerk = pflicht(d, "vermerk", Vorgangsregeln.MAX_KOMMENTAR, "Der Abschlussvermerk", "Bitte geben Sie einen Abschlussvermerk an.");
        for (JsonNode a : v.path("aufgaben")) {
            if (!a.path("erledigt").asBoolean(false)) throw new ApiFehler(409, "Bitte erledigen Sie zuerst die offenen Aufgaben.", null, "OFFENE_AUFGABEN");
        }
        boolean beschwerde = Beschwerderegeln.istBeschwerde(v);
        if (beschwerde) {
            List<String> fehlt = Beschwerderegeln.fehltZumAbschluss(v);
            if (!fehlt.isEmpty()) {
                throw new ApiFehler(409, "Zum Abschluss der Beschwerde fehlen: " + String.join(", ", fehlt) + ". Bitte ergänzen Sie sie unter „Beschwerde“.",
                        null, "BESCHWERDE_UNVOLLSTAENDIG");
            }
        }
        ObjectNode w = workflowVon(v);
        List<JsonNode> s = schritte(w);
        String alt = schritt(w, t(v, "status")) == null ? t(v, "status") : t(schritt(w, t(v, "status")), "name");
        v.put("status", t(s.get(s.size() - 1), "code"));
        v.remove("fristPausiertSeit");
        v.remove("wiedervorlage");
        v.putObject("abschluss").put("am", zeit.jetztIso()).put("von", b.vollerName()).put("vermerk", vermerk);
        for (JsonNode e : v.path("eskalationen")) {
            if (e.path("stufe").asInt() >= 1 && !e.path("quittiert").isObject()) {
                ((ObjectNode) e).putObject("quittiert").put("am", zeit.jetztIso()).put("von", b.vollerName()).put("massnahme", "Mit dem Abschluss erledigt");
            }
        }
        bearbeitet(v);
        verlauf(v, "Abgeschlossen (aus „" + alt + "“): " + vermerk, b);
        if (beschwerde) {
            String befragung = befragungen.einladen(v);
            if (befragung != null) verlauf(v, befragung, null);
        }
        repo.servicevorgangSpeichern(v);
        protokoll(id, "ABGESCHLOSSEN", b, "Vorgang abgeschlossen");
        return detail(id, b);
    }

    /** Wiedereröffnung mit Grund: zurück in den Bearbeitungsschritt, neue Frist ab heute, Eskalationsregeln greifen erneut. */
    @Transactional
    public ObjectNode wiedereroeffnen(String id, JsonNode d, Benutzer b) {
        ObjectNode v = vorgangOderFehler(id, b);
        if (!abgeschlossen(v)) throw new ApiFehler(409, "Der Vorgang ist noch offen.", null, "OFFEN");
        String grund = pflicht(d, "grund", Vorgangsregeln.MAX_KOMMENTAR, "Der Grund", "Bitte geben Sie den Grund der Wiedereröffnung an.");
        ObjectNode w = workflowVon(v);
        String ziel = null;
        for (JsonNode s : schritte(w)) if ("BEARBEITUNG".equals(t(s, "code"))) ziel = "BEARBEITUNG";
        if (ziel == null) for (JsonNode s : schritte(w)) if (ziel == null && "BEARBEITUNG".equals(t(s, "typ"))) ziel = t(s, "code");
        v.withArray("wiedereroeffnungen").addObject().put("am", zeit.jetztIso()).put("von", b.vollerName()).put("grund", grund)
                .set("abschluss", v.get("abschluss"));
        v.remove("abschluss");
        v.put("status", ziel).put("wiedereroeffnet", zeit.jetztIso()).put("pausiertTage", 0).put("fristManuell", false)
                .put("eskalationsrunde", v.path("eskalationsrunde").asInt(0) + 1).put("eskalationsstufe", 0);
        v.put("frist", frist(v, arten().get(t(v, "art"))));
        bearbeitet(v);
        verlauf(v, "Wiedereröffnet: " + grund + "; Frist " + Datum.format(t(v, "frist")), b);
        repo.servicevorgangSpeichern(v);
        protokoll(id, "WIEDEREROEFFNET", b, "Vorgang wiedereröffnet");
        return detail(id, b);
    }

    /** Teamleitung nimmt offene Eskalationen zur Kenntnis und hält die Maßnahme fest. */
    @Transactional
    public ObjectNode quittieren(String id, JsonNode d, Benutzer b) {
        ObjectNode v = offenerVorgang(id, b);
        if (!leitet(v, b)) throw new ApiFehler(403, "Eskalationen bearbeitet die Teamleitung.", null, "NUR_TEAMLEITUNG");
        if (!eskalationOffen(v)) throw new ApiFehler(409, "Es gibt keine offene Eskalation.", null, "KEINE_ESKALATION");
        String massnahme = pflicht(d, "massnahme", Vorgangsregeln.MAX_KOMMENTAR, "Die Maßnahme", "Bitte halten Sie die Maßnahme fest.");
        for (JsonNode e : v.path("eskalationen")) {
            if (e.path("stufe").asInt() >= 1 && !e.path("quittiert").isObject()) {
                ((ObjectNode) e).putObject("quittiert").put("am", zeit.jetztIso()).put("von", b.vollerName()).put("massnahme", massnahme);
            }
        }
        v.put("eskalationsstufe", 0);
        bearbeitet(v);
        verlauf(v, "Eskalation von der Teamleitung übernommen: " + massnahme, b);
        repo.servicevorgangSpeichern(v);
        protokoll(id, "ESKALATION_QUITTIERT", b, massnahme);
        return detail(id, b);
    }

    // ------------------------------------------------------------------ Konfiguration (CRM-Administration)

    private static void nurAdministration(Benutzer b) {
        if (b == null || !Benutzer.CRM_ADMINISTRATOR.equals(b.rolle)) {
            throw new ApiFehler(403, "Die Konfiguration pflegt die CRM-Administration.", null, "NUR_ADMINISTRATION");
        }
    }

    public ObjectNode konfiguration(Benutzer b) {
        nurAdministration(b);
        ObjectNode o = kataloge(b);
        List<ObjectNode> alle = repo.servicevorgaenge();
        ArrayNode arten = o.putArray("arten");
        for (ObjectNode a : arten().values()) {
            ObjectNode x = a.deepCopy();
            x.put("vorgaenge", alle.stream().filter(v -> t(a, "code").equals(t(v, "art"))).count());
            arten.add(x);
        }
        ArrayNode wf = o.putArray("workflows");
        for (ObjectNode w : workflows().values()) {
            ObjectNode x = w.deepCopy();
            x.put("arten", arten().values().stream().filter(a -> t(w, "code").equals(t(a, "workflow"))).count());
            for (JsonNode s : x.path("schritte")) {
                ((ObjectNode) s).put("offeneVorgaenge", alle.stream().filter(v -> !abgeschlossen(v) && t(w, "code").equals(t(v, "workflow"))
                        && t(s, "code").equals(t(v, "status"))).count());
            }
            wf.add(x);
        }
        o.set("regeln", json.valueToTree(repo.konfiguration(REGEL)));
        return o;
    }

    @Transactional
    public ObjectNode artSpeichern(String code, JsonNode d, Benutzer b) {
        nurAdministration(b);
        Vorgangsregeln.artPruefen(code, d, workflows().keySet());
        ObjectNode alt = arten().get(code);
        ObjectNode a = json.createObjectNode();
        a.put("code", code).put("name", t(d, "name")).put("abteilung", t(d, "abteilung")).put("workflow", t(d, "workflow"))
                .put("fristArbeitstage", d.path("fristArbeitstage").asInt()).put("leistungsbezug", d.path("leistungsbezug").asBoolean(false))
                .put("aktiv", !d.has("aktiv") || d.path("aktiv").asBoolean(true)).put("rechtsgrundlage", t(d, "rechtsgrundlage"))
                .put("reihenfolge", alt == null ? arten().size() + 1 : alt.path("reihenfolge").asInt(99));
        repo.konfigurationSpeichern(ART, code, a);
        revision.revisionEintragen(KONFIGURATION, code, alt == null ? "ANGELEGT" : "GEAENDERT", b,
                (alt == null ? "Vorgangsart angelegt: " : "Vorgangsart geändert: ") + t(a, "name") + (a.path("aktiv").asBoolean() ? "" : " (inaktiv)"), null);
        return konfiguration(b);
    }

    @Transactional
    public ObjectNode workflowSpeichern(String code, JsonNode d, Benutzer b) {
        nurAdministration(b);
        Vorgangsregeln.workflowPruefen(code, d);
        ObjectNode alt = workflows().get(code);
        Set<String> neu = new HashSet<>();
        for (JsonNode s : d.path("schritte")) neu.add(t(s, "code"));
        if (alt != null) {
            for (ObjectNode v : repo.servicevorgaenge()) {
                if (abgeschlossen(v) || !code.equals(t(v, "workflow"))) continue;
                if (!neu.contains(t(v, "status"))) {
                    throw new ApiFehler(409, "Im Schritt „" + t(schritt(alt, t(v, "status")), "name") + "“ stehen noch offene Vorgänge (z. B. " + t(v, "nummer")
                            + "). Der Schritt lässt sich erst danach entfernen.", "schritte", "SCHRITT_IN_BENUTZUNG");
                }
            }
        }
        ObjectNode w = json.createObjectNode();
        w.put("code", code).put("name", t(d, "name")).put("reihenfolge", alt == null ? workflows().size() + 1 : alt.path("reihenfolge").asInt(99));
        ArrayNode s = w.putArray("schritte");
        for (JsonNode x : d.path("schritte")) {
            s.addObject().put("code", t(x, "code")).put("name", t(x, "name")).put("typ", t(x, "typ")).put("optional", x.path("optional").asBoolean(false));
        }
        repo.konfigurationSpeichern(WORKFLOW, code, w);
        revision.revisionEintragen(KONFIGURATION, code, alt == null ? "ANGELEGT" : "GEAENDERT", b,
                (alt == null ? "Workflow angelegt: " : "Workflow geändert: ") + t(w, "name") + " (" + s.size() + " Schritte)", null);
        return konfiguration(b);
    }

    @Transactional
    public ObjectNode regelSpeichern(String id, JsonNode d, Benutzer b) {
        nurAdministration(b);
        Vorgangsregeln.regelPruefen(d, arten().keySet());
        boolean neu = id == null || id.isEmpty();
        String rid = neu ? "R" + (repo.konfiguration(REGEL).stream().mapToInt(r -> {
            try {
                return Integer.parseInt(t(r, "id").substring(1));
            } catch (RuntimeException e) {
                return 0;
            }
        }).max().orElse(0) + 1) : id;
        if (!neu && repo.konfiguration(REGEL).stream().noneMatch(r -> rid.equals(t(r, "id")))) {
            throw new ApiFehler(404, "Diese Regel gibt es nicht.", null, "NICHT_GEFUNDEN");
        }
        ObjectNode r = json.createObjectNode();
        r.put("id", rid).put("name", t(d, "name")).put("aktiv", !d.has("aktiv") || d.path("aktiv").asBoolean(true)).put("bedingung", t(d, "bedingung"))
                .put("wert", d.path("wert").asInt()).put("stufe", d.path("stufe").asInt()).put("prioritaetErhoehen", d.path("prioritaetErhoehen").asBoolean(false));
        if (!t(d, "prioritaetAb").isEmpty()) r.put("prioritaetAb", t(d, "prioritaetAb"));
        ArrayNode arten = r.putArray("arten");
        d.path("arten").forEach(a -> arten.add(a.asString("")));
        repo.konfigurationSpeichern(REGEL, rid, r);
        revision.revisionEintragen(KONFIGURATION, rid, neu ? "ANGELEGT" : "GEAENDERT", b, (neu ? "Eskalationsregel angelegt: " : "Eskalationsregel geändert: ") + t(r, "name"), null);
        return konfiguration(b);
    }

    @Transactional
    public ObjectNode regelLoeschen(String id, Benutzer b) {
        nurAdministration(b);
        ObjectNode r = repo.konfiguration(REGEL).stream().filter(x -> id.equals(t(x, "id"))).findFirst()
                .orElseThrow(() -> new ApiFehler(404, "Diese Regel gibt es nicht.", null, "NICHT_GEFUNDEN"));
        repo.konfigurationLoeschen(REGEL, id);
        revision.revisionEintragen(KONFIGURATION, id, "GELOESCHT", b, "Eskalationsregel gelöscht: " + t(r, "name"), null);
        return konfiguration(b);
    }
}
