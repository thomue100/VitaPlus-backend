package de.vitaplus.gesundheit;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Feste Kataloge aus der Simulation (Arztsuche, Gesundheitskurse); Quelle: {@code werkzeuge/kataloge-export.mjs}. */
@Component
public class Kataloge {

    private final List<ObjectNode> aerzte;
    private final List<ObjectNode> kurse;

    public Kataloge(JsonMapper json) {
        this.aerzte = lesen(json, "kataloge/aerzte.json");
        this.kurse = lesen(json, "kataloge/kurse.json");
    }

    private static List<ObjectNode> lesen(JsonMapper json, String pfad) {
        try (InputStream in = new ClassPathResource(pfad).getInputStream()) {
            List<ObjectNode> l = new ArrayList<>();
            for (JsonNode n : json.readTree(in)) l.add((ObjectNode) n);
            return List.copyOf(l);
        } catch (IOException e) {
            throw new UncheckedIOException("Katalog nicht lesbar: " + pfad, e);
        }
    }

    public List<ObjectNode> aerzte() {
        return aerzte;
    }

    public List<ObjectNode> kurse() {
        return kurse;
    }
}
