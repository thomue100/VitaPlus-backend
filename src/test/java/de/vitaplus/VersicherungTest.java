package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

class VersicherungTest extends TestBasis {

    private static final byte[] PNG = new byte[25000];

    static {
        byte[] kopf = {(byte) 0x89, 'P', 'N', 'G'};
        System.arraycopy(kopf, 0, PNG, 0, kopf.length);
    }

    private String erika() throws Exception {
        return anmelden("erika.weber@example.de", "Erika!Weber1");
    }

    @Test
    @DisplayName("Familie: Anmeldung mit Prüfregeln, Bearbeitung aktiviert die Familienversicherung samt Karte")
    void familie() throws Exception {
        String anna = anmelden(ANNA, ANNA_PW);
        JsonNode liste = get("/api/familie", anna).body();
        assertThat(liste.size()).isEqualTo(2);
        assertThat(liste.toString()).contains("\"endetAm\"");

        // Angemeldet wird nur über den Antrag; die Vorprüfung nutzt dieselben Regeln (Kind 26 ohne Ausbildung, zweiter Ehepartner)
        Map<String, Object> grund = Map.of("wohnsitzDeutschland", "JA", "vorversicherung", "KEINE", "beginn", LocalDate.now().toString());
        java.util.HashMap<String, Object> alt = new java.util.HashMap<>(grund);
        alt.putAll(Map.of("vorname", "Lea", "nachname", "Schmidt", "geburtsdatum", LocalDate.now().minusYears(26).toString(), "beziehung", "KIND", "geschlecht", "W",
                "taetigkeit", "NICHT_ERWERBSTAETIG"));
        assertThat(post("/api/familie/vorpruefung", alt, anna).body().path("ergebnis").path("einstufung").asString()).isEqualTo("NICHT_MOEGLICH");
        java.util.HashMap<String, Object> partner = new java.util.HashMap<>(grund);
        partner.putAll(Map.of("vorname", "Lea", "nachname", "Schmidt", "geburtsdatum", "1980-01-01", "beziehung", "EHEPARTNER", "geschlecht", "W"));
        assertThat(post("/api/familie/vorpruefung", partner, anna).body().path("ergebnis").path("gruende").toString()).contains("bereits ein Ehe- bzw. Lebenspartner");
        assertThat(post("/api/familie", partner, anna).status()).isIn(404, 405);
        // Anmeldung über den Antrag mit Geburtsurkunde: Bearbeitung ohne Rückfrage
        String urkunde = hochladen("Geburtsurkunde.pdf", "application/pdf", "%PDF-1.4\n%Urkunde\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII), anna).text("id");
        Map<String, Object> neu = Map.of("beziehung", "KIND", "vorname", "Lea", "nachname", "Schmidt", "geburtsdatum", LocalDate.now().minusYears(3).toString(),
                "geschlecht", "W", "beginn", LocalDate.now().toString(), "wohnsitzDeutschland", "JA", "vorversicherung", "KEINE",
                "andererElternteil", Map.of("versicherung", "KEINE"));
        Antwort a = post("/api/antraege", Map.of("typ", "FAMILIENVERSICHERUNG", "daten", Map.of("personen", java.util.List.of(neu)),
                "anhaenge", java.util.List.of(Map.of("id", urkunde, "feld", "nachweisGeburt"))), anna);
        assertThat(a.status()).as(a.body().toString()).isEqualTo(201);
        assertThat(get("/api/familie", anna).body().toString()).contains("BEANTRAGT");

        zeitraffer();
        JsonNode lea = null;
        for (JsonNode f : get("/api/familie", anna).body()) if (f.path("vorname").asString().equals("Lea")) lea = f;
        assertThat(lea.path("status").asString()).isEqualTo("AKTIV");
        assertThat(get("/api/karten", anna).body().toString()).contains("Lea Schmidt");
    }

    @Test
    @DisplayName("Karte sperren, Ersatz bestellen, nach Versand aktivieren; Ersatzbescheinigung und Sendungsverfolgung")
    void karten() throws Exception {
        String anna = anmelden(ANNA, ANNA_PW);
        assertThat(post("/api/karten/k1/ersatz", Map.of(), anna).status()).isEqualTo(409);
        assertThat(post("/api/karten/k1/sperren", Map.of("grund", "VERLUST"), anna).text("status")).isEqualTo("GESPERRT");
        Antwort ersatz = post("/api/karten/k1/ersatz", Map.of(), anna);
        assertThat(ersatz.status()).isEqualTo(201);
        String neueKarte = ersatz.body().path("daten").path("neueKarteId").asString();
        assertThat(get("/api/karten/" + neueKarte + "/versand", anna).body().path("sendungsnummer").isNull()).isTrue();

        zeitraffer();
        JsonNode versand = get("/api/karten/" + neueKarte + "/versand", anna).body();
        assertThat(versand.path("status").asString()).isEqualTo("VERSENDET");
        String nummer = versand.path("kartennummer").asString().replaceAll("\\D", "");
        assertThat(post("/api/karten/" + neueKarte + "/aktivieren", Map.of("letzteZiffern", "0000"), anna).text("feld")).isEqualTo("letzteZiffern");
        assertThat(post("/api/karten/" + neueKarte + "/aktivieren", Map.of("letzteZiffern", nummer.substring(nummer.length() - 4)), anna).text("status"))
                .isEqualTo("AKTIV");

        Antwort eeb = post("/api/karten/ersatzbescheinigung", Map.of("karteId", neueKarte, "praxis", "Praxis Dr. Berg", "behandlungsdatum", LocalDate.now().toString()), anna);
        assertThat(eeb.body().path("uebermittelt").asBoolean()).isTrue();
        String foto = hochladen("foto.png", "image/png", PNG, anna).text("id");
        assertThat(post("/api/karten/" + neueKarte + "/foto", Map.of("foto", Map.of("id", foto)), anna).body().path("fotoVorhanden").asBoolean()).isTrue();
        assertThat(post("/api/karten/" + neueKarte + "/pin", Map.of("verfahren", "EID"), anna).text("status")).isEqualTo("VERSENDET");
    }

    @Test
    @DisplayName("Versicherung, Beiträge mit Beitragskonto, Zuzahlungen, Leistungsdaten, Krankengeld")
    void uebersichten() throws Exception {
        String anna = anmelden(ANNA, ANNA_PW);
        JsonNode v = get("/api/versicherung", anna).body();
        assertThat(v.path("tarifName").asString()).isEqualTo("VitaPlus Komfort");
        assertThat(v.path("kundenberater").path("name").asString()).isEqualTo("Sabine Müller");
        assertThat(v.path("zeiten").size()).isEqualTo(2);

        JsonNode b = get("/api/beitraege", anna).body();
        assertThat(b.path("zahlungsweg").asString()).isEqualTo("ARBEITGEBER");
        assertThat(b.path("aktuell").path("summeVersicherter").asDouble()).isPositive();
        assertThat(b.path("kontostand").isNull()).isTrue();
        assertThat(b.path("arbeitgebermeldungen").size()).isPositive();

        String max = anmelden("max.mustermann@example.de", "Sicher#2026");
        JsonNode student = get("/api/beitraege", max).body();
        assertThat(student.path("selbstzahler").asBoolean()).isTrue();
        assertThat(student.path("kontostand").has("mahnstufe")).isTrue();

        JsonNode z = get("/api/zuzahlungen?jahr=2026", erika()).body();
        assertThat(z.path("schaetzung").path("chroniker").asBoolean()).isTrue();
        assertThat(z.path("liste").size()).isPositive();

        JsonNode l = get("/api/leistungsdaten", anna).body();
        assertThat(l.path("eintraege").size()).isPositive();
        assertThat(l.path("personen").size()).isPositive();
        JsonNode kg = get("/api/krankengeld", anna).body();
        assertThat(kg.path("anspruch").asBoolean()).isTrue();
        assertThat(kg.path("zahlungen").size()).isEqualTo(2);
    }

    @Test
    @DisplayName("Pflege: Akte mit Budgets; Bescheinigungen erstellen")
    void pflegeUndDokumente() throws Exception {
        String erika = erika();
        JsonNode p = get("/api/pflege", erika).body();
        assertThat(p.path("akte").path("pflegegrad").asInt()).isEqualTo(2);
        assertThat(p.path("pflegegeld").asInt()).isEqualTo(347);
        assertThat(p.path("budget").path("rest").asDouble()).isEqualTo(3539 - 1240);
        assertThat(post("/api/pflege/begutachtung", Map.of("datum", "2030-01-07", "uhrzeit", "09:00"), erika).status()).isEqualTo(404);

        String anna = anmelden(ANNA, ANNA_PW);
        assertThat(get("/api/pflege", anna).body().path("akte").isNull()).isTrue();
        JsonNode typen = get("/api/dokumente", anna).body().path("typen");
        assertThat(typen.size()).isEqualTo(6);
        Antwort ohneZweck = post("/api/dokumente", Map.of("typ", "MITGLIEDSBESCHEINIGUNG"), anna);
        assertThat(ohneZweck.status()).isEqualTo(400);
        assertThat(ohneZweck.text("feld")).isEqualTo("zweck");
        Antwort d = post("/api/dokumente", Map.of("typ", "MITGLIEDSBESCHEINIGUNG", "parameter", Map.of("zweck", "VERMIETER")), anna);
        assertThat(d.text("dateiname")).startsWith("Mitgliedsbescheinigung_");
        assertThat(d.body().path("zeilen").toString()).contains("Tarif: VitaPlus Komfort");
        assertThat(post("/api/dokumente", Map.of("typ", "STUDIUM"), anna).status()).isEqualTo(403);
        assertThat(post("/api/dokumente", Map.of("typ", "EHIC", "parameter", Map.of("land", "Japan", "von", LocalDate.now().toString(),
                "bis", LocalDate.now().plusDays(5).toString())), anna).text("feld")).isEqualTo("land");
        assertThat(get("/api/dokumente", anna).body().path("historie").size()).isEqualTo(1);
        assertThat(get("/api/digital", anna).body().path("digas").size()).isEqualTo(8);
    }
}
