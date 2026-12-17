package de.vitaplus.marketing.internal;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.gemeinsam.Datenauskunft;
import de.vitaplus.marketing.Marketing;
import de.vitaplus.marketing.Zielgruppen;

/** Datenauskunft: Kampagnenhistorie (Sendungen und Reaktionen) und Widerspruch gegen Informationen */
@Component
class MarketingDatenauskunft implements Datenauskunft {

    private final BenutzerRepository benutzer;
    private final Marketing marketing;
    private final MarketingRepository repo;

    MarketingDatenauskunft(BenutzerRepository benutzer, Marketing marketing, MarketingRepository repo) {
        this.benutzer = benutzer;
        this.marketing = marketing;
        this.repo = repo;
    }

    @Override
    public Map<String, List<?>> fuer(String benutzerId) {
        String vnr = benutzer.nachId(benutzerId).map(b -> b.versichertennummer).orElse(null);
        if (vnr == null || vnr.isEmpty()) return Map.of();
        String kundenId = Zielgruppen.VERSICHERTE + vnr;
        return Map.of("marketing", marketing.historie(kundenId), "informationswiderspruch", repo.widerspruch(kundenId).map(List::of).orElse(List.of()));
    }
}
