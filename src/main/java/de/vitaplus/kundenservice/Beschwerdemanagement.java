package de.vitaplus.kundenservice;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.Postfach;
import de.vitaplus.kundenservice.Versichertenuebersicht.Person;
import de.vitaplus.kundenservice.internal.KundenRepository;
import de.vitaplus.vertrieb.Partnerverwaltung;
import de.vitaplus.vorgaenge.VorgangRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Beschwerde- und Qualitätsmanagement (VitaSale Modul 6, Pflichtenheft Abschnitt 8). Beschwerden sind CRM-Vorgänge der Art
 * BESCHWERDE (Modul 3) – damit hat jede Beschwerde eine eindeutige Vorgangsnummer, eine Zuständigkeit und einen Bearbeitungsstatus
 * (Abnahmekriterium 8.2); Fristen, Eskalation, Aufgaben und Historie kommen von dort. Hier: Erfassung der Beschwerdeangaben,
 * Eingangsbestätigung, Ursachenanalyse, Lösung, Weitergabe an die Teamleitung, das Cockpit des Beschwerdemanagements und der
 * Qualitätsbericht (ohne Werte je Person).
 */
@Service
public class Beschwerdemanagement {

    private static final String OBJEKT = "BESCHWERDE";

    private final Vorgangsmanagement vorgaenge;
    private final Versichertenuebersicht uebersicht;
    private final Befragungen befragungen;
    private final KundenRepository repo;
    private final BenutzerRepository benutzer;
    private final VorgangRepository antraege;
    private final Postfach postfach;
    private final Partnerverwaltung revision;
    private final JsonMapper json;
    private final Zeit zeit;

    public Beschwerdemanagement(Vorgangsmanagement vorgaenge, Versichertenuebersicht uebersicht, Befragungen befragungen, KundenRepository repo,
                                BenutzerRepository benutzer, VorgangRepository antraege, Postfach postfach, Partnerverwaltung revision, JsonMapper json, Zeit zeit) {
        this.vorgaenge = vorgaenge;
        this.uebersicht = uebersicht;
        this.befragungen = befragungen;
        this.repo = repo;
        this.benutzer = benutzer;
        this.antraege = antraege;
        this.postfach = postfach;
        this.revision = revision;
        this.json = json;
        this.zeit = zeit;
    }

    // ------------------------------------------------------------------ Hilfen

    private static String t(JsonNode n, String feld) {
        JsonNode x = n.path(feld);
        return x.isString() ? x.asString().strip() : "";
    }

    private static LocalDate tag(String iso) {
        return LocalDate.parse(iso.substring(0, 10));
    }

    private static boolean abgeschlossen(JsonNode v) {
        return v.path("abschluss").isObject();
    }

    private String name(String id) {
        return id == null || id.isEmpty() ? "" : benutzer.nachId(id).map(Benutzer::vollerName).orElse(id);
    }

    private static void nurSteuerung(Benutzer b) {
        if (!Beschwerderegeln.steuert(b)) throw new ApiFehler(403, "Diese Übersicht sehen Beschwerdemanagement und Teamleitung.", null, "KEIN_RECHT");
    }

    private List<ObjectNode> beschwerden() {
        return repo.servicevorgaenge().stream().filter(Beschwerderegeln::istBeschwerde).toList();
    }

    /** Offene, sichtbare Beschwerde für Änderungen. */
    private ObjectNode offeneBeschwerde(String id, Benutzer b) {
        ObjectNode v = repo.servicevorgang(id).filter(Beschwerderegeln::istBeschwerde)
                .orElseThrow(() -> new ApiFehler(404, "Diese Beschwerde gibt es nicht.", null, "NICHT_GEFUNDEN"));
        if (!Vorgangsmanagement.sichtbar(v, b)) throw new ApiFehler(403, "Sie dürfen diese Beschwerde nicht bearbeiten.", null, "KEIN_RECHT");
        if (abgeschlossen(v)) throw new ApiFehler(409, "Die Beschwerde ist abgeschlossen. Bitte öffnen Sie sie zuerst wieder.", null, "ABGESCHLOSSEN");
        return v;
    }

    private static String text(JsonNode d, String feld, String bezeichnung) {
        String s = t(d, feld);
        if (s.length() > Beschwerderegeln.MAX_TEXT) throw new ApiFehler(400, bezeichnung + " darf höchstens " + Beschwerderegeln.MAX_TEXT + " Zeichen lang sein.", feld);
        return s;
    }

    private void speichern(ObjectNode v, String verlauf, String aktion, Benutzer b) {
        v.put("geaendert", zeit.jetztIso());
        vorgaenge.verlauf(v, verlauf, b);
        repo.servicevorgangSpeichern(v);
        revision.revisionEintragen(OBJEKT, t(v, "id"), aktion, b, verlauf, null);
    }

    // ------------------------------------------------------------------ Kataloge

    public ObjectNode uebersicht(Benutzer b) {
        ObjectNode o = json.createObjectNode();
        ObjectNode k = o.putObject("kataloge");
        k.set("kategorien", json.valueToTree(Beschwerderegeln.KATEGORIEN));
        k.set("ursachen", json.valueToTree(Beschwerderegeln.URSACHEN));
        k.set("ergebnisse", json.valueToTree(Beschwerderegeln.ERGEBNISSE));
        k.set("bestaetigungswege", json.valueToTree(Beschwerderegeln.BESTAETIGUNGSWEGE));
        k.set("kanaele", json.valueToTree(Kontaktregeln.KANAELE));
        o.putObject("grenzen").put("text", Beschwerderegeln.MAX_TEXT).put("bestaetigungArbeitstage", Beschwerderegeln.BESTAETIGUNG_ARBEITSTAGE)
                .put("wiederholungMonate", Beschwerderegeln.WIEDERHOLUNG_MONATE).put("mindestAntworten", Beschwerderegeln.MIN_ANTWORTEN)
                .put("berichtMonate", Beschwerderegeln.MAX_BERICHT_MONATE);
        o.putObject("rechte").put("steuern", Beschwerderegeln.steuert(b)).put("beschwerdemanagement", Beschwerderegeln.beschwerdemanagement(b));
        o.put("hinweisPersonen", "Berichte enthalten keine Werte je Mitarbeiterin oder Mitarbeiter. Betrifft eine Beschwerde eine Person, sieht den "
                + "Namen nur das Beschwerdemanagement; es kann ihn an die zuständige Teamleitung weitergeben.");
        o.put("hinweisBefragung", "Nach dem Abschluss lädt VitaPlus Versicherte mit Online-Konto über das Postfach zu einer freiwilligen Befragung ein ("
                + Beschwerderegeln.BEFRAGUNG_ANTWORT_TAGE + " Tage). Antworten werden ohne Bezug zur Person und zum Vorgang gespeichert, nur zusammengefasst ab "
                + Beschwerderegeln.MIN_ANTWORTEN + " Antworten ausgewertet und nach " + Beschwerderegeln.BEFRAGUNG_AUFBEWAHRUNG_MONATE + " Monaten gelöscht.");
        return o;
    }

    /** Person für eine neue Beschwerde (das Beschwerdemanagement hat keine 360°-Sicht): Name, Postfach, offene Beschwerde-Anträge. */
    @Transactional
    public ObjectNode person(String kundenId, Benutzer b) {
        Person p;
        try {
            p = uebersicht.person(kundenId == null ? "" : kundenId.strip());
        } catch (ApiFehler e) {
            throw new ApiFehler(404, "Zu dieser Kunden-ID gibt es keinen Eintrag.", "kundenId", "NICHT_GEFUNDEN");
        }
        ObjectNode o = json.createObjectNode();
        o.put("kundenId", p.kundenId()).put("name", p.name()).put("postfach", p.konto() != null);
        ArrayNode fach = o.putArray("fachvorgaenge");
        for (ObjectNode f : uebersicht.vorgaengeVon(p.kundenId(), false)) {
            if (f.path("offen").asBoolean(false) && Kundenregeln.BESCHWERDEN.contains(t(f, "typ"))) fach.add(f);
        }
        LocalDate ab = Datum.plusMonate(zeit.heute(), -Beschwerderegeln.WIEDERHOLUNG_MONATE);
        ArrayNode frueher = o.putArray("beschwerden");
        for (ObjectNode v : repo.servicevorgaengeVon(p.kundenId())) {
            if (Beschwerderegeln.istBeschwerde(v) && !tag(t(v, "erstellt")).isBefore(ab)) {
                frueher.addObject().put("nummer", t(v, "nummer")).put("titel", t(v, "titel")).put("erstellt", t(v, "erstellt")).put("offen", !abgeschlossen(v));
            }
        }
        return o;
    }

    // ------------------------------------------------------------------ Cockpit

    @Transactional
    public ObjectNode cockpit(Benutzer b) {
        nurSteuerung(b);
        LocalDate heute = zeit.heute();
        Map<String, ObjectNode> roh = new LinkedHashMap<>();
        beschwerden().forEach(v -> roh.put(t(v, "id"), v));
        List<ObjectNode> offen = new ArrayList<>();
        for (ObjectNode k : vorgaenge.kurzansichten(b)) {
            ObjectNode v = roh.get(t(k, "id"));
            if (v == null || !k.path("offen").asBoolean()) continue;
            JsonNode bs = v.path("beschwerde");
            ObjectNode e = k.deepCopy();
            e.put("kategorieText", Beschwerderegeln.KATEGORIEN.getOrDefault(t(bs, "kategorie"), ""));
            e.put("aufsicht", bs.path("aufsicht").asBoolean(false)).put("wiederholung", bs.path("wiederholung").path("anzahl").asInt(0));
            boolean bestaetigt = bs.path("bestaetigung").isObject();
            String bf = t(bs, "bestaetigungsfrist");
            e.put("bestaetigt", bestaetigt).put("bestaetigungsfrist", bf);
            e.put("bestaetigungUeberfaellig", !bestaetigt && !bf.isEmpty() && heute.isAfter(LocalDate.parse(bf)));
            e.put("bestaetigungFaellig", !bestaetigt && !bf.isEmpty() && !heute.isAfter(LocalDate.parse(bf)));
            boolean laeuftAb = !k.path("ueberfaellig").asBoolean() && !k.path("fristPausiert").asBoolean() && !t(k, "frist").isEmpty()
                    && Vorgangsregeln.arbeitstageZwischen(heute, LocalDate.parse(t(k, "frist"))) <= Beschwerderegeln.LAEUFT_AB_ARBEITSTAGE;
            e.put("laeuftAb", laeuftAb).put("betrifftPerson", !t(bs, "betroffenId").isEmpty());
            e.put("ohneKategorie", t(bs, "kategorie").isEmpty());
            e.put("anMichWeitergegeben", b.id.equals(t(bs.path("weitergabe"), "anId")));
            offen.add(e);
        }
        offen.sort(Comparator.comparing((ObjectNode e) -> !e.path("eskalationOffen").asBoolean())
                .thenComparing(e -> !(e.path("bestaetigungUeberfaellig").asBoolean() || e.path("ueberfaellig").asBoolean()))
                .thenComparing(e -> t(e, "frist").isEmpty() ? "9999" : t(e, "frist")));
        ObjectNode o = json.createObjectNode();
        ObjectNode z = o.putObject("kennzahlen");
        z.put("offen", offen.size());
        z.put("unzugewiesen", offen.stream().filter(e -> t(e, "bearbeiterId").isEmpty()).count());
        z.put("bestaetigungFaellig", offen.stream().filter(e -> e.path("bestaetigungFaellig").asBoolean()).count());
        z.put("bestaetigungUeberfaellig", offen.stream().filter(e -> e.path("bestaetigungUeberfaellig").asBoolean()).count());
        z.put("antwortUeberfaellig", offen.stream().filter(e -> e.path("ueberfaellig").asBoolean()).count());
        z.put("laeuftAb", offen.stream().filter(e -> e.path("laeuftAb").asBoolean()).count());
        z.put("eskaliert", offen.stream().filter(e -> e.path("eskalationOffen").asBoolean()).count());
        z.put("wiederholungen", offen.stream().filter(e -> e.path("wiederholung").asInt() > 0).count());
        z.put("aufsicht", offen.stream().filter(e -> e.path("aufsicht").asBoolean()).count());
        z.put("ohneKategorie", offen.stream().filter(e -> e.path("ohneKategorie").asBoolean()).count());
        o.set("beschwerden", json.valueToTree(offen));
        o.set("weitergaben", json.valueToTree(offen.stream().filter(e -> e.path("anMichWeitergegeben").asBoolean()).toList()));
        o.set("eingang", eingang(heute, roh.values()));
        return o;
    }

    /** Noch nicht erfasste Beschwerden: Kontakte mit dem Anliegen Beschwerde und offene Beschwerde-Anträge aus dem Portal. */
    private ArrayNode eingang(LocalDate heute, java.util.Collection<ObjectNode> beschwerden) {
        ArrayNode a = json.createArrayNode();
        LocalDate ab = heute.minusDays(30);
        for (ObjectNode c : repo.kontakte()) {
            if (!"BESCHWERDE".equals(t(c, "anliegen")) || !t(c, "vorgangId").isEmpty() || "AUS".equals(t(c, "richtung"))) continue;
            if (Set.of(Kontaktregeln.WARTEND, Kontaktregeln.IM_GESPRAECH).contains(t(c, "status")) || t(c, "eingang").isEmpty()) continue;
            if (tag(t(c, "eingang")).isBefore(ab)) continue;
            a.addObject().put("quelle", "KONTAKT").put("id", t(c, "id")).put("eingang", t(c, "eingang")).put("kundenId", t(c, "kundenId"))
                    .put("kundenName", t(c, "kundenName")).put("kanalText", Kontaktregeln.KANAELE.getOrDefault(t(c, "kanal"), t(c, "kanal")))
                    .put("betreff", t(c, "betreff")).put("statusText", Kontaktregeln.STATUS.getOrDefault(t(c, "status"), t(c, "status")));
        }
        Set<String> verknuepft = new HashSet<>();
        beschwerden.forEach(v -> verknuepft.add(t(v, "fachvorgangId")));
        Set<String> geprueft = new HashSet<>();
        for (String typ : Kundenregeln.BESCHWERDEN) {
            for (ObjectNode f : antraege.vomTyp(typ)) {
                if (verknuepft.contains(t(f, "id"))) continue;
                Benutzer k = benutzer.nachId(t(f, "benutzerId")).filter(Benutzer::istVersicherter).orElse(null);
                if (k == null || k.versichertennummer == null || !geprueft.add(k.id)) continue;
                String kundenId = Kundenregeln.kundenId(k.versichertennummer);
                for (ObjectNode x : uebersicht.vorgaengeVon(kundenId, false)) {
                    if (!Kundenregeln.BESCHWERDEN.contains(t(x, "typ")) || !x.path("offen").asBoolean(false) || verknuepft.contains(t(x, "id"))) continue;
                    a.addObject().put("quelle", "ANTRAG").put("id", t(x, "id")).put("nummer", t(x, "nummer")).put("eingang", t(x, "erstelltAm"))
                            .put("kundenId", kundenId).put("kundenName", k.vollerName()).put("kanalText", "Online-Geschäftsstelle (Beschwerdeformular)")
                            .put("betreff", t(x, "titel").isEmpty() ? t(x, "typText") : t(x, "titel")).put("statusText", t(x, "statusText"));
                }
            }
        }
        return a;
    }

    // ------------------------------------------------------------------ Angaben, Bestätigung, Lösung, Weitergabe

    /** Kategorie, Kanal, Aufsicht, Ursache (mit Notiz), Verbesserungsmaßnahme, betroffene Person (nur Beschwerdemanagement). */
    @Transactional
    public ObjectNode aendern(String id, JsonNode d, Benutzer b) {
        ObjectNode v = offeneBeschwerde(id, b);
        ObjectNode bs = v.withObject("beschwerde");
        List<String> teile = new ArrayList<>();
        if (d.has("kategorie")) {
            String k = t(d, "kategorie");
            if (!Beschwerderegeln.KATEGORIEN.containsKey(k)) throw new ApiFehler(400, "Bitte wählen Sie die Kategorie.", "kategorie");
            if (!k.equals(t(bs, "kategorie"))) {
                bs.put("kategorie", k);
                teile.add("Kategorie " + Beschwerderegeln.KATEGORIEN.get(k));
            }
        }
        if (d.has("kanal")) {
            String k = t(d, "kanal");
            if (!Kontaktregeln.KANAELE.containsKey(k)) throw new ApiFehler(400, "Bitte wählen Sie den Eingangskanal.", "kanal");
            if (!k.equals(t(bs, "kanal"))) {
                bs.put("kanal", k);
                teile.add("Eingangskanal " + Kontaktregeln.KANAELE.get(k));
            }
        }
        if (d.has("aufsicht") && d.path("aufsicht").isBoolean() && d.path("aufsicht").asBoolean() != bs.path("aufsicht").asBoolean(false)) {
            bs.put("aufsicht", d.path("aufsicht").asBoolean());
            teile.add(d.path("aufsicht").asBoolean() ? "über die Aufsichtsbehörde eingegangen" : "keine Aufsichtsbeschwerde");
        }
        if (d.has("ursache")) {
            String u = t(d, "ursache");
            if (!u.isEmpty() && !Beschwerderegeln.URSACHEN.containsKey(u)) throw new ApiFehler(400, "Bitte wählen Sie die Ursache.", "ursache");
            if (!u.equals(t(bs, "ursache"))) {
                if (u.isEmpty()) bs.remove("ursache"); else bs.put("ursache", u);
                teile.add(u.isEmpty() ? "Ursache entfernt" : "Ursache " + Beschwerderegeln.URSACHEN.get(u));
            }
        }
        if (d.has("ursacheNotiz")) {
            String n = text(d, "ursacheNotiz", "Die Notiz zur Ursache");
            if (!n.equals(t(bs, "ursacheNotiz"))) {
                bs.put("ursacheNotiz", n);
                teile.add("Notiz zur Ursache");
            }
        }
        if (d.has("massnahme")) {
            String m = text(d, "massnahme", "Die Maßnahme");
            if (!m.equals(t(bs, "massnahme"))) {
                bs.put("massnahme", m);
                teile.add(m.isEmpty() ? "Verbesserungsmaßnahme entfernt" : "Verbesserungsmaßnahme");
            }
        }
        if (d.has("betroffenId")) {
            if (!Beschwerderegeln.beschwerdemanagement(b)) {
                throw new ApiFehler(403, "Betroffene Mitarbeitende erfasst nur das Beschwerdemanagement.", "betroffenId", "NUR_BESCHWERDEMANAGEMENT");
            }
            String p = t(d, "betroffenId");
            if (!p.equals(t(bs, "betroffenId"))) {
                if (p.isEmpty()) {
                    bs.remove(List.of("betroffenId", "weitergabe"));
                    teile.add("Bezug zu einer Person entfernt");
                } else {
                    Benutzer x = benutzer.nachId(p).filter(m -> Benutzer.MITARBEITERROLLEN.contains(m.rolle))
                            .orElseThrow(() -> new ApiFehler(400, "Bitte wählen Sie eine Mitarbeiterin oder einen Mitarbeiter.", "betroffenId"));
                    if (x.id.equals(t(v, "bearbeiterId"))) {
                        throw new ApiFehler(409, "Die Beschwerde ist der betroffenen Person zugewiesen. Bitte weisen Sie sie zuerst jemand anderem zu.",
                                "betroffenId", "BETROFFEN");
                    }
                    bs.put("betroffenId", x.id);
                    bs.remove("weitergabe");
                    // Name nie in Historie oder Protokolltext: die Historie sehen alle Bearbeitenden
                    teile.add("betrifft eine Mitarbeiterin oder einen Mitarbeiter");
                }
            }
        }
        if (teile.isEmpty()) throw new ApiFehler(400, "Es gibt keine Änderung.", null, "UNVERAENDERT");
        speichern(v, "Beschwerde: " + String.join(", ", teile), "GEAENDERT", b);
        return vorgaenge.detail(id, b);
    }

    /** Eingangsbestätigung (Frist zwei Arbeitstage). Das Postfach versendet selbst; andere Wege werden dokumentiert. */
    @Transactional
    public ObjectNode bestaetigen(String id, JsonNode d, Benutzer b) {
        ObjectNode v = offeneBeschwerde(id, b);
        ObjectNode bs = v.withObject("beschwerde");
        if (bs.path("bestaetigung").isObject()) throw new ApiFehler(409, "Der Eingang ist bereits bestätigt.", null, "BEREITS_BESTAETIGT");
        String weg = t(d, "weg");
        if (!Beschwerderegeln.BESTAETIGUNGSWEGE.containsKey(weg)) throw new ApiFehler(400, "Bitte wählen Sie den Weg der Bestätigung.", "weg");
        if ("POSTFACH".equals(weg)) {
            Person p = uebersicht.person(t(v, "kundenId"));
            if (p.konto() == null) throw new ApiFehler(409, "Ohne Online-Konto gibt es kein Postfach. Bitte wählen Sie einen anderen Weg.", "weg", "KEIN_KONTO");
            String text = Postfach.anrede(p.konto()) + ",\n\nvielen Dank für Ihre Rückmeldung. Ihre Beschwerde ist bei uns eingegangen und hat die Nummer "
                    + t(v, "nummer") + ". Unser Beschwerdemanagement prüft den Sachverhalt und meldet sich spätestens bis zum " + Datum.format(t(v, "frist"))
                    + " bei Ihnen.\n\nIhre VitaPlus";
            postfach.nachricht(p.konto(), "Eingangsbestätigung Ihrer Beschwerde " + t(v, "nummer"), text,
                    Postfach.Optionen.von("KONTAKT", "Beschwerdemanagement VitaPlus"));
        }
        bs.putObject("bestaetigung").put("am", zeit.jetztIso()).put("weg", weg).put("von", b.vollerName());
        String frist = t(bs, "bestaetigungsfrist");
        boolean spaet = !frist.isEmpty() && zeit.heute().isAfter(LocalDate.parse(frist));
        speichern(v, "Eingang bestätigt (" + Beschwerderegeln.BESTAETIGUNGSWEGE.get(weg) + ")" + (spaet ? " – nach der Frist" : ""), "EINGANG_BESTAETIGT", b);
        return vorgaenge.detail(id, b);
    }

    /** Lösung dokumentieren: Ergebnis der Prüfung und Antwort an die Person; änderbar, solange die Beschwerde offen ist. */
    @Transactional
    public ObjectNode loesung(String id, JsonNode d, Benutzer b) {
        ObjectNode v = offeneBeschwerde(id, b);
        ObjectNode bs = v.withObject("beschwerde");
        String ergebnis = t(d, "ergebnis");
        if (!Beschwerderegeln.ERGEBNISSE.containsKey(ergebnis)) throw new ApiFehler(400, "Bitte wählen Sie das Ergebnis der Prüfung.", "ergebnis");
        String txt = text(d, "text", "Die Lösung");
        if (txt.isEmpty()) throw new ApiFehler(400, "Bitte beschreiben Sie die Lösung bzw. die Antwort an die Person.", "text");
        boolean neu = !bs.path("loesung").isObject();
        bs.putObject("loesung").put("ergebnis", ergebnis).put("text", txt).put("am", zeit.jetztIso()).put("von", b.vollerName());
        speichern(v, (neu ? "Lösung dokumentiert: " : "Lösung geändert: ") + Beschwerderegeln.ERGEBNISSE.get(ergebnis), "LOESUNG", b);
        return vorgaenge.detail(id, b);
    }

    /** Weitergabe einer Beschwerde über Mitarbeitende an die Teamleitung ihres Teams – nur das Beschwerdemanagement, einmal. */
    @Transactional
    public ObjectNode weitergeben(String id, JsonNode d, Benutzer b) {
        if (!Beschwerderegeln.beschwerdemanagement(b)) throw new ApiFehler(403, "Weitergeben kann nur das Beschwerdemanagement.", null, "NUR_BESCHWERDEMANAGEMENT");
        ObjectNode v = offeneBeschwerde(id, b);
        ObjectNode bs = v.withObject("beschwerde");
        String betroffen = t(bs, "betroffenId");
        if (betroffen.isEmpty()) throw new ApiFehler(409, "Die Beschwerde betrifft keine Person.", null, "KEINE_PERSON");
        if (bs.path("weitergabe").isObject()) throw new ApiFehler(409, "Die Beschwerde ist bereits weitergegeben.", null, "BEREITS_WEITERGEGEBEN");
        String teamId = repo.mitarbeiterprofil(betroffen).map(p -> t(p, "teamId")).orElse("");
        String leitung = teamId.isEmpty() ? "" : repo.serviceteam(teamId).map(x -> t(x, "leitungId")).orElse("");
        if (leitung.isEmpty() || leitung.equals(betroffen)) {
            throw new ApiFehler(409, "Für die betroffene Person ist keine Teamleitung hinterlegt (Servicecenter › Teams & Mitarbeitende).", null, "KEINE_TEAMLEITUNG");
        }
        String notiz = text(d, "notiz", "Die Notiz");
        bs.putObject("weitergabe").put("anId", leitung).put("anName", name(leitung)).put("am", zeit.jetztIso()).put("von", b.vollerName()).put("notiz", notiz);
        speichern(v, "An die zuständige Teamleitung weitergegeben (" + name(leitung) + ")", "WEITERGEGEBEN", b);
        return vorgaenge.detail(id, b);
    }

    // ------------------------------------------------------------------ Qualitätsbericht

    private static int monate(LocalDate von, LocalDate bis) {
        return (int) java.time.temporal.ChronoUnit.MONTHS.between(YearMonth.from(von), YearMonth.from(bis)) + 1;
    }

    private static Double quote(long teil, long ganz) {
        return ganz == 0 ? null : Math.round(1000.0 * teil / ganz) / 10.0;
    }

    private static boolean im(LocalDate d, LocalDate von, LocalDate bis) {
        return !d.isBefore(von) && !d.isAfter(bis);
    }

    private ArrayNode verteilung(Map<String, String> katalog, Map<String, Long> werte, String ohne) {
        ArrayNode a = json.createArrayNode();
        katalog.forEach((k, txt) -> {
            if (werte.getOrDefault(k, 0L) > 0) a.addObject().put("code", k).put("text", txt).put("anzahl", werte.get(k));
        });
        if (werte.getOrDefault("", 0L) > 0) a.addObject().put("code", "").put("text", ohne).put("anzahl", werte.get(""));
        return a;
    }

    /**
     * Qualitätsbericht für einen Zeitraum (Standard: die letzten zwölf Monate): Eingang und Abschluss je Monat, Beschwerdequote je
     * 1.000 Kontakte, Kategorien, Kanäle, Ursachen, Ergebnisse, Fristtreue, Wiederholungs- und Aufsichtsbeschwerden, Maßnahmen und
     * Zufriedenheit. Keine Werte je Mitarbeiterin oder Mitarbeiter.
     */
    @Transactional
    public ObjectNode bericht(String vonText, String bisText, Benutzer b) {
        nurSteuerung(b);
        LocalDate heute = zeit.heute();
        LocalDate bis, von;
        try {
            bis = bisText == null || bisText.isBlank() ? heute : LocalDate.parse(bisText);
            von = vonText == null || vonText.isBlank() ? YearMonth.from(heute).minusMonths(11).atDay(1) : LocalDate.parse(vonText);
        } catch (DateTimeParseException e) {
            throw new ApiFehler(400, "Bitte geben Sie gültige Daten an.", "von");
        }
        if (bis.isAfter(heute)) throw new ApiFehler(400, "Der Zeitraum endet spätestens heute.", "bis");
        if (von.isAfter(bis)) throw new ApiFehler(400, "Der Beginn liegt nach dem Ende.", "von");
        if (monate(von, bis) > Beschwerderegeln.MAX_BERICHT_MONATE) {
            throw new ApiFehler(400, "Der Bericht umfasst höchstens " + Beschwerderegeln.MAX_BERICHT_MONATE + " Monate.", "von");
        }
        vorgaenge.pruefen();
        List<ObjectNode> alle = beschwerden();
        List<ObjectNode> ein = alle.stream().filter(v -> im(tag(t(v, "erstellt")), von, bis)).toList();
        List<ObjectNode> zu = alle.stream().filter(v -> abgeschlossen(v) && im(tag(t(v.path("abschluss"), "am")), von, bis)).toList();

        ObjectNode o = json.createObjectNode();
        o.put("von", von.toString()).put("bis", bis.toString());
        long kontakte = repo.kontakte().stream().filter(c -> !"AUS".equals(t(c, "richtung")) && !t(c, "eingang").isEmpty() && im(tag(t(c, "eingang")), von, bis)).count();
        ObjectNode z = o.putObject("kennzahlen");
        z.put("eingegangen", ein.size()).put("abgeschlossen", zu.size()).put("offen", alle.stream().filter(v -> !abgeschlossen(v)).count());
        z.put("kontakte", kontakte);
        z.put("quote", kontakte < Beschwerderegeln.MIN_KONTAKTE_QUOTE ? null : Math.round(10000.0 * ein.size() / kontakte) / 10.0);
        z.put("mindestKontakte", Beschwerderegeln.MIN_KONTAKTE_QUOTE);
        long berechtigt = zu.stream().filter(v -> !"UNBERECHTIGT".equals(t(v.path("beschwerde").path("loesung"), "ergebnis"))).count();
        z.put("berechtigtQuote", quote(berechtigt, zu.size()));
        long wieder = ein.stream().filter(v -> v.path("beschwerde").has("wiederholung")).count();
        z.put("wiederholungen", wieder).put("wiederholungsquote", quote(wieder, ein.size()));
        z.put("aufsicht", ein.stream().filter(v -> v.path("beschwerde").path("aufsicht").asBoolean(false)).count());
        z.put("eskaliert", ein.stream().filter(v -> {
            for (JsonNode e : v.path("eskalationen")) if (e.path("stufe").asInt() >= 1) return true;
            return false;
        }).count());
        // Fristtreue
        long bestFaellig = 0, bestInFrist = 0;
        for (ObjectNode v : ein) {
            JsonNode bs = v.path("beschwerde");
            String f = t(bs, "bestaetigungsfrist");
            if (f.isEmpty()) continue;
            LocalDate frist = LocalDate.parse(f);
            if (bs.path("bestaetigung").isObject()) {
                bestFaellig++;
                if (!tag(t(bs.path("bestaetigung"), "am")).isAfter(frist)) bestInFrist++;
            } else if (heute.isAfter(frist)) bestFaellig++;
        }
        z.put("bestaetigungInFrist", quote(bestInFrist, bestFaellig));
        long antwortInFrist = zu.stream().filter(v -> t(v, "frist").isEmpty() || !tag(t(v.path("abschluss"), "am")).isAfter(LocalDate.parse(t(v, "frist")))).count();
        z.put("antwortInFrist", quote(antwortInFrist, zu.size()));
        z.put("dauerArbeitstage", zu.isEmpty() ? null
                : Math.round(10.0 * zu.stream().mapToInt(v -> Vorgangsregeln.arbeitstageZwischen(tag(t(v, "erstellt")), tag(t(v.path("abschluss"), "am")))).average().orElse(0)) / 10.0);

        // Verlauf je Monat
        ArrayNode monate = o.putArray("monate");
        for (YearMonth m = YearMonth.from(von); !m.isAfter(YearMonth.from(bis)); m = m.plusMonths(1)) {
            YearMonth mm = m;
            monate.addObject().put("monat", m.toString())
                    .put("eingegangen", ein.stream().filter(v -> YearMonth.from(tag(t(v, "erstellt"))).equals(mm)).count())
                    .put("abgeschlossen", zu.stream().filter(v -> YearMonth.from(tag(t(v.path("abschluss"), "am"))).equals(mm)).count());
        }
        // Kategorien mit Anteil berechtigt (abgeschlossene derselben Kategorie)
        ArrayNode kat = o.putArray("kategorien");
        Map<String, Long> katEin = zaehlen(ein, v -> t(v.path("beschwerde"), "kategorie"));
        for (Map.Entry<String, String> e : withOhne(Beschwerderegeln.KATEGORIEN, "noch ohne Kategorie").entrySet()) {
            long n = katEin.getOrDefault(e.getKey(), 0L);
            List<ObjectNode> zk = zu.stream().filter(v -> e.getKey().equals(t(v.path("beschwerde"), "kategorie"))).toList();
            if (n == 0 && zk.isEmpty()) continue;
            long ber = zk.stream().filter(v -> !"UNBERECHTIGT".equals(t(v.path("beschwerde").path("loesung"), "ergebnis"))).count();
            kat.addObject().put("code", e.getKey()).put("text", e.getValue()).put("eingegangen", n).put("abgeschlossen", zk.size())
                    .put("berechtigtQuote", quote(ber, zk.size()));
        }
        o.set("kanaele", verteilung(Kontaktregeln.KANAELE, zaehlen(ein, v -> t(v.path("beschwerde"), "kanal")), "ohne Angabe"));
        o.set("ursachen", verteilung(Beschwerderegeln.URSACHEN, zaehlen(zu, v -> t(v.path("beschwerde"), "ursache")), "ohne Angabe"));
        o.set("ergebnisse", verteilung(Beschwerderegeln.ERGEBNISSE, zaehlen(zu, v -> t(v.path("beschwerde").path("loesung"), "ergebnis")), "ohne Angabe"));
        // Maßnahmen ohne Vorgang und Person
        ArrayNode mass = o.putArray("massnahmen");
        alle.stream().filter(v -> !t(v.path("beschwerde"), "massnahme").isEmpty())
                .filter(v -> im(tag(abgeschlossen(v) ? t(v.path("abschluss"), "am") : t(v, "geaendert").isEmpty() ? t(v, "erstellt") : t(v, "geaendert")), von, bis))
                .sorted(Comparator.comparing((ObjectNode v) -> t(v, "erstellt")).reversed())
                .forEach(v -> mass.addObject().put("monat", YearMonth.from(tag(t(v, "erstellt"))).toString())
                        .put("kategorieText", Beschwerderegeln.KATEGORIEN.getOrDefault(t(v.path("beschwerde"), "kategorie"), "ohne Kategorie"))
                        .put("ursacheText", Beschwerderegeln.URSACHEN.getOrDefault(t(v.path("beschwerde"), "ursache"), "ohne Ursache"))
                        .put("massnahme", t(v.path("beschwerde"), "massnahme")).put("umgesetzt", abgeschlossen(v)));
        o.set("zufriedenheit", befragungen.auswertung(von, bis));
        o.put("hinweis", "Der Bericht enthält keine Werte je Mitarbeiterin oder Mitarbeiter; Beschwerden über Mitarbeitende zählen nur als Ursache.");
        return o;
    }

    private static Map<String, String> withOhne(Map<String, String> katalog, String ohne) {
        Map<String, String> m = new LinkedHashMap<>(katalog);
        m.put("", ohne);
        return m;
    }

    private static Map<String, Long> zaehlen(List<ObjectNode> l, java.util.function.Function<ObjectNode, String> f) {
        Map<String, Long> m = new LinkedHashMap<>();
        for (ObjectNode v : l) m.merge(f.apply(v), 1L, Long::sum);
        return m;
    }
}
