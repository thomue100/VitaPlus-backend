package de.vitaplus.ausweis;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.Zeit;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Simulierter Identitätsanbieter für den Online-Ausweis (Demo): Testausweise mit 6-stelliger PIN, drei Fehlversuche
 * sperren den Ausweis. Eine erfolgreiche Identifizierung liefert einen einmaligen Code (zwei Minuten gültig), den die
 * Online-Geschäftsstelle für Anmeldung oder Einrichtung der GesundheitsID einlöst.
 */
@Service
public class Identitaetsanbieter {

    public static final int MAX_FEHLVERSUCHE = 3;
    static final Duration VORGANG_GUELTIG = Duration.ofMinutes(10);
    static final Duration CODE_GUELTIG = Duration.ofMinutes(2);
    public static final List<String> ZWECKE = List.of("ANMELDUNG_EID", "ANMELDUNG_GESUNDHEITSID", "GESUNDHEITSID", "REGISTRIERUNG_EID", "REGISTRIERUNG_GESUNDHEITSID");
    /** Bei der Registrierung folgen nach der Identifizierung noch die Zugangsdaten: der Code gilt dafür länger */
    static final Duration CODE_GUELTIG_REGISTRIERUNG = Duration.ofMinutes(30);

    /** Feste Test-PINs der bekannten Testpersonen (im Demo-Bereich sichtbar); alle anderen erhalten 123456. */
    static final Map<String, String> TEST_PINS = Map.of("u1", "246813", "u2", "135792", "u3", "975312", "u4", "112358", "u5", "864201",
            "u6", "314159", "u7", "271828");

    private static final SecureRandom ZUFALL = new SecureRandom();

    private final JdbcClient jdbc;
    private final PasswordEncoder passwoerter;
    private final JsonMapper json;
    private final BenutzerRepository benutzer;
    private final Zeit zeit;
    private final de.vitaplus.benutzer.Stammdaten stammdaten;

    public Identitaetsanbieter(JdbcClient jdbc, PasswordEncoder passwoerter, JsonMapper json, BenutzerRepository benutzer, Zeit zeit,
                               de.vitaplus.benutzer.Stammdaten stammdaten) {
        this.stammdaten = stammdaten;
        this.jdbc = jdbc;
        this.passwoerter = passwoerter;
        this.json = json;
        this.benutzer = benutzer;
        this.zeit = zeit;
    }

    // ------------------------------------------------------------------ Testausweise

    /** Testausweise für alle Versicherten ohne Ausweis anlegen (Startdaten) */
    public void testausweiseAnlegen() {
        for (Benutzer b : benutzer.mitRolle(Benutzer.VERSICHERTER)) {
            boolean vorhanden = jdbc.sql("select exists (select 1 from testausweis where benutzer_id = ?)").param(b.id).query(Boolean.class).single();
            if (vorhanden) continue;
            String pin = TEST_PINS.getOrDefault(b.id, "123456");
            ObjectNode d = json.createObjectNode();
            d.put("dokument", "Personalausweis (Testausweis)");
            d.put("nummer", "T" + String.format("%08d", Math.floorMod(b.id.hashCode() * 7919L, 100_000_000L)));
            d.put("vorname", b.vorname).put("nachname", b.nachname);
            if (b.geburtsdatum != null) d.put("geburtsdatum", b.geburtsdatum.toString());
            JsonNode a = b.profil == null ? json.createObjectNode() : b.profil.path("adresse");
            d.put("anschrift", (a.path("strasse").asString("") + " " + a.path("hausnummer").asString("") + ", " + a.path("plz").asString("") + " "
                    + a.path("ort").asString("")).strip());
            d.put("gueltigBis", zeit.heute().plusYears(6).withMonth(12).withDayOfMonth(31).toString());
            d.put("demoPin", pin);
            jdbc.sql("insert into testausweis (id, benutzer_id, versichertennummer, pin_hash, daten) values (?, ?, ?, ?, cast(? as jsonb))")
                    .params(Ids.neu("ta"), b.id, b.versichertennummer, passwoerter.encode(pin), json.writeValueAsString(d)).update();
        }
        fuerMitgliedschaftenOhneZugang();
    }

    /** Testausweise für Mitglieder, die sich noch registrieren können (PIN 123456; Zuordnung über die Versichertennummer) */
    private void fuerMitgliedschaftenOhneZugang() {
        for (de.vitaplus.benutzer.Stammdaten.Mitgliedschaft m : stammdaten.ohneZugang()) {
            boolean vorhanden = jdbc.sql("select exists (select 1 from testausweis where versichertennummer = ?)").param(m.versichertennummer()).query(Boolean.class).single();
            if (vorhanden) continue;
            JsonNode st = m.daten();
            ObjectNode d = json.createObjectNode();
            d.put("dokument", "Personalausweis (Testausweis)");
            d.put("nummer", "T" + String.format("%08d", Math.floorMod(m.versichertennummer().hashCode() * 7919L, 100_000_000L)));
            d.put("vorname", st.path("vorname").asString()).put("nachname", st.path("nachname").asString());
            d.put("geburtsdatum", st.path("geburtsdatum").asString());
            JsonNode a = st.path("adresse");
            d.put("anschrift", (a.path("strasse").asString("") + " " + a.path("hausnummer").asString("") + ", " + a.path("plz").asString("") + " "
                    + a.path("ort").asString("")).strip());
            d.put("gueltigBis", zeit.heute().plusYears(6).withMonth(12).withDayOfMonth(31).toString());
            d.put("demoPin", "123456");
            jdbc.sql("insert into testausweis (id, benutzer_id, versichertennummer, pin_hash, daten) values (?, null, ?, ?, cast(? as jsonb))")
                    .params(Ids.neu("ta"), m.versichertennummer(), passwoerter.encode("123456"), json.writeValueAsString(d)).update();
        }
    }

    /** Nach der Registrierung gehört der Testausweis zum neuen Online-Zugang (Anmeldung mit Ausweis möglich) */
    public void zuordnen(String versichertennummer, String benutzerId) {
        jdbc.sql("update testausweis set benutzer_id = ? where versichertennummer = ? and benutzer_id is null").params(benutzerId, versichertennummer).update();
    }

    /** Testausweise für das Lesegerät (ohne PIN) bzw. für den Demo-Bereich (mit PIN) */
    public List<Map<String, Object>> testausweise(boolean mitPin) {
        fuerMitgliedschaftenOhneZugang();
        return jdbc.sql("select id, benutzer_id, fehlversuche, gesperrt, daten from testausweis order by daten->>'nachname', daten->>'vorname'")
                .query((rs, i) -> {
                    JsonNode d = json.readTree(rs.getString("daten"));
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getString("id"));
                    m.put("name", d.path("vorname").asString() + " " + d.path("nachname").asString());
                    m.put("dokument", d.path("dokument").asString());
                    String nr = d.path("nummer").asString("");
                    m.put("nummer", mitPin ? nr : nr.length() > 4 ? nr.substring(0, 2) + "*****" + nr.substring(nr.length() - 2) : nr);
                    m.put("fehlversuche", rs.getInt("fehlversuche"));
                    m.put("gesperrt", rs.getBoolean("gesperrt"));
                    if (mitPin) m.put("pin", d.path("demoPin").asString());
                    return m;
                }).list();
    }

    /** Demo: gesperrten Testausweis entsperren (wie mit der PUK) */
    public void entsperren(String id) {
        int n = jdbc.sql("update testausweis set gesperrt = false, fehlversuche = 0 where id = ?").param(id).update();
        if (n == 0) throw new ApiFehler(404, "Testausweis nicht gefunden.");
    }

    // ------------------------------------------------------------------ Identifizierung

    private static String hash(String code) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(code.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private Instant jetzt() {
        return zeit.echt();
    }

    public Map<String, Object> vorgangStarten(String zweck) {
        if (!ZWECKE.contains(zweck)) throw new ApiFehler(400, "Unbekannter Zweck der Identifizierung.", "zweck");
        String id = Ids.neu("idv");
        jdbc.sql("insert into ausweis_vorgang (id, zweck, status, erstellt, ablauf) values (?, ?, 'GESTARTET', ?, ?)")
                .params(id, zweck, Timestamp.from(jetzt()), Timestamp.from(jetzt().plus(VORGANG_GUELTIG))).update();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("zweck", zweck);
        m.put("anbieter", "VitaPlus Online-Geschäftsstelle");
        m.put("daten", List.of("Vor- und Nachname", "Geburtsdatum", "Anschrift", "Dokumentart"));
        m.put("gueltigMinuten", VORGANG_GUELTIG.toMinutes());
        return m;
    }

    private record Vorgang(String id, String zweck, String status, String ausweisId) {
    }

    private Vorgang vorgang(String id) {
        return jdbc.sql("select id, zweck, status, ausweis_id from ausweis_vorgang where id = ? and ablauf > ?").params(id, Timestamp.from(jetzt()))
                .query((rs, i) -> new Vorgang(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4))).optional()
                .orElseThrow(() -> new ApiFehler(410, "Die Identifizierung ist abgelaufen. Bitte starten Sie erneut.", null, "ABGELAUFEN"));
    }

    private record Ausweis(String id, String benutzerId, String pinHash, int fehlversuche, boolean gesperrt, JsonNode daten) {
    }

    private Optional<Ausweis> ausweis(String id) {
        return jdbc.sql("select id, benutzer_id, pin_hash, fehlversuche, gesperrt, daten from testausweis where id = ?").param(id)
                .query((rs, i) -> new Ausweis(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getBoolean(5), json.readTree(rs.getString(6))))
                .optional();
    }

    private static ApiFehler gesperrt() {
        return new ApiFehler(423, "Die PIN dieses Ausweises ist nach drei Fehleingaben gesperrt. Entsperren Sie sie mit der PUK (Demo: im Demo-Bereich unter „Testausweise“).",
                "pin", "AUSWEIS_GESPERRT");
    }

    /** Ausweis auf das Lesegerät gelegt */
    public Map<String, Object> ausweisAuflegen(String vorgangId, String ausweisId) {
        Vorgang v = vorgang(vorgangId);
        if (!"GESTARTET".equals(v.status()) && !"AUSWEIS_ERKANNT".equals(v.status())) throw new ApiFehler(409, "Die Identifizierung ist bereits abgeschlossen.");
        Ausweis a = ausweis(ausweisId).orElseThrow(() -> new ApiFehler(404, "Ausweis nicht erkannt.", "ausweis"));
        if (a.gesperrt()) throw gesperrt();
        jdbc.sql("update ausweis_vorgang set status = 'AUSWEIS_ERKANNT', ausweis_id = ? where id = ?").params(a.id(), v.id()).update();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("dokument", a.daten().path("dokument").asString());
        m.put("verbleibendeVersuche", MAX_FEHLVERSUCHE - a.fehlversuche());
        return m;
    }

    /** PIN eingegeben: bei Erfolg einmaliger Code für den Rücksprung */
    public Map<String, Object> pinPruefen(String vorgangId, String pin) {
        Vorgang v = vorgang(vorgangId);
        if (!"AUSWEIS_ERKANNT".equals(v.status()) || v.ausweisId() == null) throw new ApiFehler(409, "Bitte legen Sie zuerst Ihren Ausweis auf.");
        if (pin == null || !pin.matches("\\d{6}")) throw new ApiFehler(400, "Die PIN besteht aus 6 Ziffern.", "pin");
        Ausweis a = ausweis(v.ausweisId()).orElseThrow(() -> new ApiFehler(404, "Ausweis nicht erkannt."));
        if (a.gesperrt()) throw gesperrt();
        if (!passwoerter.matches(pin, a.pinHash())) {
            int n = a.fehlversuche() + 1;
            jdbc.sql("update testausweis set fehlversuche = ?, gesperrt = ? where id = ?").params(n, n >= MAX_FEHLVERSUCHE, a.id()).update();
            if (n >= MAX_FEHLVERSUCHE) throw gesperrt();
            throw new ApiFehler(400, "Die PIN ist falsch. Verbleibende Versuche: " + (MAX_FEHLVERSUCHE - n) + ".", "pin", "PIN_FALSCH");
        }
        jdbc.sql("update testausweis set fehlversuche = 0 where id = ?").param(a.id()).update();
        byte[] roh = new byte[24];
        ZUFALL.nextBytes(roh);
        String code = HexFormat.of().formatHex(roh);
        jdbc.sql("update ausweis_vorgang set status = 'BESTAETIGT', code_hash = ?, ablauf = ? where id = ?")
                .params(hash(code), Timestamp.from(jetzt().plus(v.zweck().startsWith("REGISTRIERUNG_") ? CODE_GUELTIG_REGISTRIERUNG : CODE_GUELTIG)), v.id()).update();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("zweck", v.zweck());
        return m;
    }

    /**
     * Bestätigte Identität: Code einlösen (einmalig); liefert die Benutzer-ID des Ausweisinhabers (null, solange er keinen Online-Zugang hat),
     * seine Versichertennummer und die bestätigten Daten.
     */
    public record Identitaet(String benutzerId, String versichertennummer, String zweck, JsonNode daten) {
    }

    public Identitaet einloesen(String code, String zweck) {
        if (code == null || !code.matches("[0-9a-f]{48}")) throw new ApiFehler(400, "Ungültiger Code.", "code");
        record Treffer(String id, String zweck, String ausweisId) {
        }
        Treffer t = jdbc.sql("select id, zweck, ausweis_id from ausweis_vorgang where code_hash = ? and status = 'BESTAETIGT' and ablauf > ?")
                .params(hash(code), Timestamp.from(jetzt())).query((rs, i) -> new Treffer(rs.getString(1), rs.getString(2), rs.getString(3))).optional()
                .orElseThrow(() -> new ApiFehler(401, "Die Identifizierung ist ungültig oder abgelaufen. Bitte versuchen Sie es erneut.", null, "IDENTIFIZIERUNG_UNGUELTIG"));
        if (!t.zweck().equals(zweck)) throw new ApiFehler(400, "Die Identifizierung wurde für einen anderen Zweck durchgeführt.", "code");
        jdbc.sql("update ausweis_vorgang set status = 'EINGELOEST', code_hash = null where id = ?").param(t.id()).update();
        Ausweis a = ausweis(t.ausweisId()).orElseThrow(() -> new ApiFehler(401, "Ausweis nicht gefunden."));
        ObjectNode d = (ObjectNode) a.daten().deepCopy();
        d.remove("demoPin");
        String nr = jdbc.sql("select versichertennummer from testausweis where id = ?").param(a.id()).query(String.class).optional().orElse(null);
        return new Identitaet(a.benutzerId(), nr, t.zweck(), d);
    }
}
