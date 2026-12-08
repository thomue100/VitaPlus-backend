package de.vitaplus.gemeinsam;

import java.math.BigDecimal;

import tools.jackson.databind.JsonNode;

/**
 * JSON-Werte so auswerten, wie es die Simulation in JavaScript tut: Wahrheitswert, strikte Gleichheit,
 * {@code String(x)} und {@code Number(x)}. Formulardaten kommen ungetypt vom Client, deshalb zählt die gleiche Auslegung.
 */
public final class JsWerte {

    private JsWerte() {
    }

    public static boolean wahr(JsonNode n) {
        if (n == null || n.isMissingNode() || n.isNull()) return false;
        if (n.isBoolean()) return n.booleanValue();
        if (n.isNumber()) return n.doubleValue() != 0 && !Double.isNaN(n.doubleValue());
        if (n.isString()) return !n.stringValue().isEmpty();
        return true;
    }

    /** {@code w === x}; Zahlen gelten unabhängig von ihrer Darstellung (1 und 1.0) als gleich. */
    public static boolean gleich(JsonNode a, JsonNode b) {
        boolean aFehlt = a == null || a.isMissingNode();
        boolean bFehlt = b == null || b.isMissingNode();
        if (aFehlt || bFehlt) return aFehlt && bFehlt;
        if (a.isNumber() && b.isNumber()) return a.doubleValue() == b.doubleValue();
        if (a.isContainer() || b.isContainer()) return false;
        return a.equals(b);
    }

    /** {@code String(x)} für einfache Werte. */
    public static String text(JsonNode n) {
        if (n == null || n.isMissingNode()) return "undefined";
        if (n.isNull()) return "null";
        if (n.isNumber()) return zahlText(n.doubleValue());
        if (n.isValueNode()) return n.asString();
        if (n.isArray()) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < n.size(); i++) {
                if (i > 0) sb.append(',');
                JsonNode e = n.get(i);
                if (!e.isNull()) sb.append(text(e));
            }
            return sb.toString();
        }
        return "[object Object]";
    }

    /** {@code Number(x)}; nicht umwandelbare Werte ergeben NaN. */
    public static double zahl(JsonNode n) {
        if (n == null || n.isMissingNode()) return Double.NaN;
        if (n.isNull()) return 0;
        if (n.isBoolean()) return n.booleanValue() ? 1 : 0;
        if (n.isNumber()) return n.doubleValue();
        if (n.isString()) return zahl(n.stringValue());
        return Double.NaN;
    }

    public static double zahl(String s) {
        String t = s.strip();
        if (t.isEmpty()) return 0;
        if (t.matches("[+-]?Infinity")) return t.startsWith("-") ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY;
        if (!t.matches("[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?")) return Double.NaN;
        return Double.parseDouble(t);
    }

    /** Zahl wie JavaScript sie als Text ausgibt (ganze Zahlen ohne „.0“). */
    public static String zahlText(double d) {
        if (d == Math.rint(d) && !Double.isInfinite(d) && Math.abs(d) < 1e21) return String.valueOf((long) d);
        return new BigDecimal(String.valueOf(d)).stripTrailingZeros().toPlainString();
    }

    /** {@code n.toLocaleString('de-DE')}: Tausenderpunkte, höchstens drei Nachkommastellen. */
    public static String deutsch(double d) {
        return deutschFormat(d, 0, 3);
    }

    /** Betrag wie {@code euro()} der Simulation, z. B. „1.234,50 €“. */
    public static String euro(double d) {
        return deutschFormat(d, 2, 2) + " €";
    }

    /**
     * Deutsche Zahlendarstellung ohne Locale-Daten (das Native Image enthält nur die Standard-Locale):
     * Tausenderpunkte, Dezimalkomma, Rundung wie {@code NumberFormat} (kaufmännisch zur geraden Ziffer).
     */
    public static String deutschFormat(double d, int minNachkomma, int maxNachkomma) {
        if (Double.isNaN(d) || Double.isInfinite(d)) return String.valueOf(d);
        java.math.BigDecimal x = new java.math.BigDecimal(Double.toString(d)).setScale(maxNachkomma, java.math.RoundingMode.HALF_EVEN);
        boolean negativ = x.signum() < 0;
        String[] teile = x.abs().toPlainString().split("\\.");
        String ganz = teile[0];
        String nachkomma = teile.length > 1 ? teile[1] : "";
        while (nachkomma.length() > minNachkomma && nachkomma.endsWith("0")) nachkomma = nachkomma.substring(0, nachkomma.length() - 1);
        StringBuilder g = new StringBuilder();
        for (int i = 0; i < ganz.length(); i++) {
            if (i > 0 && (ganz.length() - i) % 3 == 0) g.append('.');
            g.append(ganz.charAt(i));
        }
        return (negativ ? "-" : "") + g + (nachkomma.isEmpty() ? "" : "," + nachkomma);
    }

    /** {@code Math.round(n * 100) / 100}. */
    public static double r2(double d) {
        return Math.floor(d * 100 + 0.5) / 100;
    }

    /** Pflichtangabe wie {@code pflicht()} der Simulation: fehlt, null oder leerer Text ergibt HTTP 400 am Feld. */
    public static void pflicht(JsonNode w, String feld) {
        if (w == null || w.isMissingNode() || w.isNull() || (w.isString() && w.stringValue().isBlank())) {
            throw new ApiFehler(400, "Pflichtfeld", feld, "PFLICHTFELD");
        }
    }
}
