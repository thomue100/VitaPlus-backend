package de.vitaplus.vorgaenge;

import de.vitaplus.benutzer.Benutzer;

/**
 * Ereignis: Ein Vorgang hat einen neuen Status, und nicht die versicherte Person selbst hat ihn ausgelöst.
 *
 * @param versicherter Inhaber des Vorgangs
 * @param statusText   lesbarer Status, z. B. „In Prüfung“
 */
public record VorgangStatusGeaendert(Benutzer versicherter, String vorgangId, String vorgangsnummer, String status, String statusText) {
}
