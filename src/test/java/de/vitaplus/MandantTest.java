package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class MandantTest extends TestBasis {

    private static String kennung() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 20);
    }

    private long feedback(String schema) {
        return jdbc.sql("select count(*) from " + schema + ".feedback").query(Long.class).single();
    }

    @Test
    @DisplayName("Jeder Testbestand hat eigene Daten und Sitzungen; Zurücksetzen stellt die Startdaten wieder her")
    void getrennteBestaende() throws Exception {
        String a = kennung(), b = kennung();
        long gemeinsam = feedback("public");

        sandbox = a;
        String tokenA = anmelden(ANNA, ANNA_PW);
        long start = feedback("m_" + a);
        assertThat(post("/api/feedback", Map.of("bewertung", 4, "text", "Nur im Bestand A")).status()).isEqualTo(201);
        assertThat(feedback("m_" + a)).isEqualTo(start + 1);

        sandbox = b;
        assertThat(get("/api/profil", tokenA).status()).isEqualTo(401);
        assertThat(get("/api/inhalte/faq", null).status()).isEqualTo(200);
        assertThat(feedback("m_" + b)).isEqualTo(start);
        assertThat(feedback("public")).isEqualTo(gemeinsam);

        sandbox = a;
        assertThat(get("/api/profil", tokenA).status()).isEqualTo(200);
        assertThat(post("/api/demo/zuruecksetzen", null).body().path("ok").asBoolean()).isTrue();
        assertThat(get("/api/profil", tokenA).status()).isEqualTo(401);
        assertThat(feedback("m_" + a)).isEqualTo(start);
    }

    @Test
    @DisplayName("Ungültige Kennung wird abgewiesen, der gemeinsame Bestand lässt sich nicht zurücksetzen")
    void grenzen() throws Exception {
        sandbox = "Kurz!";
        assertThat(get("/api/inhalte/faq", null).text("code")).isEqualTo("SANDBOX_UNGUELTIG");
        sandbox = null;
        assertThat(post("/api/demo/zuruecksetzen", null).text("code")).isEqualTo("KEIN_TESTBESTAND");
    }
}
