package de.vitaplus.kundenservice.internal;

import java.time.LocalDate;
import java.util.List;

import org.springframework.stereotype.Component;

import de.vitaplus.gemeinsam.Loeschregel;
import de.vitaplus.kundenservice.Beschwerderegeln;
import de.vitaplus.kundenservice.Servicecenterregeln;

/** Löschregeln des Kundenservice (Servicecenter-Kennzahlen, Gesprächsbewertungen, Zufriedenheitsbefragungen). */
@Component
class KundenserviceLoeschregeln implements Loeschregel {

    static final String TAGESWERTE = "SERVICE_TAGESWERTE_PERSON", GESAMTWERTE = "SERVICE_GESAMTWERTE", BEWERTUNGEN = "GESPRAECHSBEWERTUNGEN",
            BEFRAGUNGEN = "BEFRAGUNGEN", BEFRAGUNGEN_PERSON = "BEFRAGUNGEN_PERSONENBEZUG";

    private final KundenRepository repo;

    KundenserviceLoeschregeln(KundenRepository repo) {
        this.repo = repo;
    }

    @Override
    public List<Regel> regeln() {
        return List.of(
                new Regel(TAGESWERTE, "Servicecenter-Kennzahlen je Mitarbeiterin und Mitarbeiter (Tageswerte)", "BESCHAEFTIGTE", "kundenservice",
                        Servicecenterregeln.AUSWERTUNG_MAX_TAGE + " Tage", "§ 26 BDSG; Dienstvereinbarung – Auswertungen je Person eng begrenzt", "LOESCHEN"),
                new Regel(GESAMTWERTE, "Servicecenter-Kennzahlen gesamt je Tag (ohne Personenbezug)", "BERICHTE", "kundenservice",
                        Servicecenterregeln.GESAMT_AUFBEWAHRUNG_MONATE + " Monate ab Monatsbeginn", "Art. 5 Abs. 1 Buchst. e DSGVO (Speicherbegrenzung); Grundlage für Reporting und Prognose", "LOESCHEN"),
                new Regel(BEWERTUNGEN, "Gesprächsbewertungen (Stichproben-Coaching) mit Stellungnahmen", "BESCHAEFTIGTE", "kundenservice",
                        Servicecenterregeln.BEWERTUNG_AUFBEWAHRUNG_MONATE + " Monate", "§ 26 BDSG; Dienstvereinbarung Qualitätsmanagement", "LOESCHEN"),
                new Regel(BEFRAGUNGEN_PERSON, "Zufriedenheitsbefragungen: Bezug zur Person", "KOMMUNIKATION", "kundenservice",
                        "nach Antwort bzw. Antwortfrist (" + Beschwerderegeln.BEFRAGUNG_ANTWORT_TAGE + " Tage)", "Art. 5 Abs. 1 Buchst. c DSGVO (Datenminimierung)", "ANONYMISIEREN"),
                new Regel(BEFRAGUNGEN, "Zufriedenheitsbefragungen", "KOMMUNIKATION", "kundenservice",
                        Beschwerderegeln.BEFRAGUNG_AUFBEWAHRUNG_MONATE + " Monate", "Art. 6 Abs. 1 Buchst. a DSGVO (freiwillige Teilnahme); Art. 5 Abs. 1 Buchst. e DSGVO", "LOESCHEN"));
    }

    @Override
    public long faellig(String code, LocalDate stichtag) {
        return switch (code) {
            case TAGESWERTE -> repo.kennzahlenPersonVor(Servicecenterregeln.aufbewahrungAb(stichtag));
            case GESAMTWERTE -> repo.kennzahlenGesamtVor(Servicecenterregeln.gesamtAufbewahrungAb(stichtag));
            case BEWERTUNGEN -> repo.bewertungenFaellig(stichtag);
            case BEFRAGUNGEN -> repo.befragungenFaellig(stichtag);
            case BEFRAGUNGEN_PERSON -> repo.befragungenZuAnonymisieren(stichtag);
            default -> 0;
        };
    }

    @Override
    public long durchsetzen(String code, LocalDate stichtag) {
        return switch (code) {
            case TAGESWERTE -> repo.kennzahlenPersonLoeschen(Servicecenterregeln.aufbewahrungAb(stichtag));
            case GESAMTWERTE -> repo.kennzahlenGesamtLoeschen(Servicecenterregeln.gesamtAufbewahrungAb(stichtag));
            case BEWERTUNGEN -> repo.abgelaufeneBewertungenLoeschen(stichtag);
            case BEFRAGUNGEN -> repo.abgelaufeneBefragungenLoeschen(stichtag);
            case BEFRAGUNGEN_PERSON -> repo.befragungenAnonymisieren(stichtag);
            default -> 0;
        };
    }
}
