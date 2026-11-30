package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class RegistrierungTest extends TestBasis {

    private static final String LAURA_PW = "Hamburg#Hafen7";

    private Map<String, Object> laura(String identifizierung) {
        Map<String, Object> m = new HashMap<>();
        m.put("versichertennummer", "e111222333");
        m.put("geburtsdatum", "1995-04-12");
        m.put("email", "laura.becker@example.de");
        m.put("passwort", LAURA_PW);
        m.put("mobil", "0170 1112223");
        m.put("nutzungsbedingungen", true);
        m.put("datenschutz", true);
        m.put("identifizierung", identifizierung);
        return m;
    }

    @Test
    @DisplayName("Mitgliedschaft prüfen")
    void pruefen() throws Exception {
        Antwort ok = post("/api/registrierung/pruefen", Map.of("versichertennummer", "E111222333", "geburtsdatum", "1995-04-12"));
        assertThat(ok.status()).isEqualTo(201);
        assertThat(ok.text("vorname")).isEqualTo("Laura");
        assertThat(ok.text("ort")).isEqualTo("Hamburg");

        Antwort vorhanden = post("/api/registrierung/pruefen", Map.of("versichertennummer", "A123456789", "geburtsdatum", "1986-05-17"));
        assertThat(vorhanden.status()).isEqualTo(409);
        assertThat(vorhanden.text("code")).isEqualTo("BEREITS_REGISTRIERT");

        assertThat(post("/api/registrierung/pruefen", Map.of("versichertennummer", "123", "geburtsdatum", "1995-04-12")).text("feld"))
                .isEqualTo("versichertennummer");
        assertThat(post("/api/registrierung/pruefen", Map.of("versichertennummer", "E111222333", "geburtsdatum", "1995-04-13")).status())
                .isEqualTo(404);
    }

    @Test
    @DisplayName("Registrierung mit Aktivierungscode per Brief")
    void registrierungPerPost() throws Exception {
        Antwort r = post("/api/registrierung", laura("POST"));
        assertThat(r.status()).isEqualTo(201);
        assertThat(r.body().path("aktivierungPerPost").asBoolean()).isTrue();
        String code = r.text("entwicklerCode");
        assertThat(code).matches("VP\\d{2}-[A-Z0-9]{4}");

        Antwort gesperrt = post("/api/auth/login", Map.of("kennung", "laura.becker@example.de", "passwort", LAURA_PW));
        assertThat(gesperrt.status()).isEqualTo(423);
        assertThat(gesperrt.text("code")).isEqualTo("NICHT_AKTIVIERT");

        assertThat(post("/api/registrierung/aktivieren", Map.of("versichertennummer", "E111222333", "aktivierungscode", "VP00-XXXX")).status())
                .isEqualTo(400);
        assertThat(post("/api/registrierung/aktivieren", Map.of("versichertennummer", "E111222333", "aktivierungscode", code.toLowerCase())).status())
                .isEqualTo(201);

        Antwort login = post("/api/auth/login", Map.of("kennung", "laura.becker@example.de", "passwort", LAURA_PW));
        assertThat(login.status()).isEqualTo(201);
        var b = login.body().path("benutzer");
        assertThat(b.path("tarif").asString()).isEqualTo("KOMFORT");
        assertThat(b.path("adresse").path("ort").asString()).isEqualTo("Hamburg");
        assertThat(b.path("mobil").asString()).isEqualTo("0170 1112223");
        assertThat(b.path("anrede").asString()).isEqualTo("DIVERS");
        assertThat(jdbc.sql("select count(*) from ausgehende_nachricht where kanal = 'BRIEF' and text like ?").param("%" + code + "%")
                .query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from gesundheitskarte g join benutzer b on b.id = g.benutzer_id where b.email = 'laura.becker@example.de'")
                .query(Long.class).single()).isEqualTo(1);

        assertThat(post("/api/registrierung/pruefen", Map.of("versichertennummer", "E111222333", "geburtsdatum", "1995-04-12")).status())
                .isEqualTo(409);
    }

    @Test
    @DisplayName("Registrierung mit Online-Ausweis ist sofort nutzbar")
    void registrierungMitEid() throws Exception {
        Antwort r = post("/api/registrierung", laura("EID"));
        assertThat(r.body().path("aktivierungPerPost").asBoolean()).isFalse();
        assertThat(r.body().has("entwicklerCode")).isFalse();
        assertThat(anmelden("laura.becker@example.de", LAURA_PW)).isNotBlank();
    }

    @Test
    @DisplayName("Registrierung prüft Verfahren, Einwilligung, E-Mail und Passwort")
    void registrierungFehler() throws Exception {
        assertThat(post("/api/registrierung", laura("FAX")).text("feld")).isEqualTo("identifizierung");

        var ohneEinwilligung = laura("EID");
        ohneEinwilligung.put("datenschutz", false);
        assertThat(post("/api/registrierung", ohneEinwilligung).text("detail")).contains("Datenschutzerklärung");

        var vergeben = laura("EID");
        vergeben.put("email", "ANNA.schmidt@example.de");
        Antwort v = post("/api/registrierung", vergeben);
        assertThat(v.status()).isEqualTo(409);
        assertThat(v.text("feld")).isEqualTo("email");

        var schwach = laura("EID");
        schwach.put("passwort", "kurz");
        assertThat(post("/api/registrierung", schwach).text("detail")).isEqualTo("Das Passwort erfüllt nicht die Sicherheitsanforderungen.");

        var persoenlich = laura("EID");
        persoenlich.put("passwort", "Becker#1995xx");
        assertThat(post("/api/registrierung", persoenlich).text("detail")).isEqualTo("Das Passwort darf weder Ihren Namen noch Ihr Geburtsjahr enthalten.");
    }
}
