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

    public static Optional<LocalDate> datum(String iso) {
        try {
            return iso == null ? Optional.empty() : Optional.of(LocalDate.parse(iso.trim()));
        } catch (DateTimeParseException e) {
            return Optional.empty();
        }
    }
}
