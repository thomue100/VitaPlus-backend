package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

import de.vitaplus.kommunikation.internal.EmailVersand;
import de.vitaplus.kommunikation.Versand;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** E-Mail-Versand gegen einen nachgebildeten Brevo-Endpunkt (ohne Spring, ohne Datenbank). */
class EmailVersandTest {

    private final JsonMapper json = JsonMapper.builder().build();
    private final LinkedBlockingQueue<String[]> eingang = new LinkedBlockingQueue<>();
    private HttpServer server;

    @BeforeEach
    void starten() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v3/smtp/email", t -> {
            eingang.add(new String[] {t.getRequestHeaders().getFirst("api-key"), new String(t.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)});
            byte[] a = "{\"messageId\":\"<1@brevo>\"}".getBytes(StandardCharsets.UTF_8);
            t.sendResponseHeaders(201, a.length);
            t.getResponseBody().write(a);
            t.close();
        });
        server.start();
    }

    @AfterEach
    void stoppen() {
        server.stop(0);
    }

    private EmailVersand versand(String empfaenger, int limit) {
        return new EmailVersand("test-schluessel", "absender@vitaplus-test.de", "VitaPlus", empfaenger, "https://vitaplus.example/", limit,
                "http://127.0.0.1:" + server.getAddress().getPort() + "/v3/smtp/email", json);
    }

    @Test
    @DisplayName("Nur Empfänger aus der Positivliste (Adresse oder Domain); ohne Liste ist der Versand aus")
    void positivliste() {
        EmailVersand v = versand("pia@firma.de, @team.de", 10);
        assertThat(v.aktiv()).isTrue();
        assertThat(v.empfaengerErlaubt("Pia@Firma.de")).isTrue();
        assertThat(v.empfaengerErlaubt("max@team.de")).isTrue();
        assertThat(v.empfaengerErlaubt("anna.schmidt@example.de")).isFalse();
        assertThat(v.empfaengerErlaubt("max@team.de.boese.com")).isFalse();
        assertThat(v.empfaengerErlaubt(null)).isFalse();
        assertThat(versand("", 10).aktiv()).isFalse();
    }

    @Test
    @DisplayName("Verschickt Text und HTML mit absolutem Link und Testhinweis; HTML-Zeichen werden maskiert")
    void verschicken() throws Exception {
        versand("@team.de", 10).senden("max@team.de", "Neue Nachricht <wichtig>", "Guten Tag,\n\nes gibt Neues.", new Versand.Link("Zum Postfach", "/postfach/n1"));
        String[] anfrage = eingang.poll(10, TimeUnit.SECONDS);
        assertThat(anfrage).isNotNull();
        assertThat(anfrage[0]).isEqualTo("test-schluessel");
        JsonNode body = json.readTree(anfrage[1]);
        assertThat(body.path("to").get(0).path("email").asString()).isEqualTo("max@team.de");
        assertThat(body.path("subject").asString()).isEqualTo("[VitaPlus Test] Neue Nachricht <wichtig>");
        assertThat(body.path("textContent").asString()).contains("Zum Postfach: https://vitaplus.example/postfach/n1").contains("fiktive Krankenkasse");
        assertThat(body.path("htmlContent").asString()).contains("href=\"https://vitaplus.example/postfach/n1\"").contains("Neue Nachricht &lt;wichtig&gt;");
    }

    @Test
    @DisplayName("Nicht erlaubte Empfänger und Mails über dem Tageslimit werden nicht verschickt")
    void grenzen() throws Exception {
        EmailVersand v = versand("@team.de", 1);
        v.senden("anna.schmidt@example.de", "A", "Text", null);
        v.senden("max@team.de", "B", "Text", null);
        v.senden("max@team.de", "C", "Text", null);
        assertThat(eingang.poll(10, TimeUnit.SECONDS)).isNotNull();
        assertThat(eingang.poll(2, TimeUnit.SECONDS)).isNull();
    }
}
