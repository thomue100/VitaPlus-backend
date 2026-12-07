package de.vitaplus.gemeinsam;

import java.util.List;
import java.util.Map;

/**
 * Erweiterungspunkt für die Datenauskunft nach Art. 15 DSGVO: Jedes Modul liefert die gespeicherten Daten einer Person aus seinen
 * eigenen Tabellen, das Modul konto setzt die Auskunft zusammen. So liest kein Modul fremde Tabellen.
 */
public interface Datenauskunft {

    /** Bereiche dieses Moduls (z. B. {@code bonus}, {@code termine}) mit ihren Datensätzen */
    Map<String, List<?>> fuer(String benutzerId);
}
