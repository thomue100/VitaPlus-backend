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

import de.vitaplus.startdaten.internal.Testpersonen;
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

    private static final List<String> TABELLEN = List.of("startdaten_bereich", "kassenwahlmeldung", "zusatzbeitragsaenderung", "einmalformular", "einmal_zugang", "passkey", "webauthn_challenge", "faq", "glossar", "meldung", "feedback", "seitenaufruf", "fehlereintrag", "kursbuchung", "gesundheitsziel", "challengeteilnahme", "arztfavorit", "arbeitgebermeldung", "krankengeldzahlung", "einwilligung", "aenderungshistorie", "bonusmassnahme", "termin", "leistungsdatum", "vorgang", "pflegeakte", "beitragsbuchung", "zuzahlung", "dokument", "datei", "ausgehende_nachricht", "protokolleintrag", "benachrichtigung", "nachricht",
            "familienmitglied", "gesundheitskarte", "vollmacht", "epa_akte", "passwort_reset_token", "stammdatensatz", "sitzung", "benutzer",
            "systemzustand");

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final BenutzerRepository benutzer;
    private final PasswordEncoder passwoerter;
    private final java.util.Map<String, String> hashes = new java.util.concurrent.ConcurrentHashMap<>();
    private final de.vitaplus.anmeldung.Geheimnisse geheimnisse;
    private final de.vitaplus.gemeinsam.Zeit zeit;
    private final org.springframework.beans.factory.ObjectProvider<de.vitaplus.ausweis.Identitaetsanbieter> identitaet;

    /**
     * Schlüssel der Authenticator-App für die Testzugänge mit Zwei-Faktor-Anmeldung. Sie sind öffentlich (README), damit
     * Testende und Testwerkzeuge die Codes berechnen können – es sind erfundene Konten.
     */
    public static final java.util.Map<String, String> DEMO_TOTP = java.util.Map.of("u2", "VitaPlusDemo-Max-001", "s1", "VitaPlusDemo-Sabine1",
            "s2", "VitaPlusDemo-Kai-001", "s3", "VitaPlusDemo-Nicole1", "s4", "VitaPlusDemo-Oemer01", "a1", "VitaPlusDemo-Admin01");

    public StartdatenLader(JdbcClient jdbc, JsonMapper json, BenutzerRepository benutzer, PasswordEncoder passwoerter,
                           de.vitaplus.anmeldung.Geheimnisse geheimnisse, de.vitaplus.gemeinsam.Zeit zeit,
                           org.springframework.beans.factory.ObjectProvider<de.vitaplus.ausweis.Identitaetsanbieter> identitaet) {
        this.identitaet = identitaet;
        this.geheimnisse = geheimnisse;
        this.zeit = zeit;
        this.jdbc = jdbc;
        this.json = json;
        this.benutzer = benutzer;
        this.passwoerter = passwoerter;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) throws IOException {
        einrichten();
    }

    /** Lädt alle Bereiche der Startdaten, die im aktuellen Schema noch fehlen (neuer Mandant oder neue Bereiche nach einem Update). */
    @Transactional
    public void einrichten() throws IOException {
        List<String> geladen = jdbc.sql("select bereich from startdaten_bereich").query(String.class).list();
        JsonNode s = null;
        for (String bereich : BEREICHE) {
            if (geladen.contains(bereich)) continue;
            if (s == null) s = lesen();
            bereichLaden(s, bereich);
            LOG.info("Startdaten geladen: {} ({})", bereich, s.path("quelle").asString(""));
        }
    }

    /** Setzt den gesamten Datenbestand auf die Startdaten zurück. */
    @Transactional
    public void neuAufsetzen() throws IOException {
        jdbc.sql("truncate table " + String.join(", ", TABELLEN)).update();
        JsonNode s = lesen();
        for (String bereich : BEREICHE) bereichLaden(s, bereich);
    }

    private JsonNode lesen() throws IOException {
        try (InputStream in = new ClassPathResource("startdaten/startdaten.json").getInputStream()) {
            return json.readTree(in);
        }
    }

    /**
     * Startdaten in Bereichen, die nacheinander zum Java-Backend hinzukamen. Fehlt ein Bereich in einer bestehenden
     * Datenbank, wird er beim Start ergänzt.
     */
    private static final List<String> BEREICHE = List.of("benutzer", "authenticator-app", "vorgaenge", "benachrichtigungen", "konto", "versicherung", "gesundheit", "inhalte", "familienfaelle", "testausweise", "testpersonen");

    /**
     * Datenbestände aus der Zeit vor der Authenticator-App: Testzugänge mit zweitem Faktor bekommen ihre festen Schlüssel.
     * Läuft je Datenbestand einmal; vorhandene Schlüssel bleiben unberührt.
     */
    private void totpNachruesten() {
        DEMO_TOTP.forEach((id, totp) -> jdbc.sql("update benutzer set totp_geheimnis = ?, zwei_faktor_aktiv = true where id = ? and totp_geheimnis is null")
                .param(geheimnisse.verschluesseln(totp.getBytes(java.nio.charset.StandardCharsets.US_ASCII))).param(id).update());
    }

    private static final java.util.regex.Pattern RELATIV = java.util.regex.Pattern.compile("^@heute((?:[+-]\\d+[JMT])*)(?: (\\d{2}:\\d{2}))?$");
    private static final java.util.regex.Pattern TEIL = java.util.regex.Pattern.compile("([+-])(\\d+)([JMT])");

    /** „@heute-24J-10M+5T“ (optional „ 10:15“) zum Datum relativ zu heute – wie relativesDatum der Simulation */
    static String relativesDatum(String wert, LocalDate heute) {
        java.util.regex.Matcher m = RELATIV.matcher(wert);
        if (!m.matches()) return wert;
        LocalDate d = heute;
        java.util.regex.Matcher t = TEIL.matcher(m.group(1));
        while (t.find()) {
            int n = Integer.parseInt(t.group(2)) * ("-".equals(t.group(1)) ? -1 : 1);
            d = switch (t.group(3)) {
                case "J" -> d.plusMonths(12L * n);
                case "M" -> d.plusMonths(n);
                default -> d.plusDays(n);
            };
        }
        return m.group(2) != null ? d + "T" + m.group(2) + ":00" : d.toString();
    }

    private JsonNode aufloesen(JsonNode w, LocalDate heute) {
        if (w.isString() && w.stringValue().startsWith("@heute")) return json.getNodeFactory().stringNode(relativesDatum(w.stringValue(), heute));
        if (w.isArray()) {
            tools.jackson.databind.node.ArrayNode a = json.createArrayNode();
            for (JsonNode x : w) a.add(aufloesen(x, heute));
            return a;
        }
        if (w.isObject()) {
            ObjectNode o = json.createObjectNode();
            w.properties().forEach(e -> o.set(e.getKey(), aufloesen(e.getValue(), heute)));
            return o;
        }
        return w;
    }

    /** Testfälle zur Familienversicherung (familienfaelle.json, dieselbe Datei wie in der Simulation), relativ zum heutigen Datum. */
    private void familienfaelleLaden() {
        JsonNode f;
        try (InputStream in = new ClassPathResource("startdaten/familienfaelle.json").getInputStream()) {
            f = aufloesen(json.readTree(in), zeit.heute());
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        for (JsonNode b : f.path("benutzer")) benutzer.anlegen(benutzerAus((ObjectNode) b));
        for (JsonNode a : f.path("familieAendern")) {
            jdbc.sql("update familienmitglied set daten = daten || cast(? as jsonb) where id = ?").params(json.writeValueAsString(a), a.path("id").asString()).update();
        }
        vorgaengeLaden(f);
        for (JsonNode k : f.path("karten")) {
            jdbc.sql("insert into gesundheitskarte (id, benutzer_id, familienmitglied_id, daten) values (?, ?, ?, cast(? as jsonb)) on conflict do nothing")
                    .params(k.path("id").asString(), k.path("benutzerId").asString(), k.path("familienmitgliedId").asString(), json.writeValueAsString(k)).update();
        }
    }

    /** Weitere Testpersonen mit zwei Jahren Vorgeschichte (siehe {@link Testpersonen}), dazu ihre Testausweise */
    private void testpersonenLaden() {
        JsonNode t = new Testpersonen(json, zeit.heute()).erzeugen();
        for (JsonNode b : t.path("benutzer")) {
            if (benutzer.nachId(b.path("id").asString()).isPresent()) return;
        }
        for (JsonNode b : t.path("benutzer")) benutzer.anlegen(benutzerAus((ObjectNode) b));
        for (JsonNode e : t.path("epa")) {
            jdbc.sql("insert into epa_akte (benutzer_id, gesundheits_id, daten) values (?, ?, cast(? as jsonb)) on conflict do nothing")
                    .params(e.path("benutzerId").asString(), e.path("gesundheitsId").asString("KEINE"), json.writeValueAsString(e)).update();
        }
        for (JsonNode v : t.path("vollmachten")) {
            jdbc.sql("insert into vollmacht (id, benutzer_id, email, status, online_zugriff, daten) values (?, ?, ?, ?, ?, cast(? as jsonb)) on conflict do nothing")
                    .params(v.path("id").asString(), v.path("benutzerId").asString(), v.path("email").asString(""), v.path("status").asString(),
                            v.path("onlineZugriff").asBoolean(), json.writeValueAsString(v)).update();
        }
        vorgaengeLaden(t);
        dokumenteLaden(t, "leistungsdaten", "leistungsdatum");
        dokumenteLaden(t, "arbeitgebermeldungen", "arbeitgebermeldung");
        dokumenteLaden(t, "bonus", "bonusmassnahme");
        for (JsonNode k : t.path("karten")) {
            jdbc.sql("insert into gesundheitskarte (id, benutzer_id, familienmitglied_id, daten) values (?, ?, ?, cast(? as jsonb)) on conflict do nothing")
                    .params(k.path("id").asString(), k.path("benutzerId").asString(),
                            k.hasNonNull("familienmitgliedId") ? k.path("familienmitgliedId").asString() : null, json.writeValueAsString(k)).update();
        }
        identitaet.getObject().testausweiseAnlegen();
    }

    private void bereichLaden(JsonNode s, String bereich) {
        switch (bereich) {
            case "benutzer" -> benutzerLaden(s);
            case "authenticator-app" -> totpNachruesten();
            case "familienfaelle" -> familienfaelleLaden();
            case "testausweise" -> identitaet.getObject().testausweiseAnlegen();
            case "testpersonen" -> testpersonenLaden();
            case "vorgaenge" -> vorgaengeLaden(s);
            case "benachrichtigungen" -> benachrichtigungenLaden(s);
            case "konto" -> kontoLaden(s);
            case "gesundheit" -> gesundheitLaden(s);
            case "inhalte" -> inhalteLaden(s);
            case "versicherung" -> {
                dokumenteLaden(s, "leistungsdaten", "leistungsdatum");
                dokumenteLaden(s, "arbeitgebermeldungen", "arbeitgebermeldung");
                dokumenteLaden(s, "krankengeldZahlungen", "krankengeldzahlung");
            }
            default -> throw new IllegalArgumentException(bereich);
        }
        jdbc.sql("insert into startdaten_bereich (bereich) values (?) on conflict do nothing").param(bereich).update();
    }

    private void benutzerLaden(JsonNode s) {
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
                            values (?, ?, ?, ?, ?, ?, ?, cast(? as jsonb)) on conflict do nothing""")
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

    /** Einwilligungen, Änderungshistorie und Sicherheitsprotokoll. */
    private void kontoLaden(JsonNode s) {
        for (JsonNode e : s.path("einwilligungen")) {
            jdbc.sql("insert into einwilligung (id, benutzer_id, code, daten) values (?, ?, ?, cast(? as jsonb)) on conflict do nothing")
                    .params(e.path("id").asString(), e.path("benutzerId").asString(), e.path("code").asString(), json.writeValueAsString(e)).update();
        }
        for (JsonNode h : s.path("aenderungshistorie")) {
            jdbc.sql("insert into aenderungshistorie (id, benutzer_id, zeitpunkt, daten) values (?, ?, ?, cast(? as jsonb)) on conflict do nothing")
                    .params(h.path("id").asString(), h.path("benutzerId").asString(), h.path("zeitpunkt").asString(), json.writeValueAsString(h)).update();
        }
        for (JsonNode p : s.path("protokoll")) {
            jdbc.sql("""
                            insert into protokolleintrag (id, benutzer_id, akteur_id, zeitpunkt, ereignis, details, geraet, stufe)
                            values (?, ?, ?, ?, ?, ?, ?, ?) on conflict do nothing""")
                    .params(p.path("id").asString(), p.hasNonNull("benutzerId") ? p.path("benutzerId").asString() : null,
                            p.hasNonNull("akteurId") ? p.path("akteurId").asString() : null, p.path("zeitpunkt").asString(), p.path("ereignis").asString(),
                            p.path("details").asString(""), p.hasNonNull("geraet") ? p.path("geraet").asString() : null, p.path("stufe").asString("INFO"))
                    .update();
        }
    }

    /** Bonusprogramm, Termine, Kurse, Ziele, Challenges und Arzt-Favoriten. */
    private void gesundheitLaden(JsonNode s) {
        dokumenteLaden(s, "bonus", "bonusmassnahme");
        dokumenteLaden(s, "termine", "termin");
        dokumenteLaden(s, "gesundheitsziele", "gesundheitsziel");
        for (JsonNode k : s.path("kursbuchungen")) {
            jdbc.sql("insert into kursbuchung (id, benutzer_id, kurs_id, daten) values (?, ?, ?, cast(? as jsonb)) on conflict do nothing")
                    .params(k.path("id").asString(), k.path("benutzerId").asString(), k.path("kursId").asString(), json.writeValueAsString(k)).update();
        }
        for (JsonNode c : s.path("challengeTeilnahmen")) {
            jdbc.sql("insert into challengeteilnahme (benutzer_id, challenge_id, daten) values (?, ?, cast(? as jsonb)) on conflict do nothing")
                    .params(c.path("benutzerId").asString(), c.path("challengeId").asString(), json.writeValueAsString(c)).update();
        }
        for (var e : s.path("arztFavoriten").properties()) {
            int i = 0;
            for (JsonNode a : e.getValue()) {
                jdbc.sql("insert into arztfavorit (benutzer_id, arzt_id, position) values (?, ?, ?) on conflict do nothing").params(e.getKey(), a.asString(), i++).update();
            }
        }
    }

    /** Hilfe-Inhalte (FAQ, Glossar, Meldungen) und Feedback. */
    private void inhalteLaden(JsonNode s) {
        JsonNode i = s.path("inhalte");
        for (JsonNode f : i.path("faq")) {
            jdbc.sql("insert into faq (id, daten) values (?, cast(? as jsonb)) on conflict do nothing").params(f.path("id").asString(), json.writeValueAsString(f)).update();
        }
        for (JsonNode g : i.path("glossar")) {
            jdbc.sql("insert into glossar (begriff, erklaerung) values (?, ?) on conflict do nothing")
                    .params(g.path("begriff").asString(), g.path("erklaerung").asString()).update();
        }
        for (JsonNode m : i.path("meldungen")) {
            jdbc.sql("insert into meldung (id, daten) values (?, cast(? as jsonb)) on conflict do nothing").params(m.path("id").asString(), json.writeValueAsString(m)).update();
        }
        for (JsonNode f : s.path("feedback")) {
            jdbc.sql("insert into feedback (id, daten) values (?, cast(? as jsonb)) on conflict do nothing").params(f.path("id").asString(), json.writeValueAsString(f)).update();
        }
    }

    /** Glocke und Gesundheitskarten. */
    private void benachrichtigungenLaden(JsonNode s) {
        for (JsonNode n : s.path("benachrichtigungen")) {
            jdbc.sql("""
                            insert into benachrichtigung (id, benutzer_id, zeitpunkt, kategorie, titel, text, link, gelesen)
                            values (?, ?, ?, ?, ?, ?, ?, ?) on conflict do nothing""")
                    .params(n.path("id").asString(), n.path("benutzerId").asString(), n.path("zeitpunkt").asString(), n.path("kategorie").asString(),
                            n.path("titel").asString(), n.path("text").asString(), n.hasNonNull("link") ? n.path("link").asString() : null,
                            n.path("gelesen").asBoolean())
                    .update();
        }
        for (JsonNode k : s.path("karten")) {
            jdbc.sql("insert into gesundheitskarte (id, benutzer_id, familienmitglied_id, daten) values (?, ?, ?, cast(? as jsonb)) on conflict do nothing")
                    .params(k.path("id").asString(), k.path("benutzerId").asString(),
                            k.hasNonNull("familienmitgliedId") ? k.path("familienmitgliedId").asString() : null, json.writeValueAsString(k))
                    .update();
        }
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
        // Gleiche Testpasswörter in jedem Mandanten: Hash nur einmal je Passwort berechnen
        b.passwortHash = hashes.computeIfAbsent(o.path("passwort").asString(), passwoerter::encode);
        b.versichertennummer = o.hasNonNull("versichertennummer") ? o.path("versichertennummer").asString() : null;
        b.vorname = o.path("vorname").asString();
        b.nachname = o.path("nachname").asString();
        b.geburtsdatum = LocalDate.parse(o.path("geburtsdatum").asString());
        b.konto = o.path("konto").asString("AKTIV");
        b.gesperrt = o.path("gesperrt").asBoolean();
        b.fehlversuche = o.path("fehlversuche").asInt();
        String totp = DEMO_TOTP.get(b.id);
        b.zweiFaktorAktiv = totp != null;
        if (totp != null) b.totpGeheimnis = geheimnisse.verschluesseln(totp.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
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
