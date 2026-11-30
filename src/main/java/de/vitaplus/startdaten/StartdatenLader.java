package de.vitaplus.startdaten;

import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Füllt eine leere Datenbank mit den Startdaten der Simulation ({@code startdaten/startdaten.json}),
 * damit Testzugänge und Benutzer-IDs in beiden Backends gleich sind.
 */
@Component
public class StartdatenLader implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(StartdatenLader.class);

    /** Felder mit eigener Spalte; alles andere bleibt im Profil-Dokument. */
    private static final List<String> SPALTENFELDER = List.of("id", "rolle", "email", "passwort", "versichertennummer", "vorname", "nachname",
            "geburtsdatum", "konto", "gesperrt", "fehlversuche", "zweiFaktorAktiv", "zweiFaktorCode", "aktivierungscode", "letzterLogin",
            "passwortGeaendertAm", "bekannteGeraete");

    private static final List<String> TABELLEN = List.of("vorgang", "pflegeakte", "beitragsbuchung", "zuzahlung", "dokument", "datei", "ausgehende_nachricht", "protokolleintrag", "benachrichtigung", "nachricht",
            "familienmitglied", "gesundheitskarte", "vollmacht", "epa_akte", "passwort_reset_token", "stammdatensatz", "sitzung", "benutzer",
            "systemzustand");

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final BenutzerRepository benutzer;
    private final PasswordEncoder passwoerter;

    public StartdatenLader(JdbcClient jdbc, JsonMapper json, BenutzerRepository benutzer, PasswordEncoder passwoerter) {
        this.jdbc = jdbc;
        this.json = json;
        this.benutzer = benutzer;
        this.passwoerter = passwoerter;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) throws IOException {
        if (jdbc.sql("select count(*) from systemzustand").query(Long.class).single() == 0) {
            laden();
        } else if (jdbc.sql("select count(*) from vorgang").query(Long.class).single() == 0) {
            // Bestand aus der Zeit vor der Umstellung der Vorgänge: neue Bereiche aus den Startdaten ergänzen
            vorgaengeLaden(lesen());
            LOG.info("Startdaten ergänzt: Familie, Vorgänge und Nachrichten");
        }
    }

    /** Setzt den gesamten Datenbestand auf die Startdaten zurück. */
    @Transactional
    public void neuAufsetzen() throws IOException {
        jdbc.sql("truncate table " + String.join(", ", TABELLEN)).update();
        laden();
    }

    private JsonNode lesen() throws IOException {
        try (InputStream in = new ClassPathResource("startdaten/startdaten.json").getInputStream()) {
            return json.readTree(in);
        }
    }

    private void laden() throws IOException {
        JsonNode s = lesen();
        JsonNode sys = s.path("system");
        jdbc.sql("insert into systemzustand (id, wartungsmodus, wartungstext, version, stoerung) values (1, ?, ?, ?, ?)")
                .params(sys.path("wartungsmodus").asBoolean(), sys.path("wartungstext").asString(), sys.path("version").asString(),
                        sys.path("stoerung").asBoolean())
                .update();
        for (JsonNode b : s.path("benutzer")) benutzer.anlegen(benutzerAus((ObjectNode) b));
        for (JsonNode st : s.path("stammdaten")) {
            jdbc.sql("insert into stammdatensatz (versichertennummer, geburtsdatum, registriert, daten) values (?, ?, ?, cast(? as jsonb))")
                    .params(st.path("versichertennummer").asString(), LocalDate.parse(st.path("geburtsdatum").asString()),
                            st.path("registriert").asBoolean(), json.writeValueAsString(st))
                    .update();
        }
        for (JsonNode e : s.path("epa")) {
            jdbc.sql("insert into epa_akte (benutzer_id, gesundheits_id, daten) values (?, ?, cast(? as jsonb))")
                    .params(e.path("benutzerId").asString(), e.path("gesundheitsId").asString("KEINE"), json.writeValueAsString(e)).update();
        }
        for (JsonNode v : s.path("vollmachten")) {
            jdbc.sql("insert into vollmacht (id, benutzer_id, email, status, online_zugriff, daten) values (?, ?, ?, ?, ?, cast(? as jsonb))")
                    .params(v.path("id").asString(), v.path("benutzerId").asString(), v.path("email").asString(""), v.path("status").asString(),
                            v.path("onlineZugriff").asBoolean(), json.writeValueAsString(v))
                    .update();
        }
        vorgaengeLaden(s);
        LOG.info("Startdaten geladen: {} Benutzer ({})", s.path("benutzer").size(), s.path("quelle").asString(""));
    }

    /** Familie, Vorgänge und Postfach – die Grundlage des Bereichs Vorgänge, Anträge und Formulare. */
    private void vorgaengeLaden(JsonNode s) {
        for (JsonNode f : s.path("familie")) {
            jdbc.sql("insert into familienmitglied (id, hauptversicherter_id, daten) values (?, ?, cast(? as jsonb)) on conflict do nothing")
                    .params(f.path("id").asString(), f.path("hauptversicherterId").asString(), json.writeValueAsString(f)).update();
        }
        for (JsonNode v : s.path("vorgaenge")) {
            jdbc.sql("""
                            insert into vorgang (id, vorgangsnummer, benutzer_id, typ, status, erstellt_am, geaendert_am, daten)
                            values (?, ?, ?, ?, ?, ?, ?, cast(? as jsonb))""")
                    .params(v.path("id").asString(), v.path("vorgangsnummer").asString(), v.path("benutzerId").asString(), v.path("typ").asString(),
                            v.path("status").asString(), v.path("erstelltAm").asString(), v.path("geaendertAm").asString(), json.writeValueAsString(v))
                    .update();
        }
        for (JsonNode n : s.path("nachrichten")) {
            jdbc.sql("insert into nachricht (id, benutzer_id, datum, daten) values (?, ?, ?, cast(? as jsonb)) on conflict do nothing")
                    .params(n.path("id").asString(), n.path("benutzerId").asString(), n.path("datum").asString(), json.writeValueAsString(n)).update();
        }
        dokumenteLaden(s, "pflege", "pflegeakte");
        dokumenteLaden(s, "beitragskonto", "beitragsbuchung");
        dokumenteLaden(s, "zuzahlungen", "zuzahlung");
        dokumenteLaden(s, "dokumente", "dokument");
    }

    /** Einträge mit id und benutzerId als JSON-Dokument in eine Tabelle (id, benutzer_id, daten). */
    private void dokumenteLaden(JsonNode s, String bereich, String tabelle) {
        for (JsonNode e : s.path(bereich)) {
            jdbc.sql("insert into " + tabelle + " (id, benutzer_id, daten) values (?, ?, cast(? as jsonb)) on conflict do nothing")
                    .params(e.path("id").asString(), e.path("benutzerId").asString(), json.writeValueAsString(e)).update();
        }
    }

    private Benutzer benutzerAus(ObjectNode o) {
        Benutzer b = new Benutzer();
        b.id = o.path("id").asString();
        b.rolle = o.path("rolle").asString();
        b.email = o.path("email").asString();
        b.passwortHash = passwoerter.encode(o.path("passwort").asString());
        b.versichertennummer = o.hasNonNull("versichertennummer") ? o.path("versichertennummer").asString() : null;
        b.vorname = o.path("vorname").asString();
        b.nachname = o.path("nachname").asString();
        b.geburtsdatum = LocalDate.parse(o.path("geburtsdatum").asString());
        b.konto = o.path("konto").asString("AKTIV");
        b.gesperrt = o.path("gesperrt").asBoolean();
        b.fehlversuche = o.path("fehlversuche").asInt();
        b.zweiFaktorAktiv = o.path("zweiFaktorAktiv").asBoolean();
        b.zweiFaktorCode = o.path("zweiFaktorCode").asString("000000");
        b.aktivierungscode = o.hasNonNull("aktivierungscode") ? o.path("aktivierungscode").asString() : null;
        b.letzterLogin = o.hasNonNull("letzterLogin") ? o.path("letzterLogin").asString() : null;
        b.passwortGeaendertAm = o.hasNonNull("passwortGeaendertAm") ? o.path("passwortGeaendertAm").asString() : null;
        b.bekannteGeraete = new ArrayList<>();
        o.path("bekannteGeraete").forEach(g -> b.bekannteGeraete.add(g.asString()));
        ObjectNode profil = o.deepCopy();
        SPALTENFELDER.forEach(profil::remove);
        b.profil = profil;
        return b;
    }
}
