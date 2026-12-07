package de.vitaplus.einmal.internal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * Einmal-PIN: 8 Zeichen ohne verwechselbare Zeichen (kein 0/O, 1/I/l), gespeichert nur als PBKDF2-Hash mit Salt
 * (JDK, ohne zusätzliche Bibliothek), Vergleich in konstanter Zeit.
 */
public final class EinmalPin {

    public static final String ZEICHEN = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    public static final int LAENGE = 8;
    static final int ITERATIONEN = 60_000;
    private static final SecureRandom ZUFALL = new SecureRandom();

    private EinmalPin() {
    }

    public static String neu() {
        StringBuilder s = new StringBuilder(LAENGE);
        for (int i = 0; i < LAENGE; i++) s.append(ZEICHEN.charAt(ZUFALL.nextInt(ZEICHEN.length())));
        return s.toString();
    }

    /** Eingabe vereinheitlichen: Großbuchstaben, ohne Leer- und Trennzeichen */
    public static String normalisieren(String eingabe) {
        return eingabe == null ? "" : eingabe.toUpperCase(java.util.Locale.ROOT).replaceAll("[^A-Z0-9]", "");
    }

    private static byte[] ableiten(String pin, byte[] salt, int iterationen) {
        try {
            PBEKeySpec spec = new PBEKeySpec(pin.toCharArray(), salt, iterationen, 256);
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Format: {@code pbkdf2$<iterationen>$<salt base64>$<hash base64>} */
    public static String hash(String pin) {
        byte[] salt = new byte[16];
        ZUFALL.nextBytes(salt);
        Base64.Encoder b64 = Base64.getEncoder();
        return "pbkdf2$" + ITERATIONEN + "$" + b64.encodeToString(salt) + "$" + b64.encodeToString(ableiten(normalisieren(pin), salt, ITERATIONEN));
    }

    public static boolean pruefen(String pin, String gespeichert) {
        if (gespeichert == null) return false;
        String[] t = gespeichert.split("\\$");
        if (t.length != 4 || !"pbkdf2".equals(t[0])) return false;
        Base64.Decoder d = Base64.getDecoder();
        byte[] erwartet = d.decode(t[3]);
        byte[] ist = ableiten(normalisieren(pin), d.decode(t[2]), Integer.parseInt(t[1]));
        return MessageDigest.isEqual(erwartet, ist);
    }

    /** SHA-256 (hex) für Zugangstoken – die Tokens sind zufällig und lang, ein langsamer Hash ist dort nicht nötig */
    public static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
