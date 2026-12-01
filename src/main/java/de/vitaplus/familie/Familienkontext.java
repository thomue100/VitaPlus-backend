package de.vitaplus.familie;

import java.util.List;

import org.springframework.stereotype.Component;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.Zeit;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Was Regeln und Formulare über das Konto und die gespeicherten Angehörigen wissen müssen. */
@Component
public class Familienkontext {

    private final FamilieRepository familie;
    private final JsonMapper json;
    private final Zeit zeit;

    public Familienkontext(FamilieRepository familie, JsonMapper json, Zeit zeit) {
        this.familie = familie;
        this.json = json;
        this.zeit = zeit;
    }

    /** Laufende (nicht abgelehnte oder beendete) Angehörige, optional ohne eine Person */
    public List<ObjectNode> laufend(Benutzer b, String ohneId) {
        return familie.alle(b.id).stream()
                .filter(f -> !List.of("ABGELEHNT", "BEENDET").contains(f.path("status").asString()))
                .filter(f -> ohneId == null || !ohneId.equals(f.path("id").asString())).toList();
    }

    /** Rahmen für die Familienregeln */
    public Familienregeln.Kontext regeln(Benutzer b, String ohneId) {
        boolean partner = laufend(b, ohneId).stream().anyMatch(f -> Familienregeln.PARTNER.contains(f.path("beziehung").asString()));
        return new Familienregeln.Kontext(zeit.heute(), b.profil.path("bruttoMonat").asDouble(0),
                "FAMILIENVERSICHERT".equals(b.profilText("versicherungsart")), partner);
    }

    /** Kontextdaten der Formulare („_kontext“) – wie formularKontext der Simulation */
    public ObjectNode formular(Benutzer b) {
        Familienregeln.Kontext k = regeln(b, null);
        ObjectNode o = json.createObjectNode();
        o.put("heute", k.heute().toString());
        o.put("mitgliedEinkommenMonat", k.mitgliedEinkommenMonat());
        o.put("mitgliedFamilienversichert", k.mitgliedFamilienversichert());
        o.put("partnerVorhanden", k.partnerVorhanden());
        String familienstand = b.profilText("familienstand");
        if (familienstand == null || familienstand.isEmpty()) o.putNull("familienstand");
        else o.put("familienstand", familienstand);
        ArrayNode a = o.putArray("angehoerige");
        for (ObjectNode f : laufend(b, null)) {
            ObjectNode x = a.addObject();
            for (String feld : List.of("id", "vorname", "nachname", "geburtsdatum", "beziehung", "status")) x.set(feld, f.path(feld));
        }
        return o;
    }
}
