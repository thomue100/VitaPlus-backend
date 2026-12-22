package de.vitaplus.datenschutz;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Katalog {@code kataloge/datenschutz.json}: Datenbereiche (Pflichtenheft 12.4), Datenarten ohne Frist, technische und organisatorische Maßnahmen. */
@Component
public class Datenschutzkatalog {

    private final JsonNode katalog;

    Datenschutzkatalog(JsonMapper json) {
        try (InputStream in = new ClassPathResource("kataloge/datenschutz.json").getInputStream()) {
            this.katalog = json.readTree(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public String hinweis() {
        return katalog.path("hinweis").asString();
    }

    public JsonNode bereiche() {
        return katalog.path("bereiche");
    }

    public JsonNode ohneFrist() {
        return katalog.path("ohneFrist");
    }

    public JsonNode massnahmen() {
        return katalog.path("massnahmen");
    }

    public String bereichName(String code) {
        for (JsonNode b : bereiche()) if (code.equals(b.path("code").asString())) return b.path("name").asString();
        return code;
    }

    int bereichPosition(String code) {
        int i = 0;
        for (JsonNode b : bereiche()) {
            if (code.equals(b.path("code").asString())) return i;
            i++;
        }
        return i;
    }
}
