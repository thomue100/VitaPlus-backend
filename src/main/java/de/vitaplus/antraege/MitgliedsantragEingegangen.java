package de.vitaplus.antraege;

import tools.jackson.databind.node.ObjectNode;

/**
 * Ereignis: Über die Website ist ein Mitgliedsantrag eingegangen.
 *
 * @param daten     bereinigte Angaben des Antrags (Kopie)
 * @param einladung Kennung einer Einladung aus dem Vertrieb, falls der Antrag über deren Link gestellt wurde
 */
public record MitgliedsantragEingegangen(String vorgangId, String vorgangsnummer, ObjectNode daten, String einladung) {
}
