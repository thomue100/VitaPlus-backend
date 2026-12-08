package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/**
 * Ergänzung zu {@link ApplicationModulesTest}: Spring Modulith sieht nur Java-Abhängigkeiten, kein SQL. Dieser Test sorgt dafür, dass
 * jede Tabelle nur von ihrem Besitzer-Modul per SQL angesprochen wird; andere Module gehen über dessen öffentliche Klassen.
 *
 * <p>Neue Tabelle (Flyway-Migration) → hier einen Besitzer eintragen. Ausnahme: {@code startdaten} lädt die Testdaten in alle Tabellen.
 * Grenze: SQL mit zusammengesetztem Tabellennamen ({@code "from " + tabelle}) erkennt der Test nicht; das gibt es nur für eigene Tabellen.
 */
class TabellenbesitzTest {

    static final Map<String, String> BESITZER = Map.ofEntries(
            Map.entry("benutzer", "benutzer"), Map.entry("stammdatensatz", "benutzer"),
            Map.entry("sitzung", "zugang"), Map.entry("systemzustand", "zugang"),
            Map.entry("demo_zeit", "gemeinsam"),
            Map.entry("passwort_reset_token", "anmeldung"), Map.entry("passkey", "anmeldung"), Map.entry("webauthn_challenge", "anmeldung"),
            Map.entry("testausweis", "ausweis"), Map.entry("ausweis_vorgang", "ausweis"),
            Map.entry("nachricht", "kommunikation"), Map.entry("benachrichtigung", "kommunikation"), Map.entry("protokolleintrag", "kommunikation"),
            Map.entry("ausgehende_nachricht", "kommunikation"),
            Map.entry("datei", "dateien"),
            Map.entry("vorgang", "vorgaenge"),
            Map.entry("familienmitglied", "familie"),
            Map.entry("gesundheitskarte", "versicherung"), Map.entry("pflegeakte", "versicherung"), Map.entry("dokument", "versicherung"),
            Map.entry("beitragsbuchung", "versicherung"), Map.entry("zuzahlung", "versicherung"), Map.entry("leistungsdatum", "versicherung"),
            Map.entry("arbeitgebermeldung", "versicherung"),
            Map.entry("krankengeldzahlung", "krankengeld"),
            Map.entry("einmalformular", "einmal"), Map.entry("einmal_zugang", "einmal"),
            Map.entry("kassenwahlmeldung", "kassenwahl"), Map.entry("zusatzbeitragsaenderung", "kassenwahl"),
            Map.entry("epa_akte", "konto"), Map.entry("vollmacht", "konto"), Map.entry("einwilligung", "konto"), Map.entry("aenderungshistorie", "konto"),
            Map.entry("bonusmassnahme", "gesundheit"), Map.entry("termin", "gesundheit"), Map.entry("kursbuchung", "gesundheit"),
            Map.entry("gesundheitsziel", "gesundheit"), Map.entry("challengeteilnahme", "gesundheit"),
            Map.entry("arztfavorit", "arztsuche"),
            Map.entry("faq", "betrieb"), Map.entry("glossar", "betrieb"), Map.entry("meldung", "betrieb"), Map.entry("feedback", "betrieb"),
            Map.entry("seitenaufruf", "betrieb"), Map.entry("fehlereintrag", "betrieb"),
            Map.entry("startdaten_bereich", "startdaten"));

    static final String AUSNAHME = "startdaten";

    static final Path QUELLEN = Path.of("src/main/java/de/vitaplus");
    static final Path MIGRATIONEN = Path.of("src/main/resources/db/migration");
    static final Pattern ZUGRIFF = Pattern.compile("(?i)\\b(?:from|join|into|update)\\s+([a-z_]+)\\b");

    @Test
    void jedeTabelleHatEinenBesitzer() throws IOException {
        TreeSet<String> ohne = new TreeSet<>();
        Pattern anlegen = Pattern.compile("(?i)create table (?:if not exists )?([a-z_]+)");
        try (Stream<Path> dateien = Files.list(MIGRATIONEN)) {
            for (Path p : dateien.toList()) {
                Matcher m = anlegen.matcher(Files.readString(p, StandardCharsets.UTF_8));
                while (m.find()) if (!BESITZER.containsKey(m.group(1).toLowerCase())) ohne.add(m.group(1) + " (" + p.getFileName() + ")");
            }
        }
        assertThat(ohne).as("Tabellen ohne Besitzer-Modul – bitte in BESITZER eintragen").isEmpty();
    }

    @Test
    void tabellenNurImBesitzerModul() throws IOException {
        List<String> verstoesse = new ArrayList<>();
        try (Stream<Path> dateien = Files.walk(QUELLEN)) {
            for (Path p : dateien.filter(x -> x.toString().endsWith(".java")).toList()) {
                Path relativ = QUELLEN.relativize(p);
                if (relativ.getNameCount() < 2) continue;
                String modul = relativ.getName(0).toString();
                if (AUSNAHME.equals(modul)) continue;
                List<String> zeilen = Files.readAllLines(p, StandardCharsets.UTF_8);
                for (int i = 0; i < zeilen.size(); i++) {
                    Matcher m = ZUGRIFF.matcher(zeilen.get(i));
                    while (m.find()) {
                        String besitzer = BESITZER.get(m.group(1).toLowerCase());
                        if (besitzer != null && !besitzer.equals(modul)) {
                            verstoesse.add(relativ + ":" + (i + 1) + " – Modul " + modul + " greift auf Tabelle " + m.group(1) + " von Modul " + besitzer + " zu");
                        }
                    }
                }
            }
        }
        assertThat(verstoesse).as("Fremde Tabellen bitte über die öffentlichen Klassen des Besitzer-Moduls ansprechen").isEmpty();
    }
}
