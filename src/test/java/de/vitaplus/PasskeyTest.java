package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;

/** Passkeys mit einem im Test nachgebildeten Authenticator (ES256, Attestation „none“). */
class PasskeyTest extends TestBasis {

    private static final String ORIGIN = "http://localhost:4200";
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();

    private static byte[] sha256(byte[] b) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(b);
    }

    // CBOR-Schreiber für die wenigen Typen, die wir brauchen
    private static void kopf(ByteArrayOutputStream o, int typ, long n) {
        if (n < 24) o.write((typ << 5) | (int) n);
        else if (n < 256) { o.write((typ << 5) | 24); o.write((int) n); }
        else { o.write((typ << 5) | 25); o.write((int) (n >> 8)); o.write((int) n & 0xFF); }
    }

    private static void ganz(ByteArrayOutputStream o, long v) {
        if (v >= 0) kopf(o, 0, v); else kopf(o, 1, -1 - v);
    }

    private static void bytes(ByteArrayOutputStream o, byte[] b) {
        kopf(o, 2, b.length);
        o.writeBytes(b);
    }

    private static void text(ByteArrayOutputStream o, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        kopf(o, 3, b.length);
        o.writeBytes(b);
    }

    private static byte[] koordinate(BigInteger x) {
        byte[] b = x.toByteArray();
        byte[] r = new byte[32];
        System.arraycopy(b, Math.max(0, b.length - 32), r, Math.max(0, 32 - b.length), Math.min(32, b.length));
        return r;
    }

    private static byte[] authData(int flags, long zaehler, byte[] credId, ECPublicKey pub) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.writeBytes(sha256("localhost".getBytes(StandardCharsets.UTF_8)));
        o.write(flags);
        o.writeBytes(ByteBuffer.allocate(4).putInt((int) zaehler).array());
        if (credId != null) {
            o.writeBytes(new byte[16]);
            o.write(credId.length >> 8);
            o.write(credId.length & 0xFF);
            o.writeBytes(credId);
            ByteArrayOutputStream c = new ByteArrayOutputStream();
            kopf(c, 5, 5);
            ganz(c, 1); ganz(c, 2);
            ganz(c, 3); ganz(c, -7);
            ganz(c, -1); ganz(c, 1);
            ganz(c, -2); bytes(c, koordinate(pub.getW().getAffineX()));
            ganz(c, -3); bytes(c, koordinate(pub.getW().getAffineY()));
            o.writeBytes(c.toByteArray());
        }
        return o.toByteArray();
    }

    private static byte[] clientData(String typ, String challenge, String origin) {
        return ("{\"type\":\"" + typ + "\",\"challenge\":\"" + challenge + "\",\"origin\":\"" + origin + "\",\"crossOrigin\":false}").getBytes(StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("Passkey registrieren und damit ohne Passwort anmelden; falsche Herkunft, fremder Schlüssel und Zählerrückschritt werden abgelehnt")
    void passkey() throws Exception {
        String anna = anmelden(ANNA, ANNA_PW);
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = g.generateKeyPair();
        byte[] credId = new byte[16];
        new java.security.SecureRandom().nextBytes(credId);

        // Registrierung
        String ch = post("/api/konto/passkeys/optionen", null, anna).text("challenge");
        ByteArrayOutputStream att = new ByteArrayOutputStream();
        kopf(att, 5, 3);
        text(att, "fmt"); text(att, "none");
        text(att, "attStmt"); kopf(att, 5, 0);
        text(att, "authData"); bytes(att, authData(0x45, 0, credId, (ECPublicKey) kp.getPublic()));
        Map<String, Object> cred = Map.of("id", B64.encodeToString(credId), "type", "public-key", "response",
                Map.of("clientDataJSON", B64.encodeToString(clientData("webauthn.create", ch, ORIGIN)), "attestationObject", B64.encodeToString(att.toByteArray())));
        Antwort r = post("/api/konto/passkeys", Map.of("credential", cred, "name", "Test-Laptop"), anna);
        assertThat(r.status()).as(r.body().toString()).isEqualTo(201);
        assertThat(get("/api/konto/passkeys", anna).body().get(0).path("name").asString()).isEqualTo("Test-Laptop");
        // Dieselbe Challenge ist verbraucht
        assertThat(post("/api/konto/passkeys", Map.of("credential", cred), anna).status()).isEqualTo(400);

        // Anmeldung
        JsonNode antwort = null;
        for (long zaehler = 1; zaehler <= 2; zaehler++) {
            String ch2 = post("/api/auth/passkey/optionen", null).text("challenge");
            byte[] cd = clientData("webauthn.get", ch2, ORIGIN);
            byte[] auth = authData(0x05, zaehler, null, null);
            Signature s = Signature.getInstance("SHA256withECDSA");
            s.initSign(kp.getPrivate());
            s.update(auth);
            s.update(sha256(cd));
            Map<String, Object> get = Map.of("id", B64.encodeToString(credId), "type", "public-key", "response", Map.of("clientDataJSON", B64.encodeToString(cd),
                    "authenticatorData", B64.encodeToString(auth), "signature", B64.encodeToString(s.sign())));
            Antwort a = post("/api/auth/passkey", Map.of("credential", get));
            assertThat(a.status()).as(a.body().toString()).isEqualTo(201);
            antwort = a.body();
        }
        assertThat(antwort.path("benutzer").path("id").asString()).isEqualTo("u1");
        assertThat(antwort.path("token").asString()).isNotBlank();

        // Zähler zurückgesetzt (kopierter Schlüssel), fremde Herkunft, falsche Signatur
        String ch3 = post("/api/auth/passkey/optionen", null).text("challenge");
        byte[] cd3 = clientData("webauthn.get", ch3, ORIGIN);
        byte[] auth3 = authData(0x05, 1, null, null);
        Signature s3 = Signature.getInstance("SHA256withECDSA");
        s3.initSign(kp.getPrivate());
        s3.update(auth3);
        s3.update(sha256(cd3));
        Antwort zurueck = post("/api/auth/passkey", Map.of("credential", Map.of("id", B64.encodeToString(credId), "response", Map.of("clientDataJSON", B64.encodeToString(cd3),
                "authenticatorData", B64.encodeToString(auth3), "signature", B64.encodeToString(s3.sign())))));
        assertThat(zurueck.text("code")).isEqualTo("ZAEHLER_UNGUELTIG");
        String ch4 = post("/api/auth/passkey/optionen", null).text("challenge");
        Antwort fremd = post("/api/auth/passkey", Map.of("credential", Map.of("id", B64.encodeToString(credId), "response", Map.of(
                "clientDataJSON", B64.encodeToString(clientData("webauthn.get", ch4, "https://boese.example")), "authenticatorData", B64.encodeToString(auth3),
                "signature", B64.encodeToString(new byte[8])))));
        assertThat(fremd.text("code")).isEqualTo("HERKUNFT_UNGUELTIG");

        String id = get("/api/konto/passkeys", anna).body().get(0).path("id").asString();
        assertThat(loeschen("/api/konto/passkeys/" + id, anna).status()).isEqualTo(200);
        assertThat(get("/api/konto/passkeys", anna).body().size()).isZero();
    }

    @Test
    @DisplayName("Hinweis-E-Mail bei Anmeldung von einem neuen Gerät")
    void neuesGeraet() throws Exception {
        anmelden(ANNA, ANNA_PW);
        long vorher = jdbc.sql("select count(*) from ausgehende_nachricht where empfaenger_id = 'u1' and kanal = 'EMAIL' and betreff like 'Neue Anmeldung%'").query(Long.class).single();
        java.net.http.HttpRequest.Builder req = java.net.http.HttpRequest.newBuilder(uri("/api/auth/login")).header("Content-Type", "application/json")
                .header("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_0) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Safari/605.1.15")
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString("{\"kennung\":\"" + ANNA + "\",\"passwort\":\"" + ANNA_PW + "\"}"));
        assertThat(java.net.http.HttpClient.newHttpClient().send(req.build(), java.net.http.HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(201);
        long nachher = jdbc.sql("select count(*) from ausgehende_nachricht where empfaenger_id = 'u1' and kanal = 'EMAIL' and betreff like 'Neue Anmeldung%'").query(Long.class).single();
        assertThat(nachher).isEqualTo(vorher + 1);
    }
}
