package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class FamilienversicherungTest extends TestBasis {

    private static final byte[] PDF = "%PDF-1.4\n%Geburtsurkunde\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII);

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

    @Test
    @DisplayName("Geburt melden prüft nach den Familienregeln: Einkommen des privat versicherten Ehegatten, Wahlrecht bei zwei gesetzlich Versicherten")
    void geburt() throws Exception {
        String anna = anmelden(ANNA, ANNA_PW);
        String datei = hochladen("Geburtsurkunde.pdf", "application/pdf", PDF, anna).text("id");
        java.util.function.Function<Map<String, Object>, Antwort> melden = mehr -> {
            Map<String, Object> d = new java.util.HashMap<>(Map.of("vorname", "Mia", "nachname", "Schmidt", "geburtsdatum",
                    java.time.LocalDate.now().minusDays(10).toString(), "geschlecht", "W"));
            d.putAll(mehr);
            try {
                return post("/api/antraege", Map.of("typ", "GEBURT", "daten", d, "anhaenge", java.util.List.of(Map.of("id", datei))), anna);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        };
        Antwort reich = melden.apply(Map.of("anderesElternteilVersicherung", "PKV", "verheiratet", true, "einkommenAnderesElternteil", 20000));
        assertThat(reich.status()).isEqualTo(422);
        assertThat(reich.text("feld")).isEqualTo("einkommenAnderesElternteil");
        Antwort ohneWahl = melden.apply(Map.of("anderesElternteilVersicherung", "GKV"));
        assertThat(ohneWahl.status()).isEqualTo(400);
        assertThat(ohneWahl.text("feld")).isEqualTo("versicherungUeber");
        Antwort anderer = melden.apply(Map.of("anderesElternteilVersicherung", "GKV", "versicherungUeber", "ANDERER"));
        assertThat(anderer.status()).isEqualTo(422);
        assertThat(anderer.text("feld")).isEqualTo("versicherungUeber");
        assertThat(melden.apply(Map.of("anderesElternteilVersicherung", "PKV", "verheiratet", true, "einkommenAnderesElternteil", 4000)).status()).isEqualTo(201);
    }

    @Test
    @DisplayName("Mitgliedsantrag: Angehörige nach den Familienregeln, Alter zum Beginn, Fehler mit Pfad des Listeneintrags")
    void mitgliedsantragMitAngehoerigen() throws Exception {
        java.time.LocalDate beginn = java.time.LocalDate.now().withDayOfMonth(1).plusMonths(1);
        Map<String, Object> daten = new java.util.HashMap<>(Map.of("anrede", "FRAU", "vorname", "Lena", "nachname", "Neu", "geburtsdatum", "1975-04-02",
                "staatsangehoerigkeit", "deutsch", "email", "lena.familie@example.de", "strasse", "Hauptstraße 1", "plz", "10115", "ort", "Berlin",
                "bundesland", "Berlin"));
        daten.putAll(Map.of("status", "RENTNER", "vorversicherung", "KEINE", "beginn", beginn.toString(), "tarif", "BASIS", "einwilligung", true,
                "familieMitversichern", true));
        Map<String, Object> kind = new java.util.HashMap<>(Map.of("vorname", "Kai", "nachname", "Neu", "geburtsdatum", beginn.minusYears(24).toString(), "beziehung", "KIND"));
        daten.put("familie", java.util.List.of(kind));
        Antwort ohneTaetigkeit = post("/api/oeffentlich/formulare/MITGLIEDSANTRAG", Map.of("daten", daten));
        assertThat(ohneTaetigkeit.status()).isEqualTo(400);
        assertThat(ohneTaetigkeit.text("feld")).isEqualTo("familie[0].taetigkeit");
        kind.put("taetigkeit", "ERWERBSTAETIG");
        kind.put("einkommenMonat", 2500);
        Antwort erwerbstaetig = post("/api/oeffentlich/formulare/MITGLIEDSANTRAG", Map.of("daten", daten));
        assertThat(erwerbstaetig.status()).isEqualTo(422);
        assertThat(erwerbstaetig.body().path("details").toString()).contains("familie[0].taetigkeit", "familie[0].einkommenMonat");
        kind.put("taetigkeit", "STUDIUM");
        kind.put("einkommenMonat", 300);
        kind.put("ausbildungEnde", beginn.plusMonths(8).toString());
        Antwort studium = post("/api/oeffentlich/formulare/MITGLIEDSANTRAG", Map.of("daten", daten));
        assertThat(studium.status()).isEqualTo(201);
    }
}
