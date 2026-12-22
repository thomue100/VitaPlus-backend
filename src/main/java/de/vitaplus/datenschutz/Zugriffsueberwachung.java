package de.vitaplus.datenschutz;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.datenschutz.internal.DatenschutzRepository;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Kundenauskunft;
import de.vitaplus.gemeinsam.Schutzvermerke;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kundenservice.PersonAufgerufen;
import de.vitaplus.vertrieb.Partnerverwaltung;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Auffällige Zugriffe (Pflichtenheft 12.3 „Sicherheitsüberwachung“): feste, nachvollziehbare Regeln über die Aufrufe der
 * Versichertenübersicht – viele verschiedene Personen in kurzer Zeit, Aufruf ohne erkennbaren Anlass, Aufruf eines besonders
 * geschützten Datensatzes. Treffer werden Meldungen an den Datenschutz, der sie mit Begründung als berechtigt oder als Verstoß
 * bewertet. Keine Bewertung von Personen durch das System, keine Rangliste; die Regeln sind mit der Interessenvertretung abzustimmen.
 */
@Service
public class Zugriffsueberwachung implements Schutzvermerke {

    public static final String HAEUFUNG = "HAEUFUNG", OHNE_ANLASS = "OHNE_ANLASS", GESCHUETZT = "GESCHUETZT";
    /** Schwelle: so viele verschiedene Personen … */
    public static final int HAEUFUNG_PERSONEN = 15;
    /** … in so vielen Minuten */
    public static final int HAEUFUNG_MINUTEN = 30;
    public static final Map<String, String> REGELN = geordnet(
            HAEUFUNG, "Viele Personen in kurzer Zeit",
            OHNE_ANLASS, "Aufruf ohne erkennbaren Anlass",
            GESCHUETZT, "Besonders geschützter Datensatz");
    public static final Map<String, String> BESCHREIBUNG = geordnet(
            HAEUFUNG, "Eine Person ruft in " + HAEUFUNG_MINUTEN + " Minuten die Versichertenübersicht von " + HAEUFUNG_PERSONEN
                    + " oder mehr verschiedenen Personen auf – Hinweis auf Durchblättern ohne Anlass.",
            OHNE_ANLASS, "Aufruf einer versicherten Person ohne offenen oder kürzlichen (30 Tage) Kontakt, Rückruf, Vorgang oder offene Wiedervorlage.",
            GESCHUETZT, "Aufruf einer Person mit Schutzvermerk (Mitarbeitende der Kasse, Personen des öffentlichen Lebens) – jeder Aufruf wird gemeldet.");
    public static final Map<String, String> GRUENDE = geordnet(
            "MITARBEITENDE", "Mitarbeiterin oder Mitarbeiter der VitaPlus",
            "OEFFENTLICH", "Person des öffentlichen Lebens",
            "SONSTIGES", "Besonderer Schutzbedarf");
    public static final String OFFEN = "OFFEN", BERECHTIGT = "BERECHTIGT", VERSTOSS = "VERSTOSS";
    public static final Map<String, String> STATUS = geordnet(OFFEN, "Offen", BERECHTIGT, "Berechtigt", VERSTOSS, "Verstoß");
    public static final int MIN_BEGRUENDUNG = 10, MAX_TEXT = 2000;
    static final String OBJEKT = "ZUGRIFFSMELDUNG";

    private final DatenschutzRepository repo;
    private final List<Kundenauskunft> module;
    private final Partnerverwaltung revision;
    private final JsonMapper json;
    private final Zeit zeit;

    public Zugriffsueberwachung(DatenschutzRepository repo, List<Kundenauskunft> module, Partnerverwaltung revision, JsonMapper json, Zeit zeit) {
        this.repo = repo;
        this.module = module;
        this.revision = revision;
        this.json = json;
        this.zeit = zeit;
    }

    private static Map<String, String> geordnet(String... p) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < p.length; i += 2) m.put(p[i], p[i + 1]);
        return java.util.Collections.unmodifiableMap(m);
    }

    private static String t(JsonNode n, String f) {
        return n.path(f).isString() ? n.path(f).asString() : "";
    }

    private Optional<String> name(String kundenId) {
        for (Kundenauskunft m : module) {
            Optional<String> n = m.name(kundenId);
            if (n.isPresent()) return n;
        }
        return Optional.empty();
    }

    // ------------------------------------------------------------------ Schutzvermerke (Erweiterungspunkt)

    @Override
    public Optional<String> vermerk(String kundenId) {
        return repo.schutzvermerk(kundenId).map(v -> "Besonders geschützter Datensatz (" + GRUENDE.getOrDefault(t(v, "grund"), t(v, "grund"))
                + "): Jeder Aufruf wird dem Datenschutz gemeldet. Bitte nur mit konkretem Anlass öffnen.");
    }

    // ------------------------------------------------------------------ Regeln

    @EventListener
    public void personAufgerufen(PersonAufgerufen e) {
        Instant jetzt = zeit.jetzt();
        LocalDate heute = zeit.heute();
        repo.zugriffSpeichern(e.benutzerId(), e.kundenId(), jetzt);
        ObjectNode zugriff = json.createObjectNode().put("zeitpunkt", zeit.jetztIso()).put("kundenId", e.kundenId()).put("name", e.name());
        if (e.anlass() != null) zugriff.put("anlass", e.anlass());

        Optional<ObjectNode> sv = repo.schutzvermerk(e.kundenId());
        if (sv.isPresent()) {
            melden(GESCHUETZT, e, e.kundenId(), heute, zugriff, "Schutzvermerk: " + GRUENDE.getOrDefault(t(sv.get(), "grund"), t(sv.get(), "grund"))
                    + (e.anlass() == null ? "; kein erkennbarer Anlass" : "; Anlass: " + e.anlass()));
        } else if (e.anlass() == null && !"INTERESSENT".equals(e.art())) {
            melden(OHNE_ANLASS, e, e.kundenId(), heute, zugriff, "Kein offener oder kürzlicher Kontakt, Rückruf, Vorgang und keine offene Wiedervorlage zu "
                    + e.name() + " (" + e.kundenId() + ")");
        }

        List<String> personen = repo.personenSeit(e.benutzerId(), jetzt.minus(Duration.ofMinutes(HAEUFUNG_MINUTEN)));
        if (personen.size() >= HAEUFUNG_PERSONEN) {
            String erklaerung = personen.size() + " verschiedene Personen in " + HAEUFUNG_MINUTEN + " Minuten (Schwelle " + HAEUFUNG_PERSONEN + ")";
            melden(HAEUFUNG, e, null, heute, zugriff, erklaerung);
        }
    }

    /** Neue Meldung oder – am selben Tag, solange offen – den Aufruf an die bestehende anhängen. */
    private void melden(String regel, PersonAufgerufen e, String kundenId, LocalDate tag, ObjectNode zugriff, String erklaerung) {
        Optional<ObjectNode> vorhanden = repo.offeneMeldung(regel, e.benutzerId(), kundenId, tag);
        ObjectNode m;
        if (vorhanden.isPresent()) {
            m = vorhanden.get();
            m.withArray("zugriffe").add(zugriff);
            m.put("erklaerung", erklaerung).put("zuletzt", zeit.jetztIso());
        } else {
            m = json.createObjectNode();
            m.put("id", repo.naechsteMeldung(tag.getYear())).put("regel", regel).put("benutzerId", e.benutzerId()).put("benutzer", e.benutzer())
                    .put("rolle", e.rolle()).put("tag", tag.toString()).put("erstellt", zeit.jetztIso()).put("zuletzt", zeit.jetztIso())
                    .put("status", OFFEN).put("erklaerung", erklaerung);
            if (kundenId != null) m.put("kundenId", kundenId).put("name", e.name());
            m.putArray("zugriffe").add(zugriff);
            revision.revisionEintragen(OBJEKT, m.path("id").asString(), "GEMELDET", null, REGELN.get(regel) + ": " + e.benutzer(), null);
        }
        m.put("anzahl", m.path("zugriffe").size());
        repo.meldungSpeichern(m);
    }

    // ------------------------------------------------------------------ Lesen

    private ObjectNode anzeigen(ObjectNode m) {
        m.put("regelName", REGELN.getOrDefault(t(m, "regel"), t(m, "regel"))).put("statusName", STATUS.getOrDefault(t(m, "status"), t(m, "status")));
        return m;
    }

    @Transactional(readOnly = true)
    public ObjectNode liste(Benutzer b) {
        ObjectNode o = json.createObjectNode();
        ArrayNode l = o.putArray("meldungen");
        int offen = 0, verstoss = 0, berechtigt = 0;
        String jahr = String.valueOf(zeit.heute().getYear());
        for (ObjectNode m : repo.meldungen(200)) {
            ObjectNode k = anzeigen(m);
            k.remove("zugriffe");
            l.add(k);
            String st = t(m, "status");
            if (OFFEN.equals(st)) offen++;
            else if (m.path("bewertung").path("am").asString("").startsWith(jahr)) {
                if (VERSTOSS.equals(st)) verstoss++;
                else berechtigt++;
            }
        }
        o.putObject("kennzahlen").put("offen", offen).put("verstoesseImJahr", verstoss).put("berechtigtImJahr", berechtigt);
        ArrayNode r = o.putArray("regeln");
        REGELN.forEach((code, name) -> r.addObject().put("code", code).put("name", name).put("beschreibung", BESCHREIBUNG.get(code)));
        ArrayNode s = o.putArray("schutzvermerke");
        for (ObjectNode v : repo.schutzvermerke()) s.add(v.put("grundName", GRUENDE.getOrDefault(t(v, "grund"), t(v, "grund"))));
        o.set("gruende", json.valueToTree(GRUENDE));
        o.put("hinweis", "Die Regeln sind fest und für alle gleich; das System bewertet keine Personen. Vor dem Einsatz sind sie mit der "
                + "Interessenvertretung abzustimmen (§ 26 BDSG, Mitbestimmung bei technischer Überwachung). Gemeldet wird nur an den Datenschutz.");
        o.putObject("rechte").put("bewerten", Benutzer.DATENSCHUTZ.equals(b.rolle));
        return o;
    }

    @Transactional(readOnly = true)
    public ObjectNode detail(String id, Benutzer b) {
        ObjectNode m = anzeigen(repo.meldung(id).orElseThrow(() -> new ApiFehler(404, "Meldung nicht gefunden.")));
        m.put("beschreibung", BESCHREIBUNG.get(t(m, "regel")));
        m.putObject("rechte").put("bewerten", Benutzer.DATENSCHUTZ.equals(b.rolle) && OFFEN.equals(t(m, "status")));
        return m;
    }

    // ------------------------------------------------------------------ Bewerten

    /** Bewertung durch den Datenschutz: berechtigt oder Verstoß, immer mit Begründung; bei Verstoß Angabe zur Meldepflicht (Art. 33 DSGVO). */
    @Transactional
    public ObjectNode bewerten(String id, JsonNode eingabe, Benutzer b) {
        ObjectNode m = repo.meldung(id).orElseThrow(() -> new ApiFehler(404, "Meldung nicht gefunden."));
        if (!OFFEN.equals(t(m, "status"))) throw new ApiFehler(409, "Die Meldung ist bereits bewertet.", null, "BEWERTET");
        JsonNode d = eingabe == null ? json.createObjectNode() : eingabe;
        String ergebnis = t(d, "ergebnis");
        if (!List.of(BERECHTIGT, VERSTOSS).contains(ergebnis)) throw new ApiFehler(400, "Bitte wählen Sie die Bewertung.", "ergebnis");
        String grund = t(d, "begruendung").strip();
        if (grund.length() < MIN_BEGRUENDUNG) throw new ApiFehler(400, "Bitte begründen Sie die Bewertung.", "begruendung");
        if (grund.length() > MAX_TEXT) throw new ApiFehler(400, "Die Begründung darf höchstens " + MAX_TEXT + " Zeichen lang sein.", "begruendung");
        ObjectNode bw = m.putObject("bewertung").put("ergebnis", ergebnis).put("begruendung", grund).put("am", zeit.jetztIso()).put("von", b.vollerName());
        if (VERSTOSS.equals(ergebnis)) {
            boolean art33 = d.path("art33").asBoolean(false);
            bw.put("art33", art33);
            bw.put("hinweis", art33 ? "Meldung an die Aufsichtsbehörde binnen 72 Stunden ab Kenntnis (Art. 33 DSGVO); Benachrichtigung der Person prüfen (Art. 34)."
                    : "Keine Meldung an die Aufsicht erforderlich (voraussichtlich kein Risiko für die Person); Begründung dokumentiert (Art. 33 Abs. 5 DSGVO).");
        }
        m.put("status", ergebnis);
        repo.meldungSpeichern(m);
        revision.revisionEintragen(OBJEKT, id, "BEWERTET", b, REGELN.get(t(m, "regel")) + ": " + STATUS.get(ergebnis)
                + (bw.path("art33").asBoolean(false) ? " – Meldung an die Aufsicht" : ""), null);
        return detail(id, b);
    }

    // ------------------------------------------------------------------ Schutzvermerke pflegen

    @Transactional
    public ObjectNode vermerkSetzen(JsonNode eingabe, Benutzer b) {
        JsonNode d = eingabe == null ? json.createObjectNode() : eingabe;
        String kunde = t(d, "kundenId").strip().toUpperCase(Locale.ROOT);
        if (kunde.isEmpty()) throw new ApiFehler(400, "Bitte geben Sie die Kunden- oder Versichertennummer an.", "kundenId");
        if (!kunde.startsWith("K-") && !kunde.startsWith("I-")) kunde = "K-" + kunde;
        String kundenId = kunde;
        String name = name(kundenId).orElseThrow(() -> new ApiFehler(400, "Zu dieser Nummer gibt es keine Person.", "kundenId"));
        String grund = t(d, "grund");
        if (!GRUENDE.containsKey(grund)) throw new ApiFehler(400, "Bitte wählen Sie den Grund.", "grund");
        ObjectNode v = json.createObjectNode().put("kundenId", kundenId).put("name", name).put("grund", grund).put("am", zeit.jetztIso()).put("von", b.vollerName());
        repo.schutzvermerkSpeichern(v);
        revision.revisionEintragen(OBJEKT, kundenId, "SCHUTZVERMERK", b, "Schutzvermerk gesetzt: " + GRUENDE.get(grund), null);
        return liste(b);
    }

    @Transactional
    public ObjectNode vermerkEntfernen(String kundenId, Benutzer b) {
        if (!repo.schutzvermerkLoeschen(kundenId)) throw new ApiFehler(404, "Kein Schutzvermerk zu dieser Person.");
        revision.revisionEintragen(OBJEKT, kundenId, "SCHUTZVERMERK", b, "Schutzvermerk entfernt", null);
        return liste(b);
    }

    // ------------------------------------------------------------------ Startdaten

    /** Schutzvermerke und Beispielmeldungen für den Demo-Bestand; Namen kommen aus den Fachmodulen. */
    @Transactional
    public void startdatenLaden(JsonNode daten) {
        for (JsonNode x : daten.path("schutzvermerke")) {
            ObjectNode v = (ObjectNode) x.deepCopy();
            name(t(v, "kundenId")).ifPresent(n -> repo.schutzvermerkSpeichern(v.put("name", n)));
        }
        for (JsonNode x : daten.path("meldungen")) {
            ObjectNode m = (ObjectNode) x.deepCopy();
            LocalDate tag = LocalDate.parse(t(m, "tag"));
            m.put("id", repo.naechsteMeldung(tag.getYear()));
            ArrayNode zugriffe = m.putArray("zugriffe");
            List<String> kunden = new ArrayList<>();
            x.path("kunden").forEach(k -> kunden.add(k.asString()));
            java.time.LocalDateTime start = tag.atTime(java.time.LocalTime.parse(t(m, "beginn")));
            java.time.format.DateTimeFormatter iso = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");
            for (int i = 0; i < kunden.size(); i++) {
                String k = kunden.get(i);
                int fi = i;
                name(k).ifPresent(n -> zugriffe.addObject().put("zeitpunkt", start.plusSeconds(95L * fi).format(iso)).put("kundenId", k).put("name", n));
            }
            m.remove(List.of("kunden", "beginn"));
            if (m.has("kundenId")) name(t(m, "kundenId")).ifPresent(n -> m.put("name", n));
            m.put("anzahl", zugriffe.size()).put("erstellt", zugriffe.isEmpty() ? tag + "T09:00:00" : zugriffe.get(0).path("zeitpunkt").asString())
                    .put("zuletzt", zugriffe.isEmpty() ? tag + "T09:00:00" : zugriffe.get(zugriffe.size() - 1).path("zeitpunkt").asString());
            if (HAEUFUNG.equals(t(m, "regel"))) {
                m.put("erklaerung", zugriffe.size() + " verschiedene Personen in " + HAEUFUNG_MINUTEN + " Minuten (Schwelle " + HAEUFUNG_PERSONEN + ")");
            }
            repo.meldungSpeichern(m);
        }
    }
}
