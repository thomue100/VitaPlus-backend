package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

class BearbeitungTest extends TestBasis {

    private static final byte[] PDF = "%PDF-1.4\n%Beleg\n".getBytes(StandardCharsets.US_ASCII);

    private String sabine() throws Exception {
        String vorlaeufig = post("/api/auth/login", Map.of("kennung", "sabine.mueller@vitaplus.de", "passwort", "Sachbearbeitung1!")).text("token");
        return post("/api/auth/zwei-faktor", Map.of("token", vorlaeufig, "code", "135790")).text("token");
    }

    private JsonNode postfach(String token) throws Exception {
        return get("/api/nachrichten", token).body();
    }

    private static JsonNode mitBetreff(JsonNode liste, String anfang) {
        for (JsonNode n : liste) if (n.path("betreff").asString().startsWith(anfang)) return n;
        return null;
    }

    @Test
    @DisplayName("Postfach: senden, Eingangsbestätigung, lesen mit Verlauf, Papierkorb")
    void postfachAblauf() throws Exception {
        String anna = anmelden(ANNA, ANNA_PW);
        long ungelesenVorher = get("/api/nachrichten/zaehler", anna).body().path("ungelesen").asLong();
        Antwort gesendet = post("/api/nachrichten", Map.of("betreff", "Frage zur Brille", "text", "Wird eine Gleitsichtbrille im Premiumtarif erstattet?",
                "kategorie", "LEISTUNG"), anna);
        assertThat(gesendet.status()).isEqualTo(201);
        assertThat(gesendet.text("ordner")).isEqualTo("GESENDET");
        assertThat(post("/api/nachrichten", Map.of("betreff", "kurz", "text", "zu kurz", "kategorie", "LEISTUNG"), anna).text("feld")).isEqualTo("betreff");

        JsonNode bestaetigung = mitBetreff(postfach(anna), "Eingangsbestätigung: Frage zur Brille");
        assertThat(bestaetigung).isNotNull();
        assertThat(get("/api/nachrichten/zaehler", anna).body().path("ungelesen").asLong()).isEqualTo(ungelesenVorher + 1);
        JsonNode gelesen = get("/api/nachrichten/" + bestaetigung.path("id").asString(), anna).body();
        assertThat(gelesen.path("gelesen").asBoolean()).isTrue();
        assertThat(gelesen.path("verlauf").get(0).path("id").asString()).isEqualTo(gesendet.text("id"));
        assertThat(post("/api/nachrichten", Map.of("betreff", "Antwort auf System", "text", "Ich antworte auf eine Systemnachricht.", "kategorie", "LEISTUNG",
                "antwortAufId", bestaetigung.path("id").asString()), anna).status()).isEqualTo(422);

        String id = bestaetigung.path("id").asString();
        assertThat(loeschen("/api/nachrichten/" + id, anna).body().path("verschoben").asBoolean()).isTrue();
        assertThat(get("/api/nachrichten?ordner=PAPIERKORB", anna).body().size()).isEqualTo(1);
        assertThat(loeschen("/api/nachrichten/papierkorb", anna).body().path("geloescht").asLong()).isEqualTo(1);
    }

    @Test
    @DisplayName("Benachrichtigungen und Takt")
    void benachrichtigungen() throws Exception {
        String anna = anmelden(ANNA, ANNA_PW);
        JsonNode l = get("/api/benachrichtigungen", anna).body();
        assertThat(l.path("ungelesen").asLong()).isPositive();
        assertThat(get("/api/takt", anna).body().path("neu").size()).isPositive();
        assertThat(put("/api/benachrichtigungen/alle/gelesen", Map.of(), anna).body().path("ungelesen").asLong()).isZero();
        assertThat(get("/api/takt?seit=2099-01-01T00:00:00", anna).body().path("neu").size()).isZero();
    }

    @Test
    @DisplayName("Dunkelverarbeitung: Erstattung wird entschieden und ausgezahlt, Nachricht beantwortet")
    void dunkelverarbeitung() throws Exception {
        String anna = anmelden(ANNA, ANNA_PW);
        String datei = hochladen("Rechnung.pdf", "application/pdf", PDF, anna).text("id");
        Antwort e = post("/api/erstattung", Map.of("leistung", "REISEIMPF", "rechnungsdatum", LocalDate.now().minusDays(3).toString(), "rechnungsnummer", "RI-900",
                "leistungserbringer", "Impfzentrum Süd", "betrag", 120, "reiseziel", "Peru", "anhaenge", List.of(Map.of("id", datei))), anna);
        assertThat(e.text("status")).isEqualTo("EINGEREICHT");
        post("/api/nachrichten", Map.of("betreff", "Frage zur Impfung", "text", "Wann wird meine Reiseimpfung erstattet?", "kategorie", "LEISTUNG",
                "vorgangId", e.text("id")), anna);
        assertThat(get("/api/demo/status", anna).body().path("inVerarbeitung").asInt()).isEqualTo(1);

        assertThat(post("/api/demo/zeitraffer", null).body().path("schritte").asInt()).isPositive();
        JsonNode v = get("/api/vorgaenge/" + e.text("id"), anna).body();
        assertThat(v.path("status").asString()).isEqualTo("AUSGEZAHLT");
        assertThat(v.path("betragErstattet").asDouble()).isEqualTo(120);
        JsonNode p = postfach(anna);
        assertThat(mitBetreff(p, "Entscheidung zu Ihrem Antrag " + e.text("vorgangsnummer"))).isNotNull();
        assertThat(mitBetreff(p, "Zahlungsavis zu " + e.text("vorgangsnummer"))).isNotNull();
        JsonNode antwort = mitBetreff(p, "AW: Frage zur Impfung");
        assertThat(antwort).isNotNull();
        assertThat(antwort.path("vorgangId").asString()).isEqualTo(e.text("id"));
    }

    @Test
    @DisplayName("Sachbearbeitung: übernehmen, Rückfrage, Nachreichen, Entscheidung")
    void sachbearbeitung() throws Exception {
        String anna = anmelden(ANNA, ANNA_PW);
        String datei = hochladen("Verordnung.pdf", "application/pdf", PDF, anna).text("id");
        Antwort a = post("/api/antraege", Map.of("typ", "HEILMITTEL", "daten", Map.of("person", "SELBST", "heilmittel", "PHYSIO",
                "begruendung", "Rückenschmerzen seit mehreren Wochen"), "anhaenge", List.of(Map.of("id", datei))), anna);
        String id = a.text("id");

        String sabine = sabine();
        assertThat(get("/api/vorgaenge", sabine).status()).isEqualTo(403);
        JsonNode eingang = get("/api/sb/vorgaenge", sabine).body();
        assertThat(eingang.toString()).contains(a.text("vorgangsnummer"));
        assertThat(get("/api/sb/statistik", sabine).body().path("neu").asInt()).isPositive();
        assertThat(post("/api/sb/vorgaenge/" + id + "/entscheidung", Map.of("entscheidung", "GENEHMIGT"), sabine).status()).isEqualTo(403);

        JsonNode uebernommen = post("/api/sb/vorgaenge/" + id + "/uebernehmen", null, sabine).body();
        assertThat(uebernommen.path("status").asString()).isEqualTo("IN_BEARBEITUNG");
        assertThat(uebernommen.path("darfEntscheiden").asBoolean()).isTrue();
        assertThat(uebernommen.path("versicherterDetails").path("bank").path("iban").asString()).startsWith("DE");
        assertThat(uebernommen.path("versicherterDetails").has("zweiFaktorCode")).isFalse();

        JsonNode rf = post("/api/sb/vorgaenge/" + id + "/rueckfrage", Map.of("text", "Bitte reichen Sie den Therapieplan der Praxis nach."), sabine).body();
        assertThat(rf.path("status").asString()).isEqualTo("RUECKFRAGE");
        assertThat(mitBetreff(postfach(anna), "Rückfrage zu Ihrem Antrag " + a.text("vorgangsnummer"))).isNotNull();
        post("/api/vorgaenge/" + id + "/nachreichen", Map.of("text", "Der Therapieplan liegt bei."), anna);

        post("/api/sb/vorgaenge/" + id + "/notiz", Map.of("text", "Telefonisch geklärt"), sabine);
        assertThat(post("/api/sb/vorgaenge/" + id + "/entscheidung", Map.of("entscheidung", "ABGELEHNT", "begruendung", "kurz"), sabine).text("feld"))
                .isEqualTo("begruendung");
        JsonNode entschieden = post("/api/sb/vorgaenge/" + id + "/entscheidung", Map.of("entscheidung", "GENEHMIGT"), sabine).body();
        assertThat(entschieden.path("status").asString()).isEqualTo("GENEHMIGT");
        assertThat(entschieden.path("daten").path("notizen").size()).isEqualTo(1);
        JsonNode bescheid = mitBetreff(postfach(anna), "Entscheidung zu Ihrem Antrag " + a.text("vorgangsnummer"));
        assertThat(bescheid.path("anhaenge").get(0).path("name").asString()).isEqualTo("Bescheid_" + a.text("vorgangsnummer") + ".pdf");
    }

    @Test
    @DisplayName("Mitgliedsantrag wird maschinell bearbeitet: Versichertennummer und Registrierungslink per E-Mail")
    void mitgliedsantrag() throws Exception {
        Map<String, Object> daten = new HashMap<>(Map.of("anrede", "HERR", "vorname", "Tim", "nachname", "Neumann", "geburtsdatum", "1958-07-01",
                "staatsangehoerigkeit", "deutsch", "email", "tim.neumann@example.de", "strasse", "Gartenweg 7", "plz", "20095", "ort", "Hamburg",
                "bundesland", "Hamburg"));
        daten.putAll(Map.of("status", "RENTNER", "vorversicherung", "KEINE", "beginn", LocalDate.now().withDayOfMonth(1).plusMonths(1).toString(),
                "tarif", "KOMFORT", "einwilligung", true));
        assertThat(post("/api/oeffentlich/formulare/MITGLIEDSANTRAG", Map.of("daten", daten)).status()).isEqualTo(201);
        post("/api/demo/zeitraffer", null);
        String nr = jdbc.sql("select versichertennummer from stammdatensatz where daten ->> 'email' = 'tim.neumann@example.de'").query(String.class).single();
        assertThat(nr).matches("N\\d{9}");
        String link = jdbc.sql("select link ->> 'ziel' from ausgehende_nachricht where an = 'tim.neumann@example.de' and betreff like 'Willkommen%'")
                .query(String.class).single();
        assertThat(link).isEqualTo("/registrieren?versichertennummer=" + nr + "&geburtsdatum=1958-07-01");
    }

    @Test
    @DisplayName("Testszenario Rückfrage legt einen Vorgang mit offener Rückfrage an")
    void szenario() throws Exception {
        String anna = anmelden(ANNA, ANNA_PW);
        Antwort s = post("/api/demo/szenario", Map.of("code", "RUECKFRAGE"), anna);
        assertThat(s.status()).isEqualTo(201);
        assertThat(get("/api/vorgaenge/" + s.text("vorgangId"), anna).text("status")).isEqualTo("RUECKFRAGE");
        assertThat(post("/api/demo/szenario", Map.of("code", "RUECKFRAGE")).status()).isEqualTo(401);
    }
}
