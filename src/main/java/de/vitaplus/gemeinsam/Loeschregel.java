package de.vitaplus.gemeinsam;

import java.time.LocalDate;
import java.util.List;

/**
 * Erweiterungspunkt für das Lösch- und Aufbewahrungskonzept (VitaSale Modul 10): Jedes Modul beschreibt die Löschregeln seiner
 * eigenen Tabellen und setzt sie selbst durch; das Modul datenschutz zeigt den Katalog, ruft den täglichen Löschlauf auf und
 * protokolliert nur Anzahlen. So löscht kein Modul in fremden Tabellen.
 */
public interface Loeschregel {

    /**
     * Eine Regel. {@code bereich} ist einer der Datenbereiche aus dem Berechtigungskonzept (z. B. {@code KOMMUNIKATION}),
     * {@code aktion} {@code LOESCHEN} oder {@code ANONYMISIEREN}.
     */
    record Regel(String code, String datenart, String bereich, String modul, String frist, String rechtsgrundlage, String aktion) {
    }

    /** Regeln dieses Moduls */
    List<Regel> regeln();

    /** Wie viele Datensätze die Regel am Stichtag erfassen würde (ohne zu löschen) */
    long faellig(String code, LocalDate stichtag);

    /** Setzt die Regel zum Stichtag durch; liefert die Anzahl gelöschter bzw. anonymisierter Datensätze */
    long durchsetzen(String code, LocalDate stichtag);
}
