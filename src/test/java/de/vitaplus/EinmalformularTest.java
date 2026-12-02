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

    private long briefe(String betreffAnfang) {
        return jdbc.sql("select count(*) from ausgehende_nachricht where empfaenger_id = 'u1' and kanal = 'BRIEF' and betreff like ?").param(betreffAnfang + "%")
                .query(Long.class).single();
    }

    @Test
    @DisplayName("Erinnerung mit neuer PIN nach 14 Tagen, Folge bei Fristablauf als Brief und Vorgang, neuer Brief über das Kontaktformular")
    void lebenszyklus() throws Exception {
        var f = anstossen("u1", PIN);
        jdbc.sql("update einmalformular set zustellung = current_date - 15 where id = ?").param(f.id()).update();
        einmal.nachholen("u1");
        assertThat(briefe("Erinnerung:")).isEqualTo(1);
        assertThat(jdbc.sql("select erinnert is not null from einmalformular where id = ?").param(f.id()).query(Boolean.class).single()).isTrue();
        assertThat(freischalten(ANNA_VNR, PIN).status()).isEqualTo(400);
        // Nur eine Erinnerung
        einmal.nachholen("u1");
        assertThat(briefe("Erinnerung:")).isEqualTo(1);

        // Neuer Brief über das Kontaktformular: falsches Geburtsdatum → keine Wirkung, gleiche Antwort
        String geb = jdbc.sql("select geburtsdatum::text from benutzer where id = 'u1'").query(String.class).single();
        long vorher = briefe("Fragebogen zu");
        Antwort falsch = post("/api/einmalformular/neuer-brief", Map.of("versichertennummer", ANNA_VNR, "geburtsdatum", "1900-01-01"));
        Antwort richtig = post("/api/einmalformular/neuer-brief", Map.of("versichertennummer", ANNA_VNR, "geburtsdatum", geb, "kennung", f.kennung()));
        assertThat(falsch.status()).isEqualTo(201);
        assertThat(falsch.text("hinweis")).isEqualTo(richtig.text("hinweis"));
        assertThat(briefe("Fragebogen zu")).isEqualTo(vorher + 1);

        // Fristablauf: Status, Folgebrief, Vorgang für das Team (ohne automatische Entscheidung)
        jdbc.sql("update einmalformular set gueltig_bis = current_date - 1 where id = ?").param(f.id()).update();
        einmal.nachholenAlle();
        assertThat(status(f.id())).isEqualTo("ABGELAUFEN");
        assertThat(briefe("Fragebogen nicht beantwortet")).isEqualTo(1);
        String vorgang = jdbc.sql("select vorgang_id from einmalformular where id = ?").param(f.id()).query(String.class).single();
        assertThat(jdbc.sql("select daten->'daten'->>'ergebnis' from vorgang where id = ?").param(vorgang).query(String.class).single()).isEqualTo("NICHT_BEANTWORTET");
        assertThat(jdbc.sql("select (daten->'verarbeitung'->>'manuell')::boolean from vorgang where id = ?").param(vorgang).query(Boolean.class).single()).isTrue();
        // Kein zweites Mal
        einmal.nachholenAlle();
        assertThat(briefe("Fragebogen nicht beantwortet")).isEqualTo(1);
    }

    @Test
    @DisplayName("Im Online-Konto: derselbe Fragebogen als Aufgabe; Antwort im Konto macht die Brief-PIN ungültig; fremde Fragebögen bleiben verborgen")
    void konto() throws Exception {
        var f = anstossen("u1", PIN);
        var fremd = anstossen("u2", "P3R4S5T6");
        String anna = anmelden(ANNA, ANNA_PW);
        var liste = get("/api/einmalformulare", anna).body();
        assertThat(liste.size()).isEqualTo(1);
        assertThat(liste.get(0).path("kennung").asString()).isEqualTo(f.kennung());
        assertThat(get("/api/einmalformulare/" + fremd.kennung(), anna).status()).isEqualTo(404);
        // Zwischenstand im Konto gilt auch auf dem Brief-Weg
        assertThat(put("/api/einmalformulare/" + f.kennung() + "/zwischenstand", Map.of("daten", Map.of("unfallart", "HAUS")), anna).status()).isEqualTo(200);
        String zugang = freischalten(ANNA_VNR, PIN).text("token");
        assertThat(mitZugang("GET", "/api/einmalformular", null, zugang).body().path("daten").path("unfallart").asString()).isEqualTo("HAUS");
        Antwort ab = post("/api/einmalformulare/" + f.kennung() + "/absenden", Map.of("daten", Map.of("unfallart", "KEIN")), anna);
        assertThat(ab.status()).as(ab.body().toString()).isEqualTo(201);
        assertThat(jdbc.sql("select weg from einmalformular where id = ?").param(f.id()).query(String.class).single()).isEqualTo("KONTO");
        // Der andere Weg ist erledigt
        assertThat(freischalten(ANNA_VNR, PIN).status()).isEqualTo(400);
        assertThat(mitZugang("GET", "/api/einmalformular", null, zugang).status()).isEqualTo(401);
        assertThat(get("/api/einmalformulare", anna).body().size()).isZero();
    }

    @Test
    @DisplayName("Sachbearbeitung: anstoßen, Liste mit Ampel und Filter, sperren, neuer Brief, widerrufen; nur für die Sachbearbeitung")
    void sachbearbeitung() throws Exception {
        String sb = anmelden("sabine.mueller@vitaplus.de", "Sachbearbeitung1!");
        assertThat(post("/api/sb/einmalformulare", Map.of("versichertennummer", ANNA_VNR, "typ", "UNFALLFRAGEBOGEN", "anlass", "x"), sb).status()).isEqualTo(400);
        Antwort neu = post("/api/sb/einmalformulare", Map.of("versichertennummer", ANNA_VNR, "typ", "UNFALLFRAGEBOGEN", "anlass", "Abrechnung Notaufnahme mit Unfallhinweis"), sb);
        assertThat(neu.status()).as(neu.body().toString()).isEqualTo(201);
        String id = neu.text("id");
        var liste = get("/api/sb/einmalformulare?status=OFFEN", sb).body();
        assertThat(liste.path("eintraege").size()).isEqualTo(1);
        assertThat(liste.path("eintraege").get(0).path("ampel").asString()).isEqualTo("GRUEN");
        assertThat(liste.path("typen").size()).isGreaterThanOrEqualTo(1);
        jdbc.sql("update einmalformular set gueltig_bis = current_date + 1 where id = ?").param(id).update();
        assertThat(get("/api/sb/einmalformulare", sb).body().path("eintraege").get(0).path("ampel").asString()).isEqualTo("GELB");

        assertThat(post("/api/sb/einmalformulare/" + id + "/sperren", Map.of("art", "GESPERRT"), sb).status()).isEqualTo(201);
        assertThat(status(id)).isEqualTo("GESPERRT");
        assertThat(post("/api/sb/einmalformulare/" + id + "/neuer-brief", null, sb).status()).isEqualTo(201);
        assertThat(status(id)).isEqualTo("VERSENDET");
        assertThat(post("/api/sb/einmalformulare/" + id + "/sperren", Map.of("art", "WIDERRUFEN"), sb).status()).isEqualTo(201);
        assertThat(status(id)).isEqualTo("WIDERRUFEN");
        assertThat(post("/api/sb/einmalformulare/" + id + "/neuer-brief", null, sb).status()).isEqualTo(409);
        // Versicherte haben keinen Zugriff
        assertThat(get("/api/sb/einmalformulare", anmelden(ANNA, ANNA_PW)).status()).isEqualTo(403);
    }
}
