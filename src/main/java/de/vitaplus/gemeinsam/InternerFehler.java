package de.vitaplus.gemeinsam;

/**
 * Ereignis: Bei einer Anfrage ist ein unerwarteter technischer Fehler aufgetreten (HTTP 500).
 *
 * @param quelle  z. B. {@code BACKEND}
 * @param meldung Fehlermeldung
 * @param details Stacktrace
 * @param pfad    Methode und Pfad der Anfrage
 */
public record InternerFehler(String quelle, String meldung, String details, String pfad) {
}
