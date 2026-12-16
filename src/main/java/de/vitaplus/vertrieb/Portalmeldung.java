package de.vitaplus.vertrieb;

/**
 * Neuigkeit für das Partnerportal (Vermittlung, Abrechnung, Nachricht): geht an die Unternehmenskonten des Partners und, wenn ein
 * Vermittler genannt ist, an dessen Konto. Inhalte ohne Mitgliedschafts- oder Gesundheitsdaten.
 *
 * @param vermittlerId betroffener Vermittler (null = nur das Unternehmen)
 * @param nurUnternehmen nur Unternehmenskonten (z. B. Abrechnungen über alle Vermittler)
 */
public record Portalmeldung(String partnerId, String vermittlerId, String titel, String text, String link, boolean nurUnternehmen) {
}
