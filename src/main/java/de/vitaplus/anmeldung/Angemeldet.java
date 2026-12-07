package de.vitaplus.anmeldung;

import de.vitaplus.benutzer.Benutzer;

/**
 * Ereignis: Eine Person hat sich erfolgreich angemeldet. Bereiche, die bei der Anmeldung Fälliges nachholen
 * (Fristen, Zahlungen, Fragebögen), hören darauf. Wird im selben Ablauf und in derselben Transaktion zugestellt.
 */
public record Angemeldet(Benutzer benutzer) {
}
