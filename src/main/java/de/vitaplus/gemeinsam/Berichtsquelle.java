package de.vitaplus.gemeinsam;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Erweiterungspunkt für das Reporting (VitaSale Modul 9): Jedes Modul liefert anonyme Fakten aus seinen eigenen Tabellen, das Modul
 * reporting fasst sie zusammen. So liest kein Modul fremde Tabellen, und das Reporting sieht nie Personen.
 *
 * <p>Ein Fakt ist ein Ereignis oder ein Tageswert: Tag, beschreibende Merkmale (Klartext, z. B. Kanal „Telefon“, Team „Team Nord“) und
 * Werte, die sich addieren lassen. Der Wert {@code faelle} zählt die zugrunde liegenden Fälle (Personen, Kontakte, Vorgänge) – danach
 * richtet sich das Ausblenden kleiner Zahlen. Merkmale dürfen keine Namen, Kennungen oder Freitexte von Personen enthalten.
 */
public interface Berichtsquelle {

    /** Ein Fakt eines Themas (z. B. {@code KONTAKTE}) an einem Tag */
    record Fakt(String thema, LocalDate tag, Map<String, String> merkmale, Map<String, Double> werte) {
    }

    /** Themen, zu denen dieses Modul Fakten liefert */
    Set<String> themen();

    /** Fakten eines Themas mit Tag im Zeitraum (einschließlich) */
    List<Fakt> fakten(String thema, LocalDate von, LocalDate bis);
}
