package de.vitaplus.betrieb.internal;

/**
 * Kontaktdaten der (fiktiven) VitaPlus – einzige Quelle im Backend für {@code /api/kontakt}. Gleiche Werte wie {@code KONTAKT}
 * in {@code konfiguration.ts} des Frontends (Footer, Impressum, Simulation). Die Servicezeiten-Texte erzeugt
 * {@link Servicezeiten} aus denselben Zeiten, mit denen die Erreichbarkeit berechnet wird.
 */
final class Kontakt {

    private Kontakt() {
    }

    static final String TELEFON = "0800 123 456 0";
    static final String MEDIZINISCHE_HOTLINE = "0800 123 456 9";
    static final String AUSLAND = "+49 30 99887 0";
    static final String OMBUDSSTELLE_EMAIL = "ombudsstelle@vitaplus.de";
}
