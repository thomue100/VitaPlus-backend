package de.vitaplus.datenschutz.internal;

import java.time.LocalDate;
import java.util.List;

import org.springframework.stereotype.Component;

import de.vitaplus.gemeinsam.Loeschregel;

/**
 * Löschregeln des Datenschutzes selbst: abgeschlossene Anfragen von Betroffenen nach drei Jahren, Zugriffsdaten für die
 * Überwachungsregeln nach sieben Tagen, bewertete Zugriffsmeldungen nach zwölf Monaten (berechtigt) bzw. drei Jahren (Verstoß).
 */
@Component
class DatenschutzLoeschregeln implements Loeschregel {

    static final int NACHWEIS_JAHRE = 3, ZUGRIFF_TAGE = 7, BERECHTIGT_MONATE = 12;

    private final DatenschutzRepository repo;

    DatenschutzLoeschregeln(DatenschutzRepository repo) {
        this.repo = repo;
    }

    @Override
    public List<Regel> regeln() {
        return List.of(new Regel("BETROFFENENANFRAGEN", "Anfragen von Betroffenen mit Identitätsprüfung, Entscheidung und Begründung", "AUFSICHT", "datenschutz",
                        NACHWEIS_JAHRE + " Jahre nach Abschluss", "Art. 5 Abs. 2 DSGVO (Rechenschaft); Verjährung möglicher Ansprüche (Art. 82 DSGVO, § 195 BGB)", "LOESCHEN"),
                new Regel("ZUGRIFFSDATEN", "Aufrufe der Versichertenübersicht für die Überwachungsregeln (wer, wen, wann)", "AUFSICHT", "datenschutz",
                        ZUGRIFF_TAGE + " Tage", "§ 26 BDSG, Art. 5 Abs. 1 Buchst. c und e DSGVO (nur so lange, wie die Regeln es brauchen)", "LOESCHEN"),
                new Regel("ZUGRIFFSMELDUNGEN_BERECHTIGT", "Zugriffsmeldungen, als berechtigt bewertet", "AUFSICHT", "datenschutz",
                        BERECHTIGT_MONATE + " Monate nach Bewertung", "§ 26 BDSG; Art. 5 Abs. 2 DSGVO (Nachweis der Prüfung)", "LOESCHEN"),
                new Regel("ZUGRIFFSMELDUNGEN_VERSTOSS", "Zugriffsmeldungen, als Verstoß bewertet", "AUFSICHT", "datenschutz",
                        NACHWEIS_JAHRE + " Jahre nach Bewertung", "Art. 33 Abs. 5 DSGVO (Dokumentation von Verletzungen); § 195 BGB", "LOESCHEN"));
    }

    private static java.time.Instant zugriffsgrenze(LocalDate stichtag) {
        return stichtag.minusDays(ZUGRIFF_TAGE).atStartOfDay(java.time.ZoneId.of("Europe/Berlin")).toInstant();
    }

    @Override
    public long faellig(String code, LocalDate stichtag) {
        return switch (code) {
            case "ZUGRIFFSDATEN" -> repo.zugriffeVor(zugriffsgrenze(stichtag));
            case "ZUGRIFFSMELDUNGEN_BERECHTIGT" -> repo.meldungenBewertetVor("BERECHTIGT", stichtag.minusMonths(BERECHTIGT_MONATE));
            case "ZUGRIFFSMELDUNGEN_VERSTOSS" -> repo.meldungenBewertetVor("VERSTOSS", stichtag.minusYears(NACHWEIS_JAHRE));
            default -> repo.anfragenAbgeschlossenVor(stichtag.minusYears(NACHWEIS_JAHRE));
        };
    }

    @Override
    public long durchsetzen(String code, LocalDate stichtag) {
        return switch (code) {
            case "ZUGRIFFSDATEN" -> repo.zugriffeVorLoeschen(zugriffsgrenze(stichtag));
            case "ZUGRIFFSMELDUNGEN_BERECHTIGT" -> repo.meldungenBewertetVorLoeschen("BERECHTIGT", stichtag.minusMonths(BERECHTIGT_MONATE));
            case "ZUGRIFFSMELDUNGEN_VERSTOSS" -> repo.meldungenBewertetVorLoeschen("VERSTOSS", stichtag.minusYears(NACHWEIS_JAHRE));
            default -> repo.anfragenAbgeschlossenVorLoeschen(stichtag.minusYears(NACHWEIS_JAHRE));
        };
    }
}
