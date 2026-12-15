package de.vitaplus.bearbeitung.internal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.bearbeitung.internal.Entscheidungen;
import de.vitaplus.regelwerk.Fachwerte;
import de.vitaplus.bearbeitung.internal.Entscheidungen.Akteur;
import de.vitaplus.bearbeitung.internal.Entscheidungen.Entscheidung;
import de.vitaplus.anmeldung.ZweiterFaktor;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.Postfach;
import de.vitaplus.kommunikation.Protokoll;
import de.vitaplus.vorgaenge.VorgangRepository;
import de.vitaplus.vorgaenge.Vorgaenge;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.SitzungRepository;
import de.vitaplus.zugang.Zugang.NurRolle;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Arbeitsplatz der Sachbearbeitung: Eingang, Übernahme, Entscheidung, Rückfrage, Notizen, Kontosperren. */
@RestController
@RequestMapping("/api/sb")
public class SachbearbeitungController {

    private static final Map<String, Integer> SLA_TAGE = Map.of("KOSTENERSTATTUNG", 10, "FAMILIENVERSICHERUNG", 14, "ZAHNERSATZ", 21, "ERSATZKARTE", 3);

    private final VorgangRepository repo;
    private final Vorgaenge vorgaenge;
    private final Entscheidungen entscheidungen;
    private final BenutzerRepository benutzer;
    private final SitzungRepository sitzungen;
    private final Postfach postfach;
    private final Protokoll protokoll;
    private final JsonMapper json;
    private final Zeit zeit;
    private final ZweiterFaktor zweiterFaktor;

    public SachbearbeitungController(VorgangRepository repo, Vorgaenge vorgaenge, Entscheidungen entscheidungen, BenutzerRepository benutzer,
                                     SitzungRepository sitzungen, Postfach postfach, Protokoll protokoll, JsonMapper json, Zeit zeit,
                                     ZweiterFaktor zweiterFaktor) {
        this.zweiterFaktor = zweiterFaktor;
        this.repo = repo;
        this.vorgaenge = vorgaenge;
        this.entscheidungen = entscheidungen;
        this.benutzer = benutzer;
        this.sitzungen = sitzungen;
        this.postfach = postfach;
        this.protokoll = protokoll;
        this.json = json;
        this.zeit = zeit;
    }

    private boolean ueberfaellig(JsonNode v) {
        if (!List.of("EINGEREICHT", "IN_BEARBEITUNG").contains(v.path("status").asString())) return false;
        int frist = SLA_TAGE.getOrDefault(v.path("typ").asString(), 7);
        return Datum.tageZwischen(Datum.parse(v.path("erstelltAm").asString()), zeit.heute()) > frist;
    }

    /**
     * Fristenampel: maßgeblich ist die Rückfragefrist bzw. die Bearbeitungsfrist (sonst Eingang plus Bearbeitungszeit in
     * Arbeitstagen). Rot = überfällig, gelb = höchstens drei Arbeitstage bis zum Ablauf, grün sonst.
     */
    private Optional<String[]> ampel(JsonNode v, Benutzer vers) {
        String status = v.path("status").asString();
        if (!List.of("EINGEREICHT", "IN_BEARBEITUNG", "RUECKFRAGE").contains(status)) return Optional.empty();
        String land = de.vitaplus.gemeinsam.Kalender.bundesland(vers);
        java.time.LocalDate frist;
        if ("RUECKFRAGE".equals(status) && v.hasNonNull("rueckfrageFrist")) frist = Datum.parse(v.path("rueckfrageFrist").asString());
        else if (v.hasNonNull("fristBis")) frist = Datum.parse(v.path("fristBis").asString());
        else frist = de.vitaplus.gemeinsam.Kalender.plusArbeitstage(Datum.parse(v.path("erstelltAm").asString()), SLA_TAGE.getOrDefault(v.path("typ").asString(), 7), land);
        java.time.LocalDate heute = zeit.heute();
        if (heute.isAfter(frist)) return Optional.of(new String[] {"ROT", frist.toString()});
        int arbeitstage = 0;
        for (java.time.LocalDate d = heute.plusDays(1); !d.isAfter(frist) && arbeitstage <= 3; d = d.plusDays(1)) {
            if (de.vitaplus.gemeinsam.Kalender.istArbeitstag(d, land)) arbeitstage++;
        }
        return Optional.of(new String[] {arbeitstage <= 3 ? "GELB" : "GRUEN", frist.toString()});
    }

    /** Kolleginnen und Kollegen, die heute abwesend sind und von dieser Person vertreten werden */
    List<String> vertretene(Benutzer sb) {
        java.time.LocalDate heute = zeit.heute();
        return benutzer.mitRolle("SACHBEARBEITER").stream().filter(x -> abwesend(x, heute) && sb.id.equals(x.profil.path("abwesenheit").path("vertretungId").asString("")))
                .map(x -> x.id).toList();
    }

    public static boolean abwesend(Benutzer x, java.time.LocalDate tag) {
        JsonNode a = x.profil == null ? null : x.profil.path("abwesenheit");
        if (a == null || !a.isObject() || !a.hasNonNull("von")) return false;
        return !tag.isBefore(Datum.parse(a.path("von").asString())) && (!a.hasNonNull("bis") || !tag.isAfter(Datum.parse(a.path("bis").asString())));
    }

    private ObjectNode anreichern(ObjectNode v) {
        ObjectNode o = v.deepCopy();
        Optional<Benutzer> vers = benutzer.nachId(v.path("benutzerId").asString());
        if (vers.isPresent()) {
            Benutzer b = vers.get();
            ObjectNode vs = o.putObject("versicherter");
            vs.put("id", b.id);
            vs.put("name", b.vollerName());
            if (b.versichertennummer != null) vs.put("versichertennummer", b.versichertennummer);
            if (b.profilText("tarif") != null) vs.put("tarif", b.profilText("tarif"));
        } else {
            o.putNull("versicherter");
        }
        Optional<Benutzer> bearb = v.hasNonNull("bearbeiterId") ? benutzer.nachId(v.path("bearbeiterId").asString()) : Optional.empty();
        if (bearb.isPresent()) o.put("bearbeiter", bearb.get().vollerName());
        else o.putNull("bearbeiter");
        o.put("ueberfaellig", ueberfaellig(v));
        ampel(v, vers.orElse(null)).ifPresent(a -> {
            o.put("ampel", a[0]);
            o.put("frist", a[1]);
        });
        JsonNode va = v.path("vierAugen");
        o.put("freigabeOffen", va.isObject() && !va.path("freigegeben").asBoolean(false));
        String typText = Fachwerte.VORGANG_TYP_TEXT.get(v.path("typ").asString());
        if (typText != null) o.put("typText", typText);
        return o;
    }

    @NurRolle("SACHBEARBEITER")
    @GetMapping("/vorgaenge")
    public List<ObjectNode> eingang(@RequestParam(required = false) String status, @RequestParam(required = false) String typ,
                                    @RequestParam(required = false) String suche, @RequestParam(required = false) String meine,
                                    @RequestParam(required = false) String team, @RequestParam(required = false) String sortierung, Anfragekontext k) {
        Benutzer sb = k.angemeldet();
        String st = status == null || status.isEmpty() ? "OFFEN" : status;
        String t = team != null ? team : sb.profil.path("teamleitung").asBoolean(false) ? "" : sb.profil.path("team").asString("");
        String s = suche == null ? "" : suche.toLowerCase(Locale.ROOT);
        List<String> vertreten = vertretene(sb);
        List<ObjectNode> l = repo.eingereichte().stream()
                .filter(v -> t.isEmpty() || "ALLE".equals(t) || imTeam(v, t))
                .filter(v -> "FREIGABE".equals(st) ? v.path("vierAugen").isObject() && !v.path("vierAugen").path("freigegeben").asBoolean(false)
                        && !sb.id.equals(v.path("vierAugen").path("vonId").asString()) && Vorgaenge.offen(v)
                        : "OFFEN".equals(st) ? Vorgaenge.offen(v) : "ALLE".equals(st) || st.equals(v.path("status").asString()))
                .filter(v -> typ == null || typ.isEmpty() || typ.equals(v.path("typ").asString()))
                .filter(v -> !"true".equals(meine) || sb.id.equals(v.path("bearbeiterId").asString()) || vertreten.contains(v.path("bearbeiterId").asString()))
                .map(this::anreichern)
                .filter(v -> s.isEmpty() || v.path("vorgangsnummer").asString().toLowerCase(Locale.ROOT).contains(s)
                        || name(v).toLowerCase(Locale.ROOT).contains(s)
                        || v.path("versicherter").path("versichertennummer").asString("").toLowerCase(Locale.ROOT).contains(s))
                .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        String sort = sortierung == null || sortierung.isEmpty() ? "ALT" : sortierung;
        Comparator<ObjectNode> nachFrist = Comparator.comparing((ObjectNode v) -> v.path("ueberfaellig").asBoolean() ? 0 : 1);
        Comparator<ObjectNode> danach = switch (sort) {
            case "ALT" -> Comparator.comparing(v -> v.path("erstelltAm").asString());
            case "BETRAG" -> Comparator.comparing((ObjectNode v) -> v.path("betragBeantragt").asDouble(0)).reversed();
            default -> Comparator.comparing((ObjectNode v) -> v.path("erstelltAm").asString()).reversed();
        };
        l.sort(nachFrist.thenComparing(danach));
        return l;
    }

    private static boolean imTeam(JsonNode v, String team) {
        String z = v.path("zustaendig").asString("");
        String zustaendig = z.isEmpty() ? "Leistungen" : z;
        return zustaendig.equals(team) || ("Leistungen".equals(team) && "Krankengeld-Team".equals(z))
                || ("Kundenservice".equals(team) && "Beschwerdemanagement".equals(z)) || ("Datenschutz".equals(team) && "Widerspruchsstelle".equals(z));
    }

    private static String name(JsonNode v) {
        String n = v.path("versicherter").path("name").asString("");
        return n.isEmpty() ? v.path("externKontakt").path("name").asString("") : n;
    }

    @NurRolle("SACHBEARBEITER")
    @GetMapping("/statistik")
    public Map<String, Object> statistik(Anfragekontext k) {
        Benutzer sb = k.angemeldet();
        List<ObjectNode> offen = repo.eingereichte().stream().filter(Vorgaenge::offen).toList();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("offen", offen.size());
        m.put("neu", offen.stream().filter(v -> "EINGEREICHT".equals(v.path("status").asString())).count());
        m.put("inBearbeitung", offen.stream().filter(v -> "IN_BEARBEITUNG".equals(v.path("status").asString())).count());
        m.put("rueckfragen", offen.stream().filter(v -> "RUECKFRAGE".equals(v.path("status").asString())).count());
        m.put("ueberfaellig", offen.stream().filter(this::ueberfaellig).count());
        m.put("meine", offen.stream().filter(v -> sb.id.equals(v.path("bearbeiterId").asString())).count());
        m.put("meinTeam", offen.stream().filter(v -> v.path("zustaendig").asString("").equals(sb.profil.path("team").asString(null))).count());
        m.put("gesperrteKonten", java.util.stream.Stream.concat(java.util.stream.Stream.of("VERSICHERTER"), Benutzer.MITARBEITERROLLEN.stream())
                .mapToLong(r -> benutzer.mitRolle(r).stream().filter(b -> b.gesperrt).count()).sum());
        return m;
    }

    private ObjectNode vorgang(String id) {
        return repo.finden(id).filter(v -> !"ENTWURF".equals(v.path("status").asString())).orElseThrow(() -> new ApiFehler(404, "Vorgang nicht gefunden."));
    }

    @NurRolle("SACHBEARBEITER")
    @GetMapping("/vorgaenge/{id}")
    @Transactional
    public ObjectNode detail(@PathVariable String id, Anfragekontext k) {
        return detail(id, k.angemeldet(), true);
    }

    private ObjectNode detail(String id, Benutzer sb, boolean protokollieren) {
        ObjectNode v = vorgang(id);
        ObjectNode o = anreichern(v);
        // Notizen nur in der Sicht der Sachbearbeitung (Oberfläche liest daten.notizen)
        if (o.path("daten").isObject()) ((ObjectNode) o.path("daten")).set("notizen", repo.notizen(v.path("id").asString()));
        o.put("darfEntscheiden", sb.id.equals(v.path("bearbeiterId").asString()));
        o.put("freigabeLimit", sb.profil.path("freigabeLimit").asDouble(0));
        Optional<Benutzer> vers = benutzer.nachId(v.path("benutzerId").asString());
        if (vers.isEmpty()) {
            o.putNull("versicherterDetails");
            o.putArray("weitereVorgaenge");
            return o;
        }
        Benutzer b = vers.get();
        if (protokollieren) {
            protokoll.eintragen(b.id, sb.id, "DATENZUGRIFF", "Vorgang " + v.path("vorgangsnummer").asString() + " durch Sachbearbeitung geöffnet", null, Protokoll.Stufe.INFO);
        }
        ObjectNode details = b.alsAntwort();
        JsonNode bank = b.profil.path("bank");
        if (bank.isObject()) {
            ObjectNode bk = details.putObject("bank");
            bk.set("kontoinhaber", bank.path("kontoinhaber"));
            bk.set("iban", bank.path("iban"));
        } else {
            details.putNull("bank");
        }
        o.set("versicherterDetails", details);
        ArrayNode weitere = o.putArray("weitereVorgaenge");
        repo.vonBenutzer(b.id).stream().filter(x -> !x.path("id").asString().equals(v.path("id").asString()) && !"ENTWURF".equals(x.path("status").asString()))
                .limit(10).forEach(x -> weitere.addObject().put("id", x.path("id").asString()).put("vorgangsnummer", x.path("vorgangsnummer").asString())
                        .put("titel", x.path("titel").asString()).put("status", x.path("status").asString()).put("erstelltAm", x.path("erstelltAm").asString()));
        // Reihenfolge der Felder: Details vor den Berechtigungsangaben
        JsonNode darf = o.remove("darfEntscheiden"), limit = o.remove("freigabeLimit");
        o.set("darfEntscheiden", darf);
        o.set("freigabeLimit", limit);
        return o;
    }

    @NurRolle("SACHBEARBEITER")
    @PostMapping("/vorgaenge/{id}/uebernehmen")
    @Transactional
    public ObjectNode uebernehmen(@PathVariable String id, Anfragekontext k) {
        Benutzer sb = k.angemeldet();
        ObjectNode v = vorgang(id);
        if (!Vorgaenge.offen(v)) throw new ApiFehler(409, "Der Vorgang ist bereits abgeschlossen.");
        String bisher = v.hasNonNull("bearbeiterId") ? v.path("bearbeiterId").asString() : null;
        if (bisher != null && !bisher.equals(sb.id) && !sb.profil.path("teamleitung").asBoolean(false) && !vertretene(sb).contains(bisher)) {
            String name = benutzer.nachId(bisher).map(Benutzer::vollerName).orElse("einer Kollegin/einem Kollegen");
            throw new ApiFehler(409, "Der Vorgang wird bereits von " + name + " bearbeitet.");
        }
        v.put("bearbeiterId", sb.id);
        if (v.path("verarbeitung").isObject()) ((ObjectNode) v.path("verarbeitung")).put("manuell", true);
        if ("EINGEREICHT".equals(v.path("status").asString())) {
            vorgaenge.statusSetzen(v, "IN_BEARBEITUNG", "Vorgang übernommen", sb.vollerName());
        } else {
            ((ArrayNode) v.path("historie")).addObject().put("zeitpunkt", zeit.jetztIso()).put("status", v.path("status").asString())
                    .put("text", bisher != null ? "Vorgang neu zugewiesen" : "Vorgang übernommen").put("von", sb.vollerName());
        }
        repo.speichern(v);
        return detail(id, sb, true);
    }

    @NurRolle("SACHBEARBEITER")
    @PostMapping("/vorgaenge/{id}/freigeben")
    @Transactional
    public Map<String, Boolean> freigeben(@PathVariable String id, Anfragekontext k) {
        ObjectNode v = vorgang(id);
        v.remove("bearbeiterId");
        if ("IN_BEARBEITUNG".equals(v.path("status").asString())) {
            vorgaenge.statusSetzen(v, "EINGEREICHT", "Vorgang zurück in den Eingang gelegt", k.angemeldet().vollerName());
        }
        repo.speichern(v);
        return Map.of("ok", true);
    }

    @NurRolle("SACHBEARBEITER")
    @PostMapping("/vorgaenge/{id}/entscheidung")
    @Transactional
    public ObjectNode entscheiden(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer sb = k.angemeldet();
        ObjectNode v = vorgang(id);
        JsonNode d = body == null ? json.createObjectNode() : body;
        if (!sb.id.equals(v.path("bearbeiterId").asString())) throw new ApiFehler(403, "Bitte übernehmen Sie den Vorgang, bevor Sie entscheiden.");
        if ("RUECKFRAGE".equals(v.path("status").asString())) throw new ApiFehler(409, "Es besteht eine offene Rückfrage an den Versicherten.");
        if (!"IN_BEARBEITUNG".equals(v.path("status").asString())) throw new ApiFehler(409, "Der Vorgang kann in diesem Status nicht entschieden werden.");
        if (sb.id.equals(v.path("benutzerId").asString())) throw new ApiFehler(403, "Eigene Vorgänge dürfen nicht selbst entschieden werden.");
        double betrag = JsWerte.zahl(d.path("betrag"));
        Entscheidung e = new Entscheidung(JsWerte.wahr(d.path("entscheidung")) ? JsWerte.text(d.path("entscheidung")) : null,
                d.has("betrag") && !d.get("betrag").isNull() && !Double.isNaN(betrag) ? betrag : null,
                JsWerte.wahr(d.path("begruendung")) ? JsWerte.text(d.path("begruendung")) : null,
                d.path("zusatz").isObject() ? d.path("zusatz") : null);
        if (entscheidungen.vierAugenNoetig(v, e)) {
            if (e.betrag() > v.path("betragBeantragt").asDouble(0)) throw new ApiFehler(400, "Der Betrag darf den beantragten Betrag nicht übersteigen.", "betrag");
            entscheidungen.vorschlagen(v, e, sb.id, sb.vollerName());
            return detail(id, sb, false);
        }
        entscheidungen.treffen(v, e, new Akteur(sb.vollerName(), null, sb));
        return detail(id, sb, false);
    }

    /** Vier-Augen-Prinzip: Vorschlag einer Kollegin/eines Kollegen freigeben oder zurückweisen */
    @NurRolle("SACHBEARBEITER")
    @PostMapping("/vorgaenge/{id}/vier-augen")
    @Transactional
    public ObjectNode vierAugen(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer sb = k.angemeldet();
        ObjectNode v = vorgang(id);
        if (!"IN_BEARBEITUNG".equals(v.path("status").asString())) throw new ApiFehler(409, "Der Vorgang kann in diesem Status nicht freigegeben werden.");
        JsonNode d = body == null ? json.createObjectNode() : body;
        entscheidungen.freigabe(v, sb, d.path("freigeben").asBoolean(false), d.path("begruendung").asString(null));
        return detail(id, sb, false);
    }

    /** Abwesenheit mit Vertretung eintragen (von, bis, vertretungId) */
    @NurRolle("SACHBEARBEITER")
    @org.springframework.web.bind.annotation.PutMapping("/abwesenheit")
    @Transactional
    public Map<String, Object> abwesenheit(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer sb = k.angemeldet();
        JsonNode d = body == null ? json.createObjectNode() : body;
        String von = d.path("von").asString(""), bis = d.path("bis").asString(""), vertretung = d.path("vertretungId").asString("");
        if (von.isEmpty()) throw new ApiFehler(400, "Bitte geben Sie den Beginn der Abwesenheit an.", "von");
        if (!bis.isEmpty() && Datum.parse(bis).isBefore(Datum.parse(von))) throw new ApiFehler(400, "Das Ende darf nicht vor dem Beginn liegen.", "bis");
        Benutzer v = benutzer.nachId(vertretung).filter(x -> "SACHBEARBEITER".equals(x.rolle) && !x.id.equals(sb.id))
                .orElseThrow(() -> new ApiFehler(400, "Bitte wählen Sie eine Kollegin oder einen Kollegen als Vertretung.", "vertretungId"));
        ObjectNode a = sb.profil.putObject("abwesenheit");
        a.put("von", Datum.parse(von).toString()).put("vertretungId", v.id).put("vertretungName", v.vollerName());
        if (!bis.isEmpty()) a.put("bis", Datum.parse(bis).toString());
        benutzer.speichern(sb);
        protokoll.eintragen(sb.id, sb.id, "ABWESENHEIT", "Abwesenheit " + Datum.format(von) + (bis.isEmpty() ? "" : "–" + Datum.format(bis)) + ", Vertretung " + v.vollerName(),
                k.geraet(), Protokoll.Stufe.INFO);
        return abwesenheitLesen(k);
    }

    @NurRolle("SACHBEARBEITER")
    @org.springframework.web.bind.annotation.DeleteMapping("/abwesenheit")
    @Transactional
    public Map<String, Object> abwesenheitBeenden(Anfragekontext k) {
        Benutzer sb = k.angemeldet();
        sb.profil.remove("abwesenheit");
        benutzer.speichern(sb);
        return abwesenheitLesen(k);
    }

    /** Eigene Abwesenheit, Kolleginnen und Kollegen (für die Vertretung) und wen man gerade vertritt */
    @NurRolle("SACHBEARBEITER")
    @GetMapping("/abwesenheit")
    public Map<String, Object> abwesenheitLesen(Anfragekontext k) {
        Benutzer sb = k.angemeldet();
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("abwesenheit", sb.profil.path("abwesenheit").isObject() ? sb.profil.path("abwesenheit") : null);
        m.put("kollegen", benutzer.mitRolle("SACHBEARBEITER").stream().filter(x -> !x.id.equals(sb.id))
                .map(x -> Map.of("id", x.id, "name", x.vollerName(), "team", x.profil.path("team").asString(""))).toList());
        m.put("vertretungFuer", benutzer.mitRolle("SACHBEARBEITER").stream().filter(x -> vertretene(sb).contains(x.id)).map(Benutzer::vollerName).toList());
        return m;
    }

    @NurRolle("SACHBEARBEITER")
    @PostMapping("/vorgaenge/{id}/rueckfrage")
    @Transactional
    public ObjectNode rueckfrage(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer sb = k.angemeldet();
        ObjectNode v = vorgang(id);
        String text = body == null ? "" : JsWerte.wahr(body.path("text")) ? JsWerte.text(body.path("text")).strip() : "";
        if (!sb.id.equals(v.path("bearbeiterId").asString())) throw new ApiFehler(403, "Bitte übernehmen Sie den Vorgang zuerst.");
        if (!"IN_BEARBEITUNG".equals(v.path("status").asString())) throw new ApiFehler(409, "Rückfragen sind nur bei Vorgängen in Bearbeitung möglich.");
        if (text.length() < 20) throw new ApiFehler(400, "Bitte formulieren Sie die Rückfrage mit mindestens 20 Zeichen.", "text");
        long bisher = 0;
        for (JsonNode h : v.path("historie")) if ("RUECKFRAGE".equals(h.path("status").asString())) bisher++;
        if (bisher >= 3) throw new ApiFehler(409, "Es wurden bereits 3 Rückfragen gestellt. Bitte entscheiden Sie nach Aktenlage.");
        String frist = vorgaenge.rueckfrageFrist(v);
        v.put("rueckfrage", text);
        v.put("rueckfrageFrist", frist);
        vorgaenge.statusSetzen(v, "RUECKFRAGE", "Rückfrage an Versicherten gestellt", sb.vollerName());
        repo.speichern(v);
        benutzer.nachId(v.path("benutzerId").asString()).ifPresent(vers -> postfach.nachricht(vers, "Rückfrage zu Ihrem Antrag " + v.path("vorgangsnummer").asString(),
                Postfach.anrede(vers) + ",\n\n" + text + "\n\nSie können Unterlagen direkt in Ihrem Vorgang nachreichen.\n\nMit freundlichen Grüßen\n" + sb.vollerName(),
                Postfach.Optionen.von("LEISTUNG", "VitaPlus Leistungsabteilung").zumVorgang(v.path("id").asString()).alsWichtig()));
        return detail(id, sb, true);
    }

    @NurRolle("SACHBEARBEITER")
    @PostMapping("/vorgaenge/{id}/notiz")
    @Transactional
    public ObjectNode notiz(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer sb = k.angemeldet();
        ObjectNode v = vorgang(id);
        String text = body == null ? "" : JsWerte.wahr(body.path("text")) ? JsWerte.text(body.path("text")).strip() : "";
        if (text.length() < 3) throw new ApiFehler(400, "Die Notiz ist zu kurz.", "text");
        repo.notizHinzufuegen(v.path("id").asString(), json.createObjectNode().put("zeitpunkt", zeit.jetztUtc()).put("von", sb.vollerName()).put("text", text));
        return detail(id, sb, true);
    }

    @NurRolle("SACHBEARBEITER")
    @GetMapping("/versicherte")
    public List<Map<String, Object>> versicherte(@RequestParam(required = false) String suche) {
        String s = suche == null ? "" : suche.strip().toLowerCase(Locale.ROOT);
        if (s.length() < 3) throw new ApiFehler(400, "Bitte geben Sie mindestens 3 Zeichen ein.", "suche");
        List<Map<String, Object>> l = new ArrayList<>();
        for (Benutzer b : benutzer.mitRolle("VERSICHERTER")) {
            boolean treffer = (b.vorname + " " + b.nachname).toLowerCase(Locale.ROOT).contains(s)
                    || (b.versichertennummer == null ? "" : b.versichertennummer).toLowerCase(Locale.ROOT).contains(s) || b.email.toLowerCase(Locale.ROOT).contains(s);
            if (!treffer) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", b.id);
            m.put("name", b.vollerName());
            m.put("versichertennummer", b.versichertennummer);
            m.put("email", b.email);
            m.put("geburtsdatum", b.geburtsdatum.toString());
            m.put("gesperrt", b.gesperrt);
            m.put("tarif", b.profilText("tarif"));
            m.put("ort", b.profil.path("adresse").path("ort").asString(null));
            l.add(m);
        }
        return l;
    }

    private Benutzer versicherter(String id) {
        return benutzer.nachId(id).filter(Benutzer::istVersicherter).orElseThrow(() -> new ApiFehler(404, "Versicherte/r nicht gefunden."));
    }

    @NurRolle("SACHBEARBEITER")
    @PostMapping("/versicherte/{id}/entsperren")
    @Transactional
    public Map<String, Boolean> entsperren(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        Benutzer b = versicherter(id);
        if (!b.gesperrt) throw new ApiFehler(409, "Der Zugang ist nicht gesperrt.");
        if (body == null || !JsWerte.wahr(body.path("identitaetGeprueft"))) {
            throw new ApiFehler(400, "Bitte bestätigen Sie, dass die Identität geprüft wurde.", "identitaetGeprueft");
        }
        b.gesperrt = false;
        b.fehlversuche = 0;
        benutzer.speichern(b);
        postfach.nachricht(b, "Ihr Zugang wurde entsperrt", Postfach.anrede(b)
                        + ",\n\nIhr Zugang zur Online-Geschäftsstelle wurde durch unseren Kundenservice entsperrt.\n\nIhre VitaPlus",
                Postfach.Optionen.von("SYSTEM", "VitaPlus Sicherheit"));
        return Map.of("ok", true);
    }

    @NurRolle("SACHBEARBEITER")
    @PostMapping("/versicherte/{id}/sperren")
    @Transactional
    public Map<String, Boolean> sperren(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = versicherter(id);
        String grund = body == null ? "" : JsWerte.wahr(body.path("grund")) ? JsWerte.text(body.path("grund")).strip() : "";
        if (grund.length() < 10) throw new ApiFehler(400, "Bitte dokumentieren Sie den Grund der Sperre (mindestens 10 Zeichen).", "grund");
        b.gesperrt = true;
        benutzer.speichern(b);
        sitzungen.alleEntfernenFuer(b.id);
        protokoll.eintragen(b.id, k.angemeldet().id, "KONTO_GESPERRT", "Sperre durch Mitarbeitende: " + grund, null, Protokoll.Stufe.KRITISCH);
        return Map.of("ok", true);
    }

    /**
     * Authenticator-App zurücksetzen, wenn das Smartphone und die Wiederherstellungscodes verloren sind – erst nach
     * Prüfung der Identität (z. B. Rückruf, Ausweis). Die Person meldet sich danach nur mit Passwort an und richtet die App neu ein.
     */
    @NurRolle("SACHBEARBEITER")
    @PostMapping("/versicherte/{id}/zwei-faktor-zuruecksetzen")
    @Transactional
    public Map<String, Boolean> zweiFaktorZuruecksetzen(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = versicherter(id);
        if (!b.zweiFaktorAktiv) throw new ApiFehler(409, "Für diesen Zugang ist keine Authenticator-App eingerichtet.");
        if (body == null || !JsWerte.wahr(body.path("identitaetGeprueft"))) {
            throw new ApiFehler(400, "Bitte bestätigen Sie, dass die Identität geprüft wurde.", "identitaetGeprueft");
        }
        zweiterFaktor.entfernen(b);
        benutzer.speichern(b);
        sitzungen.alleEntfernenFuer(b.id);
        protokoll.eintragen(b.id, k.angemeldet().id, "ZWEI_FAKTOR_ENTFERNT", "Authenticator-App durch Mitarbeitende zurückgesetzt (Identität geprüft)",
                null, Protokoll.Stufe.KRITISCH);
        postfach.nachricht(b, "Ihre Authenticator-App wurde zurückgesetzt", Postfach.anrede(b)
                        + ",\n\nauf Ihren Wunsch haben wir die Anmeldung mit Authenticator-App für Ihren Zugang zurückgesetzt. Bitte richten Sie sie in "
                        + "den Einstellungen unter „Sicherheit“ neu ein. Falls Sie das nicht veranlasst haben, rufen Sie uns bitte sofort an.\n\nIhre VitaPlus",
                Postfach.Optionen.von("SYSTEM", "VitaPlus Sicherheit"));
        return Map.of("ok", true);
    }
}
