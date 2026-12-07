package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import de.vitaplus.krankengeld.internal.Krankengeldrechner;
import tools.jackson.databind.JsonNode;

class KrankengeldTest extends TestBasis {

    @AfterEach
    void aufraeumen() throws Exception {
        if (sandbox != null) post("/api/demo/zuruecksetzen", null);
        sandbox = null;
    }

    @Test
    @DisplayName("Berechnung: 70 % brutto, höchstens 90 % netto, Höchstbetrag, Abzüge aus 80 % des Regelentgelts")
    void berechnung() {
        Krankengeldrechner.Berechnung r = Krankengeldrechner.berechnen(4250, 2800, 1, 40);
        assertThat(r.regelentgeltTag()).isEqualTo(141.67);
        assertThat(r.bruttoTag()).isEqualTo(84.0);
        assertThat(r.begrenzung()).isEqualTo("90 % des Nettoentgelts");
        assertThat(r.rentenversicherungTag()).isEqualTo(10.54);
        assertThat(r.arbeitslosenversicherungTag()).isEqualTo(1.47);
        assertThat(r.pflegeversicherungTag()).isEqualTo(2.04);
        assertThat(r.auszahlungTag()).isEqualTo(69.95);
        Krankengeldrechner.Berechnung hoch = Krankengeldrechner.berechnen(8000, 6000, 0, 40);
        assertThat(hoch.bruttoTag()).isEqualTo(135.63);
        assertThat(hoch.begrenzung()).isEqualTo("70 % des Regelentgelts");
        assertThat(hoch.pflegeSatz()).isEqualTo(2.4);
    }

    private JsonNode krankengeld(String token) throws Exception {
        return get("/api/krankengeld", token).body();
    }

    @Test
    @DisplayName("eAU von der Praxis, Folgebescheinigung, ab der 7. Woche Krankengeld mit Entgeltbescheinigung, Zahlungen mit Avis, Ende bei Arbeitsfähigkeit")
    void eauBisKrankengeld() throws Exception {
        sandbox = "krankengeldtest01";
        String anna = anmelden(ANNA, ANNA_PW);
        LocalDate start = LocalDate.parse(get("/api/demo/status", anna).body().path("heute").asString());
        int vorher = krankengeld(anna).path("zahlungen").size();

        Antwort erst = post("/api/demo/eau", Map.of("art", "ERST", "tage", 28), anna);
        assertThat(erst.status()).as(erst.body().toString()).isEqualTo(201);
        assertThat(erst.body().path("status").asString()).isEqualTo("GENEHMIGT");
        assertThat(erst.body().path("daten").path("quelle").asString()).isEqualTo("EAU");
        assertThat(get("/api/nachrichten", anna).body().toString()).contains("Arbeitsunfähigkeitsbescheinigung eingegangen");
        // Folgebescheinigung erst gegen Ende der laufenden
        assertThat(post("/api/demo/eau", Map.of("art", "FOLGE", "tage", 28), anna).status()).isEqualTo(409);

        post("/api/demo/zeit", Map.of("tage", 26), anna);
        Antwort folge = post("/api/demo/eau", Map.of("art", "FOLGE", "tage", 28), anna);
        assertThat(folge.status()).as(folge.body().toString()).isEqualTo(201);
        assertThat(folge.body().path("daten").path("kettenTage").asInt()).isEqualTo(56);
        JsonNode fall = krankengeld(anna).path("faelle").get(0);
        assertThat(fall.path("status").asString()).isEqualTo("RUECKFRAGE");
        assertThat(fall.path("beginn").asString()).isEqualTo(start.plusDays(42).toString());

        Antwort eb = post("/api/demo/entgeltbescheinigung", null, anna);
        assertThat(eb.status()).as(eb.body().toString()).isEqualTo(201);
        JsonNode k = krankengeld(anna);
        assertThat(k.path("faelle").get(0).path("status").asString()).isEqualTo("GENEHMIGT");
        double tag = k.path("faelle").get(0).path("berechnung").path("auszahlungTag").asDouble();
        assertThat(tag).isGreaterThan(0);
        assertThat(k.path("zahlungen").size()).isEqualTo(vorher);
        assertThat(get("/api/nachrichten", anna).body().toString()).contains("Bescheid über Ihr Krankengeld");

        // Erste 14 Tage Krankengeld (Tag 43 bis 56) nachträglich gezahlt
        post("/api/demo/zeit", Map.of("tage", 30), anna);
        k = krankengeld(anna);
        assertThat(k.path("zahlungen").size()).isEqualTo(vorher + 1);
        JsonNode z = k.path("zahlungen").get(0);
        assertThat(z.path("zeitraumVon").asString()).isEqualTo(start.plusDays(42).toString());
        assertThat(z.path("tage").asInt()).isEqualTo(14);
        assertThat(z.path("netto").asDouble()).isBetween(14 * tag - 0.1, 14 * tag + 0.1);
        assertThat(get("/api/nachrichten", anna).body().toString()).contains("Zahlungsavis Krankengeld");
        assertThat(k.path("faelle").get(0).path("status").asString()).isEqualTo("GENEHMIGT");

        // Keine Folgebescheinigung: arbeitsfähig, Fall beendet
        post("/api/demo/zeit", Map.of("tage", 5), anna);
        k = krankengeld(anna);
        assertThat(k.path("faelle").get(0).path("status").asString()).isEqualTo("AUSGEZAHLT");
        assertThat(k.path("zahlungen").size()).isEqualTo(vorher + 1);
        assertThat(get("/api/nachrichten", anna).body().toString()).contains("Ende Ihres Krankengeldes");
    }

    @Test
    @DisplayName("Selbst eingereichte Krankmeldung (Privatarzt) mit Grund; ohne offenen Fall keine Entgeltbescheinigung")
    void ohneEau() throws Exception {
        sandbox = "krankengeldtest02";
        String anna = anmelden(ANNA, ANNA_PW);
        LocalDate heute = LocalDate.parse(get("/api/demo/status", anna).body().path("heute").asString());
        Antwort a = post("/api/arbeitsunfaehigkeit", Map.of("von", heute.toString(), "bis", heute.plusDays(3).toString(), "arzt", "Privatpraxis Dr. Klar",
                "erstbescheinigung", true, "grundOhneEau", "PRIVATARZT"), anna);
        assertThat(a.status()).as(a.body().toString()).isEqualTo(201);
        assertThat(a.body().path("daten").path("quelle").asString()).isEqualTo("SELBST");
        assertThat(a.body().path("daten").path("grundOhneEau").asString()).isEqualTo("PRIVATARZT");
        assertThat(post("/api/arbeitsunfaehigkeit", Map.of("von", heute.plusDays(10).toString(), "bis", heute.plusDays(11).toString(), "arzt", "X",
                "erstbescheinigung", true, "grundOhneEau", "UNSINN"), anna).status()).isEqualTo(400);
        assertThat(post("/api/demo/entgeltbescheinigung", null, anna).status()).isEqualTo(409);
    }

    @Test
    @DisplayName("Entgeltbescheinigung selbst eingereicht: Sachbearbeitung erfasst Brutto und Netto und bewilligt")
    void entgeltbescheinigungDurchSachbearbeitung() throws Exception {
        sandbox = "krankengeldtest03";
        String anna = anmelden(ANNA, ANNA_PW);
        post("/api/demo/eau", Map.of("art", "ERST", "tage", 28), anna);
        post("/api/demo/zeit", Map.of("tage", 26), anna);
        post("/api/demo/eau", Map.of("art", "FOLGE", "tage", 28), anna);
        String fall = krankengeld(anna).path("faelle").get(0).path("id").asString();
        Antwort n = post("/api/vorgaenge/" + fall + "/nachreichen", Map.of("text", "Die Entgeltbescheinigung meines Arbeitgebers liegt bei."), anna);
        assertThat(n.status()).as(n.body().toString()).isEqualTo(201);

        String sabine = anmelden("sabine.mueller@vitaplus.de", "Sachbearbeitung1!");
        post("/api/sb/vorgaenge/" + fall + "/uebernehmen", null, sabine);
        assertThat(post("/api/sb/vorgaenge/" + fall + "/entscheidung", Map.of("entscheidung", "GENEHMIGT", "zusatz", Map.of("brutto", 4250)), sabine).status())
                .isEqualTo(400);
        Antwort e = post("/api/sb/vorgaenge/" + fall + "/entscheidung", Map.of("entscheidung", "GENEHMIGT", "zusatz", Map.of("brutto", 4250, "netto", 2800)), sabine);
        assertThat(e.status()).as(e.body().toString()).isEqualTo(201);
        JsonNode f = krankengeld(anna).path("faelle").get(0);
        assertThat(f.path("status").asString()).isEqualTo("GENEHMIGT");
        assertThat(f.path("berechnung").path("auszahlungTag").asDouble()).isEqualTo(69.95);
        assertThat(get("/api/nachrichten", anna).body().toString()).contains("erhalten Sie Krankengeld");
    }
}
