package de.vitaplus.formulare;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import de.vitaplus.anmeldung.Pruefregeln;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.JsWerte;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Formale Prüfung von Formulardaten gegen den Katalog – wie {@code formulare/formular-pruefung.ts}. */
public final class Formularpruefung {

    public record Option(String wert, String text) {
    }

    public record FeldFehler(String feld, String meldung) {
    }

    private static final String[] MONATE = {"Januar", "Februar", "März", "April", "Mai", "Juni", "Juli", "August", "September", "Oktober",
            "November", "Dezember"};
    private static final Pattern DATUM = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");
    private static final Pattern TELEFON = Pattern.compile("^(\\+\\d{2}|0)[\\d\\s/-]{6,18}$");

    private Formularpruefung() {
    }

    /** Feste Optionen oder zur Laufzeit ermittelte (mögliche Beginntermine). */
    public static List<Option> optionenVon(JsonNode feld, LocalDate heute) {
        List<Option> l = new ArrayList<>();
        if ("MONATSERSTE".equals(feld.path("optionenQuelle").asString(""))) {
            for (int i = 0; i < 6; i++) {
                LocalDate d = heute.withDayOfMonth(1).plusMonths(1 + i);
                l.add(new Option(d.toString(), "1. " + MONATE[d.getMonthValue() - 1] + " " + d.getYear()));
            }
            return l;
        }
        for (JsonNode o : feld.path("optionen")) l.add(new Option(o.path("wert").asString(), o.path("text").asString()));
        return l;
    }

    public static List<JsonNode> bedingungen(JsonNode feld) {
        JsonNode s = feld.path("sichtbarWenn");
        List<JsonNode> l = new ArrayList<>();
        if (s.isArray()) s.forEach(l::add);
        else if (s.isObject()) l.add(s);
        return l;
    }

    static boolean bedingungErfuellt(JsonNode b, JsonNode daten) {
        JsonNode w = daten.path(b.path("feld").asString());
        if (b.has("gesetzt")) return b.path("gesetzt").asBoolean() == JsWerte.wahr(w);
        if (b.has("gleich")) return JsWerte.gleich(w, b.get("gleich"));
        if (b.has("ungleich")) return !JsWerte.gleich(w, b.get("ungleich"));
        if (b.has("in")) {
            for (JsonNode x : b.get("in")) if (JsWerte.gleich(w, x)) return true;
            return false;
        }
        return true;
    }

    public static boolean istSichtbar(JsonNode feld, JsonNode daten) {
        return bedingungen(feld).stream().allMatch(b -> bedingungErfuellt(b, daten));
    }

    public static boolean leer(JsonNode w) {
        return w == null || w.isMissingNode() || w.isNull() || (w.isString() && w.stringValue().isEmpty()) || (w.isArray() && w.isEmpty())
                || (w.isBoolean() && !w.booleanValue());
    }

    public static String pruefeFeld(JsonNode feld, JsonNode wert, JsonNode daten, LocalDate heute) {
        String typ = feld.path("typ").asString();
        if ("info".equals(typ) || !istSichtbar(feld, daten)) return null;
        if (leer(wert)) {
            if (!feld.path("pflicht").asBoolean(false)) return null;
            return "checkbox".equals(typ) ? "Bitte bestätigen Sie diese Angabe." : "Bitte füllen Sie dieses Feld aus.";
        }
        switch (typ) {
            case "text", "textarea" -> {
                String s = JsWerte.text(wert).strip();
                int min = feld.path("minLaenge").asInt(0), max = feld.path("maxLaenge").asInt(0);
                if (min > 0 && s.length() < min) return "Bitte geben Sie mindestens " + min + " Zeichen ein.";
                if (max > 0 && s.length() > max) return "Höchstens " + max + " Zeichen erlaubt.";
                if (feld.hasNonNull("muster") && !Pattern.compile(feld.path("muster").asString()).matcher(s).find()) {
                    return feld.path("musterText").asString("Ungültiges Format.");
                }
                return null;
            }
            case "zahl", "betrag" -> {
                double n = JsWerte.zahl(JsWerte.text(wert).replaceFirst(",", "."));
                if (Double.isNaN(n)) return "Bitte geben Sie eine Zahl ein.";
                if ("zahl".equals(typ) && n != Math.rint(n)) return "Bitte geben Sie eine ganze Zahl ein.";
                if (feld.has("min") && n < feld.path("min").asDouble()) return "Der Wert muss mindestens " + JsWerte.deutsch(feld.path("min").asDouble()) + " betragen.";
                if (feld.has("max") && n > feld.path("max").asDouble()) return "Der Wert darf höchstens " + JsWerte.deutsch(feld.path("max").asDouble()) + " betragen.";
                return null;
            }
            case "datum" -> {
                if (!wert.isString() || !DATUM.matcher(wert.stringValue()).matches()) return "Bitte geben Sie ein gültiges Datum ein.";
                LocalDate d = Datum.parse(wert.stringValue());
                if (feld.path("nichtZukunft").asBoolean(false) && d.isAfter(heute)) return "Das Datum darf nicht in der Zukunft liegen.";
                if (feld.path("nichtVergangenheit").asBoolean(false) && d.isBefore(heute)) return "Das Datum darf nicht in der Vergangenheit liegen.";
                if (feld.has("maxTageZurueck") && d.isBefore(heute.minusDays(feld.path("maxTageZurueck").asLong()))) {
                    return "Das Datum liegt zu weit in der Vergangenheit.";
                }
                if (feld.has("maxTageVoraus") && d.isAfter(heute.plusDays(feld.path("maxTageVoraus").asLong()))) return "Das Datum liegt zu weit in der Zukunft.";
                return null;
            }
            case "auswahl", "radio" -> {
                List<Option> optionen = optionenVon(feld, heute);
                String w = JsWerte.text(wert);
                return !optionen.isEmpty() && optionen.stream().noneMatch(o -> o.wert().equals(w)) ? "Bitte wählen Sie eine gültige Option." : null;
            }
            case "liste" -> {
                if (!wert.isArray()) return "Ungültige Angabe.";
                String eintrag = feld.path("eintragBezeichnung").asString("Eintrag");
                int min = feld.path("minEintraege").asInt(0), max = feld.path("maxEintraege").asInt(0);
                if (min > 0 && wert.size() < min) return "Bitte erfassen Sie mindestens " + min + " " + eintrag + ".";
                if (max > 0 && wert.size() > max) return "Höchstens " + max + " Einträge möglich.";
                for (int i = 0; i < wert.size(); i++) {
                    JsonNode e = wert.get(i);
                    JsonNode eDaten = e != null && e.isObject() ? e : ObjectNodeLeer.INSTANZ;
                    for (JsonNode u : feld.path("unterfelder")) {
                        String m = pruefeFeld(u, eDaten.path(u.path("name").asString()), eDaten, heute);
                        if (m != null) return eintrag + " " + (i + 1) + ", " + u.path("label").asString() + ": " + m;
                    }
                }
                return null;
            }
            case "mehrfach" -> {
                if (!wert.isArray()) return "Bitte wählen Sie gültige Optionen.";
                for (JsonNode w : wert) {
                    boolean gefunden = false;
                    for (JsonNode o : feld.path("optionen")) if (JsWerte.gleich(o.path("wert"), w)) gefunden = true;
                    if (!gefunden) return "Bitte wählen Sie gültige Optionen.";
                }
                return null;
            }
            case "email" -> {
                return Pruefregeln.istEmailGueltig(JsWerte.text(wert).strip()) ? null : "Bitte geben Sie eine gültige E-Mail-Adresse ein.";
            }
            case "telefon" -> {
                return TELEFON.matcher(JsWerte.text(wert).strip()).matches() ? null : "Bitte prüfen Sie die Telefonnummer.";
            }
            case "iban" -> {
                return Pruefregeln.istIbanGueltig(JsWerte.text(wert)) ? null : "Die IBAN ist ungültig.";
            }
            case "datei" -> {
                if (!wert.isArray()) return "Ungültige Dateiangabe.";
                int max = feld.path("maxDateien").asInt(0);
                return max > 0 && wert.size() > max ? "Höchstens " + max + " Dateien erlaubt." : null;
            }
            default -> {
                return null;
            }
        }
    }

    /** Alle Feldfehler, optional nur eines Schritts. */
    public static List<FeldFehler> pruefeFormular(JsonNode def, JsonNode daten, Integer nurSchritt, LocalDate heute) {
        List<FeldFehler> fehler = new ArrayList<>();
        int i = 0;
        for (JsonNode s : def.path("schritte")) {
            if (nurSchritt == null || nurSchritt == i) {
                for (JsonNode feld : s.path("felder")) {
                    String name = feld.path("name").asString();
                    String m = pruefeFeld(feld, daten.path(name), daten, heute);
                    if (m != null) fehler.add(new FeldFehler(name, m));
                }
            }
            i++;
        }
        return fehler;
    }

    /** Entfernt Werte ausgeblendeter Felder und Dateien, damit keine unnötigen Daten gespeichert werden. */
    public static ObjectNode bereinige(JsonNode def, JsonNode daten, ObjectNode ziel) {
        for (JsonNode s : def.path("schritte")) {
            for (JsonNode feld : s.path("felder")) {
                String typ = feld.path("typ").asString();
                if ("info".equals(typ) || "datei".equals(typ)) continue;
                String name = feld.path("name").asString();
                if (istSichtbar(feld, daten) && daten.has(name)) ziel.set(name, daten.get(name).deepCopy());
            }
        }
        return ziel;
    }

    /** Leeres Objekt für Listeneinträge, die kein Objekt sind. */
    private static final class ObjectNodeLeer {
        static final JsonNode INSTANZ = tools.jackson.databind.node.JsonNodeFactory.instance.objectNode();
    }
}
