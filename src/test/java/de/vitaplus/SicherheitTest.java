package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import de.vitaplus.zugang.SitzungRepository;

class SicherheitTest extends TestBasis {

    private static final String MAX = "max.mustermann@example.de";
    private static final String MAX_PW = "Sicher#2026";

    @Test
    @DisplayName("Antworten tragen Sicherheits-Header und werden nicht zwischengespeichert")
    void kopfzeilen() throws Exception {
        Antwort a = get("/api/inhalte/faq", null);
        assertThat(a.kopf("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(a.kopf("X-Frame-Options")).isEqualTo("DENY");
        assertThat(a.kopf("Content-Security-Policy")).contains("frame-ancestors 'none'");
        assertThat(a.kopf("Cache-Control")).isEqualTo("no-store");
    }

    @Test
    @DisplayName("Code der Authenticator-App: erneutes Anmelden setzt die Fehlversuche nicht zurück, nach drei verbrauchten Abfragen ist der Zugang gesperrt")
    void zweiFaktorNichtDurchprobierbar() throws Exception {
        for (int runde = 1; runde <= 3; runde++) {
            String t = post("/api/auth/login", Map.of("kennung", MAX, "passwort", MAX_PW)).text("token");
            for (int i = 0; i < 3; i++) post("/api/auth/zwei-faktor", Map.of("token", t, "code", "00000" + i));
        }
        Antwort danach = post("/api/auth/login", Map.of("kennung", MAX, "passwort", MAX_PW));
        assertThat(danach.status()).isEqualTo(423);
        assertThat(danach.text("code")).isEqualTo("GESPERRT");
        assertThat(jdbc.sql("select count(*) from protokolleintrag where benutzer_id = 'u2' and ereignis = 'KONTO_GESPERRT'")
                .query(Long.class).single()).isEqualTo(1);
    }

    @Test
    @DisplayName("Erfolgreiche Anmeldung mit Code setzt die Fehlversuche zurück")
    void zweiFaktorErfolgSetztZurueck() throws Exception {
        post("/api/auth/login", Map.of("kennung", MAX, "passwort", "falsch"));
        String t = post("/api/auth/login", Map.of("kennung", MAX, "passwort", MAX_PW)).text("token");
        assertThat(post("/api/auth/zwei-faktor", Map.of("token", t, "code", code("u2", demoSchluessel("u2")))).status()).isEqualTo(201);
        assertThat(jdbc.sql("select fehlversuche from benutzer where id = 'u2'").query(Integer.class).single()).isZero();
    }

    @Test
    @DisplayName("Aktivierungscode: nach fünf falschen Eingaben ist die Aktivierung gesperrt")
    void aktivierungscodeNichtDurchprobierbar() throws Exception {
        jdbc.sql("update benutzer set konto = 'NICHT_AKTIVIERT', aktivierungscode = 'VP12-ABCD' where id = 'u1'").update();
        for (int i = 0; i < 4; i++) {
            assertThat(post("/api/registrierung/aktivieren", Map.of("versichertennummer", "A123456789", "aktivierungscode", "VP12-XXX" + i)).status())
                    .isEqualTo(400);
        }
        assertThat(post("/api/registrierung/aktivieren", Map.of("versichertennummer", "A123456789", "aktivierungscode", "VP12-XXXX")).status())
                .isEqualTo(423);
        Antwort richtig = post("/api/registrierung/aktivieren", Map.of("versichertennummer", "A123456789", "aktivierungscode", "VP12-ABCD"));
        assertThat(richtig.status()).isEqualTo(423);
        assertThat(richtig.text("code")).isEqualTo("GESPERRT");
    }

    @Test
    @DisplayName("Sitzungs- und Rücksetz-Tokens stehen nur als Hash in der Datenbank")
    void tokensNurAlsHash() throws Exception {
        String t = anmelden(ANNA, ANNA_PW);
        assertThat(jdbc.sql("select count(*) from sitzung where token = ?").param(t).query(Long.class).single()).isZero();
        assertThat(jdbc.sql("select count(*) from sitzung where token = ?").param(SitzungRepository.schluessel(t)).query(Long.class).single()).isEqualTo(1);
        assertThat(get("/api/auth/ich", SitzungRepository.schluessel(t)).status()).isEqualTo(401);

        String link = post("/api/passwort/vergessen", Map.of("email", ANNA, "geburtsdatum", "1986-05-17")).text("entwicklerLink");
        String token = link.replace("/passwort-neu?token=", "");
        assertThat(token).hasSize(32);
        assertThat(jdbc.sql("select count(*) from passwort_reset_token where token = ?").param(token).query(Long.class).single()).isZero();
        assertThat(get("/api/passwort/token?token=" + token, null).status()).isEqualTo(200);
    }

    @Test
    @DisplayName("Uploads: Inhalt muss zum angegebenen Dateityp passen")
    void dateisignatur() throws Exception {
        byte[] html = "<html><script>alert(1)</script></html>".getBytes(StandardCharsets.UTF_8);
        Antwort a = hochladen("bild.png", "image/png", html, null);
        assertThat(a.status()).isEqualTo(415);
        assertThat(a.text("code")).isEqualTo("DATEITYP");
        assertThat(hochladen("beleg.pdf", "application/pdf", new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0}, null).status()).isEqualTo(415);
        assertThat(hochladen("foto.jpg", "image/jpeg", new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0}, null).status()).isEqualTo(201);
    }

    @Test
    @DisplayName("Übergroße JSON-Anfragen werden abgewiesen")
    void uebergrosseAnfrage() throws Exception {
        String riesig = "{\"bewertung\":5,\"text\":\"" + "x".repeat(2 * 1024 * 1024) + "\"}";
        Antwort a = senden(HttpRequest.newBuilder(uri("/api/feedback")).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(riesig)), null);
        assertThat(a.status()).isEqualTo(413);
        assertThat(a.text("code")).isEqualTo("ANFRAGE_ZU_GROSS");
    }
}
