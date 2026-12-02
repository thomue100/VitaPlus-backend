package de.vitaplus.formulare;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Formularkatalog aus dem Frontend-Repo ({@code docs/api/formularkatalog.json}): Felder, Regeln, Optionen und Zuständigkeiten
 * aller Online-Anträge. Frontend und Backend prüfen damit nach denselben Regeln.
 */
@Component
public class Formularkatalog {

    private final Map<String, JsonNode> formulare = new LinkedHashMap<>();
    /** Fragebögen mit Einmal-PIN: nur über die Einmalformulare erreichbar, in keiner Antragsliste */
    private final Map<String, JsonNode> einmalformulare = new LinkedHashMap<>();

    public Formularkatalog(JsonMapper json) {
        try (InputStream in = new ClassPathResource("formulare/formularkatalog.json").getInputStream()) {
            JsonNode k = json.readTree(in);
            for (JsonNode f : k.path("formulare")) formulare.put(f.path("code").asString(), f);
            for (JsonNode f : k.path("einmalformulare")) einmalformulare.put(f.path("code").asString(), f);
        } catch (IOException e) {
            throw new UncheckedIOException("Formularkatalog nicht lesbar", e);
        }
    }

    public Optional<JsonNode> formular(String code) {
        return Optional.ofNullable(code == null ? null : formulare.get(code));
    }

    public Optional<JsonNode> einmalformular(String code) {
        return Optional.ofNullable(code == null ? null : einmalformulare.get(code));
    }

    public List<JsonNode> alleEinmalformulare() {
        return List.copyOf(einmalformulare.values());
    }

    public List<JsonNode> alle() {
        return List.copyOf(formulare.values());
    }

    /** Alle Felder über alle Schritte (ohne Unterfelder von Listen). */
    public static List<JsonNode> alleFelder(JsonNode def) {
        List<JsonNode> felder = new ArrayList<>();
        for (JsonNode s : def.path("schritte")) s.path("felder").forEach(felder::add);
        return felder;
    }

    public static boolean enthaelt(JsonNode liste, String wert) {
        for (JsonNode n : liste) if (wert.equals(n.asString())) return true;
        return false;
    }
}
