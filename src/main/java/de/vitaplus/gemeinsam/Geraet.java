package de.vitaplus.gemeinsam;

/** Lesbare Gerätebeschreibung aus dem User-Agent, z. B. „Chrome auf Windows“. */
public final class Geraet {

    private Geraet() {
    }

    public static String beschreibung(String userAgent) {
        String u = userAgent == null ? "" : userAgent;
        String browser = u.contains("Edg/") ? "Edge" : u.contains("Firefox/") ? "Firefox" : u.contains("Chrome/") ? "Chrome"
                : u.contains("Safari/") ? "Safari" : "Browser";
        String os = u.contains("Windows") ? "Windows" : u.contains("Android") ? "Android"
                : (u.contains("iPhone") || u.contains("iPad")) ? "iOS" : u.contains("Mac OS X") ? "macOS"
                : u.contains("Linux") ? "Linux" : "unbekannt";
        return browser + " auf " + os;
    }
}
