package de.vitaplus.benutzer;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Voreinstellungen eines neuen Profils (entspricht {@code mitStandard} der Simulation). */
public final class Profilvorgaben {

    private Profilvorgaben() {
    }

    public static ObjectNode standard(JsonMapper json) {
        ObjectNode p = json.createObjectNode();
        p.put("sprache", "de");
        p.put("hoherKontrast", false);
        ObjectNode bn = p.putObject("benachrichtigungen");
        bn.put("email", true);
        bn.put("push", false);
        bn.put("sms", false);
        ObjectNode kat = bn.putObject("kategorien");
        for (String k : new String[] {"NACHRICHT", "STATUS", "DOKUMENT", "FRIST", "BONUS", "SICHERHEIT"}) kat.put(k, true);
        bn.put("ruhezeitAktiv", false);
        bn.put("ruhezeitVon", "22:00");
        bn.put("ruhezeitBis", "07:00");
        ObjectNode ds = p.putObject("datenschutzPraeferenzen");
        ds.put("nutzungsanalyse", false);
        ds.put("komfortCookies", true);
        ObjectNode kom = p.putObject("kommunikation");
        kom.put("email", true);
        kom.put("post", false);
        kom.put("sms", false);
        kom.put("newsletter", false);
        kom.put("erinnerungVorsorge", true);
        p.put("schriftgroesse", "NORMAL");
        p.put("kinderAnzahl", 0);
        return p;
    }
}
