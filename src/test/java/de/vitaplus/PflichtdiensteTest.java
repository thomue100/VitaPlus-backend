package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import de.vitaplus.erstattung.Belegleser;
import tools.jackson.databind.JsonNode;

class PflichtdiensteTest extends TestBasis {

    @AfterEach
    void aufraeumen() throws Exception {
        if (sandbox != null) post("/api/demo/zuruecksetzen", null);
        sandbox = null;
    }

    @Test
    @DisplayName("Datenauskunft nach Art. 15: Antrag, Bereitstellung nach Bearbeitung als JSON und PDF im Postfach")
    void datenauskunft() throws Exception {
        sandbox = "pflichtdienste01";
        String anna = anmelden(ANNA, ANNA_PW);
        Antwort a = post("/api/antraege", Map.of("typ", "DATENSCHUTZANFRAGE", "daten", Map.of("recht", "AUSKUNFT")), anna);
        assertThat(a.status()).as(a.body().toString()).isEqualTo(201);
        assertThat(a.text("status")).isNotEqualTo("GENEHMIGT");
        assertThat(get("/api/datenschutz/export", anna).status()).isEqualTo(403);
        for (int i = 0; i < 3 && !"GENEHMIGT".equals(get("/api/vorgaenge/" + a.text("id"), anna).text("status")); i++) post("/api/demo/zeitraffer", null, anna);
        assertThat(get("/api/vorgaenge/" + a.text("id"), anna).text("status")).isEqualTo("GENEHMIGT");
        JsonNode nachricht = null;
        for (JsonNode n : get("/api/nachrichten", anna).body()) if (n.path("betreff").asString().contains("Datenauskunft nach Art. 15")) nachricht = n;
        assertThat(nachricht).isNotNull();
        JsonNode voll = get("/api/nachrichten/" + nachricht.path("id").asString(), anna).body();
        assertThat(voll.path("anhaenge").size()).isEqualTo(2);
        for (JsonNode d : voll.path("anhaenge")) {
            byte[] inhalt = get("/api/dateien/" + d.path("id").asString() + "/inhalt", anna).roh().body();
            if (d.path("name").asString().endsWith(".json")) assertThat(new String(inhalt, StandardCharsets.UTF_8)).startsWith("{").contains("\"stammdaten\"");
            else assertThat(Belegleser.pdfText(inhalt)).contains("Auskunft nach Art. 15 DSGVO für Anna Schmidt");
        }
        assertThat(get("/api/datenschutz/export", anna).status()).isEqualTo(200);
    }

    @Test
    @DisplayName("ePA-Vertretung: Bevollmächtigte mit Umfang ePA ändern Widersprüche und Zugriffe; ohne Umfang nicht")
    void epaVertretung() throws Exception {
        sandbox = "pflichtdienste02";
        String claudia = anmelden("claudia.wagner@example.de", "Claudia#Wag67");
        String id = get("/api/vollmachten", claudia).body().path("erhalten").get(0).path("id").asString();
        JsonNode ansicht = get("/api/vollmachten/" + id + "/ansicht", claudia).body();
        assertThat(ansicht.path("epa").path("status").asString()).isEqualTo("AKTIV");
        boolean vorher = ansicht.path("epa").path("widerspruchForschung").asBoolean();
        Antwort w = post("/api/vollmachten/" + id + "/epa", Map.of("aktion", "WIDERSPRUCH_FORSCHUNG"), claudia);
        assertThat(w.status()).as(w.body().toString()).isEqualTo(201);
        assertThat(w.body().path("widerspruchForschung").asBoolean()).isNotEqualTo(vorher);
        assertThat(w.body().path("zugriffe").get(0).path("einrichtung").asString()).contains("Vertretung");
        assertThat(post("/api/vollmachten/" + id + "/epa", Map.of("aktion", "APP_KOPPELN"), claudia).status()).isEqualTo(400);

        String paul = anmelden("paul.weber@example.de", "Paul#Weber90");
        String pid = get("/api/vollmachten", paul).body().path("erhalten").get(0).path("id").asString();
        assertThat(post("/api/vollmachten/" + pid + "/epa", Map.of("aktion", "WIDERSPRUCH_FORSCHUNG"), paul).status()).isEqualTo(403);
    }
}
