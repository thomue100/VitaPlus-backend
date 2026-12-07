package de.vitaplus.familie;

import de.vitaplus.benutzer.Benutzer;

/**
 * Ereignis: Die jährliche Bestandsprüfung der Familienversicherung ist fällig, und die Person hat kein Online-Konto.
 * Sie bekommt deshalb einen Fragebogen mit Brief-PIN statt einer Anfrage im Postfach.
 */
public record BestandspruefungFaellig(Benutzer versicherter) {
}
