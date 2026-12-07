package de.vitaplus.dateien;

import de.vitaplus.benutzer.Benutzer;

/**
 * Erweiterungspunkt: Wer außer der Eigentümerin bzw. dem Eigentümer und Mitarbeitenden darf eine Datei abrufen? Andere Module
 * stellen dafür eine Spring-Bean bereit (z. B. das Modul konto für Bevollmächtigte mit Online-Zugriff). So muss das Modul dateien
 * diese Module nicht kennen.
 */
public interface DateiZugriff {

    /** Darf {@code anfragend} die Dateien von {@code eigentuemerId} abrufen? */
    boolean erlaubt(String eigentuemerId, Benutzer anfragend);
}
