package de.vitaplus.versicherung.internal;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import de.vitaplus.gemeinsam.Datenauskunft;
import tools.jackson.databind.json.JsonMapper;

/** Datenauskunft: Gesundheitskarten, Beitragskonto, Zuzahlungen und abgerechnete Leistungen */
@Component
class VersicherungDatenauskunft implements Datenauskunft {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    VersicherungDatenauskunft(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public Map<String, List<?>> fuer(String benutzerId) {
        Map<String, List<?>> m = new LinkedHashMap<>();
        m.put("gesundheitskarten", lesen("gesundheitskarte", benutzerId));
        m.put("beitragskonto", lesen("beitragsbuchung", benutzerId));
        m.put("zuzahlungen", lesen("zuzahlung", benutzerId));
        m.put("leistungsdaten", lesen("leistungsdatum", benutzerId));
        return m;
    }

    private List<?> lesen(String tabelle, String benutzerId) {
        return jdbc.sql("select daten from " + tabelle + " where benutzer_id = ? order by nr").param(benutzerId).query((rs, n) -> json.readTree(rs.getString(1))).list();
    }
}
