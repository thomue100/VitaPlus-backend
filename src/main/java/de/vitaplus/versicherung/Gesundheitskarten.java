package de.vitaplus.versicherung;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import de.vitaplus.anmeldung.Registriert;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.familie.FamilieRepository;
import de.vitaplus.familie.FamilienversicherungBeendet;
import de.vitaplus.gemeinsam.Ids;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Gesundheitskarten (Tabelle {@code gesundheitskarte}) als JSON-Dokument in derselben Form wie im API-Vertrag. Andere Module lesen
 * und ändern Karten nur hierüber.
 */
@Service
public class Gesundheitskarten {

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final FamilieRepository familie;

    public Gesundheitskarten(JdbcClient jdbc, JsonMapper json, FamilieRepository familie) {
        this.jdbc = jdbc;
        this.json = json;
        this.familie = familie;
    }

    public Optional<ObjectNode> finden(String id) {
        return jdbc.sql("select daten from gesundheitskarte where id = ?").param(id).query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).optional();
    }

    /** Karten der versicherten Person selbst (ohne die ihrer Angehörigen) */
    public List<ObjectNode> eigeneKarten(String benutzerId) {
        return jdbc.sql("select daten from gesundheitskarte where benutzer_id = ? and familienmitglied_id is null").param(benutzerId)
                .query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).list();
    }

    public void speichern(ObjectNode karte) {
        jdbc.sql("update gesundheitskarte set daten = cast(? as jsonb) where id = ?").params(json.writeValueAsString(karte), karte.path("id").asString()).update();
    }

    /** Neue Karte; gibt es die ID schon, bleibt die vorhandene unverändert. */
    public void anlegen(ObjectNode karte, String benutzerId, String familienmitgliedId) {
        jdbc.sql("insert into gesundheitskarte (id, benutzer_id, familienmitglied_id, daten) values (?, ?, ?, cast(? as jsonb)) on conflict do nothing")
                .params(karte.path("id").asString(), benutzerId, familienmitgliedId, json.writeValueAsString(karte)).update();
    }

    public void loeschen(String id) {
        jdbc.sql("delete from gesundheitskarte where id = ?").param(id).update();
    }

    /** Aktive Karten mit abgelaufener Gültigkeit als ABGELAUFEN markieren (Hintergrundverarbeitung) */
    public void abgelaufeneMarkieren(LocalDate heute) {
        jdbc.sql("""
                        update gesundheitskarte set daten = jsonb_set(daten, '{status}', '"ABGELAUFEN"')
                        where daten ->> 'status' = 'AKTIV' and daten ->> 'gueltigBis' < ?""")
                .param(heute.toString()).update();
    }

    /** Ende der Familienversicherung (Modul familie u. a.): Karten der Person sperren, keine Ersatzkarte */
    @EventListener
    public void familienversicherungBeendet(FamilienversicherungBeendet e) {
        jdbc.sql("""
                update gesundheitskarte set daten = daten || jsonb_build_object('status', 'GESPERRT', 'gesperrtAm', ?::text, 'sperrgrund', 'VERSICHERUNGSENDE')
                where familienmitglied_id = ? and daten->>'status' <> 'GESPERRT'""").params(e.endetAm(), e.familienmitgliedId()).update();
    }

    /**
     * Neuer Online-Zugang (Modul anmeldung): Karte des Mitglieds und die familienversicherten Angehörigen aus den Stammdaten mit
     * ihren Karten anlegen.
     */
    @EventListener
    public void registriert(Registriert e) {
        Benutzer b = e.benutzer();
        ObjectNode st = e.stammdaten();
        String nr = b.versichertennummer;
        ObjectNode karte = json.createObjectNode();
        karte.put("id", Ids.neu("k"));
        karte.put("benutzerId", b.id);
        karte.put("inhaber", b.vorname + " " + b.nachname);
        karte.put("kartennummer", "80276 " + nr.substring(1, 6) + " " + nr.substring(6) + "0 0");
        karte.put("gueltigBis", "2030-12-31");
        karte.put("status", "AKTIV");
        karte.put("fotoVorhanden", true);
        anlegen(karte, b.id, null);

        int i = 0;
        for (JsonNode f : st.path("familie")) {
            i++;
            String id = Ids.neu("f");
            String fnr = f.path("versichertennummer").asString();
            ObjectNode m = json.createObjectNode();
            m.put("id", id);
            m.put("hauptversicherterId", b.id);
            m.put("vorname", f.path("vorname").asString());
            m.put("nachname", f.path("nachname").asString());
            m.put("geburtsdatum", f.path("geburtsdatum").asString());
            m.put("geschlecht", "D");
            m.put("beziehung", f.path("beziehung").asString());
            m.put("status", "AKTIV");
            m.put("einkommenMonat", 0);
            m.put("inAusbildung", false);
            m.put("anderweitigVersichert", false);
            m.put("beantragtAm", st.path("mitgliedSeit").asString(b.profil.path("mitgliedSeit").asString()));
            m.put("versichertennummer", fnr);
            familie.anlegen(m);

            ObjectNode k = json.createObjectNode();
            k.put("id", "k" + id);
            k.put("benutzerId", b.id);
            k.put("familienmitgliedId", id);
            k.put("inhaber", m.path("vorname").asString() + " " + m.path("nachname").asString());
            k.put("kartennummer", "80276 " + fnr.substring(1, 6) + " " + fnr.substring(6) + "0 " + i);
            k.put("gueltigBis", "2030-12-31");
            k.put("status", "VERSENDET");
            k.put("fotoVorhanden", false);
            anlegen(k, b.id, id);
        }
    }
}
