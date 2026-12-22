package de.vitaplus.kundenservice;

/**
 * Die Versichertenübersicht (360°) einer Person wurde aufgerufen. {@code anlass} nennt den erkennbaren Grund (offener oder kürzlicher
 * Kontakt, Rückruf, Vorgang, Wiedervorlage) oder ist {@code null}, wenn keiner erkennbar ist. Der Datenschutz prüft daraus auffällige
 * Zugriffe; Inhalte gehen nicht mit.
 */
public record PersonAufgerufen(String kundenId, String name, String art, String benutzerId, String benutzer, String rolle, String zeitpunkt,
                               String anlass) {
}
