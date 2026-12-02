package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import de.vitaplus.familie.FamilieRepository;
import de.vitaplus.gemeinsam.Zeit;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class FamilienfristenTest extends TestBasis {

    private static final String ERIKA = "erika.weber@example.de";
    private static final String ERIKA_PW = "Erika!Weber1";
    private static final byte[] PDF = "%PDF-1.4\n%Nachweis\n".getBytes(StandardCharsets.US_ASCII);

    @Autowired
    Zeit zeit;
    @Autowired
    FamilieRepository familie;
    @Autowired
    JsonMapper json;

    @AfterEach
    void zeitZuruecksetzen() {
        zeit.versatzSetzen(0);
    }

    private ObjectNode kind(String id, LocalDate geburt, boolean ausbildung, String ausbildungEnde) {
        ObjectNode f = json.createObjectNode().put("id", id).put("hauptversicherterId", "u3").put("vorname", "Ina").put("nachname", "Weber")
                .put("geburtsdatum", geburt.toString()).put("geschlecht", "W").put("beziehung", "KIND").put("status", "AKTIV").put("einkommenMonat", 0)
                .put("inAusbildung", ausbildung).put("anderweitigVersichert", false).put("beantragtAm", LocalDate.now().minusMonths(3).toString())
                .put("versichertennummer", "W999000001");
        if (ausbildungEnde != null) f.put("ausbildungEnde", ausbildungEnde);
        familie.anlegen(f);
        jdbc.sql("insert into gesundheitskarte (id, benutzer_id, familienmitglied_id, daten) values (?, 'u3', ?, cast(? as jsonb))")
                .params("k" + id, id, "{\"id\":\"k" + id + "\",\"status\":\"AKTIV\",\"familienmitgliedId\":\"" + id + "\"}").update();
        return f;
    }

    private JsonNode person(String token, String id) throws Exception {
        for (JsonNode f : get("/api/familie", token).body()) if (id.equals(f.path("id").asString())) return f;
        return null;
    }

    @Test
    @DisplayName("Vor dem 18. Geburtstag: Anfrage nach Nachweisen; ohne Antwort nach Ablauf Ende mit Brief und gesperrter Karte")
    void endeOhneNachweis() throws Exception {
        kind("fx1", LocalDate.now().minusYears(18).plusDays(30), false, null);
        String erika = anmelden(ERIKA, ERIKA_PW);
        JsonNode lea = person(erika, "fx1");
        assertThat(lea.path("endetAm").asString()).isEqualTo(LocalDate.now().plusDays(29).toString());
        assertThat(lea.path("nachweisAnfrage").path("vorgangId").asString()).isNotEmpty();
        JsonNode anfrage = get("/api/vorgaenge/" + lea.path("nachweisAnfrage").path("vorgangId").asString(), erika).body();
        assertThat(anfrage.path("status").asString()).isEqualTo("RUECKFRAGE");
        assertThat(anfrage.path("rueckfrage").asString()).contains("18. Geburtstags");
        // Nochmals abrufen legt keine zweite Anfrage an
        get("/api/familie", erika);
        assertThat(jdbc.sql("select count(*) from vorgang where benutzer_id = 'u3' and daten->'daten'->>'familienmitgliedId' = 'fx1'").query(Long.class).single()).isEqualTo(1);

        zeit.versatzSetzen(40);
        lea = person(erika, "fx1");
        assertThat(lea.path("status").asString()).isEqualTo("BEENDET");
        assertThat(lea.path("abgemeldetAm").asString()).isEqualTo(LocalDate.now().plusDays(29).toString());
        assertThat(jdbc.sql("select daten->>'status' || '/' || (daten->>'sperrgrund') from gesundheitskarte where id = 'kfx1'").query(String.class).single()).isEqualTo("GESPERRT/VERSICHERUNGSENDE");
        assertThat(jdbc.sql("select count(*) from ausgehende_nachricht where kanal = 'BRIEF' and betreff like 'Ende der Familienversicherung von Ina%'").query(Long.class).single())
                .isEqualTo(1);
        assertThat(get("/api/vorgaenge/" + anfrage.path("id").asString(), erika).body().path("status").asString()).isEqualTo("ABGELEHNT");
    }

    @Test
    @DisplayName("Fragebogen mit Ausbildungsnachweis verlängert bis zum neuen Ende; keine Beendigung")
    void nachweisVerlaengert() throws Exception {
        kind("fx2", LocalDate.now().minusYears(22), true, LocalDate.now().plusDays(20).toString());
        String erika = anmelden(ERIKA, ERIKA_PW);
        assertThat(person(erika, "fx2").path("nachweisAnfrage").isObject()).isTrue();
        String beleg = hochladen("Studienbescheinigung.pdf", "application/pdf", PDF, erika).text("id");
        String neuesEnde = LocalDate.now().plusMonths(8).toString();
        Antwort a = post("/api/antraege", Map.of("typ", "FAMILIE_FRAGEBOGEN", "daten", Map.of("angehoeriger", "fx2", "status", "AUSBILDUNG", "ausbildungEnde", neuesEnde),
                "anhaenge", List.of(Map.of("id", beleg))), erika);
        assertThat(a.status()).as(a.body().toString()).isEqualTo(201);
        JsonNode lea = person(erika, "fx2");
        assertThat(lea.path("ausbildungEnde").asString()).isEqualTo(neuesEnde);
        assertThat(lea.path("endetAm").asString()).isEqualTo(neuesEnde);
        zeit.versatzSetzen(60);
        assertThat(person(erika, "fx2").path("status").asString()).isEqualTo("AKTIV");
    }

    @Test
    @DisplayName("Jährlicher Fragebogen zur Bestandsprüfung, einmal je Jahr")
    void bestandspruefung() throws Exception {
        ObjectNode f = kind("fx3", LocalDate.now().minusYears(8), false, null);
        f.put("letzteBestandspruefung", LocalDate.now().minusYears(1).minusDays(3).toString());
        familie.speichern(f);
        String erika = anmelden(ERIKA, ERIKA_PW);
        JsonNode lea = person(erika, "fx3");
        assertThat(lea.path("letzteBestandspruefung").asString()).isEqualTo(LocalDate.now().toString());
        get("/api/familie", erika);
        assertThat(jdbc.sql("select count(*) from vorgang where daten->'daten'->>'familienmitgliedId' = 'fx3' and daten->'daten'->>'anlass' = 'BESTANDSPRUEFUNG'").query(Long.class).single())
                .isEqualTo(1);
    }

    @Test
    @DisplayName("Sachbearbeitung bewilligt teilweise: ein Kind aktiv mit Karte, eines abgelehnt mit Begründung; Bescheid nennt Pflegeversicherung")
    void teilbewilligung() throws Exception {
        String erika = anmelden(ERIKA, ERIKA_PW);
        String beginn = LocalDate.now().withDayOfMonth(1).plusMonths(1).toString();
        Map<String, Object> basis = Map.of("beziehung", "KIND", "nachname", "Weber", "geschlecht", "M", "beginn", beginn, "wohnsitzDeutschland", "JA",
                "vorversicherung", "KEINE", "andererElternteil", Map.of("versicherung", "KEINE"));
        Map<String, Object> ben = new java.util.HashMap<>(basis);
        ben.putAll(Map.of("vorname", "Ben", "geburtsdatum", LocalDate.now().minusYears(10).toString()));
        Map<String, Object> ida = new java.util.HashMap<>(basis);
        ida.putAll(Map.of("vorname", "Ida", "geburtsdatum", LocalDate.now().minusYears(16).toString()));
        String urkunde = hochladen("Geburtsurkunden.pdf", "application/pdf", PDF, erika).text("id");
        Antwort a = post("/api/antraege", Map.of("typ", "FAMILIENVERSICHERUNG", "daten", Map.of("personen", List.of(ben, ida)),
                "anhaenge", List.of(Map.of("id", urkunde, "feld", "nachweisGeburt"))), erika);
        assertThat(a.status()).as(a.body().toString()).isEqualTo(201);
        String id = a.text("id");
        JsonNode personen = get("/api/vorgaenge/" + id, erika).body().path("daten").path("personen");
        String idaId = personen.get(1).path("familienmitgliedId").asString();

        String sabine = anmelden("sabine.mueller@vitaplus.de", "Sachbearbeitung1!");
        post("/api/sb/vorgaenge/" + id + "/uebernehmen", null, sabine);
        Antwort alle = post("/api/sb/vorgaenge/" + id + "/entscheidung", Map.of("entscheidung", "GENEHMIGT", "zusatz", Map.of("abgelehnt",
                List.of(Map.of("familienmitgliedId", idaId, "grund", "Eigene Versicherung durch Ausbildung")))), sabine);
        assertThat(alle.status()).as(alle.body().toString()).isEqualTo(201);
        assertThat(alle.text("status")).isEqualTo("TEILWEISE_GENEHMIGT");
        String familieText = get("/api/familie", erika).body().toString();
        assertThat(familieText).contains("\"vorname\":\"Ben\"", "AKTIV", "ABGELEHNT", "Eigene Versicherung durch Ausbildung");
        assertThat(get("/api/karten", erika).body().toString()).contains("Ben Weber", "\"lichtbildErforderlich\":false");
        assertThat(jdbc.sql("select count(*) from nachricht where daten::text like '%Pflegeversicherung%' and daten::text like '%Ida Weber: Eigene Versicherung%'")
                .query(Long.class).single()).isEqualTo(1);
    }

    @Test
    @DisplayName("Testfälle: relative Daten, Anfrage kurz vor 25, Verlängerung durch Dienst, Behinderung ohne Ende, Ablehnung mit Widerspruch, Rückfrage, offener Antrag")
    void testfaelle() throws Exception {
        String ayse = anmelden("ayse.yilmaz@example.de", "Ayse!Yilmaz26");
        java.util.Map<String, JsonNode> p = new java.util.HashMap<>();
        for (JsonNode f : get("/api/familie", ayse).body()) p.put(f.path("vorname").asString(), f);
        assertThat(p.get("Mert").path("nachweisAnfrage").path("vorgangId").asString()).isNotEmpty();
        LocalDate selin25 = LocalDate.parse(p.get("Selin").path("geburtsdatum").asString()).plusYears(25);
        assertThat(LocalDate.parse(p.get("Selin").path("endetAm").asString())).isAfter(selin25.plusDays(290));
        assertThat(p.get("Emre").path("endetAm").isNull()).isTrue();
        assertThat(p.get("Leon").path("status").asString()).isEqualTo("AKTIV");
        String sandra = anmelden("sandra.hoffmann@example.de", "Sandra#Hoff26");
        assertThat(get("/api/vorgaenge/vf901", sandra).body().path("status").asString()).isEqualTo("ABGELEHNT");
        assertThat(get("/api/vorgaenge/vf902", sandra).body().path("status").asString()).isEqualTo("IN_BEARBEITUNG");
        assertThat(get("/api/vorgaenge/vf903", sandra).body().path("status").asString()).isEqualTo("RUECKFRAGE");
        String erika = anmelden(ERIKA, ERIKA_PW);
        assertThat(person(erika, "f20").path("nachweisAnfrage").isObject()).isTrue();
        assertThat(jdbc.sql("select daten->>'einkommenMonat' from familienmitglied where id = 'f1'").query(String.class).single()).isEqualTo("598");
    }

    @Test
    @DisplayName("Fragebogen: Voraussetzungen entfallen (Beschäftigung) – nach Genehmigung Ende zum Monatsende und Karte gesperrt")
    void fragebogenEntfallen() throws Exception {
        kind("fx5", LocalDate.now().minusYears(20), false, null);
        String erika = anmelden(ERIKA, ERIKA_PW);
        Antwort a = post("/api/antraege", Map.of("typ", "FAMILIE_FRAGEBOGEN", "daten", Map.of("angehoeriger", "fx5", "status", "BESCHAEFTIGT", "einkommen", 2400)), erika);
        assertThat(a.status()).as(a.body().toString()).isEqualTo(201);
        String sabine = anmelden("sabine.mueller@vitaplus.de", "Sachbearbeitung1!");
        post("/api/sb/vorgaenge/" + a.text("id") + "/uebernehmen", null, sabine);
        Antwort e = post("/api/sb/vorgaenge/" + a.text("id") + "/entscheidung", Map.of("entscheidung", "GENEHMIGT"), sabine);
        assertThat(e.status()).as(e.body().toString()).isEqualTo(201);
        assertThat(jdbc.sql("select daten->>'status' from familienmitglied where id = 'fx5'").query(String.class).single()).isEqualTo("BEENDET");
        assertThat(jdbc.sql("select daten->>'sperrgrund' from gesundheitskarte where id = 'kfx5'").query(String.class).single()).isEqualTo("VERSICHERUNGSENDE");
    }
}
