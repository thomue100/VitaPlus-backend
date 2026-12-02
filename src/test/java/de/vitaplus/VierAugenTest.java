package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

class VierAugenTest extends TestBasis {

    private static final String SABINE = "sabine.mueller@vitaplus.de", SABINE_PW = "Sachbearbeitung1!";
    private static final String KAI = "kai.brandt@vitaplus.de", KAI_PW = "Teamleitung1!";

    @AfterEach
    void aufraeumen() throws Exception {
        if (sandbox != null) post("/api/demo/zuruecksetzen", null);
        sandbox = null;
    }

    @Test
    @DisplayName("Vier-Augen-Prinzip ab 500 €: Vorschlag, keine Selbstfreigabe, Freigabe durch zweite Person; Fristenampel")
    void vierAugen() throws Exception {
        sandbox = "vieraugen01";
        String anna = anmelden(ANNA, ANNA_PW);
        String hkp = hochladen("Heil-und-Kostenplan.pdf", "application/pdf", "%PDF-1.4\n%HKP\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII), anna).text("id");
        Antwort a = post("/api/antraege", Map.of("typ", "ZAHNERSATZ", "daten", Map.of("zahnarzt", "Zahnarztpraxis Dr. Lange", "regelversorgung", 2000,
                "bonusheftJahre", 0, "geplanterBeginn", LocalDate.now().plusDays(30).toString()), "anhaenge", java.util.List.of(Map.of("id", hkp))), anna);
        assertThat(a.status()).as(a.body().toString()).isEqualTo(201);
        String id = a.text("id");
        String sabine = anmelden(SABINE, SABINE_PW);
        post("/api/sb/vorgaenge/" + id + "/uebernehmen", null, sabine);
        Antwort e = post("/api/sb/vorgaenge/" + id + "/entscheidung", Map.of("entscheidung", "GENEHMIGT", "betrag", 1200), sabine);
        assertThat(e.status()).as(e.body().toString()).isEqualTo(201);
        assertThat(e.text("status")).isEqualTo("IN_BEARBEITUNG");
        assertThat(e.body().path("freigabeOffen").asBoolean()).isTrue();
        Antwort selbst = post("/api/sb/vorgaenge/" + id + "/vier-augen", Map.of("freigeben", true), sabine);
        assertThat(selbst.status()).isEqualTo(403);
        assertThat(selbst.text("code")).isEqualTo("EIGENE_ENTSCHEIDUNG");

        String kai = anmelden(KAI, KAI_PW);
        JsonNode freigaben = get("/api/sb/vorgaenge?status=FREIGABE", kai).body();
        assertThat(freigaben.toString()).contains(a.text("vorgangsnummer"));
        assertThat(get("/api/sb/vorgaenge?status=FREIGABE", sabine).body().toString()).doesNotContain(a.text("vorgangsnummer"));
        Antwort f = post("/api/sb/vorgaenge/" + id + "/vier-augen", Map.of("freigeben", true), kai);
        assertThat(f.status()).as(f.body().toString()).isEqualTo(201);
        assertThat(f.text("status")).isEqualTo("TEILWEISE_GENEHMIGT");
        assertThat(f.body().path("betragErstattet").asDouble()).isEqualTo(1200);
        assertThat(f.body().path("historie").toString()).contains("Freigegeben (Vier-Augen-Prinzip)");

        for (JsonNode v : get("/api/sb/vorgaenge?status=OFFEN&team=ALLE", kai).body()) {
            assertThat(v.path("ampel").asString()).isIn("GRUEN", "GELB", "ROT");
        }
    }

    @Test
    @DisplayName("Abwesenheit mit Vertretung: Vertretung sieht und übernimmt die Vorgänge der abwesenden Person")
    void vertretung() throws Exception {
        sandbox = "vieraugen02";
        String sabine = anmelden(SABINE, SABINE_PW);
        String kai = anmelden(KAI, KAI_PW);
        JsonNode offen = get("/api/sb/vorgaenge?status=OFFEN&team=ALLE", sabine).body();
        String id = null;
        for (JsonNode v : offen) if ("IN_BEARBEITUNG".equals(v.path("status").asString())) id = v.path("id").asString();
        assertThat(id).isNotNull();
        post("/api/sb/vorgaenge/" + id + "/uebernehmen", null, sabine);
        assertThat(put("/api/sb/abwesenheit", Map.of("von", LocalDate.now().toString(), "vertretungId", "s1"), sabine).status()).isEqualTo(400);
        Antwort ab = put("/api/sb/abwesenheit", Map.of("von", LocalDate.now().toString(), "bis", LocalDate.now().plusDays(5).toString(), "vertretungId", "s2"), sabine);
        assertThat(ab.status()).as(ab.body().toString()).isEqualTo(200);
        assertThat(get("/api/sb/abwesenheit", kai).body().path("vertretungFuer").toString()).contains("Sabine");
        assertThat(get("/api/sb/vorgaenge?meine=true&team=ALLE&status=OFFEN", kai).body().toString()).contains(id);
        assertThat(post("/api/sb/vorgaenge/" + id + "/uebernehmen", null, kai).status()).isEqualTo(201);
        assertThat(loeschen("/api/sb/abwesenheit", sabine).status()).isEqualTo(200);
    }
}
