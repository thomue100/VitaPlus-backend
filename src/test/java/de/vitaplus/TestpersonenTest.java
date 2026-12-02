package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

class TestpersonenTest extends TestBasis {

    @AfterEach
    void aufraeumen() throws Exception {
        if (sandbox != null) post("/api/demo/zuruecksetzen", null);
        sandbox = null;
    }

    private int anzahl(JsonNode n) {
        return n.isArray() ? n.size() : n.path("eintraege").isArray() ? n.path("eintraege").size() : n.path("treffer").asInt(n.size());
    }

    @Test
    @DisplayName("Neue Testpersonen mit zwei Jahren Vorgeschichte: Vorgänge, Postfach, Beiträge, Familie, Pflege mit Vollmacht, Testausweise")
    void vorgeschichte() throws Exception {
        sandbox = "testpersonen01";
        for (String[] z : new String[][] {{"gertrud.lehmann@example.de", "Gertrud#Leh51"}, {"leon.hartmann@example.de", "Leon!Hart03"},
                {"markus.becker@example.de", "Markus#Beck80"}, {"helga.wagner@example.de", "Helga!Wag39"}, {"claudia.wagner@example.de", "Claudia#Wag67"},
                {"julia.neumann@example.de", "Julia!Neu87"}}) {
            String t = anmelden(z[0], z[1]);
            JsonNode v = get("/api/vorgaenge", t).body();
            assertThat(anzahl(v)).as(z[0] + " Vorgänge").isGreaterThanOrEqualTo(8);
            assertThat(anzahl(get("/api/nachrichten", t).body())).as(z[0] + " Nachrichten").isGreaterThanOrEqualTo(10);
        }
        String markus = anmelden("markus.becker@example.de", "Markus#Beck80");
        assertThat(get("/api/beitraege", markus).body().toString()).contains("Beitrag freiwillige Versicherung");
        String julia = anmelden("julia.neumann@example.de", "Julia!Neu87");
        assertThat(get("/api/familie", julia).body().toString()).contains("\"vorname\":\"Mia\"", "\"vorname\":\"Paul\"");
        String claudia = anmelden("claudia.wagner@example.de", "Claudia#Wag67");
        assertThat(get("/api/vollmachten", claudia).body().toString()).contains("Helga");
        assertThat(get("/api/demo/testausweise", null).body().toString()).contains("Gertrud Lehmann", "Julia Neumann");
    }
}
