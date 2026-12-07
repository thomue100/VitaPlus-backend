package de.vitaplus.versicherung;

import de.vitaplus.benutzer.Benutzer;

/**
 * Ereignis: Die jährliche Einkommensanfrage für ein freiwilliges Mitglied ohne Online-Konto ist fällig. Sie geht als
 * Fragebogen mit Brief-PIN raus, höchstens einmal im Kalenderjahr.
 */
public record EinkommensanfrageFaellig(Benutzer versicherter, int jahr) {
}
