package de.vitaplus.anmeldung;

/**
 * Erweiterungspunkt: Hat eine Person eine aktive GesundheitsID? Das weiß das Modul konto (elektronische Patientenakte); es stellt
 * dafür eine Spring-Bean bereit, damit die Anmeldung das Modul konto nicht kennen muss.
 */
public interface GesundheitsIdPruefung {

    boolean aktiv(String benutzerId);
}
