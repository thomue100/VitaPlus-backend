package de.vitaplus.betrieb.internal;

import java.time.LocalDateTime;
import java.util.List;

import de.vitaplus.gemeinsam.Kalender;

/**
 * Erreichbarkeit von Telefon und Live-Chat – wie {@code SERVICEZEITEN} in {@code konfiguration.ts}. Live-Chat und Rückrufe:
 * Servicezeit Montag bis Freitag 8 bis 20 Uhr, nicht an Feiertagen ({@link Kalender}).
 */
public final class Servicezeiten {

    private Servicezeiten() {
    }

    /** Wochentage wie in JavaScript ({@code getDay()}: 0 = Sonntag). */
    private record Zeiten(List<Integer> wochentage, String von, String bis, String samstagVon, String samstagBis) {
    }

    private static final Zeiten TELEFON = new Zeiten(List.of(1, 2, 3, 4, 5), "08:00", "20:00", "09:00", "14:00");

    private static boolean offen(Zeiten z, LocalDateTime jetzt) {
        if (Kalender.feiertag(jetzt.toLocalDate(), Kalender.STANDARD).isPresent()) return false;
        int tag = jetzt.getDayOfWeek().getValue() % 7;
        String hm = "%02d:%02d".formatted(jetzt.getHour(), jetzt.getMinute());
        if (z.wochentage().contains(tag)) return hm.compareTo(z.von()) >= 0 && hm.compareTo(z.bis()) < 0;
        if (tag == 6 && z.samstagVon() != null) return hm.compareTo(z.samstagVon()) >= 0 && hm.compareTo(z.samstagBis()) < 0;
        return false;
    }

    public static boolean telefonOffen(LocalDateTime jetzt) {
        return offen(TELEFON, jetzt);
    }

    /** Live-Chat mit dem Service-Team (Feiertage des Bundeslands der versicherten Person, sonst bundesweite) */
    public static boolean chatOffen(LocalDateTime jetzt, String land) {
        return Kalender.istServicezeit(jetzt, land);
    }

    public static boolean chatOffen(LocalDateTime jetzt) {
        return chatOffen(jetzt, Kalender.STANDARD);
    }

    /** Hinweis außerhalb der Servicezeit mit Vorschlag für den nächsten Termin */
    public static String geschlossenHinweis(LocalDateTime jetzt, String land) {
        LocalDateTime n = Kalender.naechsteServicezeit(jetzt, land);
        String feiertag = Kalender.feiertag(jetzt.toLocalDate(), land).map(f -> " Heute ist " + f + ".").orElse("");
        return "Unser Service-Team ist montags bis freitags von 8 bis 20 Uhr für Sie da – außer an Feiertagen." + feiertag
                + " Die nächste Servicezeit beginnt am " + Kalender.text(n) + ". Gern rufen wir Sie dann zurück, zum Beispiel am "
                + Kalender.text(n.toLocalDate()) + " zwischen 8 und 10 Uhr.";
    }
}
