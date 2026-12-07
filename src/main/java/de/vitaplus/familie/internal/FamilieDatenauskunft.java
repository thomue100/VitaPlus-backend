package de.vitaplus.familie.internal;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import de.vitaplus.familie.FamilieRepository;
import de.vitaplus.gemeinsam.Datenauskunft;

/** Datenauskunft: familienversicherte Angehörige */
@Component
class FamilieDatenauskunft implements Datenauskunft {

    private final FamilieRepository familie;

    FamilieDatenauskunft(FamilieRepository familie) {
        this.familie = familie;
    }

    @Override
    public Map<String, List<?>> fuer(String benutzerId) {
        return Map.of("familie", familie.alle(benutzerId));
    }
}
