package de.vitaplus.marketing.internal;

import java.time.LocalDate;
import java.util.List;

import org.springframework.stereotype.Component;

import de.vitaplus.gemeinsam.Loeschregel;
import de.vitaplus.marketing.Marketingregeln;

/** Löschregel des Marketings: Versandprotokoll der Kampagnen und Strecken. */
@Component
class MarketingLoeschregeln implements Loeschregel {

    static final String VERSAND = "KAMPAGNENVERSAND";

    private final MarketingRepository repo;

    MarketingLoeschregeln(MarketingRepository repo) {
        this.repo = repo;
    }

    @Override
    public List<Regel> regeln() {
        return List.of(new Regel(VERSAND, "Versandprotokoll von Kampagnen und Strecken (Empfänger, Kanal, Zeitpunkt)", "MARKETING", "marketing",
                Marketingregeln.AUFBEWAHRUNG_MONATE + " Monate", "Art. 7 Abs. 1 DSGVO (Nachweis der Einwilligung); § 7 UWG", "LOESCHEN"));
    }

    @Override
    public long faellig(String code, LocalDate stichtag) {
        return VERSAND.equals(code) ? repo.versandVor(stichtag.minusMonths(Marketingregeln.AUFBEWAHRUNG_MONATE).toString()) : 0;
    }

    @Override
    public long durchsetzen(String code, LocalDate stichtag) {
        return VERSAND.equals(code) ? repo.versandLoeschenVor(stichtag.minusMonths(Marketingregeln.AUFBEWAHRUNG_MONATE).toString()) : 0;
    }
}
