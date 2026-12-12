package de.vitaplus.benutzer;

import java.time.LocalDate;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Stammdaten der Mitgliedschaften (Tabelle {@code stammdatensatz}): Mitglieder, die es bei der VitaPlus gibt, auch ohne
 * Online-Zugang. Die Registrierung prüft dagegen, die Sachbearbeitung legt neue Mitgliedschaften an.
 */
@Repository
public class Stammdaten {

    /** Eine Mitgliedschaft mit ihren Daten; {@code registriert}: es gibt schon einen Online-Zugang */
    public record Mitgliedschaft(String versichertennummer, boolean registriert, ObjectNode daten) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public Stammdaten(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public Optional<Mitgliedschaft> finden(String versichertennummer, LocalDate geburtsdatum) {
        return jdbc.sql("select registriert, daten from stammdatensatz where versichertennummer = ? and geburtsdatum = ?").params(versichertennummer, geburtsdatum)
                .query((rs, n) -> new Mitgliedschaft(versichertennummer, rs.getBoolean(1), (ObjectNode) json.readTree(rs.getString(2)))).optional();
    }

    public Optional<ObjectNode> daten(String versichertennummer) {
        return jdbc.sql("select daten from stammdatensatz where versichertennummer = ?").param(versichertennummer)
                .query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).optional();
    }

    public boolean vorhanden(String versichertennummer) {
        return jdbc.sql("select count(*) from stammdatensatz where versichertennummer = ?").param(versichertennummer).query(Long.class).single() > 0;
    }

    /** Neue Mitgliedschaft, noch ohne Online-Zugang */
    public void anlegen(String versichertennummer, LocalDate geburtsdatum, ObjectNode daten) {
        jdbc.sql("insert into stammdatensatz (versichertennummer, geburtsdatum, registriert, daten) values (?, ?, false, cast(? as jsonb))")
                .params(versichertennummer, geburtsdatum, json.writeValueAsString(daten)).update();
    }

    /** Online-Zugang eingerichtet bzw. (nach dem Löschen des Kontos) wieder möglich */
    /** Mitgliedschaften ohne Online-Zugang (für die Identifizierung bei der Registrierung) */
    public java.util.List<Mitgliedschaft> ohneZugang() {
        return jdbc.sql("select versichertennummer, daten from stammdatensatz where not registriert order by versichertennummer")
                .query((rs, n) -> new Mitgliedschaft(rs.getString(1), false, (ObjectNode) json.readTree(rs.getString(2)))).list();
    }

    public void registriert(String versichertennummer, boolean registriert) {
        jdbc.sql("update stammdatensatz set registriert = ? where versichertennummer = ?").params(registriert, versichertennummer).update();
    }
}
