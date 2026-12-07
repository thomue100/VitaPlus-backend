package de.vitaplus.vorgaenge;

/** Ereignis: Die versicherte Person hat einen Antrag zurückgezogen (Status STORNIERT). Bereiche räumen Vorgemerktes auf. */
public record VorgangZurueckgezogen(String vorgangId, String typ, String benutzerId) {
}
