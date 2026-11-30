package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpRequest;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CorsTest extends TestBasis {

    private Antwort vorabanfrage(String ursprung) throws Exception {
        return senden(HttpRequest.newBuilder(uri("/api/auth/ich"))
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .header("Origin", ursprung)
                .header("Access-Control-Request-Method", "GET")
                .header("Access-Control-Request-Headers", "authorization,content-type,x-vp-sandbox"), null);
    }

    @Test
    @DisplayName("Vorabanfrage aus einem erlaubten Ursprung")
    void erlaubterUrsprung() throws Exception {
        Antwort a = vorabanfrage("https://vitaplus.example");
        assertThat(a.status()).isEqualTo(200);
        assertThat(a.kopf("Access-Control-Allow-Origin")).isEqualTo("https://vitaplus.example");
        assertThat(a.kopf("Access-Control-Allow-Headers")).containsIgnoringCase("authorization").containsIgnoringCase("x-vp-sandbox");
        assertThat(a.kopf("Access-Control-Allow-Credentials")).isNull();
    }

    @Test
    @DisplayName("Fremde Ursprünge werden abgewiesen")
    void fremderUrsprung() throws Exception {
        assertThat(vorabanfrage("https://boese.example").status()).isEqualTo(403);
    }

    @Test
    @DisplayName("Antworten auf echte Anfragen tragen den CORS-Kopf")
    void echteAnfrage() throws Exception {
        Antwort a = senden(HttpRequest.newBuilder(uri("/api/auth/login")).header("Origin", "http://localhost:4200")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("kennung", ANNA, "passwort", ANNA_PW)))), null);
        assertThat(a.status()).isEqualTo(201);
        assertThat(a.kopf("Access-Control-Allow-Origin")).isEqualTo("http://localhost:4200");
    }
}
