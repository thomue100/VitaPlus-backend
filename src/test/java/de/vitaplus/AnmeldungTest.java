package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AnmeldungTest extends TestBasis {

    @Test
    @DisplayName("Anmeldung mit E-Mail und Passwort liefert Token und Benutzer ohne Geheimnisse")
    void anmeldungMitPasswort() throws Exception {
        Antwort a = post("/api/auth/login", Map.of("kennung", ANNA, "passwort", ANNA_PW));

        assertThat(a.status()).isEqualTo(201);
        assertThat(a.body().path("zweiFaktorErforderlich").asBoolean()).isFalse();
        assertThat(a.text("token")).isNotBlank();
        assertThat(a.text("letzterLogin")).isEqualTo("2026-11-20T18:42:00");
        var b = a.body().path("benutzer");
        assertThat(b.path("id").asString()).isEqualTo("u1");
        assertThat(b.path("adresse").path("ort").asString()).isEqualTo("Berlin");
        // Anna kennt bisher nur „Firefox auf Windows“ – die Anmeldung mit Chrome ist ein neues Gerät
        assertThat(b.path("bekannteGeraete").toString()).contains("Firefox auf Windows", "Chrome auf Windows");
        assertThat(jdbc.sql("select count(*) from benachrichtigung where benutzer_id = 'u1' and kategorie = 'SICHERHEIT'")
                .query(Long.class).single()).isEqualTo(1);
        assertThat(b.has("passwort")).isFalse();
        assertThat(b.has("zweiFaktorCode")).isFalse();
        assertThat(b.has("fehlversuche")).isFalse();

        Antwort ich = get("/api/auth/ich", a.text("token"));
        assertThat(ich.status()).isEqualTo(200);
        assertThat(ich.text("email")).isEqualTo(ANNA);
    }

    @Test
    @DisplayName("Anmeldung mit Versichertennummer unabhängig von Groß- und Kleinschreibung")
    void anmeldungMitVersichertennummer() throws Exception {
        assertThat(anmelden("a123456789", ANNA_PW)).isNotBlank();
    }

    @Test
    @DisplayName("Nach fünf falschen Passwörtern wird der Zugang gesperrt; Entsperrcode per Brief")
    void sperreNachFehlversuchen() throws Exception {
        Antwort erster = post("/api/auth/login", Map.of("kennung", ANNA, "passwort", "falsch"));
        assertThat(erster.status()).isEqualTo(401);
        assertThat(erster.text("detail")).endsWith("Noch 4 Versuche.");
        assertThat(erster.text("code")).isEqualTo("LOGIN_FEHLER");
        assertThat(erster.kopf("Content-Type")).startsWith("application/problem+json");

        assertThat(post("/api/auth/login", Map.of("kennung", ANNA, "passwort", "falsch")).text("detail")).endsWith("Noch 3 Versuche.");
        assertThat(post("/api/auth/login", Map.of("kennung", ANNA, "passwort", "falsch")).text("detail")).endsWith("Noch 2 Versuche.");
        assertThat(post("/api/auth/login", Map.of("kennung", ANNA, "passwort", "falsch")).text("detail")).endsWith("Noch 1 Versuch.");

        Antwort dritter = post("/api/auth/login", Map.of("kennung", ANNA, "passwort", "falsch"));
        assertThat(dritter.status()).isEqualTo(423);
        assertThat(dritter.text("code")).isEqualTo("GESPERRT");
        assertThat(dritter.text("type")).isEqualTo("/probleme/gesperrt");

        assertThat(post("/api/auth/login", Map.of("kennung", ANNA, "passwort", ANNA_PW)).status()).isEqualTo(423);
        assertThat(jdbc.sql("select count(*) from protokolleintrag where benutzer_id = 'u1' and ereignis = 'KONTO_GESPERRT'")
                .query(Long.class).single()).isEqualTo(1);
        // Entsperrcode aus dem (simulierten) Brief
        assertThat(dritter.text("detail")).contains("Code per Brief");
        String brief = jdbc.sql("select text from ausgehende_nachricht where empfaenger_id = 'u1' and kanal = 'BRIEF' order by zeitpunkt desc limit 1").query(String.class).single();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("[A-Z2-9]{4}-[A-Z2-9]{4}").matcher(brief);
        assertThat(m.find()).isTrue();
        assertThat(brief).contains("Voraussichtliche Zustellung");
        assertThat(post("/api/auth/entsperren", Map.of("kennung", ANNA, "code", "AAAA-AAAA")).status()).isEqualTo(400);
        assertThat(post("/api/auth/entsperren", Map.of("kennung", ANNA, "code", m.group().toLowerCase())).status()).isEqualTo(201);
        assertThat(anmelden(ANNA, ANNA_PW)).isNotBlank();
    }

    @Test
    @DisplayName("Unbekannte Kennung, gesperrter Zugang und fehlendes Pflichtfeld")
    void fehlerfaelle() throws Exception {
        Antwort unbekannt = post("/api/auth/login", Map.of("kennung", "niemand@example.de", "passwort", "x"));
        assertThat(unbekannt.status()).isEqualTo(401);
        assertThat(unbekannt.text("detail")).isEqualTo("Die Kombination aus Benutzerkennung und Passwort ist nicht bekannt.");

        Antwort jonas = post("/api/auth/login", Map.of("kennung", "jonas.klein@example.de", "passwort", "Jonas#Klein9"));
        assertThat(jonas.status()).isEqualTo(423);

        Antwort ohnePasswort = post("/api/auth/login", Map.of("kennung", ANNA));
        assertThat(ohnePasswort.status()).isEqualTo(400);
        assertThat(ohnePasswort.text("feld")).isEqualTo("passwort");
        assertThat(ohnePasswort.text("code")).isEqualTo("PFLICHTFELD");
        assertThat(ohnePasswort.text("instance")).isEqualTo("/api/auth/login");
    }

    @Test
    @DisplayName("Zweiter Faktor: Code aus der Authenticator-App, kein SMS-Versand")
    void zweiFaktor() throws Exception {
        Antwort erst = post("/api/auth/login", Map.of("kennung", "max.mustermann@example.de", "passwort", "Sicher#2026"));
        assertThat(erst.body().path("zweiFaktorErforderlich").asBoolean()).isTrue();
        assertThat(erst.text("verfahren")).isEqualTo("AUTHENTICATOR_APP");
        assertThat(erst.body().has("benutzer")).isFalse();
        String vorlaeufig = erst.text("token");

        assertThat(get("/api/auth/ich", vorlaeufig).status()).isEqualTo(401);
        assertThat(jdbc.sql("select count(*) from ausgehende_nachricht where kanal = 'SMS' and empfaenger_id = 'u2'").query(Long.class).single()).isZero();

        Antwort falsch = post("/api/auth/zwei-faktor", Map.of("token", vorlaeufig, "code", "000000"));
        assertThat(falsch.status()).isEqualTo(400);
        assertThat(falsch.text("feld")).isEqualTo("code");

        Antwort richtig = post("/api/auth/zwei-faktor", Map.of("token", vorlaeufig, "code", code("u2", demoSchluessel("u2"))));
        assertThat(richtig.status()).isEqualTo(201);
        assertThat(richtig.body().path("benutzer").path("id").asString()).isEqualTo("u2");
        assertThat(get("/api/auth/ich", richtig.text("token")).status()).isEqualTo(200);
        assertThat(get("/api/auth/ich", vorlaeufig).status()).isEqualTo(401);
    }

    @Test
    @DisplayName("Dreimal falscher Sicherheitscode beendet die vorläufige Sitzung")
    void zweiFaktorZuOftFalsch() throws Exception {
        String t = post("/api/auth/login", Map.of("kennung", "sabine.mueller@vitaplus.de", "passwort", "Sachbearbeitung1!")).text("token");
        post("/api/auth/zwei-faktor", Map.of("token", t, "code", "1"));
        post("/api/auth/zwei-faktor", Map.of("token", t, "code", "2"));
        Antwort dritter = post("/api/auth/zwei-faktor", Map.of("token", t, "code", "3"));
        assertThat(dritter.status()).isEqualTo(401);
        assertThat(dritter.text("code")).isEqualTo("SITZUNG_ABGELAUFEN");
        assertThat(post("/api/auth/zwei-faktor", Map.of("token", t, "code", code("s1", demoSchluessel("s1")))).status()).isEqualTo(401);
    }

    @Test
    @DisplayName("Anmeldung mit GesundheitsID und Online-Ausweis über den Identitätsanbieter; frühere Anmeldung mit beliebiger PIN entfällt")
    void externeIdentitaet() throws Exception {
        assertThat(post("/api/auth/extern", Map.of("verfahren", "EID", "versichertennummer", "A123456789", "pin", "123456")).status()).isEqualTo(410);

        Antwort gid = post("/api/auth/ausweis", Map.of("verfahren", "GESUNDHEITSID", "code", ausweisCode("ANMELDUNG_GESUNDHEITSID", "u1", "246813")));
        assertThat(gid.status()).as(gid.body().toString()).isEqualTo(201);
        assertThat(gid.body().path("benutzer").path("id").asString()).isEqualTo("u1");

        Antwort ohneGid = post("/api/auth/ausweis", Map.of("verfahren", "GESUNDHEITSID", "code", ausweisCode("ANMELDUNG_GESUNDHEITSID", "u2", "135792")));
        assertThat(ohneGid.status()).isEqualTo(409);
        assertThat(ohneGid.text("code")).isEqualTo("KEINE_GESUNDHEITSID");

        // Identifizierung mit dem Online-Ausweis entsperrt einen gesperrten Zugang
        Antwort jonas = post("/api/auth/ausweis", Map.of("verfahren", "EID", "code", ausweisCode("ANMELDUNG_EID", "u4", "112358")));
        assertThat(jonas.status()).as(jonas.body().toString()).isEqualTo(201);
        assertThat(anmelden("jonas.klein@example.de", "Jonas#Klein9")).isNotBlank();
    }

    @Test
    @DisplayName("Abmeldung beendet die Sitzung")
    void abmelden() throws Exception {
        String t = anmelden(ANNA, ANNA_PW);
        Antwort aus = post("/api/auth/logout", null, t);
        assertThat(aus.status()).isEqualTo(201);
        assertThat(aus.body().path("ok").asBoolean()).isTrue();
        Antwort danach = get("/api/auth/ich", t);
        assertThat(danach.status()).isEqualTo(401);
        assertThat(danach.text("code")).isEqualTo("SITZUNG_ABGELAUFEN");
    }

    @Test
    @DisplayName("Im Wartungsmodus können sich nur Mitarbeitende anmelden")
    void wartungsmodus() throws Exception {
        String t = anmelden(ANNA, ANNA_PW);
        jdbc.sql("update systemzustand set wartungsmodus = true").update();

        Antwort login = post("/api/auth/login", Map.of("kennung", ANNA, "passwort", ANNA_PW));
        assertThat(login.status()).isEqualTo(503);
        assertThat(login.text("code")).isEqualTo("WARTUNG");
        assertThat(get("/api/auth/ich", t).status()).isEqualTo(503);
        assertThat(post("/api/auth/login", Map.of("kennung", "sabine.mueller@vitaplus.de", "passwort", "Sachbearbeitung1!")).status()).isEqualTo(201);
    }

    @Test
    @DisplayName("Unbekannte Adresse liefert 404 als Problem Details")
    void unbekannteRoute() throws Exception {
        Antwort a = get("/api/gibt-es-nicht", null);
        assertThat(a.status()).isEqualTo(404);
        assertThat(a.text("title")).isEqualTo("Nicht gefunden");
        assertThat(a.text("detail")).isEqualTo("Die angeforderte Ressource wurde nicht gefunden.");
    }
}
