package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class DemoTest extends TestBasis {

    private static String eigenerBestand() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 20);
    }

    @Test
    @DisplayName("Gemeinsamer Bestand: kein anonymer Postausgang, keine Störung und kein Zeitraffer für alle")
    void gemeinsamerBestand() throws Exception {
        post("/api/passwort/vergessen", Map.of("email", ANNA, "geburtsdatum", "1986-05-17"));
        assertThat(get("/api/demo/postausgang", null).body().size()).isZero();
        assertThat(post("/api/demo/stoerung", Map.of("aktiv", true)).text("code")).isEqualTo("KEIN_TESTBESTAND");
        assertThat(post("/api/demo/zeitraffer", null).text("code")).isEqualTo("KEIN_TESTBESTAND");
        assertThat(jdbc.sql("select stoerung from systemzustand").query(Boolean.class).single()).isFalse();
    }

    @Test
    @DisplayName("Postausgang: E-Mails aus Abläufen ohne Anmeldung im eigenen Testbestand sichtbar, sonst nur für die eigene Person")
    void postausgang() throws Exception {
        sandbox = eigenerBestand();
        post("/api/passwort/vergessen", Map.of("email", ANNA, "geburtsdatum", "1986-05-17"));

        Antwort offen = get("/api/demo/postausgang", null);
        assertThat(offen.status()).isEqualTo(200);
        assertThat(offen.body().get(0).path("kanal").asString()).isEqualTo("EMAIL");
        assertThat(offen.body().get(0).path("betreff").asString()).isEqualTo("Passwort zurücksetzen");

        String anna = anmelden(ANNA, ANNA_PW);
        assertThat(get("/api/demo/postausgang", anna).body().get(0).path("empfaengerId").asString()).isEqualTo("u1");
        assertThat(get("/api/demo/postausgang", anmelden("erika.weber@example.de", "Erika!Weber1")).body().toString())
                .doesNotContain("Passwort zurücksetzen");

        assertThat(post("/api/demo/postausgang/gelesen", null, anna).status()).isEqualTo(201);
        assertThat(get("/api/demo/postausgang", anna).body().get(0).path("gelesen").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("Störung schalten: Uploads werden abgewiesen, danach wieder angenommen")
    void stoerung() throws Exception {
        sandbox = eigenerBestand();
        String anna = anmelden(ANNA, ANNA_PW);
        byte[] pdf = "%PDF-1.4\n".getBytes(StandardCharsets.US_ASCII);

        Antwort an = post("/api/demo/stoerung", Map.of("aktiv", true));
        assertThat(an.body().path("stoerung").asBoolean()).isTrue();
        Antwort gestoert = hochladen("a.pdf", "application/pdf", pdf, anna);
        assertThat(gestoert.status()).isEqualTo(503);
        assertThat(gestoert.text("code")).isEqualTo("DIENST_NICHT_ERREICHBAR");

        post("/api/demo/stoerung", Map.of("aktiv", false));
        assertThat(get("/api/demo/status", anna).body().path("rolle").asString()).isEqualTo("VERSICHERTER");
        assertThat(hochladen("a.pdf", "application/pdf", pdf, anna).status()).isEqualTo(201);
    }
}
