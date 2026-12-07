package de.vitaplus.anmeldung;

import de.vitaplus.benutzer.Benutzer;
import tools.jackson.databind.node.ObjectNode;

/**
 * Ereignis: Ein bestehendes Mitglied hat einen Online-Zugang eingerichtet. Die Bereiche legen daraufhin an, was zum Konto gehört
 * (Gesundheitskarten, familienversicherte Angehörige aus den Stammdaten). Wird in derselben Transaktion zugestellt.
 *
 * @param stammdaten Daten der Mitgliedschaft (u. a. {@code familie}, {@code mitgliedSeit})
 */
public record Registriert(Benutzer benutzer, ObjectNode stammdaten) {
}
