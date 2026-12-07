package de.vitaplus.gesundheit.internal;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import de.vitaplus.gemeinsam.Datenauskunft;
import tools.jackson.databind.json.JsonMapper;

/** Datenauskunft: Bonusprogramm und Termine */
@Component
class GesundheitDatenauskunft implements Datenauskunft {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    GesundheitDatenauskunft(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public Map<String, List<?>> fuer(String benutzerId) {
        Map<String, List<?>> m = new LinkedHashMap<>();
        m.put("bonus", lesen("bonusmassnahme", benutzerId));
        m.put("termine", lesen("termin", benutzerId));
        return m;
    }

    private List<?> lesen(String tabelle, String benutzerId) {
        return jdbc.sql("select daten from " + tabelle + " where benutzer_id = ? order by nr").param(benutzerId).query((rs, n) -> json.readTree(rs.getString(1))).list();
    }
}
