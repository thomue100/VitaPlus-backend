package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import de.vitaplus.anmeldung.Geheimnisse;
import de.vitaplus.anmeldung.internal.Totp;
import de.vitaplus.gemeinsam.VitaPlusEigenschaften;
import tools.jackson.databind.JsonNode;

/** Anmeldung mit Authenticator-App (TOTP): Einrichtung, Wiederherstellungscodes, Wiederholungsschutz, Zurücksetzen. */
class ZweiFaktorTest extends TestBasis {

    private static final String MAX = "max.mustermann@example.de";
    private static final String MAX_PW = "Sicher#2026";

    /** Base32 (RFC 4648) ohne Auffüllzeichen, wie Authenticator-Apps den Schlüssel lesen. */
    static byte[] base32(String text) {
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int puffer = 0, bits = 0;
        for (char c : text.replaceAll("[\\s=]", "").toUpperCase().toCharArray()) {
            puffer = (puffer << 5) | alphabet.indexOf(c);
            bits += 5;
            if (bits >= 8) {
                out.write((puffer >> (bits - 8)) & 0xff);
                bits -= 8;
            }
        }
        return out.toByteArray();
    }

    @Test
    @DisplayName("TOTP nach RFC 6238 (Prüfwert aus Anhang B) und Base32")
    void rfc6238() {
        byte[] schluessel = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);
        assertThat(Totp.code(schluessel, Totp.schritt(59_000))).isEqualTo("287082");
        assertThat(Totp.code(schluessel, Totp.schritt(1_111_111_109_000L))).isEqualTo("081804");
        assertThat(Totp.base32(schluessel)).isEqualTo("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");
        assertThat(base32("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")).isEqualTo(schluessel);
        // Ein Fenster Abweichung wird toleriert, schon verwendete Fenster nicht
        long jetzt = Totp.schritt(System.currentTimeMillis());
        assertThat(Totp.pruefen(schluessel, Totp.code(schluessel, jetzt + 1), System.currentTimeMillis(), 0)).isPresent();
        assertThat(Totp.pruefen(schluessel, Totp.code(schluessel, jetzt + 2), System.currentTimeMillis(), 0)).isEmpty();
        assertThat(Totp.pruefen(schluessel, Totp.code(schluessel, jetzt), System.currentTimeMillis(), jetzt)).isEmpty();
    }

    @Test
    @DisplayName("Ohne eigenen Schlüssel startet der Echtbetrieb nicht; verschlüsselte Schlüssel lassen sich nur mit demselben lesen")
    void verschluesselung() {
        VitaPlusEigenschaften echt = new VitaPlusEigenschaften("", false, "Europe/Berlin", 15, 3, true, "", 150, 30);
        assertThatThrownBy(() -> new Geheimnisse("", echt)).hasMessageContaining("TOTP_SCHLUESSEL");
        Geheimnisse a = new Geheimnisse("q2V3cVhsZDJvT0Z0d1JmTkxQa0Z2SmJtVnFhUW5EcXc=", echt);
        Geheimnisse b = new Geheimnisse("AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=", echt);
        String geheim = a.verschluesseln("geheim".getBytes(StandardCharsets.UTF_8));
        assertThat(geheim).startsWith("v1:").isNotEqualTo(a.verschluesseln("geheim".getBytes(StandardCharsets.UTF_8)));
        assertThat(new String(a.entschluesseln(geheim), StandardCharsets.UTF_8)).isEqualTo("geheim");
        assertThatThrownBy(() -> b.entschluesseln(geheim)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("Einrichtung: aktiv erst nach bestätigtem Code, danach fragt die Anmeldung den Code ab")
    void einrichten() throws Exception {
        String anna = anmelden(ANNA, ANNA_PW);
        assertThat(post("/api/profil/zwei-faktor/einrichten", Map.of("passwort", "falsch"), anna).status()).isEqualTo(403);
        Antwort e = post("/api/profil/zwei-faktor/einrichten", Map.of("passwort", ANNA_PW), anna);
        assertThat(e.text("uri")).startsWith("otpauth://totp/VitaPlus%3Aanna.schmidt%40example.de?secret=" + e.text("schluessel")).contains("issuer=VitaPlus");
        byte[] schluessel = base32(e.text("schluessel"));
        assertThat(schluessel).hasSize(20);

        // Noch nicht bestätigt: Anmeldung weiter nur mit Passwort
        assertThat(post("/api/auth/login", Map.of("kennung", ANNA, "passwort", ANNA_PW)).body().path("zweiFaktorErforderlich").asBoolean()).isFalse();
        assertThat(jdbc.sql("select totp_ausstehend from benutzer where id = 'u1'").query(String.class).single()).startsWith("v1:")
                .doesNotContain(e.text("schluessel"));

        Antwort ok = post("/api/profil/zwei-faktor/bestaetigen", Map.of("code", code("u1", schluessel)), anna);
        assertThat(ok.status()).isEqualTo(201);
        JsonNode codes = ok.body().path("wiederherstellungscodes");
        assertThat(codes.size()).isEqualTo(10);
        assertThat(codes.get(0).asString()).matches("[A-Z2-9]{5}-[A-Z2-9]{5}");
        assertThat(ok.body().path("benutzer").path("wiederherstellungscodesUebrig").asInt()).isEqualTo(10);
        assertThat(jdbc.sql("select wiederherstellungscodes::text from benutzer where id = 'u1'").query(String.class).single())
                .doesNotContain(codes.get(0).asString());

        Antwort login = post("/api/auth/login", Map.of("kennung", ANNA, "passwort", ANNA_PW));
        assertThat(login.body().path("zweiFaktorErforderlich").asBoolean()).isTrue();
        assertThat(post("/api/auth/zwei-faktor", Map.of("token", login.text("token"), "code", code("u1", schluessel))).status()).isEqualTo(201);
        assertThat(jdbc.sql("select count(*) from protokolleintrag where benutzer_id = 'u1' and ereignis = 'ZWEI_FAKTOR_EINGERICHTET'").query(Long.class).single())
                .isEqualTo(1);
    }

    @Test
    @DisplayName("Jeder Code gilt nur einmal")
    void wiederholungsschutz() throws Exception {
        String c = code("u2", demoSchluessel("u2"));
        String t1 = post("/api/auth/login", Map.of("kennung", MAX, "passwort", MAX_PW)).text("token");
        assertThat(post("/api/auth/zwei-faktor", Map.of("token", t1, "code", c)).status()).isEqualTo(201);
        String t2 = post("/api/auth/login", Map.of("kennung", MAX, "passwort", MAX_PW)).text("token");
        Antwort nochmal = post("/api/auth/zwei-faktor", Map.of("token", t2, "code", c));
        assertThat(nochmal.status()).isEqualTo(400);
        assertThat(nochmal.text("feld")).isEqualTo("code");
    }

    @Test
    @DisplayName("Wiederherstellungscode: ersetzt einmalig den Code und benachrichtigt die Person")
    void wiederherstellungscode() throws Exception {
        String max = anmelden(MAX, MAX_PW);
        assertThat(post("/api/profil/zwei-faktor/wiederherstellungscodes", Map.of("passwort", "falsch"), max).status()).isEqualTo(403);
        String code = post("/api/profil/zwei-faktor/wiederherstellungscodes", Map.of("passwort", MAX_PW), max).body()
                .path("wiederherstellungscodes").get(3).asString();

        String t = post("/api/auth/login", Map.of("kennung", MAX, "passwort", MAX_PW)).text("token");
        Antwort a = post("/api/auth/zwei-faktor", Map.of("token", t, "code", code.toLowerCase().replace("-", " ")));
        assertThat(a.status()).isEqualTo(201);
        assertThat(get("/api/profil", a.text("token")).body().path("wiederherstellungscodesUebrig").asInt()).isEqualTo(9);
        assertThat(jdbc.sql("select count(*) from benachrichtigung where benutzer_id = 'u2' and titel = 'Anmeldung mit Wiederherstellungscode'")
                .query(Long.class).single()).isEqualTo(1);

        String t2 = post("/api/auth/login", Map.of("kennung", MAX, "passwort", MAX_PW)).text("token");
        assertThat(post("/api/auth/zwei-faktor", Map.of("token", t2, "code", code)).status()).isEqualTo(400);
    }

    @Test
    @DisplayName("Mitarbeitende können die App nicht ausschalten; die Sachbearbeitung setzt sie bei Versicherten nach Identitätsprüfung zurück")
    void ausschaltenUndZuruecksetzen() throws Exception {
        String sabine = anmelden("sabine.mueller@vitaplus.de", "Sachbearbeitung1!");
        assertThat(put("/api/profil/zwei-faktor", Map.of("aktiv", false, "passwort", "Sachbearbeitung1!"), sabine).status()).isEqualTo(403);

        assertThat(post("/api/sb/versicherte/u2/zwei-faktor-zuruecksetzen", Map.of(), sabine).text("feld")).isEqualTo("identitaetGeprueft");
        assertThat(post("/api/sb/versicherte/u2/zwei-faktor-zuruecksetzen", Map.of("identitaetGeprueft", true), sabine).status()).isEqualTo(201);
        Antwort max = post("/api/auth/login", Map.of("kennung", MAX, "passwort", MAX_PW));
        assertThat(max.body().path("zweiFaktorErforderlich").asBoolean()).isFalse();
        assertThat(max.body().path("benutzer").path("zweiFaktorAktiv").asBoolean()).isFalse();
        assertThat(post("/api/sb/versicherte/u2/zwei-faktor-zuruecksetzen", Map.of("identitaetGeprueft", true), sabine).status()).isEqualTo(409);
    }

    @Test
    void alterDatenbestandBekommtSchluessel() throws Exception {
        // Stand vor der Authenticator-App: Spalte leer, Bereich noch nicht geladen
        jdbc.sql("update benutzer set totp_geheimnis = null where id in ('s1', 'u2')").update();
        jdbc.sql("delete from startdaten_bereich where bereich = 'authenticator-app'").update();
        startdaten.einrichten();
        Antwort login = post("/api/auth/login", Map.of("kennung", "sabine.mueller@vitaplus.de", "passwort", "Sachbearbeitung1!"));
        assertThat(login.text("verfahren")).isEqualTo("AUTHENTICATOR_APP");
        assertThat(post("/api/auth/zwei-faktor", Map.of("token", login.text("token"), "code", code("s1", demoSchluessel("s1")))).status()).isEqualTo(201);
    }
}
