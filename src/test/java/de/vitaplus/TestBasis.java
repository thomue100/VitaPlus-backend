package de.vitaplus;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.postgresql.PostgreSQLContainer;

import de.vitaplus.bearbeitung.Verarbeitung;
import de.vitaplus.startdaten.StartdatenLader;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Startet die Anwendung gegen ein PostgreSQL im Container und spricht sie über echtes HTTP an.
 * Vor jedem Test wird der Datenbestand auf die Startdaten zurückgesetzt. Die Tests laufen im Demo-Betrieb (feste
 * Schlüssel der Authenticator-App für die Testzugänge, Demo-Werkzeuge) und ohne Drosselung, weil sie viele Anmeldungen von einer Adresse schicken;
 * den Echtbetrieb und die Drosselung prüft {@link EchtbetriebTest}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"vitaplus.erlaubte-urspruenge=http://localhost:4200, https://vitaplus.example", "vitaplus.demo=true",
                "vitaplus.drosselung=false"})
public abstract class TestBasis {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    protected static final String ANNA = "anna.schmidt@example.de";
    protected static final String ANNA_PW = "VitaPlus2026!";

    @Value("${local.server.port}")
    int port;

    @Autowired
    protected JsonMapper json;

    @Autowired
    protected JdbcClient jdbc;

    @Autowired
    StartdatenLader startdaten;

    @Autowired
    Verarbeitung verarbeitung;

    protected final HttpClient http = HttpClient.newHttpClient();
    /** Kennung des Testbestands (Header X-VP-Sandbox), null = gemeinsamer Bestand */
    protected String sandbox;

    public record Antwort(int status, HttpResponse<byte[]> roh, JsonNode body) {
        public String text(String feld) {
            return body.path(feld).asString();
        }

        public String kopf(String name) {
            return roh.headers().firstValue(name).orElse(null);
        }
    }

    @BeforeEach
    void datenZuruecksetzen() throws Exception {
        startdaten.neuAufsetzen();
    }

    /**
     * Zeitraffer im gemeinsamen Bestand. Über die API ({@code /api/demo/zeitraffer}) geht das nur im eigenen Testbestand,
     * die Tests prüfen den gemeinsamen Bestand aber auch direkt per SQL.
     */
    protected int zeitraffer() {
        return verarbeitung.zeitraffer();
    }

    protected URI uri(String pfad) {
        return URI.create("http://localhost:" + port + pfad);
    }

    protected Antwort senden(HttpRequest.Builder anfrage, String token) throws Exception {
        anfrage.header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0 Safari/537.36");
        if (token != null) anfrage.header("Authorization", "Bearer " + token);
        if (sandbox != null) anfrage.header("X-VP-Sandbox", sandbox);
        HttpResponse<byte[]> r = http.send(anfrage.build(), HttpResponse.BodyHandlers.ofByteArray());
        String typ = r.headers().firstValue("Content-Type").orElse("");
        JsonNode body = typ.contains("json") && r.body().length > 0 ? json.readTree(r.body()) : json.createObjectNode();
        return new Antwort(r.statusCode(), r, body);
    }

    protected Antwort post(String pfad, Object body, String token) throws Exception {
        String inhalt = body == null ? "" : json.writeValueAsString(body);
        return senden(HttpRequest.newBuilder(uri(pfad)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(inhalt)), token);
    }

    protected Antwort post(String pfad, Object body) throws Exception {
        return post(pfad, body, null);
    }

    protected Antwort put(String pfad, Object body, String token) throws Exception {
        return senden(HttpRequest.newBuilder(uri(pfad)).header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))), token);
    }

    protected Antwort loeschen(String pfad, String token) throws Exception {
        return senden(HttpRequest.newBuilder(uri(pfad)).DELETE(), token);
    }

    protected Antwort get(String pfad, String token) throws Exception {
        return senden(HttpRequest.newBuilder(uri(pfad)).GET(), token);
    }

    protected Antwort hochladen(String name, String typ, byte[] inhalt, String token) throws Exception {
        String grenze = "----vp" + UUID.randomUUID();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String kopf = "--" + grenze + "\r\nContent-Disposition: form-data; name=\"datei\"; filename=\"" + name + "\"\r\n"
                + (typ != null ? "Content-Type: " + typ + "\r\n" : "") + "\r\n";
        out.write(kopf.getBytes(StandardCharsets.UTF_8));
        out.write(inhalt);
        out.write(("\r\n--" + grenze + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return senden(HttpRequest.newBuilder(uri("/api/dateien")).header("Content-Type", "multipart/form-data; boundary=" + grenze)
                .POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray())), token);
    }

    /** Testausweis der Person auf das Lesegerät des Demo-Identitätsanbieters legen; liefert die Vorgangs-ID */
    protected String testausweisId(String benutzerId) {
        String tabelle = sandbox == null ? "testausweis" : "m_" + sandbox + ".testausweis";
        return jdbc.sql("select id from " + tabelle + " where benutzer_id = ?").param(benutzerId).query(String.class).single();
    }

    protected String ausweisAuflegen(String zweck, String benutzerId) throws Exception {
        String ausweis = testausweisId(benutzerId);
        String vorgang = post("/api/demo-idp/vorgaenge", Map.of("zweck", zweck)).text("id");
        Antwort a = post("/api/demo-idp/vorgaenge/" + vorgang + "/ausweis", Map.of("ausweisId", ausweis));
        if (a.status() != 201) throw new AssertionError("Ausweis nicht erkannt: " + a.body());
        return vorgang;
    }

    /** Identifizierung mit Testausweis und PIN; liefert den einmaligen Code */
    protected String ausweisCode(String zweck, String benutzerId, String pin) throws Exception {
        Antwort a = post("/api/demo-idp/vorgaenge/" + ausweisAuflegen(zweck, benutzerId) + "/pin", Map.of("pin", pin));
        if (a.status() != 201) throw new AssertionError("PIN abgelehnt: " + a.body());
        return a.text("code");
    }

    /** Anmeldung; bei eingerichteter Authenticator-App mit dem passenden Code. Liefert das Sitzungstoken. */
    protected String anmelden(String kennung, String passwort) throws Exception {
        Antwort a = post("/api/auth/login", Map.of("kennung", kennung, "passwort", passwort));
        if (a.status() == 201 && a.body().path("zweiFaktorErforderlich").asBoolean()) {
            String id = benutzerId(kennung);
            a = post("/api/auth/zwei-faktor", Map.of("token", a.text("token"), "code", code(id, demoSchluessel(id))));
            if (a.status() == 400 && "code".equals(a.text("feld"))) {
                // Jeder Code gilt nur einmal: zwei Anmeldungen im selben 30-Sekunden-Fenster → auf das nächste warten
                Thread.sleep(30_000 - System.currentTimeMillis() % 30_000 + 1000);
                a = post("/api/auth/login", Map.of("kennung", kennung, "passwort", passwort));
                a = post("/api/auth/zwei-faktor", Map.of("token", a.text("token"), "code", code(id, demoSchluessel(id))));
            }
        }
        if (a.status() != 201 || a.body().path("zweiFaktorErforderlich").asBoolean()) {
            throw new AssertionError("Anmeldung fehlgeschlagen: " + a.status() + " " + a.body());
        }
        return a.text("token");
    }

    protected String benutzerId(String kennung) {
        return jdbc.sql("select id from benutzer where lower(email) = lower(?) or lower(versichertennummer) = lower(?)").params(kennung, kennung)
                .query(String.class).single();
    }

    /** Schlüssel der Authenticator-App eines Testzugangs (siehe {@code StartdatenLader.DEMO_TOTP}). */
    protected static byte[] demoSchluessel(String benutzerId) {
        String s = de.vitaplus.startdaten.StartdatenLader.DEMO_TOTP.get(benutzerId);
        if (s == null) throw new AssertionError("Kein Demo-Schlüssel für " + benutzerId);
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    /**
     * Ein Code, den das Backend jetzt annimmt: Jeder Code gilt nur einmal, deshalb das nächste noch nicht verwendete
     * 30-Sekunden-Fenster (eins vor bis eins nach dem aktuellen; danach wird gewartet).
     */
    protected String code(String benutzerId, byte[] schluessel) throws InterruptedException {
        long letzter = jdbc.sql("select totp_letzter_schritt from benutzer where id = ?").param(benutzerId).query(Long.class).single();
        while (true) {
            long jetzt = de.vitaplus.anmeldung.internal.Totp.schritt(System.currentTimeMillis());
            // nicht das vorige Fenster: wechselt das Fenster vor der Anfrage, läge der Code außerhalb der Toleranz
            long s = Math.max(letzter + 1, jetzt);
            if (s <= jetzt + 1) return de.vitaplus.anmeldung.internal.Totp.code(schluessel, s);
            Thread.sleep(1000);
        }
    }
}
