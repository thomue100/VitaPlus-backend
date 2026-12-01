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
        post("/api/auth/login", Map.of("kennung", "max.mustermann@example.de", "passwort", "Sicher#2026"));
        assertThat(get("/api/demo/postausgang", null).body().size()).isZero();
        assertThat(post("/api/demo/stoerung", Map.of("aktiv", true)).text("code")).isEqualTo("KEIN_TESTBESTAND");
        assertThat(post("/api/demo/zeitraffer", null).text("code")).isEqualTo("KEIN_TESTBESTAND");
        assertThat(jdbc.sql("select stoerung from systemzustand").query(Boolean.class).single()).isFalse();
    }

    @Test
    @DisplayName("Postausgang: Anmeldecode ohne Anmeldung sichtbar, danach nur noch für die eigene Person")
    void postausgang() throws Exception {
        sandbox = eigenerBestand();
        Antwort erst = post("/api/auth/login", Map.of("kennung", "max.mustermann@example.de", "passwort", "Sicher#2026"));
        String vorlaeufig = erst.text("token");

        Antwort offen = get("/api/demo/postausgang", vorlaeufig);
        assertThat(offen.status()).isEqualTo(200);
        assertThat(offen.body().get(0).path("kanal").asString()).isEqualTo("SMS");
        assertThat(offen.body().get(0).path("text").asString()).contains("246810");

        String max = post("/api/auth/zwei-faktor", Map.of("token", vorlaeufig, "code", "246810")).text("token");
        // Nach der Anmeldung gehört der Code nur noch Max – ohne Anmeldung ist er nicht mehr zu sehen
        assertThat(get("/api/demo/postausgang", null).body().size()).isZero();
        assertThat(get("/api/demo/postausgang", max).body().get(0).path("empfaengerId").asString()).isEqualTo("u2");
        assertThat(get("/api/demo/postausgang", anmelden(ANNA, ANNA_PW)).body().size()).isZero();

        assertThat(post("/api/demo/postausgang/gelesen", null, max).status()).isEqualTo(201);
        assertThat(get("/api/demo/postausgang", max).body().get(0).path("gelesen").asBoolean()).isTrue();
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
