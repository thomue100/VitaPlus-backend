package de.vitaplus.vertrieb;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Vertriebsgebiete nach der ersten Ziffer der Postleitzahl. */
public final class Vertriebsgebiete {

    public static final List<String> ALLE = List.of("OST", "NORD", "WEST", "SUED");

    public static final Map<String, String> NAMEN = Map.of("OST", "Ost (PLZ 0–1)", "NORD", "Nord (PLZ 2–3)", "WEST", "West (PLZ 4–5)", "SUED",
            "Süd (PLZ 6–9)");

    private Vertriebsgebiete() {
    }

    /** Gebiet zu einer fünfstelligen Postleitzahl. */
    public static Optional<String> ausPlz(String plz) {
        if (plz == null || !plz.strip().matches("\\d{5}")) return Optional.empty();
        return Optional.of(switch (plz.strip().charAt(0)) {
            case '0', '1' -> "OST";
            case '2', '3' -> "NORD";
            case '4', '5' -> "WEST";
            default -> "SUED";
        });
    }
}
