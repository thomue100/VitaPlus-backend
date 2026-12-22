package de.vitaplus.kundenservice;

/**
 * Ein Kontakt wurde an eine Abteilung weitergeleitet (Kontaktcenter). Der Datenschutz legt für die Abteilung {@code DATENSCHUTZ} daraus
 * eine Anfrage an. {@code text} ist leer, wenn der Kontakt Leistungsbezug hat.
 */
public record KontaktWeitergeleitet(String kontaktId, String kundenId, String kundenName, String abteilung, String kanal, String eingang,
                                    String betreff, String text, boolean leistungsbezug, String von) {
}
