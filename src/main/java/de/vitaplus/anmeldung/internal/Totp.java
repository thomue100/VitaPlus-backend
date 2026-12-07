package de.vitaplus.anmeldung.internal;

import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.OptionalLong;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Einmalcodes nach RFC 6238, wie sie Authenticator-Apps erzeugen: HMAC-SHA1, 6 Ziffern, 30 Sekunden. Angenommen wird das
 * aktuelle Fenster und je eines davor und danach (Uhren von Smartphones gehen nicht genau).
 */
public final class Totp {

    public static final int SEKUNDEN = 30;
    private static final int TOLERANZ = 1;
    private static final char[] BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".toCharArray();

    private Totp() {
    }

    /** 30-Sekunden-Fenster zum Zeitpunkt (ms seit 1970). */
    public static long schritt(long millis) {
        return Math.floorDiv(millis, SEKUNDEN * 1000L);
    }

    public static String code(byte[] schluessel, long schritt) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(schluessel, "HmacSHA1"));
            byte[] h = mac.doFinal(ByteBuffer.allocate(8).putLong(schritt).array());
            int o = h[h.length - 1] & 0x0f;
            int zahl = ((h[o] & 0x7f) << 24 | (h[o + 1] & 0xff) << 16 | (h[o + 2] & 0xff) << 8 | (h[o + 3] & 0xff)) % 1_000_000;
            return String.format("%06d", zahl);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Prüft einen Code. Liefert das Fenster, zu dem er passt – aber nur, wenn es nach {@code letzterSchritt} liegt (ein
     * schon verwendeter Code oder ein älterer gilt nicht noch einmal).
     */
    public static OptionalLong pruefen(byte[] schluessel, String eingabe, long millis, long letzterSchritt) {
        if (eingabe == null || !eingabe.matches("\\d{6}")) return OptionalLong.empty();
        long jetzt = schritt(millis);
        for (long s = jetzt - TOLERANZ; s <= jetzt + TOLERANZ; s++) {
            if (s > letzterSchritt && MessageDigest.isEqual(code(schluessel, s).getBytes(StandardCharsets.US_ASCII), eingabe.getBytes(StandardCharsets.US_ASCII))) {
                return OptionalLong.of(s);
            }
        }
        return OptionalLong.empty();
    }

    /** Base32 ohne Auffüllzeichen – so tippen Authenticator-Apps den Schlüssel ein. */
    public static String base32(byte[] daten) {
        StringBuilder sb = new StringBuilder();
        int puffer = 0, bits = 0;
        for (byte b : daten) {
            puffer = (puffer << 8) | (b & 0xff);
            bits += 8;
            while (bits >= 5) {
                sb.append(BASE32[(puffer >> (bits - 5)) & 31]);
                bits -= 5;
            }
        }
        if (bits > 0) sb.append(BASE32[(puffer << (5 - bits)) & 31]);
        return sb.toString();
    }

    /** Adresse für den QR-Code (Key Uri Format von Google Authenticator, von allen gängigen Apps gelesen). */
    public static String uri(byte[] schluessel, String konto) {
        String name = URLEncoder.encode("VitaPlus:" + konto, StandardCharsets.UTF_8).replace("+", "%20");
        return "otpauth://totp/" + name + "?secret=" + base32(schluessel) + "&issuer=VitaPlus&algorithm=SHA1&digits=6&period=" + SEKUNDEN;
    }
}
