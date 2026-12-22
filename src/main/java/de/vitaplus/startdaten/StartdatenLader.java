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
 * Füllt eine leere Datenbank mit den Startdaten ({@code startdaten/startdaten.json}): Testzugänge, Beispielvorgänge und
 * Inhalte für die Demo.
 */
@Component
public class StartdatenLader implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(StartdatenLader.class);

    /** Felder mit eigener Spalte; alles andere bleibt im Profil-Dokument. */
    private static final List<String> SPALTENFELDER = List.of("id", "rolle", "email", "passwort", "versichertennummer", "vorname", "nachname",
            "geburtsdatum", "konto", "gesperrt", "fehlversuche", "zweiFaktorAktiv", "zweiFaktorCode", "aktivierungscode", "letzterLogin",
            "passwortGeaendertAm", "bekannteGeraete");

    private static final List<String> TABELLEN = List.of("startdaten_bereich", "ki_vorschlag", "ki_modell", "ki_beispiel", "kontakt_dokument", "wissensluecke", "berichtsstand", "berichtsabo", "berichtsdashboard", "kampagnenversand", "kampagne", "kommunikationsvorlage", "kommunikationsstrecke", "werbewiderspruch", "zufriedenheitsbefragung", "gespraechsbewertung", "servicekennzahl", "mitarbeiterprofil", "serviceteam", "wissensartikel", "servicevorgang", "vorgangsart", "vorgangsworkflow", "eskalationsregel", "kundenkontakt", "rueckruf", "kundenhinweis", "kundenabgleich", "kundenservice_einstellung", "portal_benachrichtigung", "portal_nachricht", "portal_kenntnisnahme", "portal_dokument", "portal_token", "verguetung_einstellung", "abrechnung", "verguetungsbuchung", "vermittlung", "verguetungsmodell", "partner_protokoll", "partner_betreuung", "vermittler", "partner", "partnertyp", "lead_ereignis", "lead", "kassenwahlmeldung", "zusatzbeitragsaenderung", "einmalformular", "einmal_zugang", "passkey", "webauthn_challenge", "faq", "glossar", "meldung", "feedback", "seitenaufruf", "fehlereintrag", "kursbuchung", "gesundheitsziel", "challengeteilnahme", "arztfavorit", "arbeitgebermeldung", "krankengeldzahlung", "einwilligung", "aenderungshistorie", "bonusmassnahme", "termin", "leistungsdatum", "vorgang", "pflegeakte", "beitragsbuchung", "zuzahlung", "dokument", "datei", "ausgehende_nachricht", "protokolleintrag", "benachrichtigung", "nachricht",
            "familienmitglied", "gesundheitskarte", "vollmacht", "epa_akte", "passwort_reset_token", "stammdatensatz", "sitzung", "benutzer",
            "systemzustand");

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final BenutzerRepository benutzer;
    private final PasswordEncoder passwoerter;
    private final java.util.Map<String, String> hashes = new java.util.concurrent.ConcurrentHashMap<>();
    private final de.vitaplus.anmeldung.Geheimnisse geheimnisse;
    private final de.vitaplus.gemeinsam.Zeit zeit;
    private final org.springframework.beans.factory.ObjectProvider<de.vitaplus.datenschutz.Betroffenenanfragen> anfragen;
    private final org.springframework.beans.factory.ObjectProvider<de.vitaplus.datenschutz.Zugriffsueberwachung> zugriffe;
    private final org.springframework.beans.factory.ObjectProvider<de.vitaplus.ausweis.Identitaetsanbieter> identitaet;

    /**
     * Schlüssel der Authenticator-App für die Testzugänge mit Zwei-Faktor-Anmeldung. Sie sind öffentlich (README), damit
     * Testende und Testwerkzeuge die Codes berechnen können – es sind erfundene Konten.
     */
    public static final java.util.Map<String, String> DEMO_TOTP = java.util.Map.ofEntries(java.util.Map.entry("u2", "VitaPlusDemo-Max-001"),
            java.util.Map.entry("s1", "VitaPlusDemo-Sabine1"), java.util.Map.entry("s2", "VitaPlusDemo-Kai-001"), java.util.Map.entry("s3", "VitaPlusDemo-Nicole1"),
            java.util.Map.entry("s4", "VitaPlusDemo-Oemer01"), java.util.Map.entry("a1", "VitaPlusDemo-Admin01"),
            java.util.Map.entry("v1", "VitaPlusDemo-Lena-01"), java.util.Map.entry("v2", "VitaPlusDemo-Tobias1"), java.util.Map.entry("v3", "VitaPlusDemo-Miriam1"),
            java.util.Map.entry("v4", "VitaPlusDemo-Jan-001"), java.util.Map.entry("v5", "VitaPlusDemo-Petra01"),
            java.util.Map.entry("pb1", "VitaPlusDemo-Svenja1"), java.util.Map.entry("pb2", "VitaPlusDemo-Malte01"), java.util.Map.entry("co1", "VitaPlusDemo-Hanna01"),
            java.util.Map.entry("co2", "VitaPlusDemo-Robert1"), java.util.Map.entry("au1", "VitaPlusDemo-Ingrid1"),
            java.util.Map.entry("ab1", "VitaPlusDemo-Katrin1"), java.util.Map.entry("ab2", "VitaPlusDemo-Oliver1"),
            java.util.Map.entry("pp1", "VitaPlusDemo-Claudia"), java.util.Map.entry("pv1", "VitaPlusDemo-Stefan1"), java.util.Map.entry("pp2", "VitaPlusDemo-PetraL1"),
            java.util.Map.entry("pp3", "VitaPlusDemo-RicoN01"), java.util.Map.entry("kb1", "VitaPlusDemo-Lisa-01"),
            java.util.Map.entry("kb2", "VitaPlusDemo-Deniz01"), java.util.Map.entry("sc1", "VitaPlusDemo-Mona-01"),
            java.util.Map.entry("tl1", "VitaPlusDemo-Thomas1"), java.util.Map.entry("ca1", "VitaPlusDemo-Carina1"),
            java.util.Map.entry("wr1", "VitaPlusDemo-Jana-01"), java.util.Map.entry("bm1", "VitaPlusDemo-Krause1"),
            java.util.Map.entry("mk1", "VitaPlusDemo-Vanessa"), java.util.Map.entry("vc1", "VitaPlusDemo-Nora-01"),
            java.util.Map.entry("ds1", "VitaPlusDemo-Eva-001"));

    public StartdatenLader(JdbcClient jdbc, JsonMapper json, BenutzerRepository benutzer, PasswordEncoder passwoerter,
                           de.vitaplus.anmeldung.Geheimnisse geheimnisse, de.vitaplus.gemeinsam.Zeit zeit,
                           org.springframework.beans.factory.ObjectProvider<de.vitaplus.ausweis.Identitaetsanbieter> identitaet,
                           org.springframework.beans.factory.ObjectProvider<de.vitaplus.datenschutz.Betroffenenanfragen> anfragen,
                           org.springframework.beans.factory.ObjectProvider<de.vitaplus.datenschutz.Zugriffsueberwachung> zugriffe) {
        this.anfragen = anfragen;
        this.zugriffe = zugriffe;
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
    private static final List<String> BEREICHE = List.of("benutzer", "authenticator-app", "vorgaenge", "benachrichtigungen", "konto", "versicherung", "gesundheit", "inhalte", "familienfaelle", "testausweise", "testpersonen", "anhaenge", "vertrieb", "partnerzugaenge", "partner", "verguetungszugaenge", "verguetung", "portalzugaenge", "portal", "kundenservicezugaenge", "kundenservice", "vorgangszugaenge", "vorgangsmanagement", "wissenszugaenge", "wissen", "servicecenter", "beschwerdezugaenge", "beschwerden", "marketingzugaenge", "marketing", "reportingzugaenge", "reporting", "datenschutzzugaenge", "datenschutz", "datenschutzzugriffe");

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

    /** „@heute-24J-10M+5T“ (optional „ 10:15“) zum Datum relativ zu heute */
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

    /** Testfälle zur Familienversicherung (familienfaelle.json), relativ zum heutigen Datum. */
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

    /**
     * VitaSale: Zugänge des Vertriebs (mit Authenticator-App) und Leads über alle Quellen und Status, relativ zum heutigen Datum
     * ({@code startdaten/vertrieb.json}). Dazu die Mitgliedsanträge, aus denen Web-Leads stammen.
     */
    private void vertriebLaden() {
        JsonNode f;
        try (InputStream in = new ClassPathResource("startdaten/vertrieb.json").getInputStream()) {
            f = aufloesen(json.readTree(in), zeit.heute());
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        for (JsonNode b : f.path("benutzer")) {
            if (benutzer.nachId(b.path("id").asString()).isPresent()) continue;
            benutzer.anlegen(benutzerAus((ObjectNode) b));
        }
        vorgaengeLaden(f);
        int nr = 1001;
        for (JsonNode l : f.path("leads")) {
            ObjectNode lead = ((ObjectNode) l).deepCopy();
            JsonNode historie = lead.remove("historie");
            lead.put("nummer", "L-" + nr++);
            if (!lead.has("notizen")) lead.putArray("notizen");
            if (!lead.has("geaendertAm")) lead.put("geaendertAm", lead.path("erstelltAm").asString());
            String wv = lead.path("wiedervorlage").path("datum").asString("");
            jdbc.sql("""
                    insert into lead (id, nummer, status, zustaendig_id, gebiet, quelle, vorgang_id, einladung, wiedervorlage, erstellt, daten)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb)) on conflict do nothing""")
                    .params(lead.path("id").asString(), lead.path("nummer").asString(), lead.path("status").asString(), lead.path("zustaendigId").asString(null),
                            lead.path("gebiet").asString(null), lead.path("quelle").asString(), lead.path("vorgangId").asString(null),
                            lead.path("einladung").path("token").asString(null), wv.isEmpty() ? null : LocalDate.parse(wv),
                            java.sql.Timestamp.from(java.time.Instant.ofEpochMilli(zeit.millis(lead.path("erstelltAm").asString()))), json.writeValueAsString(lead))
                    .update();
            for (JsonNode e : historie == null ? json.createArrayNode() : historie) {
                jdbc.sql("insert into lead_ereignis (lead_id, zeitpunkt, daten) values (?, ?, cast(? as jsonb))")
                        .params(lead.path("id").asString(), java.sql.Timestamp.from(java.time.Instant.ofEpochMilli(zeit.millis(e.path("zeitpunkt").asString()))),
                                json.writeValueAsString(e))
                        .update();
            }
        }
    }

    /**
     * VitaSale Partnermanagement ({@code startdaten/partner.json}): Partnertypen, Partner über den ganzen Lebenszyklus, Vermittler,
     * Betreuung, Nachweise und Verträge als Beispiel-PDF, das Protokoll als Hash-Kette und die Zuordnung bestehender Vermittler-Leads.
     */
    private void partnerLaden() {
        JsonNode f;
        try (InputStream in = new ClassPathResource("startdaten/partner.json").getInputStream()) {
            f = aufloesen(json.readTree(in), zeit.heute());
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        int i = 1;
        for (JsonNode t : f.path("typen")) {
            jdbc.sql("insert into partnertyp (schluessel, reihenfolge, daten) values (?, ?, cast(? as jsonb)) on conflict do nothing")
                    .params(t.path("schluessel").asString(), i++, json.writeValueAsString(t)).update();
        }
        for (JsonNode d : f.path("dateien")) {
            byte[] inhalt = de.vitaplus.gemeinsam.PdfSchreiber.erzeugen(d.path("titel").asString(),
                    List.of("", "Beispieldokument der VitaPlus-Demo (Partnermanagement)", "", "Hochgeladen am " + deutschesDatum(d.path("hochgeladenAm").asString())));
            jdbc.sql("""
                            insert into datei (id, name, groesse_bytes, mime_type, hochgeladen_am, benutzer_id, inhalt, pruefsumme)
                            values (?, ?, ?, 'application/pdf', ?, null, ?, ?) on conflict do nothing""")
                    .params(d.path("id").asString(), d.path("name").asString(), inhalt.length, d.path("hochgeladenAm").asString() + "T09:00:00", inhalt,
                            de.vitaplus.gemeinsam.Hash.sha256(inhalt))
                    .update();
        }
        for (JsonNode p : f.path("partner")) {
            String ende = de.vitaplus.vertrieb.Partnerregeln.gueltigerVertrag(p).flatMap(de.vitaplus.vertrieb.Partnerregeln::wirksamesEnde).map(LocalDate::toString).orElse(null);
            ObjectNode o = ((ObjectNode) p).deepCopy();
            if (ende != null) o.put("vertragsende", ende);
            jdbc.sql("insert into partner (id, status, typ, region, betreuer_id, vertragsende, erstellt, daten) values (?, ?, ?, ?, ?, ?, ?, cast(? as jsonb)) on conflict do nothing")
                    .params(o.path("id").asString(), o.path("status").asString(), o.path("typ").asString(), o.path("region").asString(null), o.path("betreuerId").asString(null),
                            ende == null ? null : LocalDate.parse(ende), zeitstempel(o.path("erstelltAm").asString()), json.writeValueAsString(o))
                    .update();
        }
        for (JsonNode v : f.path("vermittler")) {
            jdbc.sql("insert into vermittler (id, partner_id, status, erstellt, daten) values (?, ?, ?, ?, cast(? as jsonb)) on conflict do nothing")
                    .params(v.path("id").asString(), v.path("partnerId").asString(), v.path("status").asString(), zeitstempel(v.path("erstelltAm").asString()),
                            json.writeValueAsString(v))
                    .update();
        }
        for (JsonNode b : f.path("betreuung")) {
            ObjectNode o = ((ObjectNode) b).deepCopy();
            String partnerId = o.remove("partnerId").asString();
            String faellig = o.path("faellig").asString("");
            jdbc.sql("insert into partner_betreuung (partner_id, zeitpunkt, faellig, daten) values (?, ?, ?, cast(? as jsonb))")
                    .params(partnerId, zeitstempel(o.path("zeitpunkt").asString()), faellig.isEmpty() ? null : LocalDate.parse(faellig), json.writeValueAsString(o)).update();
        }
        // Protokoll in zeitlicher Reihenfolge an die Kette anhängen
        List<JsonNode> eintraege = new ArrayList<>();
        f.path("protokoll").forEach(eintraege::add);
        eintraege.sort(java.util.Comparator.comparing(e -> e.path("zeitpunkt").asString()));
        jdbc.sql("lock table partner_protokoll in exclusive mode").update();
        String vorher = jdbc.sql("select hash from partner_protokoll order by nr desc limit 1").query(String.class).optional()
                .orElse(de.vitaplus.vertrieb.Partnerregeln.KETTENANFANG);
        for (JsonNode e : eintraege) {
            String daten = json.writeValueAsString(e);
            String hash = de.vitaplus.vertrieb.Partnerregeln.protokollHash(vorher, daten);
            jdbc.sql("""
                            insert into partner_protokoll (zeitpunkt, partner_id, objekt, objekt_id, aktion, wer_id, daten, vorheriger_hash, hash)
                            values (?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                    .params(zeitstempel(e.path("zeitpunkt").asString()), e.path("partnerId").asString(null), e.path("objekt").asString(), e.path("objektId").asString(null),
                            e.path("aktion").asString(), e.path("werId").asString(null), daten, vorher, hash)
                    .update();
            vorher = hash;
        }
        for (JsonNode z : f.path("zuordnungen")) {
            ObjectNode zusatz = json.createObjectNode().put("vermittlerId", z.path("vermittlerId").asString()).put("vermittlerName", z.path("vermittlerName").asString())
                    .put("partnerId", z.path("partnerId").asString()).put("partnerName", z.path("partnerName").asString());
            jdbc.sql("update lead set partner_id = ?, vermittler_id = ?, daten = (daten - 'vermittler') || cast(? as jsonb) where id = ? and partner_id is null")
                    .params(z.path("partnerId").asString(), z.path("vermittlerId").asString(), json.writeValueAsString(zusatz), z.path("leadId").asString()).update();
        }
    }

    /** Vergütungsmodelle und Vermittlungen zu den Leads mit Vermittler (nach Partnern und Leads geladen). */
    private void verguetungLaden() {
        JsonNode f;
        try (InputStream in = new ClassPathResource("startdaten/verguetung.json").getInputStream()) {
            f = aufloesen(json.readTree(in), zeit.heute());
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        for (JsonNode m : f.path("modelle")) {
            jdbc.sql("insert into verguetungsmodell (id, typ, gueltig_ab, status, erstellt, daten) values (?, ?, ?, ?, ?, cast(? as jsonb)) on conflict do nothing")
                    .params(m.path("id").asString(), m.path("typ").asString(), LocalDate.parse(m.path("gueltigAb").asString()), m.path("status").asString(),
                            zeitstempel(m.path("beantragtAm").asString()), json.writeValueAsString(m))
                    .update();
        }
        for (JsonNode v : f.path("vermittlungen")) {
            ObjectNode o = ((ObjectNode) v).deepCopy();
            String leadId = o.path("leadId").asString();
            // Nur zu vorhandenen Leads, deren Vermittler noch derselbe ist
            String vermittler = jdbc.sql("select vermittler_id from lead where id = ?").param(leadId).query(String.class).optional().orElse(null);
            if (!o.path("vermittlerId").asString().equals(vermittler)) continue;
            jdbc.sql("select daten->>'nummer' from lead where id = ?").param(leadId).query(String.class).optional().ifPresent(n -> o.put("leadNummer", n));
            jdbc.sql("""
                            insert into vermittlung (id, lead_id, partner_id, vermittler_id, status, versichertennummer, erstellt, daten)
                            values (?, ?, ?, ?, ?, null, ?, cast(? as jsonb)) on conflict do nothing""")
                    .params(o.path("id").asString(), leadId, o.path("partnerId").asString(), o.path("vermittlerId").asString(), o.path("status").asString(),
                            zeitstempel(o.path("uebermitteltAm").asString()), json.writeValueAsString(o))
                    .update();
        }
    }

    /** Beispiele interner Hinweise der Versichertenübersicht (Kundenservice), relativ zum heutigen Datum. */
    private void kundenserviceLaden() {
        JsonNode f;
        try (InputStream in = new ClassPathResource("startdaten/kundenservice.json").getInputStream()) {
            f = aufloesen(json.readTree(in), zeit.heute());
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        for (JsonNode h : f.path("hinweise")) {
            ObjectNode o = ((ObjectNode) h).deepCopy();
            o.put("erstellt", o.path("erstellt").asString() + "T09:15:00");
            o.put("erledigt", false);
            jdbc.sql("insert into kundenhinweis (id, kunden_id, sichtbarkeit, erstellt, daten) values (?, ?, ?, ?, cast(? as jsonb)) on conflict do nothing")
                    .params(o.path("id").asString(), o.path("kundenId").asString(), o.path("sichtbarkeit").asString(), o.path("erstellt").asString(),
                            json.writeValueAsString(o)).update();
        }
        java.time.format.DateTimeFormatter iso = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");
        for (JsonNode k : f.path("kontakte")) {
            ObjectNode o = ((ObjectNode) k).deepCopy();
            String tag = o.path("eingang").asString();
            String eingang = tag + "T" + o.path("uhrzeit").asString("09:00") + ":00";
            o.remove("uhrzeit");
            o.put("eingang", eingang);
            java.time.LocalDateTime beginn = java.time.LocalDateTime.parse(eingang);
            if (o.path("anruf").isObject()) {
                ObjectNode a = (ObjectNode) o.path("anruf");
                a.put("eingereiht", eingang);
                beginn = beginn.plusSeconds(a.path("wartezeitSek").asLong(0));
                a.put("beginn", beginn.format(iso));
                a.put("ende", beginn.plusSeconds(a.path("dauerSek").asLong(0)).format(iso));
                if (a.path("identifiziert").isObject()) ((ObjectNode) a.path("identifiziert")).put("am", beginn.plusSeconds(40).format(iso));
            }
            for (String f2 : List.of("zuordnung", "eingangsbestaetigung")) {
                if (o.path(f2).isObject() && !o.path(f2).has("am")) ((ObjectNode) o.path(f2)).put("am", eingang);
            }
            for (String f2 : List.of("notizen", "verlauf")) {
                for (JsonNode e : o.withArray(f2)) {
                    ObjectNode x = (ObjectNode) e;
                    x.put("zeitpunkt", tag + "T" + x.path("uhrzeit").asString("09:00") + ":00");
                    x.remove("uhrzeit");
                }
            }
            jdbc.sql("insert into kundenkontakt (id, kunden_id, status, eingang, daten) values (?, ?, ?, ?, cast(? as jsonb)) on conflict do nothing")
                    .params(o.path("id").asString(), o.path("kundenId").isString() ? o.path("kundenId").asString() : null, o.path("status").asString(), eingang,
                            json.writeValueAsString(o)).update();
        }
        for (JsonNode r : f.path("rueckrufe")) {
            ObjectNode o = ((ObjectNode) r).deepCopy();
            o.put("erstellt", o.path("erstellt").asString() + "T10:00:00");
            for (JsonNode e : o.withArray("versuche")) {
                ObjectNode x = (ObjectNode) e;
                x.put("zeitpunkt", x.path("zeitpunkt").asString() + "T" + x.path("uhrzeit").asString("09:00") + ":00");
                x.remove("uhrzeit");
            }
            jdbc.sql("insert into rueckruf (id, kunden_id, status, faellig, daten) values (?, ?, ?, ?, cast(? as jsonb)) on conflict do nothing")
                    .params(o.path("id").asString(), o.path("kundenId").asString(), o.path("status").asString(),
                            o.path("datum").asString() + "T" + o.path("von").asString(), json.writeValueAsString(o)).update();
        }
    }

    /** VitaSale Modul 7: Beispielartikel des Wissensmanagements (Fassungen, Gültigkeit, Prüfung, Meldung, Freigabe). */
    private void wissenLaden() {
        JsonNode f;
        try (InputStream in = new ClassPathResource("startdaten/wissen.json").getInputStream()) {
            f = aufloesen(json.readTree(in), zeit.heute());
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        for (JsonNode a : f.path("artikel")) {
            ObjectNode o = ((ObjectNode) a).deepCopy();
            if (o.path("letztePruefung").isNull()) o.remove("letztePruefung");
            jdbc.sql("insert into wissensartikel (id, art, daten) values (?, ?, cast(? as jsonb)) on conflict do nothing")
                    .params(o.path("id").asString(), o.path("art").asString(), json.writeValueAsString(o)).update();
        }
    }

    /**
     * VitaSale Modul 4: Teams, Mitarbeiterprofile, Gesprächsbewertungen und ein Verlauf der Tageswerte – je Person für die letzten 89 Tage,
     * gesamt (ohne Personenbezug, fürs Reporting) für 24 Monate (ohne heute; nur Arbeitstage). Der Verlauf ist reproduzierbar
     * (Zufall mit dem Tag als Startwert).
     */
    /**
     * VitaSale Modul 6: Beispielbeschwerden (offen und abgeschlossen) als CRM-Vorgänge, Beschwerdeangaben zum Bestand aus Modul 3,
     * ein noch nicht erfasster Kontakt mit dem Anliegen Beschwerde und anonyme Antworten der Zufriedenheitsbefragung. Fristen,
     * Bestätigungsfristen, Wiederholungen und die Historie ergeben sich wie im Betrieb.
     */
    private void beschwerdenLaden() {
        JsonNode f;
        try (InputStream in = new ClassPathResource("startdaten/beschwerden.json").getInputStream()) {
            f = aufloesen(json.readTree(in), zeit.heute());
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        f.path("ergaenzungen").properties().forEach(e -> jdbc.sql("update servicevorgang set daten = daten || cast(? as jsonb) where id = ? and not jsonb_exists(daten, 'beschwerde')")
                .params(json.writeValueAsString(e.getValue()), e.getKey()).update());
        // Frühere Beschwerden je Person (Bestand und diese Datei) für die Wiederholungserkennung
        java.util.Map<String, List<String[]>> frueher = new java.util.HashMap<>();
        jdbc.sql("select kunden_id, nummer, daten ->> 'erstellt' from servicevorgang where daten ->> 'art' = 'BESCHWERDE'")
                .query((rs, n) -> frueher.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(new String[]{rs.getString(2), rs.getString(3)})).list();
        for (JsonNode v : f.path("vorgaenge")) frueher.computeIfAbsent(v.path("kundenId").asString(), k -> new ArrayList<>())
                .add(new String[]{v.path("id").asString(), v.path("erstellt").asString()});
        for (JsonNode v : f.path("vorgaenge")) {
            ObjectNode o = ((ObjectNode) v).deepCopy();
            String erstellt = o.path("erstellt").asString();
            LocalDate tag = LocalDate.parse(erstellt.substring(0, 10));
            o.put("nummer", o.path("id").asString()).put("art", de.vitaplus.kundenservice.Beschwerderegeln.ART).put("abteilung", "BESCHWERDEMANAGEMENT")
                    .put("workflow", "STANDARD").put("leistungsbezug", false).put("pausiertTage", 0).put("eskalationsrunde", 0);
            for (String a : List.of("aufgaben", "kommentare", "dokumente", "eskalationen")) o.withArray(a);
            if (!o.has("frist")) {
                o.put("frist", de.vitaplus.kundenservice.Vorgangsregeln.plusArbeitstage(tag,
                        de.vitaplus.kundenservice.Vorgangsregeln.fristTage(10, o.path("prioritaet").asString("NORMAL"))).toString());
            }
            ObjectNode bs = o.withObject("beschwerde");
            if (!bs.has("bestaetigungsfrist")) bs.put("bestaetigungsfrist", de.vitaplus.kundenservice.Beschwerderegeln.bestaetigungsfrist(tag).toString());
            tools.jackson.databind.node.ArrayNode nummern = json.createArrayNode();
            for (String[] x : frueher.getOrDefault(o.path("kundenId").asString(), List.of())) {
                LocalDate t = LocalDate.parse(x[1].substring(0, 10));
                if (!x[0].equals(o.path("id").asString()) && t.isBefore(tag) && !t.isBefore(tag.minusMonths(de.vitaplus.kundenservice.Beschwerderegeln.WIEDERHOLUNG_MONATE))) {
                    nummern.add(x[0]);
                }
            }
            if (!nummern.isEmpty()) bs.putObject("wiederholung").put("anzahl", nummern.size()).set("nummern", nummern);
            // Historie wie im Betrieb
            tools.jackson.databind.node.ArrayNode verlauf = o.putArray("verlauf");
            java.util.function.BiConsumer<String, String[]> eintrag = (zp, tv) -> verlauf.addObject().put("zeitpunkt", zp).put("schritt", tv[0]).put("text", tv[1]).put("von", tv[2]);
            eintrag.accept(erstellt, new String[]{"EINGANG", "Vorgang angelegt: Beschwerde, Priorität " + de.vitaplus.kundenservice.Vorgangsregeln.prioritaetText(
                    o.path("prioritaet").asString()) + ", Frist " + de.vitaplus.gemeinsam.Datum.format(o.path("frist").asString()), o.path("erstelltVon").asString()});
            if (bs.has("wiederholung")) eintrag.accept(erstellt, new String[]{"EINGANG", "Wiederholungsbeschwerde: " + nummern.size() + " frühere Beschwerde(n) in 12 Monaten", "System"});
            if (bs.path("bestaetigung").isObject()) {
                eintrag.accept(bs.path("bestaetigung").path("am").asString(), new String[]{"EINGANG", "Eingang bestätigt", bs.path("bestaetigung").path("von").asString()});
            }
            if (bs.path("loesung").isObject()) {
                eintrag.accept(bs.path("loesung").path("am").asString(), new String[]{o.path("status").asString(), "Lösung dokumentiert", bs.path("loesung").path("von").asString()});
            }
            String geaendert = erstellt;
            if (o.path("abschluss").isObject()) {
                geaendert = o.path("abschluss").path("am").asString();
                eintrag.accept(geaendert, new String[]{"ABGESCHLOSSEN", "Abgeschlossen: " + o.path("abschluss").path("vermerk").asString(), o.path("abschluss").path("von").asString()});
                if (bs.path("befragung").path("eingeladen").asBoolean(false)) eintrag.accept(geaendert, new String[]{"ABGESCHLOSSEN", "Zur Zufriedenheitsbefragung eingeladen (Postfach)", "System"});
            } else if (bs.path("loesung").isObject()) {
                geaendert = bs.path("loesung").path("am").asString();
            } else if (bs.path("bestaetigung").isObject()) {
                geaendert = bs.path("bestaetigung").path("am").asString();
            }
            o.put("geaendert", geaendert);
            jdbc.sql("insert into servicevorgang (id, nummer, kunden_id, status, frist, daten) values (?, ?, ?, ?, ?, cast(? as jsonb)) on conflict do nothing")
                    .params(o.path("id").asString(), o.path("nummer").asString(), o.path("kundenId").asString(), o.path("status").asString(),
                            o.path("frist").asString(""), json.writeValueAsString(o)).update();
        }
        for (JsonNode k : f.path("kontakte")) {
            ObjectNode o = ((ObjectNode) k).deepCopy();
            String eingang = o.path("eingang").asString() + "T" + o.path("uhrzeit").asString("09:00") + ":00";
            o.remove("uhrzeit");
            o.put("eingang", eingang);
            for (JsonNode e : o.withArray("verlauf")) {
                ((ObjectNode) e).put("zeitpunkt", eingang);
                ((ObjectNode) e).remove("uhrzeit");
            }
            if (o.path("zuordnung").isObject()) ((ObjectNode) o.path("zuordnung")).put("am", eingang);
            jdbc.sql("insert into kundenkontakt (id, kunden_id, status, eingang, daten) values (?, ?, ?, ?, cast(? as jsonb)) on conflict do nothing")
                    .params(o.path("id").asString(), o.path("kundenId").asString(), o.path("status").asString(), eingang, json.writeValueAsString(o)).update();
        }
        for (JsonNode b : f.path("befragungen")) {
            jdbc.sql("insert into zufriedenheitsbefragung (id, daten) values (?, cast(? as jsonb)) on conflict do nothing")
                    .params(b.path("id").asString(), json.writeValueAsString(b)).update();
        }
    }

    /**
     * VitaSale Modul 5: Vorlagen, Kampagnen in allen Status, die Sendungen einer versandten Kampagne an Interessenten (mit Klicks) und
     * Strecken; eine aktive Strecke erhält den freigegebenen Inhalt ihrer Vorlagen.
     */
    /** VitaSale Modul 9: Dashboard des Vertriebscontrollings und Berichtsabos (das Monatsabo ist heute fällig → erster Stand in der Ablage). */
    /** Beispielanfragen von Betroffenen (datenschutz.json); Fristen berechnet das Modul datenschutz. */
    private void datenschutzLaden() {
        try (InputStream in = new ClassPathResource("startdaten/datenschutz.json").getInputStream()) {
            anfragen.getObject().startdatenLaden(aufloesen(json.readTree(in), zeit.heute()).path("anfragen"));
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /** Schutzvermerke und Beispielmeldungen auffälliger Zugriffe (datenschutz.json, „zugriffe“). */
    private void datenschutzzugriffeLaden() {
        try (InputStream in = new ClassPathResource("startdaten/datenschutz.json").getInputStream()) {
            zugriffe.getObject().startdatenLaden(aufloesen(json.readTree(in), zeit.heute()).path("zugriffe"));
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private void reportingLaden() {
        JsonNode f;
        try (InputStream in = new ClassPathResource("startdaten/reporting.json").getInputStream()) {
            f = aufloesen(json.readTree(in), zeit.heute());
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        for (JsonNode d : f.path("dashboards")) {
            jdbc.sql("insert into berichtsdashboard (benutzer_id, daten) values (?, cast(? as jsonb)) on conflict do nothing")
                    .params(d.path("benutzerId").asString(), json.writeValueAsString(d.path("daten"))).update();
        }
        for (JsonNode a : f.path("abos")) {
            ObjectNode o = ((ObjectNode) a).deepCopy();
            if ("WOECHENTLICH".equals(o.path("rhythmus").asString())) {
                o.put("naechsterLauf", de.vitaplus.reporting.Berichtsregeln.naechsterLauf("WOECHENTLICH", zeit.heute()).toString());
            }
            o.put("angelegt", o.path("angelegt").asString().replace(' ', 'T'));
            jdbc.sql("insert into berichtsabo (id, benutzer_id, daten) values (?, ?, cast(? as jsonb)) on conflict do nothing")
                    .params(o.path("id").asString(), o.path("benutzerId").asString(), json.writeValueAsString(o)).update();
        }
    }

    private void marketingLaden() {
        JsonNode f;
        try (InputStream in = new ClassPathResource("startdaten/marketing.json").getInputStream()) {
            f = aufloesen(json.readTree(in), zeit.heute());
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        java.util.Map<String, JsonNode> vorlagen = new java.util.HashMap<>();
        for (JsonNode v : f.path("vorlagen")) {
            vorlagen.put(v.path("id").asString(), v);
            jdbc.sql("insert into kommunikationsvorlage (id, daten) values (?, cast(? as jsonb)) on conflict do nothing")
                    .params(v.path("id").asString(), json.writeValueAsString(v)).update();
        }
        java.util.Map<String, JsonNode> kampagnen = new java.util.HashMap<>();
        for (JsonNode k : f.path("kampagnen")) {
            kampagnen.put(k.path("id").asString(), k);
            jdbc.sql("insert into kampagne (id, daten) values (?, cast(? as jsonb)) on conflict do nothing")
                    .params(k.path("id").asString(), json.writeValueAsString(k)).update();
        }
        f.path("versand").properties().forEach(e -> {
            JsonNode k = kampagnen.get(e.getKey());
            String am = k.path("versand").path("am").asString();
            for (JsonNode x : e.getValue()) {
                ObjectNode v = json.createObjectNode();
                v.put("id", de.vitaplus.gemeinsam.Ids.neu("mv")).put("quelleId", e.getKey()).put("quelleArt", "KAMPAGNE").put("quelleName", k.path("name").asString())
                        .put("kundenId", x.path("kundenId").asString()).put("zweck", k.path("zweck").asString()).put("kanal", k.path("kanal").asString())
                        .put("betreff", k.path("betreff").asString()).put("am", am).put("zustellungAm", am.substring(0, 10))
                        .put("token", de.vitaplus.gemeinsam.Ids.zufall(24)).put("zielaktion", k.path("zielaktion").asString("KEINE"))
                        .put("klicks", x.path("klicks").asInt(0));
                if (k.has("linkZiel")) v.put("linkZiel", k.path("linkZiel").asString());
                if (x.has("ersterKlick")) v.put("ersterKlick", x.path("ersterKlick").asString());
                jdbc.sql("insert into kampagnenversand (id, quelle_id, kunden_id, token, daten) values (?, ?, ?, ?, cast(? as jsonb)) on conflict do nothing")
                        .params(v.path("id").asString(), e.getKey(), v.path("kundenId").asString(), v.path("token").asString(), json.writeValueAsString(v)).update();
            }
        });
        for (JsonNode st : f.path("strecken")) {
            ObjectNode o = ((ObjectNode) st).deepCopy();
            if ("AKTIV".equals(o.path("status").asString())) {
                tools.jackson.databind.node.ArrayNode inhalt = o.putArray("freigegebenerInhalt");
                for (JsonNode sc : st.path("schritte")) {
                    JsonNode v = vorlagen.get(sc.path("vorlageId").asString());
                    ObjectNode c = inhalt.addObject();
                    for (String feld : List.of("zweck", "kanal", "betreff", "text", "linkZiel", "linkText", "frage")) if (v.has(feld)) c.set(feld, v.get(feld));
                    c.put("tag", sc.path("tag").asInt()).put("vorlageId", v.path("id").asString()).put("vorlageName", v.path("name").asString());
                }
            }
            jdbc.sql("insert into kommunikationsstrecke (id, daten) values (?, cast(? as jsonb)) on conflict do nothing")
                    .params(o.path("id").asString(), json.writeValueAsString(o)).update();
        }
    }

    private void servicecenterLaden() {
        JsonNode f;
        try (InputStream in = new ClassPathResource("startdaten/servicecenter.json").getInputStream()) {
            f = aufloesen(json.readTree(in), zeit.heute());
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        for (JsonNode t : f.path("teams")) {
            jdbc.sql("insert into serviceteam (id, daten) values (?, cast(? as jsonb)) on conflict do nothing").params(t.path("id").asString(), json.writeValueAsString(t)).update();
        }
        for (JsonNode p : f.path("profile")) {
            jdbc.sql("insert into mitarbeiterprofil (benutzer_id, daten) values (?, cast(? as jsonb)) on conflict do nothing")
                    .params(p.path("benutzerId").asString(), json.writeValueAsString(p)).update();
        }
        for (JsonNode q : f.path("bewertungen")) {
            ObjectNode o = ((ObjectNode) q).deepCopy();
            for (String feld : List.of("kontaktEingang", "am")) o.put(feld, o.path(feld).asString().replace(' ', 'T'));
            jdbc.sql("insert into gespraechsbewertung (id, daten) values (?, cast(? as jsonb)) on conflict do nothing").params(o.path("id").asString(), json.writeValueAsString(o)).update();
        }
        JsonNode personen = f.path("verlauf").path("personen");
        LocalDate heute = zeit.heute();
        // Gesamtwerte (ohne Personenbezug) für das Reporting 24 Monate zurück, Werte je Person nur für die letzten 89 Tage
        LocalDate personenAb = heute.minusDays(89);
        for (LocalDate d = de.vitaplus.kundenservice.Servicecenterregeln.gesamtAufbewahrungAb(heute); d.isBefore(heute); d = d.plusDays(1)) {
            if (!de.vitaplus.gemeinsam.Kalender.istArbeitstag(d, de.vitaplus.gemeinsam.Kalender.STANDARD)) continue;
            java.util.Random r = new java.util.Random(d.toEpochDay());
            double faktor = aufkommensfaktor(d, heute);
            ObjectNode g = json.createObjectNode();
            long angenommenGesamt = 0;
            for (var e : personen.properties()) {
                JsonNode v = e.getValue();
                long kontakte = Math.round(zwischen(r, v.path("kontakte")) * faktor), angenommen = Math.round(kontakte * 0.8), sek = zwischen(r, v.path("gespraechSek"));
                long erst = Math.round(angenommen * zwischen(r, v.path("erstloesung")) / 100.0);
                ObjectNode p = json.createObjectNode().put("kontakte", kontakte).put("bearbeitet", Math.max(0, kontakte - r.nextInt(3))).put("angenommen", angenommen)
                        .put("gespraeche", angenommen).put("gespraechszeitSek", angenommen * sek).put("kategorisiert", angenommen).put("erstloesung", erst);
                if (!d.isBefore(personenAb)) tageswertSchreiben(d, e.getKey(), p);
                for (String feld : List.of("kontakte", "bearbeitet", "gespraeche", "gespraechszeitSek", "kategorisiert", "erstloesung")) {
                    g.put(feld, g.path(feld).asLong(0) + p.path(feld).asLong());
                }
                angenommenGesamt += angenommen;
            }
            long anrufe = angenommenGesamt + Math.round(angenommenGesamt * (4 + r.nextInt(5)) / 100.0);
            ObjectNode k = g.putObject("kanaele").put("TELEFON", anrufe).put("EMAIL", Math.round((15 + r.nextInt(16)) * faktor))
                    .put("WEBSITE", Math.round((5 + r.nextInt(8)) * faktor)).put("LIVECHAT", Math.round((4 + r.nextInt(7)) * faktor))
                    .put("DIGITALER_POSTEINGANG", Math.round((8 + r.nextInt(13)) * faktor)).put("GESCHAEFTSSTELLE", Math.round((2 + r.nextInt(5)) * faktor));
            long eingegangen = 0;
            for (var e : k.properties()) eingegangen += e.getValue().asLong();
            long mitPerson = Math.round(eingegangen * 0.85);
            g.put("eingegangen", eingegangen).put("anrufe", anrufe).put("angeboten", anrufe).put("angenommen", angenommenGesamt)
                    .put("wartezeitSek", angenommenGesamt * (12 + r.nextInt(29))).put("imServicelevel", Math.round(angenommenGesamt * (70 + r.nextInt(23)) / 100.0))
                    .put("wartezeitMaxSek", 60 + r.nextInt(141)).put("mitPerson", mitPerson).put("wiederkontakt", Math.round(mitPerson * (7 + r.nextInt(8)) / 100.0));
            tageswertSchreiben(d, "GESAMT", g);
        }
    }

    /** Wochentag: montags am meisten (Wochenende nachholen), freitags am wenigsten. */
    private static final double[] WOCHENTAG = {1.25, 1.05, 0.95, 1.0, 0.8, 1, 1};
    /** Monat: Jahresbeginn (neue Beiträge, Bescheinigungen) hoch, Sommer niedrig. */
    private static final double[] MONAT = {1.25, 1.1, 1.0, 0.95, 0.92, 0.9, 0.85, 0.85, 0.95, 1.0, 1.05, 1.1};

    /**
     * Muster im erzeugten Verlauf, damit die Prognose des Serviceaufkommens (Modul 8) etwas zu erkennen hat: Wochentag, Monat und ein
     * leichter Anstieg (rund 5 % im Jahr, heute = 1).
     */
    static double aufkommensfaktor(LocalDate tag, LocalDate heute) {
        double jahre = java.time.temporal.ChronoUnit.DAYS.between(tag, heute) / 365.0;
        return WOCHENTAG[tag.getDayOfWeek().getValue() - 1] * MONAT[tag.getMonthValue() - 1] * (1 - 0.05 * jahre);
    }

    private static long zwischen(java.util.Random r, JsonNode bereich) {
        long von = bereich.path(0).asLong(), bis = bereich.path(1).asLong();
        return von + (bis > von ? r.nextLong(bis - von + 1) : 0);
    }

    private void tageswertSchreiben(LocalDate tag, String schluessel, ObjectNode daten) {
        jdbc.sql("insert into servicekennzahl (tag, schluessel, daten) values (?, ?, cast(? as jsonb)) on conflict do nothing").params(tag, schluessel, json.writeValueAsString(daten)).update();
    }

    /**
     * VitaSale Modul 3: Vorgangsarten, Workflows, Eskalationsregeln und Beispielvorgänge. Vorhandene Kontakte aus dem Kontaktcenter
     * werden mit ihrem Vorgang verknüpft, sofern sie noch keinen haben (auch in Testbeständen, die vor Modul 3 entstanden sind).
     */
    private void vorgangsmanagementLaden() {
        JsonNode f;
        try (InputStream in = new ClassPathResource("startdaten/vorgangsmanagement.json").getInputStream()) {
            f = aufloesen(json.readTree(in), zeit.heute());
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        for (JsonNode a : f.path("arten")) {
            jdbc.sql("insert into vorgangsart (code, daten) values (?, cast(? as jsonb)) on conflict do nothing").params(a.path("code").asString(), json.writeValueAsString(a)).update();
        }
        for (JsonNode w : f.path("workflows")) {
            jdbc.sql("insert into vorgangsworkflow (code, daten) values (?, cast(? as jsonb)) on conflict do nothing").params(w.path("code").asString(), json.writeValueAsString(w)).update();
        }
        for (JsonNode r : f.path("regeln")) {
            jdbc.sql("insert into eskalationsregel (id, daten) values (?, cast(? as jsonb)) on conflict do nothing").params(r.path("id").asString(), json.writeValueAsString(r)).update();
        }
        for (JsonNode v : f.path("vorgaenge")) {
            ObjectNode o = ((ObjectNode) v).deepCopy();
            JsonNode kontakte = o.remove("kontakte");
            jdbc.sql("insert into servicevorgang (id, nummer, kunden_id, status, frist, daten) values (?, ?, ?, ?, ?, cast(? as jsonb)) on conflict do nothing")
                    .params(o.path("id").asString(), o.path("nummer").asString(), o.path("kundenId").asString(), o.path("status").asString(),
                            o.path("frist").asString(""), json.writeValueAsString(o)).update();
            if (kontakte == null) continue;
            for (JsonNode k : kontakte) {
                jdbc.sql("""
                                update kundenkontakt set daten = daten || cast(? as jsonb)
                                where id = ? and kunden_id = ? and coalesce(daten ->> 'vorgangId', '') = ''""")
                        .params(json.writeValueAsString(json.createObjectNode().put("vorgangId", o.path("id").asString()).put("vorgangNummer", o.path("nummer").asString())),
                                k.asString(), o.path("kundenId").asString()).update();
            }
        }
    }

    /** Dokumentbibliothek (mit erzeugten Beispiel-PDFs), Kenntnisnahmen und Nachrichten des Partnerportals. */
    private void portalLaden() {
        JsonNode f;
        try (InputStream in = new ClassPathResource("startdaten/portal.json").getInputStream()) {
            f = aufloesen(json.readTree(in), zeit.heute());
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        for (JsonNode d : f.path("dokumente")) {
            ObjectNode o = ((ObjectNode) d).deepCopy();
            String dateiId = "dat-" + o.path("id").asString().toLowerCase(java.util.Locale.ROOT);
            List<String> zeilen = new java.util.ArrayList<>(List.of("", o.path("beschreibung").asString(), ""));
            for (JsonNode z : o.path("inhalt")) zeilen.add("- " + z.asString());
            zeilen.addAll(List.of("", "Fassung " + o.path("version").asString() + ", gültig ab " + deutschesDatum(o.path("gueltigAb").asString()), "Beispieldokument der VitaPlus-Demo"));
            byte[] inhalt = de.vitaplus.gemeinsam.PdfSchreiber.erzeugen(o.path("titel").asString(), zeilen);
            jdbc.sql("""
                            insert into datei (id, name, groesse_bytes, mime_type, hochgeladen_am, benutzer_id, inhalt, pruefsumme)
                            values (?, ?, ?, 'application/pdf', ?, null, ?, ?) on conflict do nothing""")
                    .params(dateiId, o.path("datei").asString(), inhalt.length, o.path("gueltigAb").asString() + "T09:00:00", inhalt, de.vitaplus.gemeinsam.Hash.sha256(inhalt))
                    .update();
            o.remove("inhalt");
            o.remove("datei");
            o.put("dateiId", dateiId).put("dateiname", d.path("datei").asString()).put("status", "AKTIV").put("erstelltVon", "VitaPlus Partnerbetreuung")
                    .put("erstelltAm", o.path("gueltigAb").asString() + "T09:00:00");
            if (!o.has("bestaetigungPflicht")) o.put("bestaetigungPflicht", false);
            if (!o.has("typen")) o.putArray("typen");
            jdbc.sql("insert into portal_dokument (id, partner_id, kategorie, status, erstellt, daten) values (?, ?, ?, 'AKTIV', ?, cast(? as jsonb)) on conflict do nothing")
                    .params(o.path("id").asString(), o.hasNonNull("partnerId") ? o.path("partnerId").asString() : null, o.path("kategorie").asString(),
                            zeitstempel(o.path("erstelltAm").asString()), json.writeValueAsString(o))
                    .update();
        }
        for (JsonNode k : f.path("kenntnisnahmen")) {
            jdbc.sql("insert into portal_kenntnisnahme (dokument_id, benutzer_id, zeitpunkt) values (?, ?, ?) on conflict do nothing")
                    .params(k.path("dokumentId").asString(), k.path("benutzerId").asString(), zeitstempel(k.path("zeitpunkt").asString())).update();
        }
        for (JsonNode n : f.path("nachrichten")) {
            jdbc.sql("""
                            insert into portal_nachricht (id, partner_id, vermittler_id, thema, status, erstellt, geaendert, daten)
                            values (?, ?, ?, ?, ?, ?, ?, cast(? as jsonb)) on conflict do nothing""")
                    .params(n.path("id").asString(), n.path("partnerId").asString(), n.hasNonNull("vermittlerId") ? n.path("vermittlerId").asString() : null,
                            n.path("thema").asString(), n.path("status").asString(), zeitstempel(n.path("erstelltAm").asString()),
                            zeitstempel(n.path("geaendertAm").asString()), json.writeValueAsString(n))
                    .update();
        }
    }

    private java.sql.Timestamp zeitstempel(String lokal) {
        return java.sql.Timestamp.from(java.time.Instant.ofEpochMilli(zeit.millis(lokal)));
    }

    /** Zugänge aus einer eigenen Datei (vorhandene Konten bleiben unverändert). */
    private void zugaengeLaden(String datei) {
        JsonNode f;
        try (InputStream in = new ClassPathResource(datei).getInputStream()) {
            f = json.readTree(in);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        for (JsonNode b : f.path("benutzer")) {
            if (benutzer.nachId(b.path("id").asString()).isPresent()) continue;
            benutzer.anlegen(benutzerAus((ObjectNode) b));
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

    private void bereichLaden(JsonNode s, String bereich) throws IOException {
        switch (bereich) {
            case "benutzer" -> benutzerLaden(s);
            case "authenticator-app" -> totpNachruesten();
            case "familienfaelle" -> familienfaelleLaden();
            case "testausweise" -> identitaet.getObject().testausweiseAnlegen();
            case "testpersonen" -> testpersonenLaden();
            case "vorgaenge" -> vorgaengeLaden(s);
            case "anhaenge" -> anhaengeLaden(s);
            case "vertrieb" -> vertriebLaden();
            case "partnerzugaenge" -> zugaengeLaden("startdaten/partnerzugaenge.json");
            case "verguetungszugaenge" -> zugaengeLaden("startdaten/verguetungszugaenge.json");
            case "portalzugaenge" -> zugaengeLaden("startdaten/portalzugaenge.json");
            case "portal" -> portalLaden();
            case "kundenservicezugaenge" -> zugaengeLaden("startdaten/kundenservicezugaenge.json");
            case "kundenservice" -> kundenserviceLaden();
            case "vorgangszugaenge" -> zugaengeLaden("startdaten/vorgangszugaenge.json");
            case "vorgangsmanagement" -> vorgangsmanagementLaden();
            case "wissenszugaenge" -> zugaengeLaden("startdaten/wissenszugaenge.json");
            case "wissen" -> wissenLaden();
            case "servicecenter" -> servicecenterLaden();
            case "beschwerdezugaenge" -> zugaengeLaden("startdaten/beschwerdezugaenge.json");
            case "beschwerden" -> beschwerdenLaden();
            case "marketingzugaenge" -> zugaengeLaden("startdaten/marketingzugaenge.json");
            case "marketing" -> marketingLaden();
            case "reportingzugaenge" -> zugaengeLaden("startdaten/reportingzugaenge.json");
            case "datenschutzzugaenge" -> zugaengeLaden("startdaten/datenschutzzugaenge.json");
            case "datenschutz" -> datenschutzLaden();
            case "datenschutzzugriffe" -> datenschutzzugriffeLaden();
            case "reporting" -> reportingLaden();
            case "partner" -> partnerLaden();
            case "verguetung" -> verguetungLaden();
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

    /**
     * Inhalte zu den Anhängen der Beispielvorgänge, damit sie sich öffnen lassen: Bilder liegen als
     * {@code startdaten/anhang-<id>.<endung>} bei, PDF-Belege entstehen aus den Angaben des Vorgangs. Die Dateigröße im Vorgang
     * wird angeglichen, solange die Anhänge noch dem Stand der Startdaten entsprechen.
     */
    private void anhaengeLaden(JsonNode s) throws IOException {
        for (JsonNode v : s.path("vorgaenge")) {
            if (v.path("anhaenge").isEmpty()) continue;
            tools.jackson.databind.node.ArrayNode neu = json.createArrayNode();
            for (JsonNode a : v.path("anhaenge")) {
                byte[] inhalt = anhangInhalt(v, a);
                ObjectNode n = ((ObjectNode) a).deepCopy();
                if (inhalt != null) {
                    jdbc.sql("""
                                    insert into datei (id, name, groesse_bytes, mime_type, hochgeladen_am, benutzer_id, inhalt, pruefsumme)
                                    values (?, ?, ?, ?, ?, ?, ?, ?) on conflict do nothing""")
                            .params(a.path("id").asString(), a.path("name").asString(), inhalt.length, a.path("mimeType").asString(),
                                    a.path("hochgeladenAm").asString(), v.path("benutzerId").asString(), inhalt, de.vitaplus.gemeinsam.Hash.sha256(inhalt))
                            .update();
                    n.put("groesseBytes", inhalt.length);
                }
                neu.add(n);
            }
            jdbc.sql("update vorgang set daten = jsonb_set(daten, '{anhaenge}', cast(? as jsonb)) where id = ? and daten->'anhaenge' = cast(? as jsonb)")
                    .params(json.writeValueAsString(neu), v.path("id").asString(), json.writeValueAsString(v.path("anhaenge"))).update();
        }
    }

    private byte[] anhangInhalt(JsonNode v, JsonNode a) throws IOException {
        String name = a.path("name").asString();
        ClassPathResource beigelegt = new ClassPathResource("startdaten/anhang-" + a.path("id").asString() + name.substring(Math.max(0, name.lastIndexOf('.'))));
        if (beigelegt.exists()) {
            try (InputStream in = beigelegt.getInputStream()) {
                return in.readAllBytes();
            }
        }
        if (!"application/pdf".equals(a.path("mimeType").asString())) return null;
        return belegPdf(v, name);
    }

    /** Einfacher Beleg aus den Angaben eines Beispielvorgangs (Rechnung bzw. Heil- und Kostenplan). */
    static byte[] belegPdf(JsonNode v, String dateiname) {
        JsonNode d = v.path("daten");
        boolean hkp = dateiname.startsWith("HKP");
        String titel = (hkp ? "Heil- und Kostenplan" : "Rechnung " + d.path("rechnungsnummer").asString("")).strip();
        List<String> z = new ArrayList<>();
        String aussteller = d.path("leistungserbringer").asString(d.path("zahnarzt").asString(""));
        if (!aussteller.isBlank()) z.add(aussteller);
        z.add("");
        if (d.hasNonNull("rechnungsdatum")) z.add("Rechnungsdatum: " + deutschesDatum(d.path("rechnungsdatum").asString()));
        if (d.hasNonNull("patient")) z.add("Patient/in: " + d.path("patient").asString());
        if (d.hasNonNull("geplanterBeginn")) z.add("Geplanter Behandlungsbeginn: " + deutschesDatum(d.path("geplanterBeginn").asString()));
        z.add("");
        z.add("Leistung: " + v.path("titel").asString());
        if (d.hasNonNull("sitzungen")) z.add("Sitzungen: " + d.path("sitzungen").asInt());
        if (d.hasNonNull("reiseziel")) z.add("Reiseziel: " + d.path("reiseziel").asString());
        if (d.hasNonNull("festzuschussProzent")) z.add("Festzuschuss: " + d.path("festzuschussProzent").asInt() + " %");
        z.add((hkp ? "Voraussichtliche Kosten: " : "Gesamtbetrag: ") + de.vitaplus.gemeinsam.JsWerte.euro(v.path("betragBeantragt").asDouble()));
        z.add("");
        z.add("Beispielbeleg der VitaPlus-Demo");
        return de.vitaplus.gemeinsam.PdfSchreiber.erzeugen(titel, z);
    }

    private static String deutschesDatum(String iso) {
        String[] t = iso.split("-");
        return t.length == 3 ? t[2] + "." + t[1] + "." + t[0] : iso;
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
        b.geburtsdatum = o.hasNonNull("geburtsdatum") ? LocalDate.parse(o.path("geburtsdatum").asString()) : null;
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
