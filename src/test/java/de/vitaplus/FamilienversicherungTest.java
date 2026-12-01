package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class FamilienversicherungTest extends TestBasis {

    @Test
    @DisplayName("Grenzwerte sind ohne Anmeldung abrufbar; 2027 ist als vorläufig gekennzeichnet")
    void grenzwerte() throws Exception {
        Antwort a = get("/api/grenzwerte", null);
        assertThat(a.status()).isEqualTo(200);
        assertThat(a.body().path("jahre")).hasSize(3);
        assertThat(a.body().path("jahre").get(1).path("gesamteinkommen").asDouble()).isEqualTo(565);
        assertThat(a.body().path("jahre").get(2).path("jahresarbeitsentgeltgrenzeMonat").asDouble()).isEqualTo(7012.5);
        assertThat(a.body().path("jahre").get(2).path("endgueltig").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("Vorprüfung berücksichtigt gespeicherte Angehörige: Anna hat bereits einen Ehepartner, Max nicht")
    void vorpruefung() throws Exception {
        Map<String, Object> partnerin = Map.of("beziehung", "EHEPARTNER", "vorname", "Eva", "nachname", "Test", "geburtsdatum", "1990-01-01",
                "wohnsitzDeutschland", true, "vorversicherung", "KEINE", "beginn", java.time.LocalDate.now().plusMonths(1).withDayOfMonth(1).toString());
        Antwort anna = post("/api/familie/vorpruefung", partnerin, anmelden(ANNA, ANNA_PW));
        assertThat(anna.status()).isEqualTo(201);
        assertThat(anna.body().path("ergebnis").path("einstufung").asString()).isEqualTo("NICHT_MOEGLICH");
        assertThat(anna.body().path("ergebnis").path("gruende").get(0).path("feld").asString()).isEqualTo("beziehung");
        Antwort max = post("/api/familie/vorpruefung", partnerin, anmelden("max.mustermann@example.de", "Sicher#2026"));
        assertThat(max.body().path("ergebnis").path("einstufung").asString()).isEqualTo("MOEGLICH");
        assertThat(max.body().path("ergebnis").path("nachweise").toString()).contains("HEIRATSURKUNDE");
        assertThat(post("/api/familie/vorpruefung", partnerin, anmelden("sabine.mueller@vitaplus.de", "Sachbearbeitung1!")).status()).isEqualTo(403);
    }
}
