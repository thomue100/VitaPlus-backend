package de.vitaplus.betrieb;

import java.time.LocalDateTime;
import java.util.List;

/** Erreichbarkeit von Telefon und Live-Chat – wie {@code SERVICEZEITEN} in {@code konfiguration.ts}. */
public final class Servicezeiten {

    private Servicezeiten() {
    }

    /** Wochentage wie in JavaScript ({@code getDay()}: 0 = Sonntag). */
    private record Zeiten(List<Integer> wochentage, String von, String bis, String samstagVon, String samstagBis) {
    }

    private static final Zeiten TELEFON = new Zeiten(List.of(1, 2, 3, 4, 5), "08:00", "20:00", "09:00", "14:00");
    private static final Zeiten CHAT = new Zeiten(List.of(1, 2, 3, 4, 5), "08:00", "18:00", null, null);

    private static boolean offen(Zeiten z, LocalDateTime jetzt) {
        int tag = jetzt.getDayOfWeek().getValue() % 7;
        String hm = "%02d:%02d".formatted(jetzt.getHour(), jetzt.getMinute());
        if (z.wochentage().contains(tag)) return hm.compareTo(z.von()) >= 0 && hm.compareTo(z.bis()) < 0;
        if (tag == 6 && z.samstagVon() != null) return hm.compareTo(z.samstagVon()) >= 0 && hm.compareTo(z.samstagBis()) < 0;
        return false;
    }

    public static boolean telefonOffen(LocalDateTime jetzt) {
        return offen(TELEFON, jetzt);
    }

    public static boolean chatOffen(LocalDateTime jetzt) {
        return offen(CHAT, jetzt);
    }
}
