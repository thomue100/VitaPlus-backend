package de.vitaplus.kommunikation.internal;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.kommunikation.NachrichtRepository;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.NurRolle;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Nachrichten zu einem Vorgang (Ansicht „Mein Vorgang“). Die Nachrichten gehören zum Postfach, deshalb liegt der Endpunkt hier. */
@RestController
public class VorgangNachrichtenController {

    private final NachrichtRepository nachrichten;
    private final JsonMapper json;

    public VorgangNachrichtenController(NachrichtRepository nachrichten, JsonMapper json) {
        this.nachrichten = nachrichten;
        this.json = json;
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/api/vorgaenge/{id}/nachrichten")
    public List<ObjectNode> nachrichten(@PathVariable String id, Anfragekontext k) {
        return nachrichten.zumVorgang(k.angemeldet().id, id).stream().map(d -> {
            ObjectNode o = json.createObjectNode();
            for (String f : List.of("id", "betreff", "datum", "ordner", "absender", "gelesen", "kategorie")) {
                if (d.has(f)) o.set(f, d.get(f));
            }
            return o;
        }).toList();
    }
}
