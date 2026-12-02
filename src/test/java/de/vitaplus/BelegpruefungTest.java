package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

class BelegpruefungTest extends TestBasis {

    @AfterEach
    void aufraeumen() throws Exception {
        if (sandbox != null) post("/api/demo/zuruecksetzen", null);
        sandbox = null;
    }

    private Map<String, Object> antrag(JsonNode v, String datei) {
        Map<String, Object> m = new HashMap<>(Map.of("leistung", "REISEIMPF", "rechnungsdatum", v.path("rechnungsdatum").asString(),
                "rechnungsnummer", v.path("rechnungsnummer").asString(), "leistungserbringer", v.path("leistungserbringer").asString(),
                "betrag", v.path("betrag").asDouble(), "reiseziel", "Kenia"));
        m.put("anhaenge", List.of(Map.of("id", datei)));
        return m;
    }

    @Test
    @DisplayName("Beleg lesen und vorschlagen; gleiche Datei und gleiche Angaben als Duplikat; unvollständiger Beleg führt zur Rückfrage")
    void belege() throws Exception {
        sandbox = "belegtest01";
        String anna = anmelden(ANNA, ANNA_PW);
        byte[] pdf = getClass().getResourceAsStream("/belege/rechnung-chrome.pdf").readAllBytes();
        String datei = hochladen("rechnung.pdf", "application/pdf", pdf, anna).text("id");
        JsonNode b = post("/api/erstattung/beleg", Map.of("dateiId", datei), anna).body();
        assertThat(b.path("lesbar").asBoolean()).isTrue();
        assertThat(b.path("vollstaendig").asBoolean()).isTrue();
        JsonNode v = b.path("vorschlag");
        assertThat(v.path("betrag").asDouble()).isEqualTo(110.5);
        assertThat(v.path("rechnungsnummer").asString()).isEqualTo("PT-2026-0815");
        assertThat(b.path("duplikat").isNull()).isTrue();

        Antwort a = post("/api/erstattung", antrag(v, datei), anna);
        assertThat(a.status()).as(a.body().toString()).isEqualTo(201);
        assertThat(a.body().path("daten").path("belegpruefung").path(datei).path("vollstaendig").asBoolean()).isTrue();

        // Dieselbe Datei erneut: Warnung beim Lesen, Ablehnung beim Einreichen
        String nochmal = hochladen("rechnung-kopie.pdf", "application/pdf", pdf, anna).text("id");
        assertThat(post("/api/erstattung/beleg", Map.of("dateiId", nochmal), anna).text("duplikat")).contains(a.text("vorgangsnummer"));
        Map<String, Object> zweiter = antrag(v, nochmal);
        zweiter.put("rechnungsnummer", "ANDERE-1");
        Antwort dup = post("/api/erstattung", zweiter, anna);
        assertThat(dup.status()).isEqualTo(409);
        assertThat(dup.text("code")).isEqualTo("DUPLIKAT");
        assertThat(dup.text("feld")).isEqualTo("anhaenge");

        // Andere Datei, aber gleicher Rechnungssteller, gleiches Datum und gleicher Betrag
        String foto = hochladen("foto.jpg", "image/jpeg", jpeg(40_000), anna).text("id");
        Antwort gleich = post("/api/erstattung", new HashMap<>(Map.of("leistung", "REISEIMPF", "rechnungsdatum", v.path("rechnungsdatum").asString(),
                "rechnungsnummer", "NEU-2", "leistungserbringer", "praxis für physiotherapie müller & söhne", "betrag", 110.5, "reiseziel", "Kenia",
                "anhaenge", List.of(Map.of("id", foto)))), anna);
        assertThat(gleich.status()).isEqualTo(409);
        assertThat(gleich.text("feld")).isEqualTo("betrag");

        // Unvollständiger Beleg (ohne Betrag und Datum) → Rückfrage
        String inhalt = "BT /F1 12 Tf 72 720 Td (Praxis Dr. Klein) Tj 0 -20 Td (Vielen Dank fuer Ihren Besuch) Tj ET";
        String teil = "%PDF-1.4\n1 0 obj << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> endobj\n2 0 obj << /Font << /F1 1 0 R >> >> endobj\n"
                + "3 0 obj << /Length " + inhalt.length() + " >>\nstream\n" + inhalt + "\nendstream\nendobj\n%%EOF";
        String unvollstaendig = hochladen("teil.pdf", "application/pdf", teil.getBytes(StandardCharsets.ISO_8859_1), anna).text("id");
        Antwort r = post("/api/erstattung", new HashMap<>(Map.of("leistung", "REISEIMPF", "rechnungsdatum", v.path("rechnungsdatum").asString(),
                "rechnungsnummer", "K-1", "leistungserbringer", "Praxis Dr. Klein", "betrag", 30, "reiseziel", "Kenia",
                "anhaenge", List.of(Map.of("id", unvollstaendig)))), anna);
        assertThat(r.status()).as(r.body().toString()).isEqualTo(201);
        assertThat(r.text("status")).isEqualTo("RUECKFRAGE");
        assertThat(r.text("rueckfrage")).contains("fehlen: Rechnungsdatum, Rechnungsbetrag");
    }

    private static byte[] jpeg(int groesse) {
        byte[] b = new byte[groesse];
        b[0] = (byte) 0xFF;
        b[1] = (byte) 0xD8;
        b[2] = (byte) 0xFF;
        b[groesse - 2] = (byte) 0xFF;
        b[groesse - 1] = (byte) 0xD9;
        for (int i = 3; i < groesse - 2; i++) b[i] = (byte) (i * 31);
        return b;
    }
}
