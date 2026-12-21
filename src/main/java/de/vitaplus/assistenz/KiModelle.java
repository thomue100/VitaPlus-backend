package de.vitaplus.assistenz;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import de.vitaplus.assistenz.Textmodell.Beispiel;
import de.vitaplus.assistenz.internal.AssistenzRepository;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.vertrieb.Partnerverwaltung;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Versionen der lernenden Textmodelle je Testbestand. Version 1 entsteht beim ersten Gebrauch aus den freigegebenen Startbeispielen;
 * Korrekturen der Mitarbeitenden werden pseudonymisiert vorgemerkt, von der CRM-Administration geprüft (freigeben, bearbeiten, verwerfen)
 * und erst mit dem nächsten Training Teil einer neuen Version. Jede Version nennt Umfang und Güte (Kreuzvalidierung).
 */
@Service
public class KiModelle {

    public static final String VORGEMERKT = "VORGEMERKT";
    public static final String FREIGEGEBEN = "FREIGEGEBEN";
    public static final String VERWORFEN = "VERWORFEN";
    public static final Map<String, String> BEISPIELSTATUS = Map.of(VORGEMERKT, "zur Prüfung", FREIGEGEBEN, "freigegeben", VERWORFEN, "verworfen");

    /** Startbeispiele je lernender Komponente */
    private static final Map<String, String> GRUNDLAGE = Map.of(KiVerzeichnis.POSTEINGANG_ANLIEGEN, "kataloge/ki-posteingang.json",
            KiVerzeichnis.DOKUMENTTYP, "kataloge/ki-dokumente.json");

    public static final int MAX_TEXT = 2000;

    public record Stand(Textmodell modell, int version) {
        public String bezeichnung(String komponente) {
            return "Textmodell „" + KiVerzeichnis.name(komponente) + "“ Version " + version;
        }
    }

    private final AssistenzRepository repo;
    private final Partnerverwaltung revision;
    private final JsonMapper json;
    private final Zeit zeit;
    private final Map<String, Stand> zwischenspeicher = new ConcurrentHashMap<>();
    private final Map<String, List<Beispiel>> grundlagen = new ConcurrentHashMap<>();
    private final Map<String, Map<String, String>> klassen = new ConcurrentHashMap<>();
    private final Map<String, JsonNode> kataloge = new ConcurrentHashMap<>();

    public KiModelle(AssistenzRepository repo, Partnerverwaltung revision, JsonMapper json, Zeit zeit) {
        this.repo = repo;
        this.revision = revision;
        this.json = json;
        this.zeit = zeit;
    }

    private static void lernendPruefen(String komponente) {
        if (!GRUNDLAGE.containsKey(komponente)) throw new ApiFehler(404, "Diese KI-Komponente lernt nicht aus Beispielen.", null, "NICHT_GEFUNDEN");
    }

    /** Freigegebene Startbeispiele (Produktbestandteil, für alle Testbestände gleich) */
    public List<Beispiel> startbeispiele(String komponente) {
        lernendPruefen(komponente);
        return grundlagen.computeIfAbsent(komponente, k -> {
            try (InputStream in = new ClassPathResource(GRUNDLAGE.get(k)).getInputStream()) {
                JsonNode d = json.readTree(in);
                kataloge.put(k, d);
                List<Beispiel> l = new ArrayList<>();
                for (JsonNode b : d.path("beispiele")) l.add(new Beispiel(b.path("text").asString(), b.path("klasse").asString()));
                Map<String, String> t = new java.util.LinkedHashMap<>();
                d.path("klassen").properties().forEach(e -> t.put(e.getKey(), e.getValue().asString()));
                klassen.put(k, java.util.Collections.unmodifiableMap(t));
                return List.copyOf(l);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    /** Der ganze Katalog der Komponente (Klassen, Beispiele und weitere Festlegungen wie Schutzregeln) */
    public JsonNode katalog(String komponente) {
        startbeispiele(komponente);
        return kataloge.get(komponente);
    }

    /** Klassen der Komponente mit Bezeichnung, in fester Reihenfolge */
    public Map<String, String> klassen(String komponente) {
        startbeispiele(komponente);
        return klassen.get(komponente);
    }

    /** Aktuelle Version des Modells; legt Version 1 an, wenn es noch keine gibt. */
    @Transactional
    public Stand aktuell(String komponente) {
        lernendPruefen(komponente);
        int version = repo.aktuelleVersion(komponente).orElseGet(() -> {
            anlegen(komponente, 1, List.of(), null);
            return repo.aktuelleVersion(komponente).orElse(1);
        });
        String schluessel = repo.schema() + "|" + komponente + "|" + version;
        return zwischenspeicher.computeIfAbsent(schluessel, s -> new Stand(Textmodell.ausJson(repo.modell(komponente, version).orElseThrow().path("modell")), version));
    }

    private ObjectNode anlegen(String komponente, int version, List<ObjectNode> korrekturen, Benutzer b) {
        List<Beispiel> alle = new ArrayList<>(startbeispiele(komponente));
        for (ObjectNode k : korrekturen) alle.add(new Beispiel(k.path("text").asString(), k.path("klasse").asString()));
        Textmodell m = Textmodell.trainieren(alle);
        ObjectNode d = json.createObjectNode();
        d.put("komponente", komponente).put("version", version).put("erstellt", zeit.jetztIso()).put("von", b == null ? "System (Erstausstattung)" : b.vollerName());
        d.put("startbeispiele", startbeispiele(komponente).size()).put("korrekturen", korrekturen.size()).put("beispiele", alle.size());
        d.put("guete", Math.round(Textmodell.guete(alle, 5) * 1000) / 1000.0);
        d.put("vokabular", m.vokabular());
        d.set("klassen", json.valueToTree(m.klassen()));
        d.set("korrekturIds", json.valueToTree(korrekturen.stream().map(k -> k.path("id").asString()).toList()));
        d.set("modell", m.alsJson(json));
        if (!repo.modellAnlegen(komponente, version, zeit.jetzt(), d) && b != null) {
            throw new ApiFehler(409, "Gerade wird schon trainiert. Bitte laden Sie die Seite neu.", null, "KONFLIKT");
        }
        return d;
    }

    /**
     * Korrektur vormerken: Die Person hat den Vorschlag geändert. Der Text wird pseudonymisiert; Texte mit Leistungsbezug werden
     * gar nicht erst vorgemerkt (Aufrufer prüft die Schutzregel).
     */
    @Transactional
    public void korrekturVormerken(String komponente, String text, String klasse, String vorher, String quelle, String vorschlagId, List<String> namen, Benutzer b) {
        lernendPruefen(komponente);
        String p = Textaufbereitung.pseudonymisieren(text, namen);
        if (p.length() > MAX_TEXT) p = p.substring(0, MAX_TEXT);
        if (Textaufbereitung.woerter(p).size() < 2) return;
        for (ObjectNode x : repo.beispiele(komponente, VORGEMERKT)) {
            if (quelle.equals(x.path("quelle").asString())) {
                x.put("klasse", klasse).put("text", p).put("geaendertAm", zeit.jetztIso());
                repo.beispielSpeichern(x, zeit.jetzt());
                return;
            }
        }
        ObjectNode x = json.createObjectNode();
        x.put("id", "TB-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase());
        x.put("komponente", komponente).put("status", VORGEMERKT).put("text", p).put("klasse", klasse).put("vorher", vorher);
        x.put("quelle", quelle).put("vorschlagId", vorschlagId).put("erstellt", zeit.jetztIso()).put("von", b.vollerName());
        repo.beispielSpeichern(x, zeit.jetzt());
    }

    public List<ObjectNode> beispiele(String komponente) {
        lernendPruefen(komponente);
        return repo.beispiele(komponente, null);
    }

    /** Vorgemerktes Beispiel freigeben (optional mit überarbeitetem Text oder anderer Klasse) oder verwerfen. */
    @Transactional
    public ObjectNode beispielEntscheiden(String id, JsonNode d, Benutzer b) {
        ObjectNode x = repo.beispiel(id).orElseThrow(() -> new ApiFehler(404, "Dieses Trainingsbeispiel gibt es nicht.", null, "NICHT_GEFUNDEN"));
        if (!VORGEMERKT.equals(x.path("status").asString())) throw new ApiFehler(409, "Über dieses Beispiel ist schon entschieden.", null, "SCHON_ENTSCHIEDEN");
        String entscheidung = d.path("entscheidung").asString("");
        if (!List.of(FREIGEGEBEN, VERWORFEN).contains(entscheidung)) throw new ApiFehler(400, "Bitte geben Sie das Beispiel frei oder verwerfen Sie es.", "entscheidung");
        if (FREIGEGEBEN.equals(entscheidung)) {
            String text = d.path("text").isString() ? d.path("text").asString().strip() : x.path("text").asString();
            if (text.length() > MAX_TEXT) throw new ApiFehler(400, "Der Text darf höchstens " + MAX_TEXT + " Zeichen lang sein.", "text");
            if (Textaufbereitung.woerter(text).size() < 2) throw new ApiFehler(400, "Bitte lassen Sie genug Text für das Training stehen.", "text");
            String klasse = d.path("klasse").isString() ? d.path("klasse").asString() : x.path("klasse").asString();
            if (!klassen(x.path("komponente").asString()).containsKey(klasse)) throw new ApiFehler(400, "Unbekannte Klasse.", "klasse");
            x.put("text", text).put("klasse", klasse);
        }
        x.put("status", entscheidung);
        x.putObject("entscheidung").put("am", zeit.jetztIso()).put("von", b.vollerName());
        repo.beispielSpeichern(x, zeit.jetzt());
        revision.revisionEintragen("KI_BEISPIEL", id, entscheidung, b, "Trainingsbeispiel " + (FREIGEGEBEN.equals(entscheidung) ? "freigegeben" : "verworfen"), null);
        return x;
    }

    /** Neue Version aus Startbeispielen und allen freigegebenen Korrekturen trainieren. */
    @Transactional
    public ObjectNode trainieren(String komponente, Benutzer b) {
        Stand alt = aktuell(komponente);
        List<ObjectNode> frei = repo.beispiele(komponente, FREIGEGEBEN);
        ObjectNode d = anlegen(komponente, alt.version() + 1, frei, b);
        revision.revisionEintragen("KI_MODELL", komponente, "TRAINIERT", b, KiVerzeichnis.name(komponente) + ": Version " + (alt.version() + 1) + " mit "
                + frei.size() + " freigegebenen Korrekturen, Güte " + Math.round(d.path("guete").asDouble() * 100) + " %", null);
        d.remove("modell");
        return d;
    }

    /** Versionen ohne Wortzählungen, neueste zuerst */
    public List<ObjectNode> versionen(String komponente) {
        aktuell(komponente);
        return repo.versionen(komponente);
    }
}
