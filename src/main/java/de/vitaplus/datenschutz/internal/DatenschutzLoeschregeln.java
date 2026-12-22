package de.vitaplus.datenschutz.internal;

import java.time.LocalDate;
import java.util.List;

import org.springframework.stereotype.Component;

import de.vitaplus.gemeinsam.Loeschregel;

/** Löschregel des Datenschutzes selbst: abgeschlossene Anfragen von Betroffenen nach drei Jahren. */
@Component
class DatenschutzLoeschregeln implements Loeschregel {

    static final int NACHWEIS_JAHRE = 3;

    private final DatenschutzRepository repo;

    DatenschutzLoeschregeln(DatenschutzRepository repo) {
        this.repo = repo;
    }

    @Override
    public List<Regel> regeln() {
        return List.of(new Regel("BETROFFENENANFRAGEN", "Anfragen von Betroffenen mit Identitätsprüfung, Entscheidung und Begründung", "AUFSICHT", "datenschutz",
                NACHWEIS_JAHRE + " Jahre nach Abschluss", "Art. 5 Abs. 2 DSGVO (Rechenschaft); Verjährung möglicher Ansprüche (Art. 82 DSGVO, § 195 BGB)", "LOESCHEN"));
    }

    @Override
    public long faellig(String code, LocalDate stichtag) {
        return repo.anfragenAbgeschlossenVor(stichtag.minusYears(NACHWEIS_JAHRE));
    }

    @Override
    public long durchsetzen(String code, LocalDate stichtag) {
        return repo.anfragenAbgeschlossenVorLoeschen(stichtag.minusYears(NACHWEIS_JAHRE));
    }
}
