package de.vitaplus.kommunikation.internal;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import de.vitaplus.gemeinsam.Datenauskunft;
import de.vitaplus.kommunikation.NachrichtRepository;
import de.vitaplus.kommunikation.Protokoll;
import tools.jackson.databind.json.JsonMapper;

/** Datenauskunft: Nachrichten im Postfach (Datum, Betreff, Absender) und das Protokoll der Zugriffe und Anmeldungen */
@Component
class KommunikationDatenauskunft implements Datenauskunft {

    private final NachrichtRepository nachrichten;
    private final Protokoll protokoll;
    private final JsonMapper json;

    KommunikationDatenauskunft(NachrichtRepository nachrichten, Protokoll protokoll, JsonMapper json) {
        this.nachrichten = nachrichten;
        this.protokoll = protokoll;
        this.json = json;
    }

    @Override
    public Map<String, List<?>> fuer(String benutzerId) {
        Map<String, List<?>> m = new LinkedHashMap<>();
        m.put("nachrichten", nachrichten.vonBenutzerChronologisch(benutzerId).stream().map(d ->
                json.createObjectNode().put("datum", d.path("datum").asString()).put("betreff", d.path("betreff").asString())
                        .put("absender", d.path("absender").asString())).toList());
        m.put("protokoll", protokoll.vonBenutzerChronologisch(benutzerId).stream().map(e -> {
            Map<String, Object> p = new LinkedHashMap<>();
            String[][] felder = {{"id", e.id()}, {"benutzerId", e.benutzerId()}, {"akteurId", e.akteurId()}, {"zeitpunkt", e.zeitpunkt()},
                    {"ereignis", e.ereignis()}, {"details", e.details()}, {"geraet", e.geraet()}, {"stufe", e.stufe()}};
            for (String[] f : felder) if (f[1] != null) p.put(f[0], f[1]);
            return p;
        }).toList());
        return m;
    }
}
