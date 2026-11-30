package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PasswortTest extends TestBasis {

    private String linkToken(String email, String geburtsdatum) throws Exception {
        Antwort a = post("/api/passwort/vergessen", Map.of("email", email, "geburtsdatum", geburtsdatum));
        assertThat(a.status()).isEqualTo(201);
        return a.text("entwicklerLink").replace("/passwort-neu?token=", "");
    }

    @Test
    @DisplayName("Passwort zurücksetzen beendet alte Sitzungen und gilt nur einmal")
    void zuruecksetzen() throws Exception {
        String alteSitzung = anmelden(ANNA, ANNA_PW);
        String token = linkToken(ANNA, "1986-05-17");

        assertThat(get("/api/passwort/token?token=" + token, null).body().path("gueltig").asBoolean()).isTrue();
        assertThat(post("/api/passwort/neu", Map.of("token", token, "passwort", ANNA_PW)).text("detail"))
                .isEqualTo("Das neue Passwort muss sich vom bisherigen unterscheiden.");
        assertThat(post("/api/passwort/neu", Map.of("token", token, "passwort", "schwach")).status()).isEqualTo(400);

        assertThat(post("/api/passwort/neu", Map.of("token", token, "passwort", "Neues#Passwort2027")).status()).isEqualTo(201);
        assertThat(get("/api/auth/ich", alteSitzung).status()).isEqualTo(401);
        assertThat(anmelden(ANNA, "Neues#Passwort2027")).isNotBlank();
        assertThat(get("/api/passwort/token?token=" + token, null).status()).isEqualTo(410);
        assertThat(jdbc.sql("select count(*) from nachricht where benutzer_id = 'u1' and daten->>'betreff' = 'Ihr Passwort wurde geändert'")
                .query(Long.class).single()).isEqualTo(1);
    }

    @Test
    @DisplayName("Zurücksetzen entsperrt einen gesperrten Zugang")
    void entsperren() throws Exception {
        String token = linkToken("jonas.klein@example.de", "1979-07-21");
        post("/api/passwort/neu", Map.of("token", token, "passwort", "Frankfurt#Zeil5"));
        assertThat(anmelden("jonas.klein@example.de", "Frankfurt#Zeil5")).isNotBlank();
    }

    @Test
    @DisplayName("Unbekannte Angaben erhalten dieselbe Antwort ohne Link")
    void gleicheAntwort() throws Exception {
        Antwort a = post("/api/passwort/vergessen", Map.of("email", "niemand@example.de", "geburtsdatum", "1990-01-01"));
        assertThat(a.status()).isEqualTo(201);
        assertThat(a.text("meldung")).startsWith("Falls die Angaben zu einem Zugang passen");
        assertThat(a.body().has("entwicklerLink")).isFalse();
        assertThat(get("/api/passwort/token?token=unsinn", null).status()).isEqualTo(410);
    }
}
