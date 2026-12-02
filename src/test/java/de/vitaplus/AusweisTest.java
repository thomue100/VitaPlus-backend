package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

class AusweisTest extends TestBasis {

    @AfterEach
    void aufraeumen() throws Exception {
        if (sandbox != null) post("/api/demo/zuruecksetzen", null);
        sandbox = null;
    }

    @Test
    @DisplayName("Demo-Identitätsanbieter: Ausweis auflegen, falsche PIN, Sperre nach drei Fehlversuchen, Entsperren, Code nur einmal")
    void identifizierung() throws Exception {
        sandbox = "ausweistest01";
        JsonNode ausweise = get("/api/demo-idp/ausweise", null).body();
        assertThat(ausweise.toString()).contains("Anna Schmidt").doesNotContain("246813");
        assertThat(get("/api/demo/testausweise", null).body().toString()).contains("246813");

        String v = ausweisAuflegen("ANMELDUNG_EID", "u1");
        Antwort falsch = post("/api/demo-idp/vorgaenge/" + v + "/pin", Map.of("pin", "000000"));
        assertThat(falsch.status()).isEqualTo(400);
        assertThat(falsch.text("detail")).contains("Verbleibende Versuche: 2");
        Antwort richtig = post("/api/demo-idp/vorgaenge/" + v + "/pin", Map.of("pin", "246813"));
        assertThat(richtig.status()).isEqualTo(201);
        String code = richtig.text("code");
        assertThat(post("/api/auth/ausweis", Map.of("verfahren", "GESUNDHEITSID", "code", code)).status()).isEqualTo(400);
        Antwort login = post("/api/auth/ausweis", Map.of("verfahren", "EID", "code", code));
        assertThat(login.status()).as(login.body().toString()).isEqualTo(201);
        assertThat(login.body().path("benutzer").path("id").asString()).isEqualTo("u1");
        assertThat(post("/api/auth/ausweis", Map.of("verfahren", "EID", "code", code)).status()).isEqualTo(401);

        // Drei falsche PINs sperren den Ausweis
        String m = ausweisAuflegen("ANMELDUNG_EID", "u2");
        for (int i = 0; i < 2; i++) assertThat(post("/api/demo-idp/vorgaenge/" + m + "/pin", Map.of("pin", "111111")).status()).isEqualTo(400);
        Antwort sperre = post("/api/demo-idp/vorgaenge/" + m + "/pin", Map.of("pin", "111111"));
        assertThat(sperre.status()).isEqualTo(423);
        assertThat(sperre.text("code")).isEqualTo("AUSWEIS_GESPERRT");
        String maxAusweis = testausweisId("u2");
        String neu = post("/api/demo-idp/vorgaenge", Map.of("zweck", "ANMELDUNG_EID")).text("id");
        assertThat(post("/api/demo-idp/vorgaenge/" + neu + "/ausweis", Map.of("ausweisId", maxAusweis)).status()).isEqualTo(423);
        assertThat(post("/api/demo/testausweise/" + maxAusweis + "/entsperren", null).status()).isEqualTo(201);
        assertThat(post("/api/auth/ausweis", Map.of("verfahren", "EID", "code", ausweisCode("ANMELDUNG_EID", "u2", "135792"))).status()).isEqualTo(201);
    }

    @Test
    @DisplayName("GesundheitsID: Einrichtung nur mit eigenem Ausweis und Einwilligung, Übersicht, Anmeldung, Widerruf")
    void gesundheitsId() throws Exception {
        sandbox = "ausweistest02";
        String max = anmelden("max.mustermann@example.de", "Sicher#2026");
        assertThat(get("/api/epa", max).text("gesundheitsId")).isEqualTo("KEINE");
        String code = ausweisCode("GESUNDHEITSID", "u2", "135792");
        assertThat(post("/api/epa/gesundheitsid", Map.of("einwilligung", false, "code", code), max).text("feld")).isEqualTo("einwilligung");
        assertThat(post("/api/epa/gesundheitsid", Map.of("einwilligung", true, "code", ausweisCode("GESUNDHEITSID", "u1", "246813")), max).status()).isEqualTo(403);
        Antwort ok = post("/api/epa/gesundheitsid", Map.of("einwilligung", true, "code", code), max);
        assertThat(ok.status()).as(ok.body().toString()).isEqualTo(201);
        assertThat(ok.text("gesundheitsId")).isEqualTo("AKTIV");
        assertThat(ok.body().path("gesundheitsIdDaten").path("identifizierung").asString()).contains("Online-Ausweis");
        assertThat(ok.body().path("gesundheitsIdDaten").path("einwilligungText").asString()).contains("§ 291");
        Antwort login = post("/api/auth/ausweis", Map.of("verfahren", "GESUNDHEITSID", "code", ausweisCode("ANMELDUNG_GESUNDHEITSID", "u2", "135792")));
        assertThat(login.status()).isEqualTo(201);
        assertThat(loeschen("/api/epa/gesundheitsid", max).text("gesundheitsId")).isEqualTo("KEINE");
        assertThat(loeschen("/api/epa/gesundheitsid", max).status()).isEqualTo(409);
        assertThat(get("/api/nachrichten", max).body().toString()).contains("GesundheitsID ist eingerichtet", "GesundheitsID wurde gelöscht");
    }
}
