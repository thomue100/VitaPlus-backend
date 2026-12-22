package de.vitaplus.reporting.internal;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import org.springframework.stereotype.Component;

import de.vitaplus.gemeinsam.Loeschregel;
import de.vitaplus.reporting.Berichtsregeln;

/** Löschregel des Reportings: Ablage der Berichtsabos. */
@Component
class ReportingLoeschregeln implements Loeschregel {

    static final String STAENDE = "BERICHTSABLAGE";

    private final ReportingRepository repo;

    ReportingLoeschregeln(ReportingRepository repo) {
        this.repo = repo;
    }

    private static Instant grenze(LocalDate stichtag) {
        return stichtag.atStartOfDay(ZoneId.of("Europe/Berlin")).toInstant().minus(java.time.Duration.ofDays(Berichtsregeln.ABLAGE_MONATE * 31L));
    }

    @Override
    public List<Regel> regeln() {
        return List.of(new Regel(STAENDE, "Abgelegte Berichtsstände der Berichtsabos (Zahlen ohne Personenbezug, kleine Fallzahlen ausgeblendet)", "BERICHTE", "reporting",
                Berichtsregeln.ABLAGE_MONATE + " Monate", "Art. 5 Abs. 1 Buchst. e DSGVO (Speicherbegrenzung)", "LOESCHEN"));
    }

    @Override
    public long faellig(String code, LocalDate stichtag) {
        return STAENDE.equals(code) ? repo.staendeVor(grenze(stichtag)) : 0;
    }

    @Override
    public long durchsetzen(String code, LocalDate stichtag) {
        return STAENDE.equals(code) ? repo.staendeLoeschenVor(grenze(stichtag)) : 0;
    }
}
