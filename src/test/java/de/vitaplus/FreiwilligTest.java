package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import de.vitaplus.erstattung.Belegleser;
import tools.jackson.databind.JsonNode;

class FreiwilligTest extends TestBasis {

    private static final String MARKUS = "markus.becker@example.de", MARKUS_PW = "Markus#Beck80";

    @AfterEach
    void aufraeumen() throws Exception {
        if (sandbox != null) post("/api/demo/zuruecksetzen", null);
        sandbox = null;
    }

    @Test
    @DisplayName("Einkommensanfrage mit Steuerbescheid → neuer Beitragsbescheid; SEPA-Mandat; Rücklastschrift mit Mahnstufen; Ausgleich")
    void einkommenUndLastschrift() throws Exception {
        sandbox = "freiwillig01";
        String markus = anmelden(MARKUS, MARKUS_PW);
        JsonNode f = get("/api/beitraege", markus).body().path("freiwillig");
        assertThat(f.path("mandat").path("mandatsreferenz").asString()).isEqualTo("VP-B800130558-01");
        assertThat(f.path("einkommensanfrage").path("status").asString()).isEqualTo("RUECKFRAGE");
        double vorher = f.path("monatsbeitrag").asDouble();

        assertThat(post("/api/beitraege/einkommen", Map.of("jahreseinkommen", 48000, "dateiId", "gibtsnicht"), markus).status()).isEqualTo(400);
        String datei = hochladen("Steuerbescheid.pdf", "application/pdf", "%PDF-1.4\n%Steuer\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII), markus).text("id");
        Antwort e = post("/api/beitraege/einkommen", Map.of("jahreseinkommen", 48000, "dateiId", datei), markus);
        assertThat(e.status()).as(e.body().toString()).isEqualTo(201);
        assertThat(e.text("status")).isEqualTo("GENEHMIGT");
        double neu = get("/api/beitraege", markus).body().path("freiwillig").path("monatsbeitrag").asDouble();
        assertThat(neu).isLessThan(vorher);
        JsonNode bescheid = null;
        for (JsonNode n : get("/api/nachrichten", markus).body()) if (n.path("betreff").asString().startsWith("Ihr Beitragsbescheid")) bescheid = n;
        assertThat(bescheid).isNotNull();
        JsonNode anhang = get("/api/nachrichten/" + bescheid.path("id").asString(), markus).body().path("anhaenge").get(0);
        assertThat(Belegleser.pdfText(get("/api/dateien/" + anhang.path("id").asString() + "/inhalt", markus).roh().body())).contains("Beitragsbescheid", "Widerspruch");

        // Rücklastschrift → Erinnerung; später Mahnung mit Gebühr; Überweisung gleicht aus
        JsonNode k = post("/api/demo/ruecklastschrift", null, markus).body();
        assertThat(k.path("mahnstufe").asInt()).isGreaterThanOrEqualTo(1);
        assertThat(get("/api/nachrichten", markus).body().toString()).contains("Lastschrift wurde zurückgegeben");
        post("/api/demo/zeit", Map.of("tage", 40), markus);
        JsonNode b = get("/api/beitraege", markus).body();
        assertThat(b.path("kontostand").path("mahnstufe").asInt()).isGreaterThanOrEqualTo(2);
        assertThat(b.path("konto").toString()).contains("Mahngebühr", "SEPA-Lastschrift");
        assertThat(get("/api/nachrichten", markus).body().toString()).contains("Mahnung");
        JsonNode bezahlt = post("/api/beitraege/rueckstand/zahlen", null, markus).body();
        assertThat(bezahlt.path("mahnstufe").asInt()).isZero();

        // Mandat widerrufen und neu erteilen
        assertThat(loeschen("/api/beitraege/sepa-mandat", markus).status()).isEqualTo(200);
        assertThat(post("/api/beitraege/sepa-mandat", Map.of("iban", "DE00123", "kontoinhaber", "Markus Becker", "einwilligung", true), markus).status()).isEqualTo(400);
        JsonNode m = post("/api/beitraege/sepa-mandat", Map.of("iban", "DE89 3704 0044 0532 0130 00", "kontoinhaber", "Markus Becker", "einwilligung", true), markus).body();
        assertThat(m.path("mandatsreferenz").asString()).isEqualTo("VP-B800130558-02");
    }

    @Test
    @DisplayName("Ohne Einkommensnachweis bis zur Frist: Einstufung zum Höchstbeitrag mit Bescheid")
    void hoechstbeitrag() throws Exception {
        sandbox = "freiwillig02";
        String markus = anmelden(MARKUS, MARKUS_PW);
        double vorher = get("/api/beitraege", markus).body().path("freiwillig").path("monatsbeitrag").asDouble();
        post("/api/demo/zeit", Map.of("tage", 50), markus);
        JsonNode f = get("/api/beitraege", markus).body().path("freiwillig");
        assertThat(f.path("hoechstbeitragSeit").isNull()).isFalse();
        assertThat(f.path("monatsbeitrag").asDouble()).isGreaterThan(vorher);
        assertThat(get("/api/nachrichten", markus).body().toString()).contains("Ihr Beitragsbescheid");
    }
}
