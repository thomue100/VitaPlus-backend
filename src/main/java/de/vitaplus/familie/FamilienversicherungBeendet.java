package de.vitaplus.familie;

/**
 * Ereignis: Die Familienversicherung einer angehörigen Person endet (Fristablauf, Abmeldung, Entscheidung, unbeantwortete
 * Bestandsprüfung). Ihre Gesundheitskarten werden ab dem Folgetag gesperrt (Modul versicherung).
 *
 * @param endetAm letzter Tag der Versicherung (ISO-Datum)
 */
public record FamilienversicherungBeendet(String familienmitgliedId, String endetAm) {
}
