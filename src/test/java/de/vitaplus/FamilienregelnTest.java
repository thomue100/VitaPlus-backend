package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import de.vitaplus.familie.Familienregeln;
import de.vitaplus.familie.Familienregeln.Einstufung;
import de.vitaplus.familie.Familienregeln.Ergebnis;
import de.vitaplus.familie.Familienregeln.Kontext;
import de.vitaplus.regelwerk.Grenzwerte;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class FamilienregelnTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final LocalDate HEUTE = LocalDate.of(2026, 12, 1);
    private static final Kontext K = new Kontext(HEUTE, 3200, false, false);

    /** Person mit Grundangaben; {@code mehr} überschreibt bzw. ergänzt Felder (Punkte trennen verschachtelte Felder). */
    private static ObjectNode person(String beziehung, String geburtsdatum, Map<String, Object> mehr) {
        ObjectNode p = JSON.createObjectNode().put("beziehung", beziehung).put("vorname", "Test").put("nachname", "Person")
                .put("geburtsdatum", geburtsdatum).put("wohnsitzDeutschland", true).put("vorversicherung", "KEINE").put("beginn", "2027-01-01");
        mehr.forEach((pfad, wert) -> {
            ObjectNode ziel = p;
            String[] teile = pfad.split("\\.");
            for (int i = 0; i < teile.length - 1; i++) ziel = ziel.has(teile[i]) ? (ObjectNode) ziel.get(teile[i]) : ziel.putObject(teile[i]);
            ziel.set(teile[teile.length - 1], JSON.valueToTree(wert));
        });
        return p;
    }

    private static Ergebnis pruefen(JsonNode p) {
        return Familienregeln.pruefen(p, K);
    }

    private static Ergebnis pruefen(JsonNode p, Kontext k) {
        return Familienregeln.pruefen(p, k);
    }

    @Test
    @DisplayName("Grenzwerte gelten nach dem Jahr des Stichtags; 2027 ist vorläufig, danach wird fortgeschrieben")
    void grenzwerte() {
        assertThat(Grenzwerte.fuer(LocalDate.of(2025, 12, 31)).gesamteinkommen()).isEqualTo(535);
        assertThat(Grenzwerte.fuer(LocalDate.of(2026, 1, 1)).minijob()).isEqualTo(603);
        assertThat(Grenzwerte.fuer(LocalDate.of(2026, 6, 1)).jahresarbeitsentgeltgrenzeMonat()).isEqualTo(6450);
        assertThat(Grenzwerte.fuer(LocalDate.of(2027, 3, 1)).jahresarbeitsentgeltgrenzeMonat()).isEqualTo(7012.5);
        assertThat(Grenzwerte.fuer(LocalDate.of(2027, 3, 1)).endgueltig()).isFalse();
        assertThat(Grenzwerte.fuer(LocalDate.of(2029, 3, 1)).jahr()).isEqualTo(2027);
        assertThat(Grenzwerte.fortgeschrieben(LocalDate.of(2028, 1, 1))).isTrue();
    }

    @Test
    @DisplayName("Einkommen: Summe aller Arten, Grenze des Beginnjahres, Minijob-Grenze nur bei reinem Minijob")
    void einkommen() {
        // 2026: 565 € – Beginn im Dezember 2026
        assertThat(pruefen(person("EHEPARTNER", "1990-05-05", Map.of("beginn", "2026-12-01", "einkommen.arbeitsentgelt", 565))).einstufung()).isEqualTo(Einstufung.MOEGLICH);
        assertThat(pruefen(person("EHEPARTNER", "1990-05-05", Map.of("beginn", "2026-12-01", "einkommen.arbeitsentgelt", 566))).einstufung()).isEqualTo(Einstufung.NICHT_MOEGLICH);
        // 2027: 590 € – derselbe Betrag ist dann zulässig
        assertThat(pruefen(person("EHEPARTNER", "1990-05-05", Map.of("einkommen.arbeitsentgelt", 580))).einstufung()).isEqualTo(Einstufung.MOEGLICH);
        // Minijob knapp unter und knapp über der Grenze (2027: 633 €)
        assertThat(pruefen(person("EHEPARTNER", "1990-05-05", Map.of("einkommen.minijob", 630))).einstufung()).isEqualTo(Einstufung.MOEGLICH);
        Ergebnis drueber = pruefen(person("EHEPARTNER", "1990-05-05", Map.of("einkommen.minijob", 640)));
        assertThat(drueber.einstufung()).isEqualTo(Einstufung.NICHT_MOEGLICH);
        assertThat(drueber.gruende().getFirst().feld()).isEqualTo("einkommen.minijob");
        // Minijob plus Mieteinnahmen: Minijob-Grenze für das gesamte Einkommen
        Ergebnis gemischt = pruefen(person("EHEPARTNER", "1990-05-05", Map.of("einkommen.minijob", 500, "einkommen.vermietungJahr", 1200)));
        assertThat(gemischt.gesamteinkommen()).isEqualTo(600);
        assertThat(gemischt.einstufung()).isEqualTo(Einstufung.MOEGLICH);
        assertThat(pruefen(person("EHEPARTNER", "1990-05-05", Map.of("einkommen.minijob", 500, "einkommen.vermietungJahr", 1800))).einstufung())
                .isEqualTo(Einstufung.NICHT_MOEGLICH);
        // ohne Minijob: 600 € Miete liegen über 590 €
        assertThat(pruefen(person("EHEPARTNER", "1990-05-05", Map.of("einkommen.vermietungJahr", 7200))).einstufung()).isEqualTo(Einstufung.NICHT_MOEGLICH);
        // Kapitalerträge erst über dem Sparer-Pauschbetrag, Einmalzahlungen anteilig
        Ergebnis kapital = pruefen(person("EHEPARTNER", "1990-05-05", Map.of("einkommen.kapitalertraegeJahr", 2200, "einkommen.einmalzahlungenJahr", 1200)));
        assertThat(kapital.gesamteinkommen()).isEqualTo(200);
    }

    @Test
    @DisplayName("Abfindung zählt nach Beschäftigungsende so viele Monate wie Monatsentgelte als Einkommen")
    void abfindung() {
        Map<String, Object> a = Map.of("einkommen.abfindung", 9000, "einkommen.abfindungLetztesEntgelt", 3000, "einkommen.abfindungBeschaeftigungsende", "2026-11-30");
        Ergebnis waehrend = Familienregeln.pruefen(person("EHEPARTNER", "1990-05-05", a), K);
        assertThat(waehrend.gesamteinkommen()).isEqualTo(3000);
        assertThat(waehrend.einstufung()).isEqualTo(Einstufung.NICHT_MOEGLICH);
        ObjectNode spaeter = person("EHEPARTNER", "1990-05-05", a).put("beginn", "2027-03-01");
        assertThat(pruefen(spaeter, new Kontext(LocalDate.of(2027, 2, 1), 3200, false, false)).gesamteinkommen()).isZero();
    }

    @Test
    @DisplayName("Ausschlüsse für alle: Wohnsitz, laufende eigene Versicherung, Versicherungsfreiheit, hauptberufliche Selbstständigkeit")
    void ausschluesse() {
        assertThat(pruefen(person("EHEPARTNER", "1990-05-05", Map.of("wohnsitzDeutschland", false))).einstufung()).isEqualTo(Einstufung.NICHT_MOEGLICH);
        assertThat(pruefen(person("EHEPARTNER", "1990-05-05", Map.of("vorversicherung", "PRIVAT"))).einstufung()).isEqualTo(Einstufung.NICHT_MOEGLICH);
        assertThat(pruefen(person("EHEPARTNER", "1990-05-05", Map.of("versicherungsfreiOderBefreit", true))).einstufung()).isEqualTo(Einstufung.NICHT_MOEGLICH);
        assertThat(pruefen(person("EHEPARTNER", "1990-05-05", Map.of("selbststaendig", true, "wochenstunden", 25))).einstufung()).isEqualTo(Einstufung.NICHT_MOEGLICH);
        assertThat(pruefen(person("EHEPARTNER", "1990-05-05", Map.of("selbststaendig", true, "wochenstunden", 10, "beschaeftigte", 1))).einstufung()).isEqualTo(Einstufung.NICHT_MOEGLICH);
        assertThat(pruefen(person("EHEPARTNER", "1990-05-05", Map.of("selbststaendig", true, "wochenstunden", 10))).einstufung()).isEqualTo(Einstufung.MOEGLICH);
        assertThat(pruefen(person("EHEPARTNER", "1990-05-05", Map.of()), new Kontext(HEUTE, 0, true, false)).einstufung()).isEqualTo(Einstufung.NICHT_MOEGLICH);
    }

    @Test
    @DisplayName("Beginn: nahtlos nach der Vorversicherung, ab Geburt, höchstens 6 Monate im Voraus, mehr als 12 Monate zurück nur mit Prüfung")
    void beginn() {
        Ergebnis nahtlos = pruefen(person("EHEPARTNER", "1990-05-05", Map.of("vorversicherung", "GESETZLICH", "vorversicherungEnde", "2027-01-31")));
        assertThat(nahtlos.beginn()).isEqualTo(LocalDate.of(2027, 2, 1));
        assertThat(nahtlos.einstufung()).isEqualTo(Einstufung.MOEGLICH);
        assertThat(pruefen(person("KIND", "2026-11-20", Map.of("beginn", "2026-11-01"))).beginn()).isEqualTo(LocalDate.of(2026, 11, 20));
        assertThat(pruefen(person("EHEPARTNER", "1990-05-05", Map.of("beginn", "2027-07-01"))).einstufung()).isEqualTo(Einstufung.NICHT_MOEGLICH);
        assertThat(pruefen(person("EHEPARTNER", "1990-05-05", Map.of("beginn", "2025-10-01"))).einstufung()).isEqualTo(Einstufung.PRUEFUNG);
    }

    @Test
    @DisplayName("Ehe- und Lebenspartner: nur einer; Mutterschutz/Elternzeit nur nach gesetzlicher Vorversicherung")
    void partner() {
        assertThat(pruefen(person("LEBENSPARTNER", "1990-05-05", Map.of()), new Kontext(HEUTE, 3200, false, true)).einstufung()).isEqualTo(Einstufung.NICHT_MOEGLICH);
        assertThat(pruefen(person("EHEPARTNER", "1990-05-05", Map.of("mutterschutzOderElternzeit", true, "vorversicherung", "PRIVAT", "vorversicherungEnde", "2026-12-31")))
                .einstufung()).isEqualTo(Einstufung.NICHT_MOEGLICH);
        assertThat(pruefen(person("EHEPARTNER", "1990-05-05", Map.of("mutterschutzOderElternzeit", true, "vorversicherung", "GESETZLICH", "vorversicherungEnde", "2026-12-31")))
                .einstufung()).isEqualTo(Einstufung.MOEGLICH);
        assertThat(pruefen(person("EHEPARTNER", "1990-05-05", Map.of())).nachweise()).contains("HEIRATSURKUNDE");
        // Teilrente wegen Alters: Vollrente über der Grenze (2027: 590 €) und vorher nicht gesetzlich versichert schließt aus
        Ergebnis teilrente = pruefen(person("EHEPARTNER", "1959-05-05", Map.of("teilrente", true, "vollrenteMonat", 1400, "vorTeilrenteGesetzlich", "NEIN", "einkommen.rente", 480)));
        assertThat(teilrente.einstufung()).isEqualTo(Einstufung.NICHT_MOEGLICH);
        assertThat(teilrente.gruende().getFirst().feld()).isEqualTo("vollrenteMonat");
        assertThat(pruefen(person("EHEPARTNER", "1959-05-05", Map.of("teilrente", true, "vollrenteMonat", 1400, "vorTeilrenteGesetzlich", "JA", "einkommen.rente", 480)))
                .einstufung()).isEqualTo(Einstufung.MOEGLICH);
        assertThat(pruefen(person("EHEPARTNER", "1959-05-05", Map.of("teilrente", true, "vollrenteMonat", 570, "vorTeilrenteGesetzlich", "NEIN", "einkommen.rente", 400)))
                .einstufung()).isEqualTo(Einstufung.MOEGLICH);
    }

    @Test
    @DisplayName("Altersstufen zum Beginn: 18 ohne Voraussetzung, 23 ohne Erwerbstätigkeit, 25 in Ausbildung, Verlängerung um Dienstzeiten")
    void altersstufen() {
        assertThat(pruefen(person("KIND", "2010-03-01", Map.of())).endeVoraussichtlich()).isEqualTo(LocalDate.of(2028, 2, 29));
        // 23 Jahre ohne Ausbildung: nicht mehr möglich; 22 und nicht erwerbstätig (Minijob zählt nicht): bis zum 23. Geburtstag
        assertThat(pruefen(person("KIND", "2003-06-10", Map.of("taetigkeit", "NICHT_ERWERBSTAETIG"))).einstufung()).isEqualTo(Einstufung.NICHT_MOEGLICH);
        Ergebnis minijob = pruefen(person("KIND", "2004-06-10", Map.of("taetigkeit", "NICHT_ERWERBSTAETIG", "einkommen.minijob", 450)));
        assertThat(minijob.einstufung()).isEqualTo(Einstufung.MOEGLICH);
        assertThat(minijob.endeVoraussichtlich()).isEqualTo(LocalDate.of(2027, 6, 9));
        assertThat(pruefen(person("KIND", "2006-06-10", Map.of("taetigkeit", "ERWERBSTAETIG"))).einstufung()).isEqualTo(Einstufung.NICHT_MOEGLICH);
        // Studium kurz vor 25: Ende mit dem 25. Geburtstag bzw. dem früheren Semesterende
        Ergebnis studium = pruefen(person("KIND", "2002-02-15", Map.of("taetigkeit", "STUDIUM", "ausbildungEnde", "2027-09-30")));
        assertThat(studium.einstufung()).isEqualTo(Einstufung.MOEGLICH);
        assertThat(studium.endeVoraussichtlich()).isEqualTo(LocalDate.of(2027, 2, 14));
        assertThat(pruefen(person("KIND", "2002-02-15", Map.of("taetigkeit", "STUDIUM", "ausbildungEnde", "2026-12-31"))).einstufung()).isEqualTo(Einstufung.NICHT_MOEGLICH);
        // 25 und Freiwilligendienst über 10 Monate: Verlängerung
        Map<String, Object> dienst = Map.of("taetigkeit", "STUDIUM", "ausbildungEnde", "2028-03-31",
                "dienste", java.util.List.of(Map.of("art", "FREIWILLIGENDIENST", "von", "2020-09-01", "bis", "2021-06-30")));
        Ergebnis verlaengert = pruefen(person("KIND", "2001-12-20", dienst));
        assertThat(verlaengert.einstufung()).isEqualTo(Einstufung.MOEGLICH);
        assertThat(verlaengert.endeVoraussichtlich()).isEqualTo(LocalDate.of(2027, 10, 18));
        assertThat(verlaengert.nachweise()).contains("DIENSTZEIT", "SCHULBESCHEINIGUNG");
        // höchstens zwölf Monate
        Map<String, Object> lang = Map.of("taetigkeit", "STUDIUM", "dienste", java.util.List.of(Map.of("art", "WEHRDIENST", "von", "2019-01-01", "bis", "2020-12-31")));
        assertThat(pruefen(person("KIND", "2001-12-20", lang)).endeVoraussichtlich()).isEqualTo(LocalDate.of(2027, 12, 19));
        // Nur Wehr-, Freiwilligen- oder Entwicklungsdienst verlängert, nicht etwa ein Praktikum
        Map<String, Object> praktikum = Map.of("taetigkeit", "STUDIUM", "ausbildungEnde", "2028-03-31",
                "dienste", java.util.List.of(Map.of("art", "PRAKTIKUM", "von", "2020-09-01", "bis", "2021-06-30")));
        Ergebnis ohne = pruefen(person("KIND", "2001-12-20", praktikum));
        assertThat(ohne.einstufung()).isEqualTo(Einstufung.NICHT_MOEGLICH);
        assertThat(ohne.nachweise()).doesNotContain("DIENSTZEIT");
        assertThat(ohne.hinweise()).anyMatch(h -> h.contains("andere Zeiten zählen nicht"));
        assertThat(Familienregeln.dienstTage(person("KIND", "2001-12-20", praktikum))).isZero();
    }

    @Test
    @DisplayName("Bestandsprüfung: gespeicherte Voraussetzungen (Haushalt, Pflege, Behinderung, Dienstzeit, anderer Elternteil) bleiben erhalten")
    void bestandspruefung() {
        JsonNode fragebogen = JSON.createObjectNode().put("status", "SCHULE");
        ObjectNode stiefkind = person("STIEFKIND", "2014-04-10", Map.of("imHaushalt", true));
        assertThat(pruefen(de.vitaplus.familie.Familienangaben.ausFragebogen(stiefkind, fragebogen, HEUTE)).einstufung()).isEqualTo(Einstufung.MOEGLICH);
        ObjectNode pflegekind = person("PFLEGEKIND", "2015-08-01", Map.of("pflegeLangfristig", true));
        assertThat(pruefen(de.vitaplus.familie.Familienangaben.ausFragebogen(pflegekind, fragebogen, HEUTE)).einstufung()).isEqualTo(Einstufung.MOEGLICH);
        // Gespeicherte Behinderung (bei der Anmeldung geprüft): weiterhin ohne Altersgrenze
        ObjectNode behindert = person("KIND", "1998-06-10", Map.of("behinderung", true));
        Ergebnis b = pruefen(de.vitaplus.familie.Familienangaben.ausFragebogen(behindert, fragebogen, HEUTE));
        assertThat(b.einstufung()).isNotEqualTo(Einstufung.NICHT_MOEGLICH);
        assertThat(b.endeVoraussichtlich()).isNull();
        // Dienstzeit verlängert weiterhin über 25 hinaus
        ObjectNode dienst = person("KIND", "2001-09-01", Map.of("dienste", java.util.List.of(Map.of("art", "FREIWILLIGENDIENST", "von", "2020-01-01", "bis", "2020-10-30"))));
        JsonNode ausbildung = JSON.createObjectNode().put("status", "AUSBILDUNG").put("ausbildungEnde", "2027-06-30");
        assertThat(pruefen(de.vitaplus.familie.Familienangaben.ausFragebogen(dienst, ausbildung, HEUTE)).einstufung()).isEqualTo(Einstufung.MOEGLICH);
        // Anderer Elternteil bleibt Teil der Prüfung (Abs. 3)
        ObjectNode kind = person("KIND", "2017-01-01", Map.of("andererElternteil.verheiratetMitMitglied", true, "andererElternteil.versicherung", "PRIVAT",
                "andererElternteil.einkommenMonat", 9000));
        assertThat(pruefen(de.vitaplus.familie.Familienangaben.ausFragebogen(kind, fragebogen, HEUTE)).einstufung()).isEqualTo(Einstufung.NICHT_MOEGLICH);
    }

    @Test
    @DisplayName("Behinderung: ohne Altersgrenze, wenn das Kind sich nicht selbst unterhalten kann und die Behinderung innerhalb der Altersgrenzen bestand")
    void behinderung() {
        Ergebnis ok = pruefen(person("KIND", "1995-04-01", Map.of("behinderung", true, "behinderungSeit", "2010-01-01", "selbstUnterhalt", false)));
        assertThat(ok.einstufung()).isEqualTo(Einstufung.PRUEFUNG);
        assertThat(ok.endeVoraussichtlich()).isNull();
        assertThat(pruefen(person("KIND", "1995-04-01", Map.of("behinderung", true, "behinderungSeit", "2022-01-01", "selbstUnterhalt", false))).einstufung())
                .isEqualTo(Einstufung.NICHT_MOEGLICH);
        assertThat(pruefen(person("KIND", "1995-04-01", Map.of("behinderung", true, "behinderungSeit", "2010-01-01", "selbstUnterhalt", true))).einstufung())
                .isEqualTo(Einstufung.NICHT_MOEGLICH);
    }

    @Test
    @DisplayName("Stief-, Enkel-, Pflege- und Adoptionspflegekinder mit ihren Voraussetzungen")
    void kinderarten() {
        assertThat(pruefen(person("STIEFKIND", "2015-01-01", Map.of("imHaushalt", true))).einstufung()).isEqualTo(Einstufung.MOEGLICH);
        assertThat(pruefen(person("STIEFKIND", "2015-01-01", Map.of())).einstufung()).isEqualTo(Einstufung.NICHT_MOEGLICH);
        assertThat(pruefen(person("ENKELKIND", "2020-01-01", Map.of("ueberwiegendUnterhalten", true))).einstufung()).isEqualTo(Einstufung.MOEGLICH);
        assertThat(pruefen(person("ENKELKIND", "2020-01-01", Map.of("elternteilFamilienversichert", true))).einstufung()).isEqualTo(Einstufung.MOEGLICH);
        assertThat(pruefen(person("ENKELKIND", "2020-01-01", Map.of())).einstufung()).isEqualTo(Einstufung.NICHT_MOEGLICH);
        assertThat(pruefen(person("PFLEGEKIND", "2016-01-01", Map.of("pflegeLangfristig", true))).einstufung()).isEqualTo(Einstufung.MOEGLICH);
        assertThat(pruefen(person("PFLEGEKIND", "2016-01-01", Map.of("pflegeLangfristig", true, "pflegeBerufsmaessig", true))).einstufung()).isEqualTo(Einstufung.NICHT_MOEGLICH);
        Ergebnis adoption = pruefen(person("ADOPTIONSPFLEGE", "2024-01-01", Map.of("adoptionEinwilligung", true, "adoptionAufnahmedatum", "2027-02-15")));
        assertThat(adoption.beginn()).isEqualTo(LocalDate.of(2027, 2, 15));
        assertThat(pruefen(person("ADOPTIONSPFLEGE", "2024-01-01", Map.of("adoptionAufnahmedatum", "2026-11-01"))).einstufung()).isEqualTo(Einstufung.NICHT_MOEGLICH);
    }

    @Test
    @DisplayName("Anderer Elternteil: nicht gesetzlich versichert, verheiratet, über 1/12 JAEG und mehr als das Mitglied schließt aus; Wahl bei zwei gesetzlich Versicherten")
    void andererElternteil() {
        Map<String, Object> gut = Map.of("andererElternteil.verheiratetMitMitglied", true, "andererElternteil.versicherung", "PRIVAT", "andererElternteil.einkommenMonat", 9000);
        Ergebnis aus = pruefen(person("KIND", "2018-01-01", gut));
        assertThat(aus.einstufung()).isEqualTo(Einstufung.NICHT_MOEGLICH);
        assertThat(aus.gruende().getFirst().feld()).isEqualTo("andererElternteil.einkommenMonat");
        // unter 1/12 JAEG 2027 (7.012,50 €) – oder nicht verheiratet – oder Mitglied verdient mehr
        assertThat(pruefen(person("KIND", "2018-01-01", Map.of("andererElternteil.verheiratetMitMitglied", true, "andererElternteil.versicherung", "PRIVAT",
                "andererElternteil.einkommenMonat", 6800))).einstufung()).isEqualTo(Einstufung.MOEGLICH);
        assertThat(pruefen(person("KIND", "2018-01-01", Map.of("andererElternteil.verheiratetMitMitglied", false, "andererElternteil.versicherung", "PRIVAT",
                "andererElternteil.einkommenMonat", 9000))).einstufung()).isEqualTo(Einstufung.MOEGLICH);
        assertThat(pruefen(person("KIND", "2018-01-01", gut), new Kontext(HEUTE, 9500, false, false)).einstufung()).isEqualTo(Einstufung.MOEGLICH);
        // Beide gesetzlich: Wahl nötig
        Map<String, Object> gesetzlich = Map.of("andererElternteil.verheiratetMitMitglied", true, "andererElternteil.versicherung", "GESETZLICH");
        assertThat(pruefen(person("KIND", "2018-01-01", gesetzlich)).einstufung()).isEqualTo(Einstufung.PRUEFUNG);
        ObjectNode gewaehlt = person("KIND", "2018-01-01", gesetzlich);
        ((ObjectNode) gewaehlt.get("andererElternteil")).put("wahl", "MITGLIED");
        assertThat(pruefen(gewaehlt).einstufung()).isEqualTo(Einstufung.MOEGLICH);
        ((ObjectNode) gewaehlt.get("andererElternteil")).put("wahl", "ANDERER");
        assertThat(pruefen(gewaehlt).einstufung()).isEqualTo(Einstufung.NICHT_MOEGLICH);
    }
}
