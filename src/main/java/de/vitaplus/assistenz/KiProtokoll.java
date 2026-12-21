package de.vitaplus.assistenz;

import java.time.Instant;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import de.vitaplus.assistenz.internal.AssistenzRepository;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Zeit;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Protokoll der KI-Vorschläge: Jeder Vorschlag wird mit Eingabebezug, Vorschlag, Begründung und Modellversion festgehalten; die
 * Mitarbeitenden übernehmen, ändern oder lehnen ihn ab (mit Person und Zeitpunkt). Einträge werden nach
 * {@value #AUFBEWAHRUNG_MONATE} Monaten gelöscht (beim nächsten Zugriff, ohne Zeitplaner). Auswertungen gibt es nur je Komponente,
 * nie je Person.
 */
@Service
public class KiProtokoll {

    public static final int AUFBEWAHRUNG_MONATE = 12;

    public static final String OFFEN = "OFFEN";
    public static final String UEBERNOMMEN = "UEBERNOMMEN";
    public static final String GEAENDERT = "GEAENDERT";
    public static final String ABGELEHNT = "ABGELEHNT";

    public static final Map<String, String> STATUS = Map.of(OFFEN, "offen", UEBERNOMMEN, "übernommen", GEAENDERT, "geändert", ABGELEHNT, "abgelehnt");

    private final AssistenzRepository repo;
    private final JsonMapper json;
    private final Zeit zeit;

    public KiProtokoll(AssistenzRepository repo, JsonMapper json, Zeit zeit) {
        this.repo = repo;
        this.json = json;
        this.zeit = zeit;
    }

    private Instant stichtag() {
        return zeit.jetzt().atZone(ZoneId.of("Europe/Berlin")).minusMonths(AUFBEWAHRUNG_MONATE).toInstant();
    }

    /** Löscht Vorschläge, die älter als die Aufbewahrungsfrist sind. */
    @Transactional
    public int bereinigen() {
        return repo.vorschlaegeLoeschenVor(stichtag());
    }

    /**
     * Neuen Vorschlag festhalten (Status offen).
     *
     * @param vorschlag  die vorgeschlagenen Werte
     * @param begruendung nachvollziehbare Gründe (z. B. ausschlaggebende Wörter)
     * @param modell     Verfahren und Version, z. B. „Textmodell Posteingang v2“
     */
    @Transactional
    public ObjectNode erfassen(String komponente, String objektArt, String objektId, ObjectNode vorschlag, List<String> begruendung, String modell) {
        bereinigen();
        ObjectNode v = json.createObjectNode();
        v.put("id", "KI-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase());
        v.put("komponente", komponente);
        v.put("komponenteText", KiVerzeichnis.name(komponente));
        v.put("objektArt", objektArt);
        v.put("objektId", objektId);
        v.put("erstellt", zeit.jetztIso());
        v.put("status", OFFEN);
        v.set("vorschlag", vorschlag);
        v.set("begruendung", json.valueToTree(begruendung));
        v.put("modell", modell);
        repo.vorschlagSpeichern(v, zeit.jetzt());
        return v;
    }

    /**
     * Entscheidung über einen offenen Vorschlag.
     *
     * @param wert bei {@code GEAENDERT} der Wert, den die Person stattdessen gewählt hat
     */
    @Transactional
    public ObjectNode entscheiden(String id, String entscheidung, JsonNode wert, String grund, Benutzer b) {
        if (!List.of(UEBERNOMMEN, GEAENDERT, ABGELEHNT).contains(entscheidung)) throw new ApiFehler(400, "Bitte übernehmen, ändern oder lehnen Sie den Vorschlag ab.", "entscheidung");
        if (grund != null && grund.length() > 500) throw new ApiFehler(400, "Die Begründung darf höchstens 500 Zeichen lang sein.", "grund");
        ObjectNode v = repo.vorschlag(id).orElseThrow(() -> new ApiFehler(404, "Diesen KI-Vorschlag gibt es nicht (mehr).", null, "NICHT_GEFUNDEN"));
        if (!OFFEN.equals(v.path("status").asString())) throw new ApiFehler(409, "Über diesen KI-Vorschlag ist schon entschieden.", null, "SCHON_ENTSCHIEDEN");
        v.put("status", entscheidung);
        ObjectNode e = v.putObject("entscheidung").put("am", zeit.jetztIso()).put("vonId", b.id).put("von", b.vollerName());
        if (wert != null && !wert.isNull()) e.set("wert", wert);
        if (grund != null && !grund.isBlank()) e.put("grund", grund.strip());
        // Bei vorhandenem Eintrag bleibt der Zeitpunkt der Erstellung erhalten
        repo.vorschlagSpeichern(v, zeit.jetzt());
        return v;
    }

    public java.util.Optional<ObjectNode> lesen(String id) {
        return repo.vorschlag(id);
    }

    public List<ObjectNode> zuObjekt(String objektArt, String objektId) {
        return repo.vorschlaegeZu(objektArt, objektId);
    }

    /** Die neuesten Vorschläge (für Revision und Compliance), optional einer Komponente */
    @Transactional
    public List<ObjectNode> neueste(String komponente, int max) {
        bereinigen();
        List<ObjectNode> l = repo.vorschlaegeSeit(stichtag(), komponente, max);
        l.forEach(v -> v.put("statusText", STATUS.getOrDefault(v.path("status").asString(), v.path("status").asString())));
        return l;
    }

    /** Anzahl je Komponente und Entscheidung in den letzten Tagen; Quote = übernommen ohne Änderung unter den entschiedenen */
    public Map<String, Map<String, Long>> kennzahlen(int tage) {
        Map<String, Map<String, Long>> m = new LinkedHashMap<>();
        for (Object[] z : repo.zaehlen(zeit.jetzt().minusSeconds(tage * 86400L))) {
            m.computeIfAbsent((String) z[0], k -> new LinkedHashMap<>()).put((String) z[1], (Long) z[2]);
        }
        return m;
    }
}
