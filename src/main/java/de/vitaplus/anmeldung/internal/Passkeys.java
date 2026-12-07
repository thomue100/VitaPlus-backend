package de.vitaplus.anmeldung.internal;

import java.math.BigInteger;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.VitaPlusEigenschaften;
import de.vitaplus.gemeinsam.Zeit;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Passkeys (WebAuthn Level 2) ohne externe Bibliothek: Registrierung (Attestation „none“ bzw. ohne Prüfung der
 * Attestierung) und Anmeldung mit auffindbaren Zugangsdaten. Geprüft werden Challenge (einmalig, fünf Minuten),
 * Herkunft (erlaubte Ursprünge), RP-ID-Hash, Nutzerpräsenz und -verifikation, Signatur (ES256, RS256) und Signaturzähler.
 */
@Service
public class Passkeys {

    static final long GUELTIG_SEKUNDEN = 300;
    static final int MAX_JE_BENUTZER = 10;
    private static final SecureRandom ZUFALL = new SecureRandom();
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder D64 = Base64.getUrlDecoder();

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;
    private final VitaPlusEigenschaften eigenschaften;

    public Passkeys(JdbcClient jdbc, JsonMapper json, Zeit zeit, VitaPlusEigenschaften eigenschaften) {
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
        this.eigenschaften = eigenschaften;
    }

    // ------------------------------------------------------------------ Challenges

    private String challenge(String zweck, String benutzerId) {
        jdbc.sql("delete from webauthn_challenge where ablauf < ?").param(Timestamp.from(zeit.echt())).update();
        byte[] c = new byte[32];
        ZUFALL.nextBytes(c);
        String s = B64.encodeToString(c);
        jdbc.sql("insert into webauthn_challenge (challenge, zweck, benutzer_id, ablauf) values (?, ?, ?, ?)")
                .params(s, zweck, benutzerId, Timestamp.from(zeit.echt().plusSeconds(GUELTIG_SEKUNDEN))).update();
        return s;
    }

    /** Challenge einlösen (einmalig); liefert die Benutzer-ID der Registrierung bzw. leer bei der Anmeldung */
    private String challengeEinloesen(String challenge, String zweck) {
        String benutzerId = jdbc.sql("select coalesce(benutzer_id, '') from webauthn_challenge where challenge = ? and zweck = ? and ablauf > ?")
                .params(challenge, zweck, Timestamp.from(zeit.echt())).query(String.class).optional()
                .orElseThrow(() -> new ApiFehler(400, "Die Anfrage ist abgelaufen. Bitte versuchen Sie es erneut.", null, "CHALLENGE_UNGUELTIG"));
        jdbc.sql("delete from webauthn_challenge where challenge = ?").param(challenge).update();
        return benutzerId;
    }

    // ------------------------------------------------------------------ Optionen

    public Map<String, Object> registrierungsoptionen(Benutzer b) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("challenge", challenge("REGISTRIERUNG", b.id));
        m.put("rp", Map.of("name", "VitaPlus Online-Geschäftsstelle"));
        m.put("user", Map.of("id", B64.encodeToString(b.id.getBytes(StandardCharsets.UTF_8)), "name", b.email, "displayName", b.vollerName()));
        m.put("pubKeyCredParams", List.of(Map.of("type", "public-key", "alg", -7), Map.of("type", "public-key", "alg", -257)));
        m.put("authenticatorSelection", Map.of("residentKey", "required", "userVerification", "required"));
        m.put("attestation", "none");
        m.put("timeout", GUELTIG_SEKUNDEN * 1000);
        m.put("excludeCredentials", jdbc.sql("select id from passkey where benutzer_id = ?").param(b.id).query(String.class).list().stream()
                .map(id -> Map.of("type", "public-key", "id", id)).toList());
        return m;
    }

    public Map<String, Object> anmeldeoptionen() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("challenge", challenge("ANMELDUNG", null));
        m.put("userVerification", "required");
        m.put("timeout", GUELTIG_SEKUNDEN * 1000);
        m.put("allowCredentials", List.of());
        return m;
    }

    // ------------------------------------------------------------------ Prüfungen

    private static byte[] sha256(byte[] b) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(b);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] b64(JsonNode n, String feld) {
        String s = n.path(feld).asString("");
        if (s.isEmpty()) throw new ApiFehler(400, "Unvollständige Passkey-Antwort.", feld);
        try {
            return D64.decode(s);
        } catch (IllegalArgumentException e) {
            throw new ApiFehler(400, "Ungültige Passkey-Antwort.", feld);
        }
    }

    private record ClientData(String rpId, String benutzerId) {
    }

    /** clientDataJSON: Typ, Challenge, erlaubte Herkunft; liefert den Host der Herkunft (RP-ID) und den Benutzer der Challenge */
    private ClientData clientDataPruefen(byte[] clientDataJson, String typ, String zweck) {
        JsonNode c = json.readTree(clientDataJson);
        if (!typ.equals(c.path("type").asString())) throw new ApiFehler(400, "Ungültiger Passkey-Vorgang.");
        String origin = c.path("origin").asString("");
        if (!eigenschaften.urspruenge().contains(origin)) throw new ApiFehler(400, "Der Passkey wurde für eine andere Website erstellt.", null, "HERKUNFT_UNGUELTIG");
        String benutzerId = challengeEinloesen(c.path("challenge").asString(""), zweck);
        return new ClientData(URI.create(origin).getHost(), benutzerId);
    }

    /** authenticatorData: RP-ID-Hash, Flags (UP, UV) und Zähler */
    private static long authDataPruefen(byte[] auth, String rpId) {
        if (auth.length < 37) throw new ApiFehler(400, "Ungültige Passkey-Antwort.");
        byte[] erwartet = sha256(rpId.getBytes(StandardCharsets.UTF_8));
        for (int i = 0; i < 32; i++) if (auth[i] != erwartet[i]) throw new ApiFehler(400, "Der Passkey gehört zu einer anderen Website.", null, "RPID_UNGUELTIG");
        int flags = auth[32] & 0xFF;
        if ((flags & 0x01) == 0) throw new ApiFehler(400, "Bitte bestätigen Sie den Passkey am Gerät.");
        if ((flags & 0x04) == 0) throw new ApiFehler(400, "Für Passkeys ist eine Bestätigung mit PIN, Fingerabdruck oder Gesichtserkennung nötig.", null, "UV_FEHLT");
        return ByteBuffer.wrap(auth, 33, 4).getInt() & 0xFFFFFFFFL;
    }

    public record Registrierung(String id, String name) {
    }

    public Registrierung registrieren(Benutzer b, JsonNode credential, String name) {
        long anzahl = jdbc.sql("select count(*) from passkey where benutzer_id = ?").param(b.id).query(Long.class).single();
        if (anzahl >= MAX_JE_BENUTZER) throw new ApiFehler(409, "Sie können höchstens " + MAX_JE_BENUTZER + " Passkeys hinterlegen.");
        JsonNode r = credential.path("response");
        byte[] clientData = b64(r, "clientDataJSON");
        ClientData cd = clientDataPruefen(clientData, "webauthn.create", "REGISTRIERUNG");
        String rpId = cd.rpId();
        if (!b.id.equals(cd.benutzerId())) throw new ApiFehler(400, "Die Anfrage gehört zu einem anderen Konto.");
        Map<Object, Object> att = asMap(new Cbor(b64(r, "attestationObject")).lesen());
        byte[] auth = (byte[]) att.get("authData");
        if (auth == null) throw new ApiFehler(400, "Ungültige Passkey-Antwort.");
        authDataPruefen(auth, rpId);
        if ((auth[32] & 0x40) == 0 || auth.length < 55) throw new ApiFehler(400, "Der Passkey enthält keinen Schlüssel.");
        int idLaenge = ((auth[53] & 0xFF) << 8) | (auth[54] & 0xFF);
        if (55 + idLaenge > auth.length) throw new ApiFehler(400, "Ungültige Passkey-Antwort.");
        byte[] credId = java.util.Arrays.copyOfRange(auth, 55, 55 + idLaenge);
        byte[] coseBytes = java.util.Arrays.copyOfRange(auth, 55 + idLaenge, auth.length);
        Cbor cose = new Cbor(coseBytes);
        Map<Object, Object> schluessel = asMap(cose.lesen());
        byte[] nurSchluessel = java.util.Arrays.copyOf(coseBytes, cose.pos);
        int alg = ((Number) schluessel.get(3L)).intValue();
        oeffentlicherSchluessel(schluessel);
        String id = B64.encodeToString(credId);
        String n = name == null || name.isBlank() ? "Passkey " + (anzahl + 1) : name.strip();
        if (n.length() > 60) n = n.substring(0, 60);
        jdbc.sql("insert into passkey (id, benutzer_id, schluessel, alg, zaehler, name, erstellt) values (?, ?, ?, ?, ?, ?, ?)")
                .params(id, b.id, nurSchluessel, alg, ByteBuffer.wrap(auth, 33, 4).getInt() & 0xFFFFFFFFL, n, Timestamp.from(zeit.echt())).update();
        return new Registrierung(id, n);
    }

    /** Anmeldung: liefert die Benutzer-ID des Passkeys */
    public String anmelden(JsonNode credential) {
        JsonNode r = credential.path("response");
        String id = credential.path("id").asString("");
        byte[] clientData = b64(r, "clientDataJSON");
        byte[] auth = b64(r, "authenticatorData");
        byte[] signatur = b64(r, "signature");
        String rpId = clientDataPruefen(clientData, "webauthn.get", "ANMELDUNG").rpId();
        record Gespeichert(String benutzerId, byte[] schluessel, int alg, long zaehler) {
        }
        Gespeichert g = jdbc.sql("select benutzer_id, schluessel, alg, zaehler from passkey where id = ?").param(id)
                .query((rs, i) -> new Gespeichert(rs.getString(1), rs.getBytes(2), rs.getInt(3), rs.getLong(4))).optional()
                .orElseThrow(() -> new ApiFehler(401, "Dieser Passkey ist bei uns nicht (mehr) hinterlegt.", null, "PASSKEY_UNBEKANNT"));
        long zaehler = authDataPruefen(auth, rpId);
        byte[] daten = new byte[auth.length + 32];
        System.arraycopy(auth, 0, daten, 0, auth.length);
        System.arraycopy(sha256(clientData), 0, daten, auth.length, 32);
        try {
            Signature s = Signature.getInstance(g.alg() == -257 ? "SHA256withRSA" : "SHA256withECDSA");
            s.initVerify(oeffentlicherSchluessel(asMap(new Cbor(g.schluessel()).lesen())));
            s.update(daten);
            if (!s.verify(signatur)) throw new ApiFehler(401, "Die Anmeldung mit dem Passkey ist fehlgeschlagen.", null, "SIGNATUR_UNGUELTIG");
        } catch (java.security.GeneralSecurityException e) {
            throw new ApiFehler(401, "Die Anmeldung mit dem Passkey ist fehlgeschlagen.", null, "SIGNATUR_UNGUELTIG");
        }
        // Zähler muss steigen, sofern der Authenticator ihn führt (geklonte Schlüssel)
        if ((zaehler != 0 || g.zaehler() != 0) && zaehler <= g.zaehler()) {
            throw new ApiFehler(401, "Der Passkey wurde möglicherweise kopiert. Bitte melden Sie sich anders an und entfernen Sie ihn.", null, "ZAEHLER_UNGUELTIG");
        }
        jdbc.sql("update passkey set zaehler = ?, zuletzt = ? where id = ?").params(zaehler, Timestamp.from(zeit.echt()), id).update();
        return g.benutzerId();
    }

    public List<Map<String, Object>> liste(Benutzer b) {
        return jdbc.sql("select id, name, erstellt, zuletzt from passkey where benutzer_id = ? order by erstellt").param(b.id).query((rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getString(1));
            m.put("name", rs.getString(2));
            m.put("erstellt", rs.getTimestamp(3).toInstant().toString());
            m.put("zuletzt", rs.getTimestamp(4) == null ? null : rs.getTimestamp(4).toInstant().toString());
            return m;
        }).list();
    }

    public void entfernen(Benutzer b, String id) {
        if (jdbc.sql("delete from passkey where id = ? and benutzer_id = ?").params(id, b.id).update() == 0) throw new ApiFehler(404, "Passkey nicht gefunden.");
    }

    // ------------------------------------------------------------------ COSE und CBOR

    @SuppressWarnings("unchecked")
    private static Map<Object, Object> asMap(Object o) {
        if (!(o instanceof Map<?, ?> m)) throw new ApiFehler(400, "Ungültige Passkey-Antwort.");
        return (Map<Object, Object>) m;
    }

    static PublicKey oeffentlicherSchluessel(Map<Object, Object> k) {
        try {
            long kty = ((Number) k.get(1L)).longValue();
            if (kty == 2) {
                if (((Number) k.get(-1L)).longValue() != 1) throw new ApiFehler(400, "Nicht unterstützte Kurve.");
                AlgorithmParameters p = AlgorithmParameters.getInstance("EC");
                p.init(new ECGenParameterSpec("secp256r1"));
                ECParameterSpec spec = p.getParameterSpec(ECParameterSpec.class);
                ECPoint punkt = new ECPoint(new BigInteger(1, (byte[]) k.get(-2L)), new BigInteger(1, (byte[]) k.get(-3L)));
                return KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(punkt, spec));
            }
            if (kty == 3) {
                return KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(new BigInteger(1, (byte[]) k.get(-1L)), new BigInteger(1, (byte[]) k.get(-2L))));
            }
        } catch (java.security.GeneralSecurityException | ClassCastException | NullPointerException e) {
            throw new ApiFehler(400, "Ungültiger Schlüssel im Passkey.");
        }
        throw new ApiFehler(400, "Nicht unterstützter Schlüsseltyp.");
    }

    /** Minimaler CBOR-Leser (RFC 8949) für Attestation und COSE-Schlüssel */
    static final class Cbor {
        private final byte[] b;
        int pos;

        Cbor(byte[] b) {
            this.b = b;
        }

        private int u8() {
            if (pos >= b.length) throw new ApiFehler(400, "Ungültige Passkey-Antwort.");
            return b[pos++] & 0xFF;
        }

        private long laenge(int info) {
            if (info < 24) return info;
            int n = info == 24 ? 1 : info == 25 ? 2 : info == 26 ? 4 : info == 27 ? 8 : -1;
            if (n < 0) throw new ApiFehler(400, "Ungültige Passkey-Antwort.");
            long v = 0;
            for (int i = 0; i < n; i++) v = (v << 8) | u8();
            return v;
        }

        Object lesen() {
            int k = u8();
            int typ = k >> 5, info = k & 0x1F;
            switch (typ) {
                case 0 -> {
                    return laenge(info);
                }
                case 1 -> {
                    return -1 - laenge(info);
                }
                case 2, 3 -> {
                    long n = laenge(info);
                    if (n < 0 || pos + n > b.length) throw new ApiFehler(400, "Ungültige Passkey-Antwort.");
                    byte[] w = java.util.Arrays.copyOfRange(b, pos, pos + (int) n);
                    pos += (int) n;
                    return typ == 2 ? w : new String(w, StandardCharsets.UTF_8);
                }
                case 4 -> {
                    long n = laenge(info);
                    if (n > 1000) throw new ApiFehler(400, "Ungültige Passkey-Antwort.");
                    List<Object> l = new ArrayList<>();
                    for (long i = 0; i < n; i++) l.add(lesen());
                    return l;
                }
                case 5 -> {
                    long n = laenge(info);
                    if (n > 1000) throw new ApiFehler(400, "Ungültige Passkey-Antwort.");
                    Map<Object, Object> m = new LinkedHashMap<>();
                    for (long i = 0; i < n; i++) m.put(lesen(), lesen());
                    return m;
                }
                case 7 -> {
                    if (info == 20) return false;
                    if (info == 21) return true;
                    if (info == 22 || info == 23) return null;
                    throw new ApiFehler(400, "Ungültige Passkey-Antwort.");
                }
                default -> throw new ApiFehler(400, "Ungültige Passkey-Antwort.");
            }
        }
    }
}
