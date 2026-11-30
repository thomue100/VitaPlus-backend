package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

class GesundheitTest extends TestBasis {

    private static final byte[] PDF = "%PDF-1.4\n%Nachweis\n".getBytes(StandardCharsets.US_ASCII);

    @Test
    @DisplayName("Bonus: Maßnahmen erfassen, Nachweispflicht, Doppelerfassung, Löschen; Vorsorge-Übersicht")
    void bonus() throws Exception {
        String anna = anmelden(ANNA, ANNA_PW);
        JsonNode u = get("/api/bonus", anna).body();
        assertThat(u.path("katalog").size()).isEqualTo(12);
        assertThat(u.path("regeln").path("mindestpunkteAuszahlung").asInt()).isEqualTo(500);

        String heute = LocalDate.now().toString();
        assertThat(post("/api/bonus", Map.of("code", "ZAHN", "datum", heute), anna).text("feld")).isEqualTo("nachweis");
        String datei = hochladen("Bonusheft.pdf", "application/pdf", PDF, anna).text("id");
        Antwort zahn = post("/api/bonus", Map.of("code", "ZAHN", "datum", heute, "nachweis", Map.of("id", datei)), anna);
        assertThat(zahn.text("status")).isEqualTo("ERFASST");
        assertThat(post("/api/bonus", Map.of("code", "ZAHN", "datum", heute, "nachweis", Map.of("id", datei)), anna).status()).isIn(409, 422);
        assertThat(loeschen("/api/bonus/" + zahn.text("id"), anna).status()).isEqualTo(200);
        assertThat(post("/api/bonus", Map.of("code", "GIBTSNICHT", "datum", heute), anna).text("feld")).isEqualTo("code");
        assertThat(post("/api/bonus/teilnahme", Map.of("teilnehmen", true, "einwilligung", true), anna).status()).isEqualTo(409);
        assertThat(get("/api/vorsorge", anna).body().size()).isPositive();
    }

    @Test
    @DisplayName("Termine: buchbare Tage, freie Zeiten, Buchung mit Bestätigung, Stornierung")
    void termine() throws Exception {
        String anna = anmelden(ANNA, ANNA_PW);
        JsonNode tage = get("/api/termine/tage", anna).body();
        assertThat(get("/api/termine/slots?datum=" + LocalDate.now() + "&kanal=TELEFON", anna).text("feld")).isEqualTo("datum");
        // Manche Tage sind komplett belegt (wie in der Simulation) – den ersten Tag mit freien Zeiten nehmen
        String tag = null, frei = null;
        for (int i = 2; i < tage.size() && frei == null; i++) {
            tag = tage.get(i).asString();
            if (get("/api/termine", anna).body().toString().contains(tag)) continue;
            for (JsonNode s : get("/api/termine/slots?datum=" + tag + "&kanal=VIDEO", anna).body()) if (s.path("frei").asBoolean()) frei = s.path("uhrzeit").asString();
        }
        assertThat(frei).isNotNull();
        Antwort t = post("/api/termine", Map.of("thema", "Zahnersatz", "kanal", "VIDEO", "datum", tag, "uhrzeit", frei), anna);
        assertThat(t.status()).isEqualTo(201);
        assertThat(get("/api/nachrichten", anna).body().toString()).contains("Terminbestätigung");
        assertThat(post("/api/termine", Map.of("thema", "Zahnersatz", "kanal", "VIDEO", "datum", tag, "uhrzeit", frei), anna).status()).isEqualTo(409);
        assertThat(post("/api/termine/" + t.text("id") + "/stornieren", null, anna).text("status")).isEqualTo("STORNIERT");
    }

    @Test
    @DisplayName("Kurse öffentlich suchen, buchen und stornieren; Ziele und Challenges")
    void kurseUndZiele() throws Exception {
        assertThat(get("/api/kurse", null).body().size()).isEqualTo(12);
        String anna = anmelden(ANNA, ANNA_PW);
        JsonNode nachher = post("/api/kurse/K01/buchen", null, anna).body();
        JsonNode k01 = null;
        for (JsonNode k : nachher) if (k.path("id").asString().equals("K01")) k01 = k;
        assertThat(k01.path("gebucht").asBoolean()).isTrue();
        assertThat(k01.path("belegt").asInt()).isEqualTo(10);
        assertThat(post("/api/kurse/K01/buchen", null, anna).status()).isEqualTo(409);
        assertThat(post("/api/kurse/K01/stornieren", null, anna).status()).isEqualTo(201);

        JsonNode z = post("/api/ziele", Map.of("titel", "10.000 Schritte", "zielwert", 30, "einheit", "Tage", "bis", LocalDate.now().plusMonths(1).toString()), anna).body();
        assertThat(z.path("ziele").size()).isEqualTo(2);
        String id = z.path("ziele").get(1).path("id").asString();
        assertThat(put("/api/ziele/" + id, Map.of("aktuell", 30), anna).body().path("ziele").get(1).path("erreicht").asBoolean()).isTrue();
        JsonNode c = post("/api/challenges/C2", null, anna).body();
        assertThat(c.path("challenges").get(1).path("teilnahme").path("fortschritt").asInt()).isZero();
        assertThat(put("/api/challenges/C2", Map.of("fortschritt", 999999), anna).body().path("challenges").get(1).path("teilnahme").path("fortschritt").asInt())
                .isEqualTo(300000);
        assertThat(loeschen("/api/challenges/C2", anna).body().path("challenges").get(1).path("teilnahme").isNull()).isTrue();
    }

    @Test
    @DisplayName("Arztsuche mit Filtern und Favoriten")
    void aerzte() throws Exception {
        JsonNode alle = get("/api/aerzte", null).body();
        assertThat(alle.path("treffer").asInt()).isEqualTo(48);
        assertThat(alle.path("ergebnisse").size()).isEqualTo(10);
        assertThat(get("/api/aerzte?name=hoffmann", null).body().path("ergebnisse").get(0).path("nachname").asString()).isEqualTo("Hoffmann");
        String anna = anmelden(ANNA, ANNA_PW);
        assertThat(get("/api/aerzte/favoriten", anna).body().size()).isEqualTo(2);
        post("/api/aerzte/A1000/favorit", null, anna);
        assertThat(get("/api/aerzte/favoriten", anna).body().size()).isEqualTo(3);
        assertThat(loeschen("/api/aerzte/A1000/favorit", anna).status()).isEqualTo(200);
        assertThat(post("/api/aerzte/X999/favorit", null, anna).status()).isEqualTo(404);
    }
}
