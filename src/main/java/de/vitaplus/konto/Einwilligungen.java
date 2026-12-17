package de.vitaplus.konto;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.Zeit;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Einwilligungen (Tabelle {@code einwilligung}) mit Verlauf; andere Module fragen und erteilen sie nur hierüber. */
@Service
public class Einwilligungen {

    /** Art einer Einwilligung; {@code pflichtFuer}: Angebot, das ohne sie nicht nutzbar ist. */
    public record Art(String code, String titel, String text, String pflichtFuer) {
    }

    public static final List<Art> ARTEN = List.of(
            new Art("BONUS_DATEN", "Verarbeitung meiner Daten im Bonusprogramm",
                    "Ich willige ein, dass die VitaPlus die von mir eingereichten Nachweise zur Berechnung meines Bonus verarbeitet.", "BONUS"),
            new Art("PERSONALISIERTE_INFOS", "Individuelle Gesundheitsinformationen",
                    "Die VitaPlus darf meine Abrechnungsdaten auswerten, um mich gezielt über passende Vorsorge- und Versorgungsangebote zu informieren (§ 68b SGB V).", null),
            new Art("WERBUNG_EMAIL", "Angebote per E-Mail", "Ich möchte Informationen zu Zusatzangeboten, Aktionen und Kursen per E-Mail erhalten.", null),
            new Art("WERBUNG_TELEFON", "Telefonische Beratung", "Die VitaPlus darf mich zu Zusatzangeboten telefonisch kontaktieren.", null),
            new Art("WERBUNG_POST", "Angebote per Brief", "Ich möchte Informationen zu Zusatzangeboten, Aktionen und Kursen per Brief erhalten.", null),
            new Art("WERBUNG_PUSH", "Angebote als App-Mitteilung",
                    "Ich möchte Informationen zu Zusatzangeboten, Aktionen und Kursen als Mitteilung in der App bzw. Online-Geschäftsstelle erhalten.", null),
            new Art("KUNDENBEFRAGUNG", "Teilnahme an Kundenbefragungen", "Ich nehme gelegentlich an Befragungen zur Servicequalität teil.", null),
            new Art("DIGITALER_ASSISTENT", "Digitaler Assistent",
                    "Meine Eingaben im Service-Chat dürfen zur Beantwortung automatisiert ausgewertet werden.", "CHAT"));

    /** Einwilligungen zu Werbung und Befragungen: ein Widerruf darf auch über den Kundenservice erfasst werden. */
    public static final List<String> WERBLICH = List.of("WERBUNG_EMAIL", "WERBUNG_TELEFON", "WERBUNG_POST", "WERBUNG_PUSH", "KUNDENBEFRAGUNG");

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;

    public Einwilligungen(JdbcClient jdbc, JsonMapper json, Zeit zeit) {
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
    }

    /** Alle Arten mit Stand und Verlauf für eine Person. */
    public List<Map<String, Object>> uebersicht(String benutzerId) {
        Map<String, JsonNode> vorhanden = new LinkedHashMap<>();
        jdbc.sql("select code, daten from einwilligung where benutzer_id = ?").param(benutzerId)
                .query((rs, n) -> vorhanden.put(rs.getString(1), json.readTree(rs.getString(2)))).list();
        List<Map<String, Object>> l = new ArrayList<>();
        for (Art d : ARTEN) {
            JsonNode e = vorhanden.get(d.code());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", d.code());
            m.put("titel", d.titel());
            m.put("text", d.text());
            if (d.pflichtFuer() != null) m.put("pflichtFuer", d.pflichtFuer());
            m.put("erteilt", e != null && e.path("erteilt").asBoolean(false));
            m.put("zeitpunkt", e == null ? json.nullNode() : e.path("zeitpunkt"));
            m.put("historie", e == null ? json.createArrayNode() : e.path("historie"));
            l.add(m);
        }
        return l;
    }

    public boolean erteilt(String benutzerId, String code) {
        return jdbc.sql("select coalesce(cast(daten ->> 'erteilt' as boolean), false) from einwilligung where benutzer_id = ? and code = ?")
                .params(benutzerId, code).query(Boolean.class).optional().orElse(false);
    }

    /**
     * Einwilligung erteilen oder widerrufen; der Verlauf bleibt erhalten.
     *
     * @param kanal z. B. {@code Online}, {@code Chat}
     */
    public void setzen(String benutzerId, String code, boolean erteilt, String kanal) {
        String jetzt = zeit.jetztIso();
        ObjectNode e = jdbc.sql("select daten from einwilligung where benutzer_id = ? and code = ?").params(benutzerId, code)
                .query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).optional()
                .orElseGet(() -> {
                    ObjectNode n = json.createObjectNode().put("id", Ids.neu("ew")).put("benutzerId", benutzerId).put("code", code);
                    n.putArray("historie");
                    return n;
                });
        e.put("erteilt", erteilt);
        e.put("zeitpunkt", jetzt);
        ((ArrayNode) e.path("historie")).addObject().put("zeitpunkt", jetzt).put("erteilt", erteilt).put("kanal", kanal);
        jdbc.sql("""
                        insert into einwilligung (id, benutzer_id, code, daten) values (?, ?, ?, cast(? as jsonb))
                        on conflict (benutzer_id, code) do update set daten = excluded.daten""")
                .params(e.path("id").asString(), benutzerId, code, json.writeValueAsString(e)).update();
    }
}
