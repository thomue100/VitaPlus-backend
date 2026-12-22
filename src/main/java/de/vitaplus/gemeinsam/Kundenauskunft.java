package de.vitaplus.gemeinsam;

import java.util.List;
import java.util.Optional;

/**
 * Erweiterungspunkt für Anfragen von Betroffenen in VitaSale (Art. 15–21 DSGVO): Jedes Modul beschreibt die Daten einer Person
 * (Kundennummer) aus seinen eigenen Tabellen mit Zweck, Rechtsgrundlage, Empfängern und Speicherdauer und setzt Löschung,
 * Einschränkung oder Widerspruch selbst um. Das Modul datenschutz setzt die Auskunft zusammen und liest keine fremden Tabellen.
 */
public interface Kundenauskunft {

    /**
     * Ein Bereich der Auskunft. {@code eintraege} sind kurze Zeilen ohne Inhalte mit Leistungsbezug; {@code loeschbar} sagt, ob der
     * Bereich auf ein Löschverlangen hin gelöscht werden kann, {@code loeschhinweis} begründet die Antwort.
     */
    record Bereich(String code, String titel, String zweck, String rechtsgrundlage, String empfaenger, String speicherdauer, String herkunft,
                   List<String> eintraege, boolean loeschbar, String loeschhinweis) {
    }

    /** Bereiche dieses Moduls für die Person (leer, wenn das Modul nichts zu ihr speichert) */
    List<Bereich> fuer(String kundenId);

    /**
     * Setzt eine Anfrage um ({@code LOESCHUNG}, {@code EINSCHRAENKUNG} oder {@code WIDERSPRUCH}); liefert je Maßnahme einen Satz für
     * das Ergebnis. {@code b} ist die Person im Datenschutz.
     */
    List<String> umsetzen(String kundenId, String art, String anfrageId, de.vitaplus.benutzer.Benutzer b);

    /** Name der Person, wenn dieses Modul die Person kennt */
    default Optional<String> name(String kundenId) {
        return Optional.empty();
    }
}
