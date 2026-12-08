package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

class VorgaengeTest extends TestBasis {

    private static final byte[] PDF = "%PDF-1.4\n%Beleg\n".getBytes(StandardCharsets.US_ASCII);

    @Test
    @DisplayName("Liste, Übersicht und Detail zeigen nur eigene Vorgänge")
    void listeUndDetail() throws Exception {
        String anna = anmelden(ANNA, ANNA_PW);
        Antwort liste = get("/api/vorgaenge", anna);
        assertThat(liste.status()).isEqualTo(200);
        assertThat(liste.body().size()).isEqualTo(7);
        liste.body().forEach(v -> assertThat(v.path("benutzerId").asString()).isEqualTo("u1"));
        assertThat(get("/api/vorgaenge?status=OFFEN", anna).body().size()).isEqualTo(2);
        assertThat(get("/api/vorgaenge?typ=ARBEITSUNFAEHIGKEIT", anna).body().size()).isEqualTo(2);

        Antwort uebersicht = get("/api/vorgaenge/uebersicht", anna);
        assertThat(uebersicht.body().path("rueckfragen").asInt()).isEqualTo(1);
        assertThat(uebersicht.body().path("offeneRueckfragen").get(0).path("id").asString()).isEqualTo("v8");
        assertThat(uebersicht.body().path("letzte").size()).isEqualTo(5);

        assertThat(get("/api/vorgaenge/v1", anna).text("vorgangsnummer")).isEqualTo("VP-2026-001031");
        Antwort fremd = get("/api/vorgaenge/v4", anna);
        assertThat(fremd.status()).isEqualTo(404);
        assertThat(fremd.text("detail")).isEqualTo("Vorgang nicht gefunden.");
        assertThat(get("/api/vorgaenge/v20/nachrichten", anna).body().size()).isGreaterThan(0);
    }

    @Test
    @DisplayName("Formulare: Liste, Definition mit Vorbelegung und Vorabprüfung")
    void formulare() throws Exception {
        String anna = anmelden(ANNA, ANNA_PW);
        JsonNode liste = get("/api/formulare", anna).body();
        assertThat(liste.size()).isEqualTo(52);
        assertThat(finde(liste, "code", "STEUERBESCHEID").path("verfuegbar").asBoolean()).isFalse();

        JsonNode def = get("/api/formulare/HEILMITTEL/definition", anna).body();
        JsonNode personen = def.path("schema").path("properties").path("person").path("oneOf");
        assertThat(personen.get(0).path("const").asString()).isEqualTo("SELBST");
        assertThat(personen.size()).isEqualTo(3);
        assertThat(def.path("schema").path("required").toString()).contains("heilmittel", "anhaenge");
        assertThat(def.path("uischema").path("type").asString()).isEqualTo("Categorization");
        assertThat(def.path("antragsteller").path("versichertennummer").asString()).isEqualTo("A123456789");
        assertThat(get("/api/formulare/MITGLIEDSANTRAG/definition", anna).status()).isEqualTo(404);

        JsonNode leer = post("/api/formulare/BESCHWERDE/pruefung", Map.of("daten", Map.of(), "schritt", 0), anna).body();
        assertThat(leer.path("gueltig").asBoolean()).isFalse();
        assertThat(leer.path("fehler").get(0).path("meldung").asString()).isEqualTo("Bitte füllen Sie dieses Feld aus.");

        JsonNode gueltig = post("/api/formulare/BESCHWERDE/pruefung", Map.of("daten", beschwerde()), anna).body();
        assertThat(gueltig.path("gueltig").asBoolean()).isTrue();
        assertThat(gueltig.path("hinweise").get(0).asString()).contains("Beschwerdemanagement");

        JsonNode oeffentlich = get("/api/oeffentlich/formulare/MITGLIEDSANTRAG/definition", null).body();
        assertThat(oeffentlich.path("schema").path("properties").path("beginn").path("oneOf").size()).isEqualTo(6);
    }

    @Test
    @DisplayName("Antrag einreichen: Vorgang, Eingangsbestätigung im Postfach, Zurückziehen")
    void antragEinreichen() throws Exception {
        String anna = anmelden(ANNA, ANNA_PW);
        Antwort a = post("/api/antraege", Map.of("typ", "BESCHWERDE", "daten", beschwerde()), anna);
        assertThat(a.status()).isEqualTo(201);
        String id = a.text("id");
        assertThat(a.text("status")).isEqualTo("EINGEREICHT");
        assertThat(a.text("zustaendig")).isEqualTo("Beschwerdemanagement");
        assertThat(a.text("vorgangsnummer")).matches("VP-\\d{4}-\\d{6}");
        assertThat(a.body().path("hinweise").size()).isEqualTo(1);

        JsonNode nachrichten = get("/api/vorgaenge/" + id + "/nachrichten", anna).body();
        assertThat(nachrichten.get(0).path("betreff").asString()).isEqualTo("Eingangsbestätigung " + a.text("vorgangsnummer"));

        assertThat(loeschen("/api/vorgaenge/" + id, anna).status()).isEqualTo(409);
        Antwort storniert = post("/api/vorgaenge/" + id + "/stornieren", Map.of("grund", "Hat sich erledigt"), anna);
        assertThat(storniert.text("status")).isEqualTo("STORNIERT");
        assertThat(storniert.body().path("historie").get(1).path("text").asString()).isEqualTo("Zurückgezogen: Hat sich erledigt");
        assertThat(post("/api/vorgaenge/" + id + "/stornieren", null, anna).status()).isEqualTo(409);
    }

    @Test
    @DisplayName("Entwurf speichern und einreichen; Anhänge nur aus dem eigenen Upload")
    void entwurf() throws Exception {
        String anna = anmelden(ANNA, ANNA_PW);
        Map<String, Object> daten = Map.of("person", "SELBST", "heilmittel", "PHYSIO", "begruendung", "Rückenschmerzen seit mehreren Wochen");
        Antwort e = post("/api/antraege", Map.of("typ", "HEILMITTEL", "daten", daten, "entwurf", true), anna);
        assertThat(e.text("status")).isEqualTo("ENTWURF");
        String id = e.text("id");

        Antwort ohneDatei = put("/api/antraege/" + id, Map.of("daten", daten, "einreichen", true), anna);
        assertThat(ohneDatei.status()).isEqualTo(400);
        assertThat(ohneDatei.text("code")).isEqualTo("VALIDIERUNG");
        Antwort unbekannt = put("/api/antraege/" + id, Map.of("daten", daten, "anhaenge", List.of(Map.of("id", "gibtsnicht", "name", "x.pdf")), "einreichen", true), anna);
        assertThat(unbekannt.text("code")).isEqualTo("DATEI_UNBEKANNT");

        JsonNode datei = hochladen("Verordnung.pdf", "application/pdf", PDF, anna).body();
        Antwort eingereicht = put("/api/antraege/" + id, Map.of("daten", daten, "anhaenge", List.of(Map.of("id", datei.path("id").asString(), "name", "egal")),
                "einreichen", true), anna);
        assertThat(eingereicht.status()).isEqualTo(200);
        assertThat(eingereicht.text("status")).isEqualTo("EINGEREICHT");
        assertThat(eingereicht.body().path("anhaenge").get(0).path("name").asString()).isEqualTo("Verordnung.pdf");
        assertThat(eingereicht.body().path("verarbeitung").path("spur").asString()).isEqualTo("SACHBEARBEITUNG");

        String zweiter = post("/api/antraege", Map.of("typ", "HEILMITTEL", "daten", daten, "entwurf", true), anna).text("id");
        assertThat(loeschen("/api/vorgaenge/" + zweiter, anna).status()).isEqualTo(200);
        assertThat(get("/api/vorgaenge/" + zweiter, anna).status()).isEqualTo(404);
    }

    @Test
    @DisplayName("Kostenerstattung: automatische Genehmigung, Duplikat, Budget")
    void kostenerstattung() throws Exception {
        String anna = anmelden(ANNA, ANNA_PW);
        String datei = hochladen("Rechnung.pdf", "application/pdf", PDF, anna).text("id");
        Map<String, Object> rechnung = Map.of("leistung", "REISEIMPF", "rechnungsdatum", LocalDate.now().minusDays(5).toString(), "rechnungsnummer", "RI-77",
                "leistungserbringer", "Tropenpraxis Nord", "betrag", 40, "reiseziel", "Kenia", "anhaenge", List.of(Map.of("id", datei)));
        Antwort a = post("/api/erstattung", rechnung, anna);
        assertThat(a.status()).isEqualTo(201);
        assertThat(a.text("status")).isEqualTo("GENEHMIGT");
        assertThat(a.body().path("betragErstattet").asDouble()).isEqualTo(40);
        assertThat(a.body().path("verarbeitung").path("spur").asString()).isEqualTo("DUNKEL");

        Antwort doppelt = post("/api/erstattung", rechnung, anna);
        assertThat(doppelt.status()).isEqualTo(409);
        assertThat(doppelt.text("code")).isEqualTo("DUPLIKAT");

        JsonNode budget = get("/api/erstattung/budget?leistung=REISEIMPF&jahr=" + LocalDate.now().getYear(), anna).body();
        assertThat(budget.path("bereitsErstattet").asDouble()).isEqualTo(40);
        assertThat(budget.path("jahresMax").asInt()).isEqualTo(250);
        assertThat(budget.has("maxAnzahl") && budget.get("maxAnzahl").isNull()).isTrue();
        assertThat(get("/api/erstattung/personen", anna).body().size()).isEqualTo(3);
    }

    @Test
    @DisplayName("Krankmeldung wird registriert; Überschneidung wird abgewiesen")
    void arbeitsunfaehigkeit() throws Exception {
        String anna = anmelden(ANNA, ANNA_PW);
        LocalDate heute = LocalDate.now();
        Map<String, Object> au = Map.of("von", heute.toString(), "bis", heute.plusDays(2).toString(), "arzt", "Dr. Berg", "erstbescheinigung", true);
        Antwort a = post("/api/arbeitsunfaehigkeit", au, anna);
        assertThat(a.status()).as(a.body().toString()).isEqualTo(201);
        assertThat(a.text("status")).isEqualTo("GENEHMIGT");
        assertThat(a.body().path("daten").path("tage").asInt()).isEqualTo(3);
        assertThat(post("/api/arbeitsunfaehigkeit", au, anna).status()).isEqualTo(409);
    }

    @Test
    @DisplayName("Rückfrage beantworten: Unterlagen nachreichen")
    void nachreichen() throws Exception {
        String anna = anmelden(ANNA, ANNA_PW);
        assertThat(post("/api/vorgaenge/v8/nachreichen", Map.of("text", "kurz"), anna).status()).isEqualTo(400);
        Antwort a = post("/api/vorgaenge/v8/nachreichen", Map.of("text", "Thomas ist weiterhin ohne eigenes Einkommen."), anna);
        assertThat(a.status()).isEqualTo(201);
        assertThat(a.text("status")).isEqualTo("IN_BEARBEITUNG");
        assertThat(a.body().has("rueckfrage")).isFalse();
        assertThat(post("/api/vorgaenge/v8/nachreichen", Map.of("text", "noch einmal geantwortet"), anna).status()).isEqualTo(409);
    }

    @Test
    @DisplayName("Mitgliedsantrag über die Website mit Eingangsbestätigung per E-Mail")
    void mitgliedsantrag() throws Exception {
        LocalDate beginn = LocalDate.now().withDayOfMonth(1).plusMonths(1);
        Map<String, Object> daten = new java.util.HashMap<>(Map.of("anrede", "FRAU", "vorname", "Lena", "nachname", "Neu", "geburtsdatum", "1960-04-02",
                "staatsangehoerigkeit", "deutsch", "email", "lena.neu@example.de", "strasse", "Hauptstraße 1", "plz", "10115", "ort", "Berlin",
                "bundesland", "Berlin"));
        daten.putAll(Map.of("status", "RENTNER", "statusBisher", "KEINE", "ereignisAm", beginn.toString(), "tarif", "BASIS", "einwilligung", true));
        Antwort a = post("/api/oeffentlich/formulare/MITGLIEDSANTRAG", Map.of("daten", daten));
        assertThat(a.status()).isEqualTo(201);
        assertThat(a.text("kontakt")).isEqualTo("lena.neu@example.de");
        assertThat(jdbc.sql("select count(*) from ausgehende_nachricht where an = 'lena.neu@example.de'").query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select benutzer_id from vorgang where vorgangsnummer = ?").param(a.text("vorgangsnummer")).query(String.class).single())
                .isEqualTo("extern");

        Map<String, Object> vergeben = new java.util.HashMap<>(daten);
        vergeben.put("email", ANNA);
        Antwort konflikt = post("/api/oeffentlich/formulare/MITGLIEDSANTRAG", Map.of("daten", vergeben));
        assertThat(konflikt.status()).isEqualTo(409);
        assertThat(konflikt.text("feld")).isEqualTo("email");
    }

    private static Map<String, Object> beschwerde() {
        return Map.of("bereich", "SERVICE", "beschreibung", "Die Wartezeit an der Hotline war sehr lang.", "rueckmeldung", "POSTFACH");
    }

    private static JsonNode finde(JsonNode liste, String feld, String wert) {
        for (JsonNode n : liste) if (wert.equals(n.path(feld).asString())) return n;
        throw new AssertionError(wert + " nicht gefunden");
    }
}
