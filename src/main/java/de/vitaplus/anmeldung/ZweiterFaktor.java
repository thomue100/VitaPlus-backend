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

    public enum Ergebnis { CODE, WIEDERHERSTELLUNGSCODE, FALSCH }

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

    /**
     * Code aus der App (6 Ziffern, jeder nur einmal) oder ein noch nicht verbrauchter Wiederherstellungscode.
     */
    public Ergebnis pruefen(Benutzer b, String eingabe) {
        if (!aktiv(b) || eingabe == null) return Ergebnis.FALSCH;
        String e = eingabe.replaceAll("\\s", "");
        if (e.matches("\\d{6}")) {
            OptionalLong s = Totp.pruefen(geheimnisse.entschluesseln(b.totpGeheimnis), e, zeit.echt().toEpochMilli(), b.totpLetzterSchritt);
            if (s.isEmpty()) return Ergebnis.FALSCH;
            b.totpLetzterSchritt = s.getAsLong();
            return Ergebnis.CODE;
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
    }

    private static String normalisiert(String code) {
        return code.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
    }
}
