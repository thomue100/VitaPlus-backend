package de.vitaplus.anmeldung;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import de.vitaplus.gemeinsam.VitaPlusEigenschaften;

/**
 * Verschlüsselt die Schlüssel der Authenticator-App (AES-256-GCM). Der Schlüssel dafür kommt aus der Umgebung
 * ({@code TOTP_SCHLUESSEL}), nicht aus der Datenbank: Wer nur die Datenbank liest, kann keine Codes erzeugen.
 */
@Component
public class Geheimnisse {

    private static final Logger LOG = LoggerFactory.getLogger(Geheimnisse.class);
    private static final String PRAEFIX = "v1:";
    private static final SecureRandom ZUFALL = new SecureRandom();

    private final SecretKeySpec schluessel;

    public Geheimnisse(@Value("${vitaplus.totp-schluessel:}") String basis64, VitaPlusEigenschaften eigenschaften) {
        byte[] roh;
        if (basis64 == null || basis64.isBlank()) {
            if (!eigenschaften.demo()) {
                throw new IllegalStateException("TOTP_SCHLUESSEL fehlt: Im Echtbetrieb ist ein eigener Schlüssel Pflicht (openssl rand -base64 32).");
            }
            LOG.warn("TOTP_SCHLUESSEL fehlt – Demo-Betrieb verwendet einen öffentlichen Entwicklungsschlüssel.");
            roh = sha256("vitaplus-nur-fuer-entwicklung-und-demo");
        } else {
            roh = Base64.getDecoder().decode(basis64.trim());
            if (roh.length != 32) throw new IllegalStateException("TOTP_SCHLUESSEL muss 32 Byte lang sein (Base64).");
        }
        this.schluessel = new SecretKeySpec(roh, "AES");
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static byte[] neuerSchluessel() {
        byte[] s = new byte[20];
        ZUFALL.nextBytes(s);
        return s;
    }

    public String verschluesseln(byte[] klartext) {
        try {
            byte[] iv = new byte[12];
            ZUFALL.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, schluessel, new GCMParameterSpec(128, iv));
            byte[] geheim = c.doFinal(klartext);
            return PRAEFIX + Base64.getEncoder().encodeToString(ByteBuffer.allocate(iv.length + geheim.length).put(iv).put(geheim).array());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public byte[] entschluesseln(String gespeichert) {
        try {
            byte[] alles = Base64.getDecoder().decode(gespeichert.substring(PRAEFIX.length()));
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, schluessel, new GCMParameterSpec(128, alles, 0, 12));
            return c.doFinal(alles, 12, alles.length - 12);
        } catch (GeneralSecurityException | RuntimeException e) {
            throw new IllegalStateException("Schlüssel der Authenticator-App lässt sich nicht entschlüsseln (anderer TOTP_SCHLUESSEL?)", e);
        }
    }
}
