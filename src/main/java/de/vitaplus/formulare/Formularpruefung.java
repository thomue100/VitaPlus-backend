package de.vitaplus.formulare;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import de.vitaplus.gemeinsam.Pruefregeln;
import de.vitaplus.regelwerk.Grenzwerte;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.JsWerte;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Formale Prüfung von Formulardaten gegen den Katalog – wie {@code formulare/formular-pruefung.ts}: Bedingungen
 * (Vergleiche auf Punktpfaden, alle/eine/nicht), berechnete Werte, Kontextdaten, Gruppen und Listen, bedingte
 * Pflichtfelder, Schritte mit Bedingungen und Bereinigung ausgeblendeter Angaben.
 */
public final class Formularpruefung {

    public record Option(String wert, String text) {
    }

    /** Fehler an einem Feld; {@code feld} ist ein Pfad wie „einkommen.minijob“ oder „personen[1].geburtsdatum“. */
    public record FeldFehler(String feld, String meldung) {
    }

    private static final JsonNodeFactory F = JsonNodeFactory.instance;
    private static final String[] MONATE = {"Januar", "Februar", "März", "April", "Mai", "Juni", "Juli", "August", "September", "Oktober",
            "November", "Dezember"};
    private static final Pattern DATUM = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");
    private static final Pattern DATUM_ANFANG = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}.*");
    private static final Pattern TELEFON = Pattern.compile("^(\\+\\d{2}|0)[\\d\\s/-]{6,18}$");

    private Formularpruefung() {
    }

    // ---------------------------------------------------------------- Werte und Bedingungen

    /** Wert unter einem Punktpfad */
    public static JsonNode wertAn(JsonNode daten, String pfad) {
        JsonNode w = daten;
        for (String teil : pfad.split("\\.")) {
            if (w == null || !w.isObject()) return null;
            w = w.get(teil);
        }
        return w;
    }

    public static boolean leer(JsonNode w) {
        return w == null || w.isMissingNode() || w.isNull() || (w.isString() && w.stringValue().isEmpty()) || (w.isArray() && w.isEmpty())
                || (w.isBoolean() && !w.booleanValue());
    }

    /** Zahl oder null (fehlend, leer, Wahrheitswert, nicht umwandelbar) */
    static Double zahl(JsonNode w) {
        if (w == null || w.isMissingNode() || w.isNull() || w.isBoolean() || (w.isString() && w.stringValue().isEmpty())) return null;
        double d = JsWerte.zahl(w);
        return Double.isNaN(d) ? null : d;
    }

    private static boolean gleich(JsonNode a, JsonNode b) {
        return a != null && !a.isMissingNode() && JsWerte.gleich(a, b);
    }

    private static boolean vergleichErfuellt(JsonNode b, JsonNode daten) {
        JsonNode w = wertAn(daten, b.path("feld").asString());
        if (b.has("gesetzt")) return b.path("gesetzt").asBoolean() != leer(w);
        if (b.has("gleich")) return gleich(w, b.get("gleich"));
        if (b.has("ungleich")) return !gleich(w, b.get("ungleich"));
        if (b.has("in")) {
            for (JsonNode x : b.get("in")) if (gleich(w, x)) return true;
            return false;
        }
        if (b.has("nichtIn")) {
            for (JsonNode x : b.get("nichtIn")) if (gleich(w, x)) return false;
            return true;
        }
        Double n = zahl(w);
        if (b.has("groesser")) return n != null && n > b.path("groesser").asDouble();
        if (b.has("kleiner")) return n != null && n < b.path("kleiner").asDouble();
        if (b.has("mindestens")) return n != null && n >= b.path("mindestens").asDouble();
        if (b.has("hoechstens")) return n != null && n <= b.path("hoechstens").asDouble();
        return true;
    }

    /** Bedingung auf den Daten einer Ebene (Formular bzw. Listeneintrag) */
    public static boolean bedingungErfuellt(JsonNode b, JsonNode daten) {
        if (b.has("alle")) {
            for (JsonNode x : b.get("alle")) if (!bedingungErfuellt(x, daten)) return false;
            return true;
        }
        if (b.has("eine")) {
            for (JsonNode x : b.get("eine")) if (bedingungErfuellt(x, daten)) return true;
            return false;
        }
        if (b.has("nicht")) return !bedingungErfuellt(b.get("nicht"), daten);
        return vergleichErfuellt(b, daten);
    }

    /** sichtbarWenn als eine Bedingung (Liste = alle) oder null */
    public static JsonNode sichtbarkeit(JsonNode feld) {
        JsonNode s = feld.path("sichtbarWenn");
        if (s.isArray()) {
            if (s.isEmpty()) return null;
            if (s.size() == 1) return s.get(0);
            ObjectNode alle = F.objectNode();
            alle.set("alle", s);
            return alle;
        }
        return s.isObject() ? s : null;
    }

    public static boolean istSichtbar(JsonNode feldOderSchritt, JsonNode daten) {
        JsonNode b = sichtbarkeit(feldOderSchritt);
        return b == null || bedingungErfuellt(b, daten);
    }

    public static boolean istPflicht(JsonNode feld, JsonNode daten) {
        if (feld.has("pflichtWenn")) return bedingungErfuellt(feld.get("pflichtWenn"), daten);
        return feld.path("pflicht").asBoolean(false);
    }

    // ---------------------------------------------------------------- Berechnete Werte

    private static JsonNode operand(JsonNode pfad, JsonNode ebene, JsonNode wurzel) {
        if (pfad.isNumber()) return pfad;
        String p = pfad.asString("");
        if (p.startsWith("/")) return wertAn(wurzel, p.substring(1));
        if (p.startsWith("_kontext.")) return wertAn(wurzel, p);
        return wertAn(ebene, p);
    }

    private static LocalDate datumOder(JsonNode w, LocalDate ersatz) {
        return w != null && w.isString() && DATUM_ANFANG.matcher(w.stringValue()).matches() ? Datum.parse(w.stringValue()) : ersatz;
    }

    private static JsonNode berechne(JsonNode b, JsonNode ebene, JsonNode wurzel, LocalDate heute) {
        switch (b.path("art").asString()) {
            case "alter" -> {
                JsonNode g = operand(b.path("geburtsdatum"), ebene, wurzel);
                if (g == null || !g.isString() || !DATUM_ANFANG.matcher(g.stringValue()).matches()) return null;
                LocalDate stichtag = datumOder(b.has("stichtag") ? operand(b.path("stichtag"), ebene, wurzel) : null, heute);
                return F.numberNode(Datum.alterAm(g.stringValue(), stichtag));
            }
            case "summe" -> {
                double s = 0;
                for (JsonNode t : b.path("teile")) {
                    Double n = zahl(operand(t.path("feld"), ebene, wurzel));
                    s += Math.max(0, (n == null ? 0 : n) - t.path("abzug").asDouble(0)) * t.path("faktor").asDouble(1);
                }
                return F.numberNode(JsWerte.r2(s));
            }
            case "grenzwert" -> {
                Grenzwerte.Jahreswerte gw = Grenzwerte.fuer(datumOder(b.has("stichtag") ? operand(b.path("stichtag"), ebene, wurzel) : null, heute));
                return F.numberNode(switch (b.path("wert").asString()) {
                    case "minijob" -> gw.minijob();
                    case "jahresarbeitsentgeltgrenze" -> gw.jahresarbeitsentgeltgrenze();
                    case "jahresarbeitsentgeltgrenzeMonat" -> gw.jahresarbeitsentgeltgrenzeMonat();
                    default -> gw.gesamteinkommen();
                });
            }
            case "vergleich" -> {
                Double l = zahl(operand(b.path("links"), ebene, wurzel)), r = zahl(operand(b.path("rechts"), ebene, wurzel));
                if (l == null || r == null) return F.booleanNode(false);
                return F.booleanNode(switch (b.path("op").asString()) {
                    case ">" -> l > r;
                    case ">=" -> l >= r;
                    case "<" -> l < r;
                    case "<=" -> l <= r;
                    default -> l.equals(r);
                });
            }
            case "anzahl" -> {
                JsonNode liste = operand(b.path("liste"), ebene, wurzel);
                int n = 0;
                if (liste != null && liste.isArray()) {
                    for (JsonNode e : liste) if (!b.has("bedingung") || bedingungErfuellt(b.get("bedingung"), e == null ? F.objectNode() : e)) n++;
                }
                return F.numberNode(n);
            }
            case "kopie" -> {
                JsonNode w = operand(b.path("quelle"), ebene, wurzel);
                return w == null ? null : w.deepCopy();
            }
            case "eintrag" -> {
                JsonNode liste = operand(b.path("liste"), ebene, wurzel), gesucht = operand(b.path("wert"), ebene, wurzel);
                if (liste == null || !liste.isArray() || gesucht == null || gesucht.isNull() || gesucht.isMissingNode() || "".equals(gesucht.asString(null))) return null;
                for (JsonNode e : liste) {
                    if (e != null && gesucht.equals(e.path(b.path("schluessel").asString()))) {
                        JsonNode w = e.path(b.path("feld").asString());
                        return w.isMissingNode() ? null : w.deepCopy();
                    }
                }
                return null;
            }
            default -> {
                return null;
            }
        }
    }

    /** Berechnungsplan eines Formulars: Formularwerte und je Liste (Pfad über Gruppen) die Werte der Einträge */
    public static ObjectNode berechnungsplan(JsonNode def) {
        ObjectNode plan = F.objectNode();
        plan.set("wurzel", def.has("berechnet") ? def.get("berechnet").deepCopy() : F.arrayNode());
        ArrayNode listen = plan.putArray("listen");
        List<JsonNode> felder = new ArrayList<>();
        for (JsonNode s : def.path("schritte")) s.path("felder").forEach(felder::add);
        listenSammeln(felder, "", listen);
        return plan;
    }

    private static void listenSammeln(Iterable<JsonNode> felder, String praefix, ArrayNode listen) {
        for (JsonNode f : felder) {
            String typ = f.path("typ").asString();
            if ("gruppe".equals(typ)) listenSammeln(f.path("unterfelder"), praefix + f.path("name").asString() + ".", listen);
            else if ("liste".equals(typ) && f.path("berechnet").isArray() && !f.path("berechnet").isEmpty()) {
                listen.addObject().put("pfad", praefix + f.path("name").asString()).set("berechnet", f.get("berechnet").deepCopy());
            }
        }
    }

    private static void listenAnwenden(JsonNode plan, ObjectNode wurzel, LocalDate heute) {
        for (JsonNode l : plan.path("listen")) {
            String[] teile = l.path("pfad").asString().split("\\.");
            JsonNode eltern = wurzel;
            for (int i = 0; i < teile.length - 1 && eltern != null; i++) eltern = eltern.get(teile[i]);
            if (!(eltern instanceof ObjectNode o) || !o.path(teile[teile.length - 1]).isArray()) continue;
            ArrayNode neu = F.arrayNode();
            for (JsonNode e : o.get(teile[teile.length - 1])) {
                ObjectNode eintrag = e != null && e.isObject() ? ((ObjectNode) e).deepCopy() : F.objectNode();
                for (JsonNode b : l.path("berechnet")) setzen(eintrag, b.path("name").asString(), berechne(b, eintrag, wurzel, heute));
                neu.add(eintrag);
            }
            o.set(teile[teile.length - 1], neu);
        }
    }

    private static void setzen(ObjectNode o, String name, JsonNode w) {
        if (w == null) o.remove(name);
        else o.set(name, w);
    }

    /** Daten mit Kontext („_kontext“) und berechneten Werten (Kopie) */
    public static ObjectNode planAnwenden(JsonNode plan, JsonNode daten, JsonNode kontext, LocalDate heute) {
        ObjectNode wurzel = daten != null && daten.isObject() ? ((ObjectNode) daten).deepCopy() : F.objectNode();
        if (kontext != null) wurzel.set("_kontext", kontext.deepCopy());
        listenAnwenden(plan, wurzel, heute);
        for (JsonNode b : plan.path("wurzel")) setzen(wurzel, b.path("name").asString(), berechne(b, wurzel, wurzel, heute));
        listenAnwenden(plan, wurzel, heute);
        return wurzel;
    }

    public static ObjectNode mitBerechnung(JsonNode def, JsonNode daten, JsonNode kontext, LocalDate heute) {
        return planAnwenden(berechnungsplan(def), daten, kontext, heute);
    }

    // ---------------------------------------------------------------- Optionen

    /** Feste Optionen oder zur Laufzeit ermittelte (mögliche Beginntermine). */
    public static List<Option> optionenVon(JsonNode feld, LocalDate heute) {
        return optionenVon(feld, heute, null);
    }

    /** Wie {@link #optionenVon(JsonNode, LocalDate)}; Optionen mit Bedingung nur, wenn sie auf den Kontextdaten zutrifft. */
    public static List<Option> optionenVon(JsonNode feld, LocalDate heute, JsonNode kontext) {
        List<Option> l = new ArrayList<>();
        if ("MONATSERSTE".equals(feld.path("optionenQuelle").asString(""))) {
            for (int i = 0; i < 6; i++) {
                LocalDate d = heute.withDayOfMonth(1).plusMonths(1 + i);
                l.add(new Option(d.toString(), "1. " + MONATE[d.getMonthValue() - 1] + " " + d.getYear()));
            }
            return l;
        }
        ObjectNode mitKontext = F.objectNode();
        mitKontext.set("_kontext", kontext == null ? F.objectNode() : kontext);
        for (JsonNode o : feld.path("optionen")) {
            if (o.has("sichtbarWenn") && !bedingungErfuellt(o.get("sichtbarWenn"), mitKontext)) continue;
            l.add(new Option(o.path("wert").asString(), o.path("text").asString()));
        }
        return l;
    }

    // ---------------------------------------------------------------- Prüfung

    /** Formale Prüfung eines Wertes (ohne Unterfelder) */
    public static String pruefeWert(JsonNode feld, JsonNode wert, LocalDate heute, JsonNode kontext) {
        String typ = feld.path("typ").asString();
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
                List<Option> optionen = optionenVon(feld, heute, kontext);
                String w = JsWerte.text(wert);
                return !optionen.isEmpty() && optionen.stream().noneMatch(o -> o.wert().equals(w)) ? "Bitte wählen Sie eine gültige Option." : null;
            }
            case "liste" -> {
                if (!wert.isArray()) return "Ungültige Angabe.";
                String eintrag = feld.path("eintragBezeichnung").asString("Eintrag");
                int min = feld.path("minEintraege").asInt(0), max = feld.path("maxEintraege").asInt(0);
                if (min > 0 && wert.size() < min) return "Bitte erfassen Sie mindestens " + min + " " + eintrag + ".";
                if (max > 0 && wert.size() > max) return "Höchstens " + max + " Einträge möglich.";
                return null;
            }
            case "gruppe" -> {
                return wert.isObject() ? null : "Ungültige Angabe.";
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

    /**
     * Felder einer Ebene prüfen. Bedingungen gelten relativ zur Ebene; Gruppen sind Namensräume derselben Ebene,
     * Listeneinträge bilden eine neue Ebene.
     */
    private static void pruefeFelder(Iterable<JsonNode> felder, JsonNode ebene, JsonNode objekt, String praefix, String gruppenPraefix,
                                     LocalDate heute, JsonNode kontext, List<FeldFehler> fehler) {
        for (JsonNode feld : felder) {
            String typ = feld.path("typ").asString();
            if ("info".equals(typ) || "anzeige".equals(typ) || !istSichtbar(feld, ebene)) continue;
            String name = feld.path("name").asString();
            String pfad = praefix + gruppenPraefix + name;
            JsonNode wert = objekt == null ? null : objekt.get(name);
            if (leer(wert) && !"gruppe".equals(typ)) {
                if (istPflicht(feld, ebene)) fehler.add(new FeldFehler(pfad, "checkbox".equals(typ) ? "Bitte bestätigen Sie diese Angabe." : "Bitte füllen Sie dieses Feld aus."));
                continue;
            }
            String m = wert == null || wert.isMissingNode() ? null : pruefeWert(feld, wert, heute, kontext);
            if (m != null) {
                fehler.add(new FeldFehler(pfad, m));
                continue;
            }
            if ("gruppe".equals(typ)) {
                pruefeFelder(feld.path("unterfelder"), ebene, wert == null || wert.isMissingNode() ? F.objectNode() : wert, praefix,
                        gruppenPraefix + name + ".", heute, kontext, fehler);
            } else if ("liste".equals(typ)) {
                for (int i = 0; i < wert.size(); i++) {
                    JsonNode e = wert.get(i);
                    JsonNode eintrag = e != null && e.isObject() ? e : F.objectNode();
                    pruefeFelder(feld.path("unterfelder"), eintrag, eintrag, pfad + "[" + i + "].", "", heute, kontext, fehler);
                }
            }
        }
    }

    /** Alle Feldfehler, optional nur eines Schritts; ausgeblendete Schritte entfallen. */
    public static List<FeldFehler> pruefeFormular(JsonNode def, JsonNode daten, Integer nurSchritt, LocalDate heute, JsonNode kontext) {
        ObjectNode voll = mitBerechnung(def, daten, kontext, heute);
        List<FeldFehler> fehler = new ArrayList<>();
        int i = 0;
        for (JsonNode s : def.path("schritte")) {
            if ((nurSchritt == null || nurSchritt == i) && istSichtbar(s, voll)) pruefeFelder(s.path("felder"), voll, voll, "", "", heute, kontext, fehler);
            i++;
        }
        return fehler;
    }

    public static List<FeldFehler> pruefeFormular(JsonNode def, JsonNode daten, Integer nurSchritt, LocalDate heute) {
        return pruefeFormular(def, daten, nurSchritt, heute, null);
    }

    // ---------------------------------------------------------------- Bereinigen

    private static ObjectNode bereinigeFelder(Iterable<JsonNode> felder, JsonNode ebene, JsonNode objekt, ObjectNode ziel) {
        for (JsonNode feld : felder) {
            String typ = feld.path("typ").asString();
            if ("info".equals(typ) || "anzeige".equals(typ) || "datei".equals(typ) || !istSichtbar(feld, ebene)) continue;
            String name = feld.path("name").asString();
            JsonNode w = objekt == null ? null : objekt.get(name);
            if (w == null || w.isMissingNode()) continue;
            if ("gruppe".equals(typ)) {
                ziel.set(name, bereinigeFelder(feld.path("unterfelder"), ebene, w.isObject() ? w : F.objectNode(), F.objectNode()));
            } else if ("liste".equals(typ) && w.isArray()) {
                ArrayNode liste = ziel.putArray(name);
                for (JsonNode e : w) {
                    JsonNode eintrag = e != null && e.isObject() ? e : F.objectNode();
                    liste.add(bereinigeFelder(feld.path("unterfelder"), eintrag, eintrag, F.objectNode()));
                }
            } else {
                ziel.set(name, w.deepCopy());
            }
        }
        return ziel;
    }

    /**
     * Entfernt Werte ausgeblendeter Felder und Schritte, berechnete Werte, Kontextdaten und Dateien – auch in Gruppen
     * und Listeneinträgen.
     */
    public static ObjectNode bereinige(JsonNode def, JsonNode daten, ObjectNode ziel, LocalDate heute, JsonNode kontext) {
        ObjectNode voll = mitBerechnung(def, daten, kontext, heute);
        for (JsonNode s : def.path("schritte")) {
            if (istSichtbar(s, voll)) bereinigeFelder(s.path("felder"), voll, voll, ziel);
        }
        return ziel;
    }
}
