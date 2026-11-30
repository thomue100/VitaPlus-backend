package de.vitaplus.gemeinsam;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.MissingNode;

/** Locker typisierter JSON-Rumpf: Werte werden wie in der Simulation bei Bedarf in Text umgewandelt. */
public final class Eingabe {

    private final JsonNode wurzel;

    private Eingabe(JsonNode wurzel) {
        this.wurzel = wurzel == null || !wurzel.isObject() ? MissingNode.getInstance() : wurzel;
    }

    public static Eingabe von(JsonNode body) {
        return new Eingabe(body);
    }

    /** Wert als Text oder {@code null}, wenn er fehlt oder {@code null} ist. */
    public String text(String feld) {
        JsonNode n = wurzel.path(feld);
        if (n.isMissingNode() || n.isNull()) return null;
        if (n.isValueNode()) return n.asString();
        return n.toString();
    }

    /** Text ohne umgebende Leerzeichen, nie {@code null}. */
    public String getrimmt(String feld) {
        String t = text(feld);
        return t == null ? "" : t.trim();
    }

    /** Wahrheitswert nach JavaScript-Regeln (true, nicht-leerer Text, Zahl ungleich 0, Objekt). */
    public boolean wahr(String feld) {
        JsonNode n = wurzel.path(feld);
        if (n.isBoolean()) return n.booleanValue();
        if (n.isNumber()) return n.doubleValue() != 0;
        if (n.isString()) return !n.stringValue().isEmpty();
        return n.isObject() || n.isArray();
    }

    /** Pflichtfeld: fehlt, ist {@code null} oder besteht nur aus Leerzeichen. */
    public String pflicht(String feld) {
        String t = text(feld);
        if (t == null || (wurzel.path(feld).isString() && t.isBlank())) {
            throw new ApiFehler(400, "Pflichtfeld", feld, "PFLICHTFELD");
        }
        return t;
    }
}
