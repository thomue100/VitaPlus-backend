package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

class BetriebTest extends TestBasis {

    private String admin() throws Exception {
        return anmelden("admin@vitaplus.de", "Administration1!");
    }

    @Test
    @DisplayName("Öffentliche Inhalte: FAQ, Meldungen, Glossar, Leistungen A–Z, Suche, Leistungsfinder, Kontakt")
    void inhalte() throws Exception {
        JsonNode faq = get("/api/inhalte/faq", null).body();
        assertThat(faq.size()).isPositive();
        assertThat(post("/api/inhalte/faq/" + faq.get(0).path("id").asString() + "/bewertung", Map.of("hilfreich", true)).status()).isEqualTo(201);
        assertThat(get("/api/inhalte/meldungen", null).body().has("wartungsmodus")).isTrue();
        JsonNode glossar = get("/api/inhalte/glossar", null).body();
        assertThat(glossar.get(0).path("begriff").asString().compareToIgnoreCase(glossar.get(1).path("begriff").asString())).isNegative();

        assertThat(get("/api/inhalte/leistungen", null).body().get(0).path("meinAnspruch").isNull()).isTrue();
        String anna = anmelden(ANNA, ANNA_PW);
        assertThat(get("/api/inhalte/leistungen", anna).body().get(0).path("meinAnspruch").asString()).isEqualTo("80 %, max. 80 € pro Jahr");

        assertThat(get("/api/suche?q=k", null).text("feld")).isEqualTo("q");
        JsonNode treffer = get("/api/suche?q=karte", anna).body().path("treffer");
        assertThat(treffer.get(0).path("art").asString()).isEqualTo("FUNKTION");
        assertThat(get("/api/suche?q=VP-2026-001031", anna).body().path("treffer").toString()).contains("VORGANG");

        JsonNode finder = post("/api/leistungsfinder", Map.of("lebenslage", "KRANK", "alter", 40)).body();
        assertThat(finder.path("leistungen").size()).isPositive();
        assertThat(finder.path("antraege").size()).isPositive();
        JsonNode kontakt = get("/api/kontakt", anna).body();
        assertThat(kontakt.path("ansprechpartner").path("name").asString()).isEqualTo("Sabine Müller");
        assertThat(get("/api/kontakt", null).body().path("ansprechpartner").isNull()).isTrue();
        // Zentrale Kontaktdaten: dieselben Werte wie KONTAKT im Frontend (Footer, Impressum)
        assertThat(kontakt.path("telefon").path("nummer").asString()).isEqualTo("0800 123 456 0");
        assertThat(kontakt.path("telefon").path("zeiten").asString()).isEqualTo("Mo–Fr 8–20 Uhr, Sa 9–14 Uhr");
        assertThat(kontakt.path("chat").path("zeiten").asString()).isEqualTo("Mo–Fr 8–20 Uhr");
        assertThat(kontakt.path("notfall").path("nummer").asString()).isEqualTo("0800 123 456 9");
        assertThat(kontakt.path("ausland").asString()).isEqualTo("+49 30 99887 0");
        assertThat(kontakt.path("aufsicht").toString()).contains("ombudsstelle@vitaplus.de");
    }

    @Test
    @DisplayName("Chat: Einwilligung, geführter Dialog, Anschlussfrage, Smalltalk, Krisenhinweis")
    void chat() throws Exception {
        assertThat(get("/api/chat/begruessung", null).body().path("vorschlaege").size()).isEqualTo(5);
        String anna = anmelden(ANNA, ANNA_PW);
        assertThat(post("/api/chat", Map.of("text", "Hallo"), anna).text("code")).isEqualTo("EINWILLIGUNG_FEHLT");

        JsonNode a1 = post("/api/chat", Map.of("text", "Ich habe meine Karte verloren", "einwilligung", true), anna).body();
        assertThat(a1.path("kontext").path("thema").asString()).isEqualTo("KARTE");
        assertThat(a1.path("vorschlaege").get(0).asString()).isEqualTo("Meine eigene");
        JsonNode a2 = post("/api/chat", Map.of("text", "meine", "kontext", a1.path("kontext")), anna).body();
        assertThat(a2.path("text").asString()).contains("Sperren Sie Ihre Karte");
        assertThat(a2.path("links").get(0).path("ziel").asString()).isEqualTo("/gesundheitskarte");
        JsonNode a3 = post("/api/chat", Map.of("text", "wie geht das?", "kontext", a2.path("kontext")), anna).body();
        assertThat(a3.path("text").asString()).startsWith("Unter „Gesundheitskarte“");

        JsonNode status = post("/api/chat", Map.of("text", "Wo steht mein Antrag?"), anna).body();
        assertThat(status.path("text").asString()).contains("offene");
        JsonNode erstattung = post("/api/chat", Map.of("text", "Zahnreinigung erstatten"), anna).body();
        assertThat(erstattung.path("text").asString()).contains("Tarif Komfort erstatten wir 80 %");
        assertThat(erstattung.path("kontext").path("merke").path("leistung").asString()).isEqualTo("PZR");

        assertThat(post("/api/chat", Map.of("text", "Danke!")).text("text")).startsWith("Gern geschehen!");
        assertThat(post("/api/chat", Map.of("text", "Ich habe Fieber")).text("text")).contains("116 117");
        assertThat(post("/api/chat", Map.of("text", "Ich bin so traurig")).text("text")).isEqualTo("Das tut mir leid. Was macht Sie traurig?");
        assertThat(post("/api/chat", Map.of("text", "")).status()).isEqualTo(400);

        // Jeder Vorschlagsknopf des Assistenten führt zu einer passenden Antwort
        assertThat(post("/api/chat", Map.of("text", "Neues Foto")).text("text")).startsWith("Ein neues Foto laden Sie");
        assertThat(post("/api/chat", Map.of("text", "Reiseschutzimpfung erstatten")).text("text")).startsWith("Reiseschutzimpfung:");
        assertThat(post("/api/chat", Map.of("text", "Auslandskrankenschein (EHIC)")).text("text")).contains("Rückseite Ihrer Gesundheitskarte");
    }

    @Test
    @DisplayName("Feedback, Fehlermeldung, Nutzungsanalyse nur mit Einwilligung")
    void rueckmeldungen() throws Exception {
        assertThat(post("/api/feedback", Map.of("bewertung", 6)).text("feld")).isEqualTo("bewertung");
        assertThat(post("/api/feedback", Map.of("bewertung", 3, "art", "BARRIERE", "text", "kurz")).text("feld")).isEqualTo("text");
        assertThat(post("/api/feedback", Map.of("bewertung", 5, "text", "Sehr übersichtlich")).status()).isEqualTo(201);
        assertThat(post("/api/fehler", Map.of("meldung", "TypeError: x is undefined", "seite", "/start")).status()).isEqualTo(201);
        String anna = anmelden(ANNA, ANNA_PW);
        post("/api/analyse", Map.of("seite", "/vorgaenge/v1abcdefg"), anna);
        assertThat(jdbc.sql("select count(*) from seitenaufruf").query(Long.class).single()).isZero();
        put("/api/konto/datenschutz", Map.of("nutzungsanalyse", true), anna);
        post("/api/analyse", Map.of("seite", "/vorgaenge/v1abcdefg"), anmelden(ANNA, ANNA_PW));
        assertThat(jdbc.sql("select seite from seitenaufruf").query(String.class).single()).isEqualTo("/vorgaenge/:id");
    }

    @Test
    @DisplayName("Administration: Mitarbeitende, Protokoll, Monitoring, Fehler, Kennzahlen, Feedback, Inhalte, Wartungsmodus, Löschlauf")
    void administration() throws Exception {
        String admin = admin();
        assertThat(get("/api/admin/mitarbeitende", anmelden(ANNA, ANNA_PW)).status()).isEqualTo(403);
        assertThat(get("/api/admin/mitarbeitende", admin).body().size()).isEqualTo(5);
        assertThat(post("/api/admin/mitarbeitende", Map.of("vorname", "Tina", "nachname", "Test", "email", "tina@example.de", "rolle", "SACHBEARBEITER",
                "team", "Leistungen"), admin).text("feld")).isEqualTo("email");
        Antwort neu = post("/api/admin/mitarbeitende", Map.of("vorname", "Tina", "nachname", "Test", "email", "tina.test@vitaplus.de", "rolle", "SACHBEARBEITER",
                "team", "Leistungen", "freigabeLimit", 2000), admin);
        assertThat(neu.status()).isEqualTo(201);
        assertThat(neu.text("startpasswort")).startsWith("Start-");
        assertThat(neu.body().has("zweiFaktorCode")).isFalse();
        // Erste Anmeldung nur mit Passwort – bis zur Einrichtung der Authenticator-App ist nur die Einrichtung erreichbar
        String tina = anmelden("tina.test@vitaplus.de", neu.text("startpasswort"));
        Antwort gesperrt = get("/api/sb/vorgaenge", tina);
        assertThat(gesperrt.status()).isEqualTo(403);
        assertThat(gesperrt.text("code")).isEqualTo("ZWEI_FAKTOR_EINRICHTEN");
        assertThat(get("/api/auth/ich", tina).status()).isEqualTo(200);
        String schluessel = post("/api/profil/zwei-faktor/einrichten", Map.of("passwort", neu.text("startpasswort")), tina).text("schluessel");
        byte[] roh = ZweiFaktorTest.base32(schluessel);
        assertThat(post("/api/profil/zwei-faktor/bestaetigen", Map.of("code", code(neu.text("id"), roh)), tina).status()).isEqualTo(201);
        assertThat(get("/api/sb/vorgaenge", tina).status()).isEqualTo(200);
        assertThat(put("/api/admin/mitarbeitende/" + neu.text("id"), Map.of("gesperrt", true), admin).body().path("gesperrt").asBoolean()).isTrue();
        assertThat(put("/api/admin/mitarbeitende/a1", Map.of("rolle", "SACHBEARBEITER"), admin).status()).isEqualTo(409);

        assertThat(get("/api/admin/protokoll?ereignis=MITARBEITER_ANGELEGT", admin).body().get(0).path("akteur").asString()).isEqualTo("admin@vitaplus.de");
        get("/api/inhalte/faq", null);
        assertThat(get("/api/admin/monitoring", admin).body().path("anfragen").asInt()).isPositive();
        post("/api/fehler", Map.of("meldung", "Testfehler"));
        assertThat(get("/api/admin/fehler", admin).body().get(0).path("quelle").asString()).isEqualTo("FRONTEND");
        assertThat(get("/api/admin/kennzahlen", admin).body().path("nachTyp").size()).isPositive();
        assertThat(get("/api/admin/feedback", admin).body().path("anzahl").asInt()).isPositive();

        Antwort faq = post("/api/admin/faq", Map.of("frage", "Neue Frage?", "antwort", "Eine ausreichend lange Antwort auf die Frage.", "kategorie", "Allgemein"), admin);
        assertThat(faq.body().path("sichtbar").asBoolean()).isTrue();
        assertThat(loeschen("/api/admin/faq/" + faq.text("id"), admin).status()).isEqualTo(200);
        Map<String, Object> meldung = new HashMap<>(Map.of("titel", "Hinweis", "text", "Text der Meldung", "typ", "INFO", "aktivVon", "2026-01-01", "aktivBis", "2025-01-01"));
        assertThat(post("/api/admin/meldungen", meldung, admin).text("feld")).isEqualTo("aktivBis");

        String anna = anmelden(ANNA, ANNA_PW);
        assertThat(put("/api/admin/system", Map.of("wartungsmodus", true), admin).text("feld")).isEqualTo("wartungstext");
        assertThat(put("/api/admin/system", Map.of("wartungsmodus", true, "wartungstext", "Wir aktualisieren das System."), admin).body().path("wartungsmodus").asBoolean())
                .isTrue();
        assertThat(get("/api/profil", anna).status()).isEqualTo(401);
        put("/api/admin/system", Map.of("wartungsmodus", false), admin);
        assertThat(post("/api/admin/loeschlauf", null, admin).body().has("nachrichten")).isTrue();
    }
}
