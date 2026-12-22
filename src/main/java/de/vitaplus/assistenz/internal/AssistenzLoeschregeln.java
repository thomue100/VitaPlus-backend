package de.vitaplus.assistenz.internal;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import org.springframework.stereotype.Component;

import de.vitaplus.assistenz.KiProtokoll;
import de.vitaplus.gemeinsam.Loeschregel;

/** Löschregel der KI-Assistenz: Vorschlagsprotokoll. */
@Component
class AssistenzLoeschregeln implements Loeschregel {

    static final String VORSCHLAEGE = "KI_PROTOKOLL";

    private final AssistenzRepository repo;

    AssistenzLoeschregeln(AssistenzRepository repo) {
        this.repo = repo;
    }

    private static Instant grenze(LocalDate stichtag) {
        return stichtag.atStartOfDay(ZoneId.of("Europe/Berlin")).minusMonths(KiProtokoll.AUFBEWAHRUNG_MONATE).toInstant();
    }

    @Override
    public List<Regel> regeln() {
        return List.of(new Regel(VORSCHLAEGE, "KI-Protokoll (Vorschläge, Begründung, Entscheidung – ohne Texte)", "KI", "assistenz",
                KiProtokoll.AUFBEWAHRUNG_MONATE + " Monate", "Art. 26 Abs. 6 KI-Verordnung (mindestens 6 Monate); Art. 5 Abs. 2 DSGVO (Rechenschaft)", "LOESCHEN"));
    }

    @Override
    public long faellig(String code, LocalDate stichtag) {
        return VORSCHLAEGE.equals(code) ? repo.vorschlaegeVor(grenze(stichtag)) : 0;
    }

    @Override
    public long durchsetzen(String code, LocalDate stichtag) {
        return VORSCHLAEGE.equals(code) ? repo.vorschlaegeLoeschenVor(grenze(stichtag)) : 0;
    }
}
