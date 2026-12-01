package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

class TestbestandGrenzeTest extends TestBasis {

    @DynamicPropertySource
    static void grenze(DynamicPropertyRegistry r) {
        r.add("vitaplus.neue-testbestaende-pro-stunde", () -> "1");
    }

    @Test
    @DisplayName("Neue Testbestände sind je Stunde begrenzt, vorhandene bleiben nutzbar")
    void grenze() throws Exception {
        String erster = UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        sandbox = erster;
        assertThat(get("/api/inhalte/faq", null).status()).isEqualTo(200);

        sandbox = UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        Antwort zweiter = senden(java.net.http.HttpRequest.newBuilder(uri("/api/inhalte/faq")).header("Origin", "http://localhost:4200").GET(), null);
        assertThat(zweiter.status()).isEqualTo(503);
        assertThat(zweiter.text("code")).isEqualTo("TESTBESTAENDE_ERSCHOEPFT");
        assertThat(zweiter.kopf("Access-Control-Allow-Origin")).isEqualTo("http://localhost:4200");

        sandbox = erster;
        assertThat(get("/api/inhalte/faq", null).status()).isEqualTo(200);
    }
}
