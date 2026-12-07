package de.vitaplus.konto.internal;

/** Bereiche der Datenkopie (Art. 15 DSGVO) in der Reihenfolge der Simulation: Schlüssel und Tabelle mit {@code benutzer_id} und {@code daten}. */
public final class Datenexport {

    private Datenexport() {
    }

    public static final String[][] WEITERE = {
            {"bonus", "bonusmassnahme"},
            {"gesundheitskarten", "gesundheitskarte"},
            {"termine", "termin"},
            {"beitragskonto", "beitragsbuchung"},
            {"zuzahlungen", "zuzahlung"},
            {"leistungsdaten", "leistungsdatum"},
            {"einwilligungen", "einwilligung"},
            {"vollmachten", "vollmacht"},
    };
}
