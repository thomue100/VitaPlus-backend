package de.vitaplus.zugang;

/**
 * Ereignis: Eine Anfrage hat die Zugangsprüfung bestanden und wird gleich bearbeitet. Wer bei eingehenden Anfragen
 * Fälliges nachholen möchte (statt mit Dauer-Timern), hört darauf. Wird im selben Ablauf zugestellt wie die Anfrage.
 */
public record AnfrageZugelassen() {
}
