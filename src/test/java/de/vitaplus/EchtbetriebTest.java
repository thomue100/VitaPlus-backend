package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Echtbetrieb ({@code vitaplus.demo=false}) mit Drosselung – so, wie die Anwendung ohne weitere Einstellungen startet. */
class EchtbetriebTest extends TestBasis {

    @DynamicPropertySource
    static void echtbetrieb(DynamicPropertyRegistry r) {
        r.add("vitaplus.demo", () -> "false");
        r.add("vitaplus.drosselung", () -> "true");
    }

    @Test
    @DisplayName("Ohne Identitätsdienst ist die Anmeldung mit GesundheitsID/Online-Ausweis abgeschaltet")
    void keineAnmeldungNurMitVersichertennummer() throws Exception {
        Antwort a = post("/api/auth/extern", Map.of("verfahren", "EID", "versichertennummer", "A123456789", "pin", "123456"));
        assertThat(a.status()).isEqualTo(503);
        assertThat(a.text("code")).isEqualTo("VERFAHREN_NICHT_VERFUEGBAR");
        assertThat(a.body().has("token")).isFalse();
    }

    @Test
    @DisplayName("Jede Anmeldung bekommt einen neuen, zufälligen SMS-Code")
    void zufaelligerSmsCode() throws Exception {
        String t = post("/api/auth/login", Map.of("kennung", "max.mustermann@example.de", "passwort", "Sicher#2026")).text("token");
        String sms = jdbc.sql("select text from ausgehende_nachricht where kanal = 'SMS' and empfaenger_id = 'u2' order by erstellt desc limit 1")
                .query(String.class).single();
        Matcher m = Pattern.compile("lautet (\\d{6})").matcher(sms);
        assertThat(m.find()).isTrue();
        assertThat(m.group(1)).isNotEqualTo("246810");
        assertThat(post("/api/auth/zwei-faktor", Map.of("token", t, "code", "246810")).status()).isEqualTo(400);
        assertThat(post("/api/auth/zwei-faktor", Map.of("token", t, "code", m.group(1))).status()).isEqualTo(201);
    }

    @Test
    @DisplayName("Demo-Werkzeuge, Testbestände und Entwickler-Links gibt es nicht")
    void keineDemoWerkzeuge() throws Exception {
        assertThat(get("/api/demo/postausgang", null).status()).isEqualTo(404);
        assertThat(post("/api/demo/stoerung", Map.of("aktiv", true)).status()).isEqualTo(404);

        sandbox = "echtbetrieb12345";
        assertThat(get("/api/inhalte/faq", null).status()).isEqualTo(200);
        sandbox = null;
        assertThat(jdbc.sql("select count(*) from information_schema.schemata where schema_name = 'm_echtbetrieb12345'").query(Long.class).single())
                .isZero();
    }

    @Test
    @DisplayName("Zu viele Anfragen von einer Adresse werden gedrosselt")
    void drosselung() throws Exception {
        Map<String, String> anfrage = Map.of("email", "niemand@example.de", "geburtsdatum", "1990-01-01");
        for (int i = 0; i < 5; i++) {
            Antwort a = post("/api/passwort/vergessen", anfrage);
            assertThat(a.status()).isEqualTo(201);
            assertThat(a.body().path("entwicklerLink").isNull() || a.body().path("entwicklerLink").isMissingNode()).isTrue();
        }
        Antwort zuViel = post("/api/passwort/vergessen", anfrage);
        assertThat(zuViel.status()).isEqualTo(429);
        assertThat(zuViel.text("code")).isEqualTo("ZU_VIELE_ANFRAGEN");
    }
}
