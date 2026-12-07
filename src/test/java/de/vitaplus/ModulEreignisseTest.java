package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.familie.FamilieRepository;
import de.vitaplus.familie.Familienfristen;
import de.vitaplus.gemeinsam.InternerFehler;

/**
 * Ereignisse zwischen Modulen (Spring Modulith): Die meldende Seite kennt die Zuhörer nicht. Geprüft wird hier, dass die Zuhörer
 * im jeweils anderen Modul wirklich ankommen. Die übrigen Ereignisse decken die fachlichen Tests ab (Anmeldung → Fristen in
 * {@link FamilienfristenTest}, Statuswechsel → Benachrichtigung in BearbeitungTest, Anfrage → Hintergrundverarbeitung überall).
 */
class ModulEreignisseTest extends TestBasis {

    private static final String KIND = "fx-modul";

    @Autowired
    Familienfristen familienfristen;
    @Autowired
    FamilieRepository familie;
    @Autowired
    BenutzerRepository benutzer;
    @Autowired
    ApplicationEventPublisher ereignisse;

    @AfterEach
    void aufraeumen() {
        jdbc.sql("delete from einmalformular where benutzer_id = 'u3' and typ = 'BESTANDSPRUEFUNG_FAMILIE'").update();
        jdbc.sql("delete from familienmitglied where id = ?").param(KIND).update();
    }

    private long bestandspruefungen() {
        return jdbc.sql("select count(*) from einmalformular where benutzer_id = 'u3' and typ = 'BESTANDSPRUEFUNG_FAMILIE'").query(Long.class).single();
    }

    @Test
    @DisplayName("familie → einmal: fällige Bestandsprüfung ohne Online-Konto wird ein Fragebogen mit Brief-PIN, genau einmal")
    void bestandspruefungWirdFragebogen() {
        familie.anlegen(json.createObjectNode().put("id", KIND).put("hauptversicherterId", "u3").put("vorname", "Mia").put("nachname", "Weber")
                .put("geburtsdatum", LocalDate.now().minusYears(8).toString()).put("geschlecht", "W").put("beziehung", "KIND").put("status", "AKTIV")
                .put("einkommenMonat", 0).put("inAusbildung", false).put("anderweitigVersichert", false)
                .put("beantragtAm", LocalDate.now().minusYears(3).toString()).put("versichertennummer", "W999000077")
                .put("letzteBestandspruefung", LocalDate.now().minusYears(2).toString()));
        Benutzer erika = benutzer.nachId("u3").orElseThrow();
        erika.konto = "OHNE_ONLINEZUGANG"; // nur für diesen Aufruf, nicht gespeichert
        long vorher = bestandspruefungen();

        familienfristen.nachholen(erika);
        assertThat(bestandspruefungen()).isEqualTo(vorher + 1);

        // Die Jahresfrist beginnt neu: kein zweiter Brief
        familienfristen.nachholen(erika);
        assertThat(bestandspruefungen()).isEqualTo(vorher + 1);
    }

    @Test
    @DisplayName("gemeinsam → betrieb: ein interner Fehler landet im Fehlerprotokoll der Administration")
    void internerFehlerImProtokoll() {
        String meldung = "Modultest " + System.nanoTime();
        ereignisse.publishEvent(new InternerFehler("BACKEND", meldung, "stack", "GET /api/test"));
        assertThat(jdbc.sql("select count(*) from fehlereintrag where meldung = ? and quelle = 'BACKEND'").param(meldung).query(Long.class).single())
                .isEqualTo(1);
    }

    @Autowired
    de.vitaplus.konto.Datenkopie datenkopie;

    @Test
    @DisplayName("Erweiterungspunkt Datenauskunft: alle Bereiche in fester Reihenfolge, Inhalte aus den Besitzer-Modulen")
    void datenauskunftAusAllenModulen() {
        Benutzer anna = benutzer.nachId("u1").orElseThrow();
        var kopie = datenkopie.erstellen(anna);
        assertThat(kopie.keySet()).containsExactly("erstelltAm", "stammdaten", "familie", "vorgaenge", "nachrichten", "bonus", "gesundheitskarten",
                "termine", "beitragskonto", "zuzahlungen", "leistungsdaten", "einwilligungen", "vollmachten", "protokoll");
        // Anna hat laut Startdaten Angehörige, Karten, Nachrichten und Bonusmaßnahmen – je aus einem anderen Modul
        for (String bereich : java.util.List.of("familie", "gesundheitskarten", "nachrichten", "bonus", "vorgaenge")) {
            assertThat((java.util.List<?>) kopie.get(bereich)).as(bereich).isNotEmpty();
        }
        assertThat(kopie.get("nachrichten").toString()).contains("betreff").doesNotContain("\"text\"");
    }
}
