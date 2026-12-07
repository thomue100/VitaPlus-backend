package de.vitaplus.gemeinsam;

import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Mandant der laufenden Anfrage. Jede Testerin und jeder Tester bekommt über den Header {@code X-VP-Sandbox} einen eigenen
 * Bestand in einem eigenen Datenbankschema ({@code m_<kennung>}); ohne Header gilt der gemeinsame Bestand im Schema {@code public}.
 */
public final class Mandant {

    public static final String HEADER = "X-VP-Sandbox";
    public static final String STANDARD = "public";
    private static final Pattern KENNUNG = Pattern.compile("^[a-z0-9]{8,32}$");
    private static final ThreadLocal<String> AKTUELL = new ThreadLocal<>();

    private Mandant() {
    }

    /** Gültige Kennungen: 8 bis 32 Kleinbuchstaben oder Ziffern (so kann sie gefahrlos Teil eines Schemanamens sein). */
    public static boolean gueltig(String kennung) {
        return kennung != null && KENNUNG.matcher(kennung).matches();
    }

    public static String schema(String kennung) {
        if (!gueltig(kennung)) throw new IllegalArgumentException("Ungültige Mandantenkennung");
        return "m_" + kennung;
    }

    /** Schema der laufenden Anfrage. */
    public static String aktuellesSchema() {
        String s = AKTUELL.get();
        return s == null ? STANDARD : s;
    }

    public static boolean istSandbox() {
        return AKTUELL.get() != null;
    }

    public static <T> T mit(String schema, Supplier<T> arbeit) {
        String vorher = AKTUELL.get();
        if (STANDARD.equals(schema)) AKTUELL.remove();
        else AKTUELL.set(schema);
        try {
            return arbeit.get();
        } finally {
            if (vorher == null) AKTUELL.remove();
            else AKTUELL.set(vorher);
        }
    }

    public static void mit(String schema, Runnable arbeit) {
        mit(schema, () -> {
            arbeit.run();
            return null;
        });
    }
}
