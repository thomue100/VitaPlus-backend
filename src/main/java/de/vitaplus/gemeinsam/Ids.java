package de.vitaplus.gemeinsam;

import java.security.SecureRandom;

/** Kurze, zufällige Kennungen im Stil der Simulation (Präfix + Kleinbuchstaben/Ziffern). */
public final class Ids {

    private static final SecureRandom ZUFALL = new SecureRandom();
    private static final char[] ZEICHEN = "0123456789abcdefghijklmnopqrstuvwxyz".toCharArray();

    private Ids() {
    }

    public static String neu(String praefix) {
        return praefix + zufall(10);
    }

    public static String zufall(int laenge) {
        StringBuilder sb = new StringBuilder(laenge);
        for (int i = 0; i < laenge; i++) sb.append(ZEICHEN[ZUFALL.nextInt(ZEICHEN.length)]);
        return sb.toString();
    }

    public static int zahl(int vonInklusive, int bisExklusive) {
        return vonInklusive + ZUFALL.nextInt(bisExklusive - vonInklusive);
    }
}
