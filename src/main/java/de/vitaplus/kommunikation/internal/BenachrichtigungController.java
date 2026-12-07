package de.vitaplus.kommunikation.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.Hintergrund;
import de.vitaplus.zugang.Zugang.NurRolle;

/** Glocke der Online-Geschäftsstelle und die leichtgewichtige Statusabfrage der geöffneten Anwendung. */
@RestController
@RequestMapping("/api")
public class BenachrichtigungController {

    public record Benachrichtigung(String id, String benutzerId, String zeitpunkt, String kategorie, String titel, String text, String link, boolean gelesen) {
    }

    private final JdbcClient jdbc;

    public BenachrichtigungController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    private List<Benachrichtigung> eigene(String benutzerId) {
        return jdbc.sql("select * from benachrichtigung where benutzer_id = ? order by zeitpunkt desc, id").param(benutzerId).query(this::zeile).list();
    }

    private Benachrichtigung zeile(ResultSet rs, int n) throws SQLException {
        return new Benachrichtigung(rs.getString("id"), rs.getString("benutzer_id"), rs.getString("zeitpunkt"), rs.getString("kategorie"),
                rs.getString("titel"), rs.getString("text"), rs.getString("link"), rs.getBoolean("gelesen"));
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/benachrichtigungen")
    public Map<String, Object> liste(@RequestParam(required = false) String kategorie, Anfragekontext k) {
        return uebersicht(k.angemeldet().id, kategorie);
    }

    private Map<String, Object> uebersicht(String benutzerId, String kategorie) {
        List<Benachrichtigung> l = eigene(benutzerId);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ungelesen", l.stream().filter(n -> !n.gelesen()).count());
        m.put("eintraege", l.stream().filter(n -> kategorie == null || kategorie.isEmpty() || kategorie.equals(n.kategorie())).limit(100).toList());
        return m;
    }

    @NurRolle("VERSICHERTER")
    @PutMapping("/benachrichtigungen/{id}/gelesen")
    @Transactional
    public Map<String, Object> gelesen(@PathVariable String id, Anfragekontext k) {
        String b = k.angemeldet().id;
        if ("alle".equals(id)) jdbc.sql("update benachrichtigung set gelesen = true where benutzer_id = ?").param(b).update();
        else jdbc.sql("update benachrichtigung set gelesen = true where benutzer_id = ? and id = ?").params(b, id).update();
        return uebersicht(b, null);
    }

    @NurRolle("VERSICHERTER")
    @DeleteMapping("/benachrichtigungen/{id}")
    @Transactional
    public Map<String, Object> loeschen(@PathVariable String id, Anfragekontext k) {
        String b = k.angemeldet().id;
        jdbc.sql("delete from benachrichtigung where benutzer_id = ? and id = ?").params(b, id).update();
        return uebersicht(b, null);
    }

    /** Glocke, Postfach-Zähler und neue Ereignisse seit dem letzten Stand; verlängert die Sitzung nicht. */
    @NurRolle("VERSICHERTER")
    @Hintergrund
    @GetMapping("/takt")
    public Map<String, Object> takt(@RequestParam(required = false) String seit, Anfragekontext k) {
        String b = k.angemeldet().id;
        String ab = seit == null ? "" : seit;
        List<Benachrichtigung> l = eigene(b);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ungelesen", l.stream().filter(n -> !n.gelesen()).count());
        m.put("postfachUngelesen", jdbc.sql("select count(*) from nachricht where benutzer_id = ? and daten ->> 'ordner' = 'EINGANG' and not cast(daten ->> 'gelesen' as boolean)")
                .param(b).query(Long.class).single());
        List<Benachrichtigung> neu = l.stream().filter(n -> !n.gelesen() && n.zeitpunkt().compareTo(ab) > 0)
                .sorted(Comparator.comparing(Benachrichtigung::zeitpunkt)).toList();
        m.put("neu", neu.subList(Math.max(0, neu.size() - 3), neu.size()));
        m.put("stand", l.stream().map(Benachrichtigung::zeitpunkt).filter(z -> z.compareTo(ab) > 0).max(String::compareTo).orElse(ab));
        return m;
    }
}
