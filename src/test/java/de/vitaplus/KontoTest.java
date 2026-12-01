package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

class KontoTest extends TestBasis {

    private static final byte[] PDF = "%PDF-1.4\n%Urkunde\n".getBytes(StandardCharsets.US_ASCII);

    @Test
    @DisplayName("Profil: Anschrift, Bankverbindung mit Bankensuche, E-Mail und Kommunikation")
    void profil() throws Exception {
        String anna = anmelden(ANNA, ANNA_PW);
        JsonNode p = get("/api/profil", anna).body();
        assertThat(p.path("bank").path("ibanMaskiert").asString()).isEqualTo("DE46 **** **** **** **78 90");
        assertThat(p.has("zweiFaktorCode")).isFalse();

        Antwort adresse = put("/api/profil/adresse", Map.of("strasse", "Neue Straße", "hausnummer", "5b", "plz", "10115", "ort", "Berlin",
                "gueltigAb", LocalDate.now().toString(), "fuerFamilie", true), anna);
        assertThat(adresse.body().path("adresse").path("strasse").asString()).isEqualTo("Neue Straße");
        assertThat(put("/api/profil/adresse", Map.of("strasse", "X", "hausnummer", "1", "plz", "00123", "ort", "Y", "gueltigAb", LocalDate.now().toString()), anna)
                .text("feld")).isEqualTo("plz");

        assertThat(get("/api/bank/suche?iban=DE89370400440532013000", anna).text("bankname")).isEqualTo("Commerzbank Köln");
        JsonNode bank = put("/api/profil/bank", Map.of("kontoinhaber", "Anna Schmidt", "iban", "DE89 3704 0044 0532 0130 00", "sepaMandat", true), anna).body();
        assertThat(bank.path("bank").path("bic").asString()).isEqualTo("COBADEFFXXX");
        assertThat(put("/api/profil/bank", Map.of("kontoinhaber", "Fremde Person", "iban", "DE89370400440532013000"), anna).text("feld"))
                .isEqualTo("zustimmungKontoinhaber");

        assertThat(put("/api/profil/email", Map.of("email", "anna.neu@example.de", "passwort", "falsch"), anna).status()).isEqualTo(403);
        assertThat(put("/api/profil/email", Map.of("email", "anna.neu@example.de", "passwort", ANNA_PW), anna).text("email")).isEqualTo("anna.neu@example.de");
        assertThat(put("/api/profil/kommunikation", Map.of("email", false, "post", false), anna).status()).isEqualTo(400);
        assertThat(get("/api/nachrichten", anna).body().toString()).contains("Bestätigung Ihrer Adressänderung", "Ihre Bankverbindung wurde geändert");
    }

    @Test
    @DisplayName("Passwort ändern beendet alle Sitzungen; Authenticator-App ein- und ausschalten")
    void sicherheit() throws Exception {
        String anna = anmelden(ANNA, ANNA_PW);
        String schluessel = post("/api/profil/zwei-faktor/einrichten", Map.of("passwort", ANNA_PW), anna).text("schluessel");
        assertThat(post("/api/profil/zwei-faktor/bestaetigen", Map.of("code", "000000"), anna).text("feld")).isEqualTo("code");
        Antwort aktiv = post("/api/profil/zwei-faktor/bestaetigen", Map.of("code", code("u1", ZweiFaktorTest.base32(schluessel))), anna);
        assertThat(aktiv.body().path("benutzer").path("zweiFaktorAktiv").asBoolean()).isTrue();
        assertThat(put("/api/profil/zwei-faktor", Map.of("aktiv", false, "passwort", "falsch"), anna).status()).isEqualTo(403);
        assertThat(put("/api/profil/zwei-faktor", Map.of("aktiv", false, "passwort", ANNA_PW), anna).body().path("zweiFaktorAktiv").asBoolean()).isFalse();

        JsonNode sitzungen = get("/api/konto/sitzungen", anna).body();
        assertThat(sitzungen.get(0).path("aktuell").asBoolean()).isTrue();
        assertThat(put("/api/profil/passwort", Map.of("altesPasswort", ANNA_PW, "neuesPasswort", "Anna2000xyz!"), anna).text("feld")).isEqualTo("neuesPasswort");
        Antwort neu = put("/api/profil/passwort", Map.of("altesPasswort", ANNA_PW, "neuesPasswort", "Sonnenblume#42"), anna);
        assertThat(neu.body().path("neuAnmelden").asBoolean()).isTrue();
        assertThat(get("/api/profil", anna).status()).isEqualTo(401);
        assertThat(anmelden(ANNA, "Sonnenblume#42")).isNotBlank();
        assertThat(get("/api/konto/protokoll", anmelden(ANNA, "Sonnenblume#42")).body().get(0).path("akteur").asString()).isEqualTo("Sie");
    }

    @Test
    @DisplayName("Einwilligungen, Steuer-ID mit Änderungshistorie, Namensänderung als Vorgang")
    void einstellungen() throws Exception {
        String anna = anmelden(ANNA, ANNA_PW);
        JsonNode e = get("/api/einwilligungen", anna).body();
        assertThat(e.size()).isEqualTo(6);
        assertThat(put("/api/einwilligungen/BONUS_DATEN", Map.of("erteilt", false), anna).text("code")).isEqualTo("BONUS_TEILNAHME");
        JsonNode nachher = put("/api/einwilligungen/WERBUNG_EMAIL", Map.of("erteilt", true), anna).body();
        for (JsonNode x : nachher) if (x.path("code").asString().equals("WERBUNG_EMAIL")) assertThat(x.path("erteilt").asBoolean()).isTrue();

        assertThat(put("/api/profil/weitere", Map.of("steuerId", "12345678901"), anna).text("feld")).isEqualTo("steuerId");
        assertThat(put("/api/profil/weitere", Map.of("steuerId", "86095742719"), anna).text("steuerId")).isEqualTo("86095742719");
        assertThat(get("/api/profil/historie", anna).body().get(0).path("bereich").asString()).isEqualTo("Steuer-ID");

        String datei = hochladen("Heiratsurkunde.pdf", "application/pdf", PDF, anna).text("id");
        Antwort n = post("/api/profil/namensaenderung", Map.of("nachname", "Schmidt-Berg", "grund", "HEIRAT", "anhaenge", List.of(Map.of("id", datei))), anna);
        assertThat(n.status()).isEqualTo(201);
        assertThat(n.text("typ")).isEqualTo("NAMENSAENDERUNG");
        assertThat(n.text("zustaendig")).isEqualTo("Mitgliedschaft & Beiträge");
        assertThat(post("/api/profil/namensaenderung", Map.of("nachname", "Schmidt-Berg", "grund", "HEIRAT", "anhaenge", List.of(Map.of("id", datei))), anna)
                .status()).isEqualTo(409);
        assertThat(get("/api/datenschutz/export", anna).text("code")).isEqualTo("KEINE_AUSKUNFT");
    }

    @Test
    @DisplayName("Vollmacht mit Online-Zugriff: Einladung, Annahme, Vertretungsansicht, Widerruf")
    void vollmacht() throws Exception {
        String anna = anmelden(ANNA, ANNA_PW);
        Antwort v = post("/api/vollmachten", Map.of("vorname", "Paul", "nachname", "Weber", "geburtsdatum", "1990-01-15", "beziehung", "Freund",
                "umfang", List.of("POSTFACH"), "onlineZugriff", true, "email", "paul.weber@example.de"), anna);
        assertThat(v.status()).isEqualTo(201);
        assertThat(v.text("status")).isEqualTo("AUSSTEHEND");

        String paul = anmelden("paul.weber@example.de", "Paul#Weber90");
        JsonNode einladungen = get("/api/vollmachten/einladungen", paul).body();
        assertThat(einladungen.get(0).path("vollmachtgeber").asString()).isEqualTo("Anna Schmidt");
        assertThat(post("/api/vollmachten/" + v.text("id") + "/annehmen", null, paul).text("status")).isEqualTo("AKTIV");
        JsonNode ansicht = get("/api/vollmachten/" + v.text("id") + "/ansicht", paul).body();
        assertThat(ansicht.path("nachrichten").size()).isPositive();
        assertThat(ansicht.path("vorgaenge").isNull()).isTrue();
        assertThat(get("/api/konto/protokoll?art=ZUGRIFFE", anna).body().get(0).path("akteur").asString()).isEqualTo("Bevollmächtigte Person");

        assertThat(post("/api/vollmachten/" + v.text("id") + "/widerrufen", null, anna).text("status")).isEqualTo("WIDERRUFEN");
        assertThat(get("/api/vollmachten/" + v.text("id") + "/ansicht", paul).status()).isEqualTo(403);
        assertThat(get("/api/vollmachten", anna).body().path("gesetzlich").size()).isEqualTo(1);
    }

    @Test
    @DisplayName("ePA: GesundheitsID beantragen und aktivieren, App koppeln, Widerspruch")
    void epa() throws Exception {
        String anna = anmelden(ANNA, ANNA_PW);
        String start = get("/api/epa", anna).text("gesundheitsId");
        if ("KEINE".equals(start)) post("/api/epa", Map.of("aktion", "GESUNDHEITSID_BEANTRAGEN"), anna);
        if (!"AKTIV".equals(start)) {
            assertThat(post("/api/epa", Map.of("aktion", "GESUNDHEITSID_AKTIVIEREN", "pin", "12"), anna).text("feld")).isEqualTo("pin");
            post("/api/epa", Map.of("aktion", "GESUNDHEITSID_AKTIVIEREN", "pin", "123456"), anna);
        }
        assertThat(post("/api/epa", Map.of("aktion", "APP_KOPPELN"), anna).body().path("appGekoppelt").asBoolean()).isTrue();
        JsonNode mit = post("/api/epa", Map.of("aktion", "BERECHTIGUNG_ERTEILEN", "einrichtung", "Praxis Dr. Berg"), anna).body();
        assertThat(mit.path("berechtigungen").toString()).contains("Praxis Dr. Berg");
        assertThat(post("/api/epa", Map.of("aktion", "WIDERSPRECHEN"), anna).text("status")).isEqualTo("WIDERSPROCHEN");
        assertThat(post("/api/epa", Map.of("aktion", "WIDERSPRECHEN"), anna).status()).isEqualTo(409);
        assertThat(post("/api/epa", Map.of("aktion", "UNSINN"), anna).status()).isEqualTo(400);
    }

    @Test
    @DisplayName("Konto: Gerät entfernen, Löschen mit offenen Vorgängen, Selbstsperre")
    void kontoVerwalten() throws Exception {
        String anna = anmelden(ANNA, ANNA_PW);
        assertThat(post("/api/konto/loeschen", Map.of("passwort", ANNA_PW), anna).text("code")).isEqualTo("OFFENE_VORGAENGE");
        assertThat(post("/api/konto/sperren", Map.of("bestaetigung", "ja"), anna).text("feld")).isEqualTo("bestaetigung");

        String jonas = anmelden("erika.weber@example.de", "Erika!Weber1");
        JsonNode geraete = get("/api/konto/geraete", jonas).body();
        assertThat(geraete.size()).isPositive();
        assertThat(post("/api/konto/sperren", Map.of("bestaetigung", "SPERREN"), jonas).status()).isEqualTo(201);
        assertThat(get("/api/profil", jonas).status()).isEqualTo(401);
        assertThat(post("/api/auth/login", Map.of("kennung", "erika.weber@example.de", "passwort", "Erika!Weber1")).status()).isNotEqualTo(201);
    }
}
