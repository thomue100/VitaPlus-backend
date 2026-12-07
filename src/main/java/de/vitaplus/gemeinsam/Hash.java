package de.vitaplus.gemeinsam;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** SHA-256 für Geheimnisse, die nur als Hash gespeichert werden (Wiederherstellungscodes). */
public final class Hash {

    private Hash() {
    }

    /** SHA-256, hexadezimal; {@code null} bleibt {@code null}. */
    public static String sha256(String wert) {
        if (wert == null) return null;
        return sha256(wert.getBytes(StandardCharsets.UTF_8));
    }

    /** SHA-256 eines Inhalts, hexadezimal (z. B. Prüfsumme einer Datei zum Erkennen doppelter Belege). */
    public static String sha256(byte[] inhalt) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(inhalt));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
