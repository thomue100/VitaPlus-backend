package de.vitaplus.anmeldung;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Fachliche Prüfungen wie in {@code util/pruefungen.ts} des Frontends. */
public final class Pruefregeln {

    private static final Pattern VERSICHERTENNUMMER = Pattern.compile("^[A-Z]\\d{9}$");
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[a-z]{2,}$", Pattern.CASE_INSENSITIVE);

    private Pruefregeln() {
    }

    public static boolean istVersichertennummerFormal(String nr) {
        return nr != null && VERSICHERTENNUMMER.matcher(nr.trim().toUpperCase()).matches();
    }

    public static boolean istEmailGueltig(String email) {
        return email != null && EMAIL.matcher(email).matches();
    }

    /** Mindestens 10 Zeichen mit Groß- und Kleinbuchstaben, Ziffer und Sonderzeichen. */
    public static boolean istPasswortRegelkonform(String pw) {
        String p = pw == null ? "" : pw;
        return p.length() >= 10
                && p.matches("(?s).*[A-ZÄÖÜ].*")
                && p.matches("(?s).*[a-zäöüß].*")
                && p.matches("(?s).*\\d.*")
                && p.matches("(?s).*[^A-Za-z0-9ÄÖÜäöüß].*");
    }

    /** Enthält das Passwort einen der Werte (ab 3 Zeichen), etwa Name oder Geburtsjahr? */
    public static boolean enthaeltPersoenlicheDaten(String pw, String... werte) {
        String p = (pw == null ? "" : pw).toLowerCase();
        return Stream.of(werte).filter(w -> w != null && w.length() >= 3).anyMatch(w -> p.contains(w.toLowerCase()));
    }

    private static final java.util.Map<String, Integer> IBAN_LAENGEN = java.util.Map.ofEntries(java.util.Map.entry("DE", 22),
            java.util.Map.entry("AT", 20), java.util.Map.entry("CH", 21), java.util.Map.entry("NL", 18), java.util.Map.entry("BE", 16),
            java.util.Map.entry("FR", 27), java.util.Map.entry("IT", 27), java.util.Map.entry("ES", 24), java.util.Map.entry("PL", 28),
            java.util.Map.entry("LU", 20), java.util.Map.entry("DK", 18));

    /** Länderlänge und Prüfziffer (Modulo 97). */
    public static boolean istIbanGueltig(String iban) {
        String n = iban == null ? "" : iban.replaceAll("\\s+", "").toUpperCase();
        if (!n.matches("^[A-Z]{2}\\d{2}[A-Z0-9]+$")) return false;
        Integer laenge = IBAN_LAENGEN.get(n.substring(0, 2));
        if (laenge == null || n.length() != laenge) return false;
        String umgestellt = n.substring(4) + n.substring(0, 4);
        int rest = 0;
        for (char ch : umgestellt.toCharArray()) {
            String wert = ch >= 'A' && ch <= 'Z' ? String.valueOf(ch - 55) : String.valueOf(ch);
            for (char z : wert.toCharArray()) rest = (rest * 10 + (z - '0')) % 97;
        }
        return rest == 1;
    }

    public static Optional<LocalDate> datum(String iso) {
        try {
            return iso == null ? Optional.empty() : Optional.of(LocalDate.parse(iso.trim()));
        } catch (DateTimeParseException e) {
            return Optional.empty();
        }
    }
}
