package de.vitaplus.gemeinsam;

import java.util.Optional;

/**
 * Erweiterungspunkt: besonders geschützte Datensätze (Mitarbeitende der Kasse, Personen des öffentlichen Lebens). Das Modul
 * datenschutz pflegt die Vermerke; die Versichertenübersicht zeigt den Hinweis, dass jeder Zugriff dem Datenschutz gemeldet wird.
 */
public interface Schutzvermerke {

    /** Hinweistext, wenn die Person einen Schutzvermerk hat */
    Optional<String> vermerk(String kundenId);
}
