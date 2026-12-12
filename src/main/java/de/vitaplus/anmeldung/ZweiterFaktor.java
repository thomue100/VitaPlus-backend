package de.vitaplus.anmeldung;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;

import org.springframework.stereotype.Component;

import de.vitaplus.anmeldung.internal.Totp;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Hash;
import de.vitaplus.gemeinsam.Zeit;

/**
 * Zweiter Faktor mit Authenticator-App (TOTP) und Wiederherstellungscodes. Ändert nur den {@link Benutzer}; speichern
 * muss der Aufrufer.
 */
@Component
public class ZweiterFaktor {

    public enum Ergebnis { CODE, SMS, WIEDERHERSTELLUNGSCODE, FALSCH }

    /** Gültigkeit eines SMS-Codes */
    public static final int SMS_MINUTEN = 10;

    public record Einrichtung(String schluessel, String uri) {
    }

    /** Ohne leicht verwechselbare Zeichen (0/O, 1/I/L). */
    private static final char[] ZEICHEN = "ABCDEFGHJKMNPQRSTUVWXYZ23456789".toCharArray();
    private static final int ANZAHL_CODES = 10;
    private static final SecureRandom ZUFALL = new SecureRandom();

    private final Geheimnisse geheimnisse;
    private final Zeit zeit;

    public ZweiterFaktor(Geheimnisse geheimnisse, Zeit zeit) {
        this.geheimnisse = geheimnisse;
        this.zeit = zeit;
    }

    /** Ist die Anmeldung mit Authenticator-App eingerichtet? */
    public static boolean aktiv(Benutzer b) {
        return b.zweiFaktorAktiv && b.totpGeheimnis != null;
    }

    /** SMS als zusätzlicher Weg zum Code: nur zusammen mit der Authenticator-App und mit hinterlegter Mobilnummer */
    public static boolean smsAktiv(Benutzer b) {
        return aktiv(b) && b.profil.path("smsZweitfaktor").asBoolean(false) && b.profilText("mobil") != null && !b.profilText("mobil").isBlank();
    }

    /** Neuer Einmal-Code für die SMS; gespeichert wird nur sein Hash mit Ablaufzeit (ein neuer Code ersetzt den alten). */
    public String smsCode(Benutzer b) {
        String code = String.format(Locale.ROOT, "%06d", ZUFALL.nextInt(1_000_000));
        b.zweiFaktorCode = "sms:" + Hash.sha256(code) + ":" + zeit.echt().plusSeconds(SMS_MINUTEN * 60L).toEpochMilli();
        return code;
    }

    private boolean smsCodePasst(Benutzer b, String code) {
        String[] t = b.zweiFaktorCode == null ? new String[0] : b.zweiFaktorCode.split(":");
        if (t.length != 3 || !"sms".equals(t[0]) || !smsAktiv(b)) return false;
        if (zeit.echt().toEpochMilli() > Long.parseLong(t[2])) return false;
        return java.security.MessageDigest.isEqual(t[1].getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                Hash.sha256(code).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    }

    /**
     * Code aus der App (6 Ziffern, jeder nur einmal), ein SMS-Code (falls eingerichtet; gilt einmal) oder ein noch nicht verbrauchter
     * Wiederherstellungscode.
     */
    public Ergebnis pruefen(Benutzer b, String eingabe) {
        if (!aktiv(b) || eingabe == null) return Ergebnis.FALSCH;
        String e = eingabe.replaceAll("\\s", "");
        if (e.matches("\\d{6}")) {
            OptionalLong s = Totp.pruefen(geheimnisse.entschluesseln(b.totpGeheimnis), e, zeit.echt().toEpochMilli(), b.totpLetzterSchritt);
            if (s.isPresent()) {
                b.totpLetzterSchritt = s.getAsLong();
                return Ergebnis.CODE;
            }
            if (smsCodePasst(b, e)) {
                b.zweiFaktorCode = "";
                return Ergebnis.SMS;
            }
            return Ergebnis.FALSCH;
        }
        String hash = Hash.sha256(normalisiert(e));
        if (b.wiederherstellungscodes.remove(hash)) return Ergebnis.WIEDERHERSTELLUNGSCODE;
        return Ergebnis.FALSCH;
    }

    /** Neuer Schlüssel, gültig erst nach {@link #bestaetigen}. */
    public Einrichtung beginnen(Benutzer b) {
        byte[] s = Geheimnisse.neuerSchluessel();
        b.totpAusstehend = geheimnisse.verschluesseln(s);
        return new Einrichtung(Totp.base32(s), Totp.uri(s, b.email));
    }

    /** Einrichtung abschließen, wenn der Code zum neuen Schlüssel passt; liefert die Wiederherstellungscodes (nur jetzt im Klartext). */
    public List<String> bestaetigen(Benutzer b, String code) {
        if (b.totpAusstehend == null) throw new ApiFehler(409, "Bitte starten Sie die Einrichtung erneut.", null, "KEINE_EINRICHTUNG");
        byte[] s = geheimnisse.entschluesseln(b.totpAusstehend);
        OptionalLong schritt = Totp.pruefen(s, code == null ? "" : code.replaceAll("\\s", ""), zeit.echt().toEpochMilli(), 0);
        if (schritt.isEmpty()) {
            throw new ApiFehler(400, "Der Code passt nicht. Bitte prüfen Sie, ob die Uhrzeit Ihres Smartphones stimmt, und geben Sie den aktuellen Code ein.",
                    "code", "CODE_FALSCH");
        }
        b.totpGeheimnis = b.totpAusstehend;
        b.totpAusstehend = null;
        b.totpLetzterSchritt = schritt.getAsLong();
        b.zweiFaktorAktiv = true;
        return neueWiederherstellungscodes(b);
    }

    public List<String> neueWiederherstellungscodes(Benutzer b) {
        List<String> klartext = new ArrayList<>();
        List<String> hashes = new ArrayList<>();
        for (int i = 0; i < ANZAHL_CODES; i++) {
            StringBuilder c = new StringBuilder();
            for (int j = 0; j < 10; j++) c.append(ZEICHEN[ZUFALL.nextInt(ZEICHEN.length)]);
            String code = c.substring(0, 5) + "-" + c.substring(5);
            klartext.add(code);
            hashes.add(Hash.sha256(normalisiert(code)));
        }
        b.wiederherstellungscodes = hashes;
        return klartext;
    }

    public void entfernen(Benutzer b) {
        b.zweiFaktorAktiv = false;
        b.totpGeheimnis = null;
        b.totpAusstehend = null;
        b.totpLetzterSchritt = 0;
        b.wiederherstellungscodes = new ArrayList<>();
        b.zweiFaktorCode = "";
        b.profil.remove("smsZweitfaktor");
    }

    private static String normalisiert(String code) {
        return code.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
    }
}
