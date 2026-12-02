package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpRequest;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.einmal.Einmalformulare;

/** Fragebogen mit Brief-PIN: Freischaltung, Umfang des Zugangs, Zwischenspeichern, Absenden, Sperre und Ablauf. */
class EinmalformularTest extends TestBasis {

    private static final String ANNA_VNR = "A123456789";
    private static final String PIN = "K7M2Q9TX";

    @Autowired
    private Einmalformulare einmal;

    @Autowired
    private BenutzerRepository benutzer;

    private Einmalformulare.Angestossen anstossen(String benutzerId, String pin) {
        return einmal.anstossen(benutzer.nachId(benutzerId).orElseThrow(), "UNFALLFRAGEBOGEN", "Abrechnung mit Unfallhinweis", "Test", pin);
    }

    private Antwort freischalten(String vnr, String pin) throws Exception {
        return post("/api/einmalformular/freischalten", Map.of("versichertennummer", vnr, "pin", pin));
    }

    private Antwort mitZugang(String methode, String pfad, Object body, String zugang) throws Exception {
        HttpRequest.Builder r = HttpRequest.newBuilder(uri(pfad)).header("Content-Type", "application/json").header("X-VP-Einmal", zugang)
                .method(methode, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        return senden(r, null);
    }

    private String status(String id) {
        return jdbc.sql("select status from einmalformular where id = ?").param(id).query(String.class).single();
    }

    @Test
    @DisplayName("Freischalten, Zwischenspeichern, Wiederaufnahme mit derselben PIN, Absenden → Vorgang; danach PIN und Zugang ungültig")
    void ablauf() throws Exception {
        var f = anstossen("u1", PIN);
        assertThat(jdbc.sql("select pin_hash from einmalformular where id = ?").param(f.id()).query(String.class).single()).startsWith("pbkdf2$").doesNotContain(PIN);
        String brief = jdbc.sql("select text from ausgehende_nachricht where empfaenger_id = 'u1' and kanal = 'BRIEF' order by zeitpunkt desc limit 1")
                .query(String.class).single();
        assertThat(brief).contains(PIN).contains(f.kennung());

        Antwort falsch = freischalten(ANNA_VNR, "AAAA2222");
        assertThat(falsch.status()).isEqualTo(400);
        assertThat(falsch.text("detail")).isEqualTo(Einmalformulare.UNGUELTIG);
        assertThat(freischalten("Z000000000", PIN).text("detail")).isEqualTo(Einmalformulare.UNGUELTIG);

        // Kleinbuchstaben und Trennzeichen werden toleriert
        Antwort ok = freischalten(ANNA_VNR.toLowerCase(), "k7m2-q9tx");
        assertThat(ok.status()).isEqualTo(201);
        String zugang = ok.text("token");
        assertThat(status(f.id())).isEqualTo("GEOEFFNET");

        Antwort ansicht = mitZugang("GET", "/api/einmalformular", null, zugang);
        assertThat(ansicht.status()).isEqualTo(200);
        assertThat(ansicht.body().path("kennung").asString()).isEqualTo(f.kennung());
        assertThat(ansicht.body().toString()).doesNotContain(PIN);

        assertThat(mitZugang("PUT", "/api/einmalformular/zwischenstand", Map.of("daten", Map.of("unfallart", "SPORT")), zugang).status()).isEqualTo(200);
        assertThat(status(f.id())).isEqualTo("ZWISCHENGESPEICHERT");
        String zugang2 = freischalten(ANNA_VNR, PIN).text("token");
        assertThat(mitZugang("GET", "/api/einmalformular", null, zugang2).body().path("daten").path("unfallart").asString()).isEqualTo("SPORT");

        Antwort unvollstaendig = mitZugang("POST", "/api/einmalformular/absenden", Map.of("daten", Map.of("unfallart", "SPORT")), zugang2);
        assertThat(unvollstaendig.status()).isEqualTo(400);
        assertThat(unvollstaendig.text("code")).isEqualTo("VALIDIERUNG");
        Antwort ab = mitZugang("POST", "/api/einmalformular/absenden", Map.of("daten", Map.of("unfallart", "SPORT", "unfalldatum", "2026-11-20",
                "hergang", "Beim Fußballtraining umgeknickt.")), zugang2);
        assertThat(ab.status()).as(ab.body().toString()).isEqualTo(201);
        assertThat(ab.text("vorgangsnummer")).isNotBlank();
        assertThat(status(f.id())).isEqualTo("ABGESENDET");
        assertThat(jdbc.sql("select count(*) from vorgang where benutzer_id = 'u1' and daten->>'typ' = 'UNFALLFRAGEBOGEN'")
                .query(Long.class).single()).isEqualTo(1);

        // Einmalig: nach dem Absenden gelten weder PIN noch Zugang
        assertThat(freischalten(ANNA_VNR, PIN).status()).isEqualTo(400);
        assertThat(mitZugang("GET", "/api/einmalformular", null, zugang).status()).isEqualTo(401);
        assertThat(mitZugang("GET", "/api/einmalformular", null, zugang2).status()).isEqualTo(401);
        // Die PIN steht in keinem Protokolleintrag
        assertThat(jdbc.sql("select count(*) from protokolleintrag where details like ?").param("%" + PIN + "%").query(Long.class).single()).isZero();
    }

    @Test
    @DisplayName("Der Zugang öffnet nur diesen Fragebogen: keine anderen Endpunkte, keine fremden Fragebögen")
    void umfang() throws Exception {
        anstossen("u1", PIN);
        var fremd = anstossen("u2", "P3R4S5T6");
        String zugang = freischalten(ANNA_VNR, PIN).text("token");
        // Als Anmeldung (Bearer) ungültig
        for (String pfad : new String[]{"/api/profil", "/api/vorgaenge", "/api/konto/sitzungen", "/api/nachrichten", "/api/sb/vorgaenge"}) {
            assertThat(get(pfad, zugang).status()).as(pfad).isEqualTo(401);
        }
        // Im eigenen Kopf von anderen Endpunkten nicht ausgewertet
        assertThat(mitZugang("GET", "/api/profil", null, zugang).status()).isEqualTo(401);
        assertThat(mitZugang("GET", "/api/vorgaenge", null, zugang).status()).isEqualTo(401);
        // Nur der eigene Fragebogen
        Antwort a = mitZugang("GET", "/api/einmalformular", null, zugang);
        assertThat(a.body().path("kennung").asString()).isNotEqualTo(fremd.kennung());
        assertThat(a.body().path("name").asString()).contains("Schmidt");
        // Die PIN der anderen Person öffnet mit Annas Nummer nichts
        assertThat(freischalten(ANNA_VNR, "P3R4S5T6").status()).isEqualTo(400);
        // Ohne oder mit erfundenem Zugang nichts
        assertThat(mitZugang("GET", "/api/einmalformular", null, "erfunden").status()).isEqualTo(401);
        assertThat(get("/api/einmalformular", null).status()).isEqualTo(401);
    }

    @Test
    @DisplayName("Nach fünf Fehlversuchen ist die PIN gesperrt; ein neuer Brief bringt eine neue PIN; abgelaufene PINs gelten nicht")
    void sperreUndAblauf() throws Exception {
        var f = anstossen("u1", PIN);
        for (int i = 0; i < 5; i++) assertThat(freischalten(ANNA_VNR, "WRNG222" + (i + 3)).status()).isEqualTo(400);
        assertThat(status(f.id())).isEqualTo("GESPERRT");
        assertThat(freischalten(ANNA_VNR, PIN).status()).isEqualTo(400);

        einmal.neuePin(einmal.nachId(f.id()).orElseThrow(), false, "N8W9X2Y3");
        assertThat(status(f.id())).isEqualTo("VERSENDET");
        assertThat(freischalten(ANNA_VNR, PIN).status()).isEqualTo(400);
        assertThat(freischalten(ANNA_VNR, "N8W9X2Y3").status()).isEqualTo(201);

        jdbc.sql("update einmalformular set gueltig_bis = current_date - 40 where id = ?").param(f.id()).update();
        assertThat(freischalten(ANNA_VNR, "N8W9X2Y3").status()).isEqualTo(400);
        assertThat(status(f.id())).isEqualTo("ABGELAUFEN");
    }
}
