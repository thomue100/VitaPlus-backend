package de.vitaplus.formulare;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import de.vitaplus.formulare.Formularpruefung.Option;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Liefert für ein Formular ein JSON Schema (Datenmodell und Regeln) und ein UI Schema (Schritte, Anordnung,
 * Ein-/Ausblendregeln) für JSON Forms im Frontend – wie {@code backend/formularservice.ts} der Simulation.
 * Bedingungen werden zu JSON-Schema-Ausdrücken: als Regel im UI Schema (scope „#“, relativ zur Ebene) und als
 * if/then für bedingte Pflichtfelder.
 */
public final class Formularbeschreibung {

    /** Auswahlwerte und Kontextdaten, die vom Konto abhängen: Personen, Angehörige, eigene Vorgänge, „_kontext“. */
    public record Auswahlkontext(List<Option> personen, List<Option> angehoerige, List<VorgangOption> vorgaenge, JsonNode kontext) {
        public Auswahlkontext(List<Option> personen, List<Option> angehoerige, List<VorgangOption> vorgaenge) {
            this(personen, angehoerige, vorgaenge, null);
        }

        public static Auswahlkontext leer() {
            return new Auswahlkontext(List.of(), List.of(), List.of(), null);
        }
    }

    public record VorgangOption(String id, String text, String status, String typ, boolean widerspruchsfaehig) {
    }

    private static final JsonNodeFactory F = JsonNodeFactory.instance;
    private static final String TELEFON = "^[+0-9][0-9 ()/-]{5,24}$";
    private static final String IBAN = "^[A-Z]{2}[0-9]{2}[A-Z0-9]{11,30}$";
    private static final String UHRZEIT = "^([01][0-9]|2[0-3]):[0-5][0-9]$";

    private final LocalDate heute;
    private final Auswahlkontext kontext;

    public Formularbeschreibung(LocalDate heute, Auswahlkontext kontext) {
        this.heute = heute;
        this.kontext = kontext;
    }

    public ObjectNode beschreiben(JsonNode def) {
        ObjectNode schema = F.objectNode();
        schema.put("$schema", "http://json-schema.org/draft-07/schema#");
        schema.put("$id", "https://api.vitaplus.de/formulare/" + def.path("code").asString() + ".schema.json");
        schema.put("title", def.path("titel").asString());
        schema.put("type", "object");
        List<JsonNode> felder = new ArrayList<>();
        List<Teil> teile = new ArrayList<>();
        for (JsonNode s : def.path("schritte")) {
            List<JsonNode> f = new ArrayList<>();
            s.path("felder").forEach(f::add);
            felder.addAll(f);
            teile.add(new Teil(f, Formularpruefung.sichtbarkeit(s)));
        }
        ebenenSchema(schema, felder, teile);

        ObjectNode uischema = F.objectNode();
        uischema.put("type", "Categorization");
        ArrayNode kategorien = uischema.putArray("elements");
        int i = 0;
        for (JsonNode s : def.path("schritte")) {
            ObjectNode k = kategorien.addObject();
            k.put("type", "Category");
            k.put("label", s.path("titel").asString());
            ObjectNode opt = k.putObject("options");
            if (s.hasNonNull("beschreibung")) opt.put("beschreibung", s.path("beschreibung").asString());
            opt.put("schritt", i++);
            ObjectNode r = regel(Formularpruefung.sichtbarkeit(s));
            if (r != null) k.set("rule", r);
            ArrayNode el = k.putArray("elements");
            for (JsonNode f : s.path("felder")) el.add(element(f, "#/properties/"));
        }

        ObjectNode o = F.objectNode();
        o.put("code", def.path("code").asString());
        o.put("titel", def.path("titel").asString());
        o.put("kurz", def.path("kurz").asString());
        if (def.hasNonNull("hinweis")) o.put("hinweis", def.path("hinweis").asString());
        o.put("zustaendig", def.path("zustaendig").asString());
        o.put("bearbeitungTage", def.path("bearbeitungTage").asInt());
        o.put("entwurfErlaubt", def.path("entwurfErlaubt").asBoolean());
        if (def.hasNonNull("einwilligung")) o.put("einwilligung", def.path("einwilligung").asString());
        o.put("oeffentlich", def.path("oeffentlich").asBoolean(false));
        ArrayNode schritte = o.putArray("schritte");
        for (JsonNode s : def.path("schritte")) {
            ObjectNode sch = schritte.addObject();
            sch.put("titel", s.path("titel").asString());
            ArrayNode namen = sch.putArray("felder");
            for (JsonNode f : s.path("felder")) if (!ohneDaten(f)) namen.add(f.path("name").asString());
        }
        o.set("schema", schema);
        o.set("uischema", uischema);
        o.set("berechnungen", Formularpruefung.berechnungsplan(def));
        o.set("kontext", kontext.kontext() == null ? F.objectNode() : kontext.kontext().deepCopy());
        return o;
    }

    // ---------------------------------------------------------------- Bedingungen als JSON Schema

    private record Teil(List<JsonNode> felder, JsonNode bedingung) {
    }

    private static ArrayNode leerWerte() {
        ArrayNode a = F.arrayNode();
        a.add(false);
        a.add("");
        a.addNull();
        a.addArray();
        return a;
    }

    /** Schema, das einen Wert unter einem Punktpfad verlangt und prüft */
    private static ObjectNode pfadSchema(String pfad, ObjectNode wert) {
        String[] teile = pfad.split("\\.");
        ObjectNode innen = wert;
        for (int i = teile.length - 1; i >= 0; i--) {
            ObjectNode o = F.objectNode();
            o.putObject("properties").set(teile[i], innen);
            o.putArray("required").add(teile[i]);
            innen = o;
        }
        return innen;
    }

    private static ObjectNode nicht(ObjectNode s) {
        ObjectNode o = F.objectNode();
        o.set("not", s);
        return o;
    }

    private static ObjectNode mit(String schluessel, JsonNode wert) {
        ObjectNode s = F.objectNode();
        s.set(schluessel, wert);
        return s;
    }

    private static ObjectNode zahlSchema(String schluessel, JsonNode wert) {
        ObjectNode s = F.objectNode();
        s.put("type", "number");
        s.set(schluessel, wert);
        return s;
    }

    /** Bedingung als JSON Schema (alle/eine/nicht als allOf/anyOf/not) – wie {@code bedingungAlsSchema} der Simulation */
    public static ObjectNode bedingungAlsSchema(JsonNode b) {
        if (b.has("alle") || b.has("eine")) {
            ObjectNode o = F.objectNode();
            ArrayNode l = o.putArray(b.has("alle") ? "allOf" : "anyOf");
            for (JsonNode x : b.has("alle") ? b.get("alle") : b.get("eine")) l.add(bedingungAlsSchema(x));
            return o;
        }
        if (b.has("nicht")) return nicht(bedingungAlsSchema(b.get("nicht")));
        String feld = b.path("feld").asString();
        if (b.has("gesetzt")) {
            ObjectNode gesetzt = pfadSchema(feld, nicht(mit("enum", leerWerte())));
            return b.path("gesetzt").asBoolean() ? gesetzt : nicht(gesetzt);
        }
        if (b.has("gleich")) return pfadSchema(feld, mit("const", b.get("gleich")));
        if (b.has("ungleich")) return nicht(pfadSchema(feld, mit("const", b.get("ungleich"))));
        if (b.has("in")) return pfadSchema(feld, mit("enum", b.get("in")));
        if (b.has("nichtIn")) return nicht(pfadSchema(feld, mit("enum", b.get("nichtIn"))));
        if (b.has("groesser")) return pfadSchema(feld, zahlSchema("exclusiveMinimum", b.get("groesser")));
        if (b.has("kleiner")) return pfadSchema(feld, zahlSchema("exclusiveMaximum", b.get("kleiner")));
        if (b.has("mindestens")) return pfadSchema(feld, zahlSchema("minimum", b.get("mindestens")));
        if (b.has("hoechstens")) return pfadSchema(feld, zahlSchema("maximum", b.get("hoechstens")));
        return F.objectNode();
    }

    /** Ein-/Ausblendregel für das UI Schema (relativ zur Ebene des Elements) */
    private static ObjectNode regel(JsonNode bedingung) {
        if (bedingung == null) return null;
        ObjectNode r = F.objectNode();
        r.put("effect", "SHOW");
        ObjectNode c = r.putObject("condition");
        c.put("scope", "#");
        c.set("schema", bedingungAlsSchema(bedingung));
        return r;
    }

    private static JsonNode und(JsonNode a, JsonNode b) {
        if (a == null) return b;
        if (b == null) return a;
        ObjectNode o = F.objectNode();
        o.putArray("alle").add(a).add(b);
        return o;
    }

    /** Schema, das das letzte Glied eines Pfades verlangt (für then) */
    private static ObjectNode pflichtSchema(String pfad) {
        String[] teile = pfad.split("\\.");
        ObjectNode innen = F.objectNode();
        innen.putArray("required").add(teile[teile.length - 1]);
        for (int i = teile.length - 2; i >= 0; i--) {
            ObjectNode o = F.objectNode();
            o.putObject("properties").set(teile[i], innen);
            o.putArray("required").add(teile[i]);
            innen = o;
        }
        return innen;
    }

    private static boolean ohneDaten(JsonNode f) {
        return "info".equals(typ(f)) || "anzeige".equals(typ(f));
    }

    /**
     * Schema einer Ebene: Eigenschaften, unbedingte Pflichtfelder und bedingte Pflichtfelder (if/then) – auch für Felder
     * in Gruppen, deren Bedingungen sich auf dieselbe Ebene beziehen.
     */
    private void ebenenSchema(ObjectNode ziel, List<JsonNode> felder, List<Teil> teile) {
        ObjectNode props = ziel.putObject("properties");
        for (JsonNode f : felder) if (!ohneDaten(f)) props.set(f.path("name").asString(), feldSchema(f));
        ArrayNode required = ziel.putArray("required");
        ArrayNode allOf = F.arrayNode();
        for (Teil t : teile) sammeln(t.felder(), "", t.bedingung(), required, allOf);
        if (!allOf.isEmpty()) ziel.set("allOf", allOf);
    }

    private static void sammeln(Iterable<JsonNode> felder, String praefix, JsonNode bedingung, ArrayNode required, ArrayNode allOf) {
        for (JsonNode f : felder) {
            if (ohneDaten(f)) continue;
            JsonNode sicht = und(bedingung, Formularpruefung.sichtbarkeit(f));
            String name = f.path("name").asString();
            if ("gruppe".equals(typ(f))) {
                sammeln(f.path("unterfelder"), praefix + name + ".", sicht, required, allOf);
                continue;
            }
            boolean bedingt = f.has("pflichtWenn");
            if (!bedingt && !pflicht(f)) continue;
            JsonNode pflichtig = bedingt ? und(sicht, f.get("pflichtWenn")) : sicht;
            if (pflichtig == null && praefix.isEmpty()) {
                required.add(name);
            } else if (pflichtig == null) {
                allOf.add(pflichtSchema(praefix + name));
            } else {
                ObjectNode wennDann = allOf.addObject();
                wennDann.set("if", bedingungAlsSchema(pflichtig));
                wennDann.set("then", pflichtSchema(praefix + name));
            }
        }
    }

    private ObjectNode feldSchema(JsonNode f) {
        ObjectNode s = F.objectNode();
        s.put("title", f.path("label").asString());
        if (f.hasNonNull("hilfe")) s.put("description", f.path("hilfe").asString());
        switch (typ(f)) {
            case "text", "textarea" -> {
                s.put("type", "string");
                if (f.path("minLaenge").asInt(0) > 0) s.put("minLength", f.path("minLaenge").asInt());
                if (f.path("maxLaenge").asInt(0) > 0) s.put("maxLength", f.path("maxLaenge").asInt());
                if (f.hasNonNull("muster") && !f.path("muster").asString().isEmpty()) s.put("pattern", f.path("muster").asString());
            }
            case "email" -> {
                s.put("type", "string");
                s.put("format", "email");
                s.put("maxLength", 120);
            }
            case "telefon" -> muster(s, TELEFON);
            case "iban" -> muster(s, IBAN);
            case "uhrzeit" -> muster(s, UHRZEIT);
            case "zahl", "betrag" -> {
                s.put("type", "zahl".equals(typ(f)) ? "integer" : "number");
                if (f.has("min")) s.set("minimum", f.get("min"));
                if (f.has("max")) s.set("maximum", f.get("max"));
            }
            case "datum" -> {
                s.put("type", "string");
                s.put("format", "date");
            }
            case "checkbox" -> {
                s.put("type", "boolean");
                if (pflicht(f)) s.put("const", true);
            }
            case "auswahl", "radio", "person", "kind", "vorgang" -> {
                s.put("type", "string");
                auswahl(s, optionenFuer(f));
            }
            case "mehrfach" -> {
                s.put("type", "array");
                s.put("uniqueItems", true);
                ObjectNode items = s.putObject("items");
                items.put("type", "string");
                auswahl(items, Formularpruefung.optionenVon(f, heute, kontext.kontext()));
                if (pflicht(f)) s.put("minItems", 1);
            }
            case "datei" -> {
                s.put("type", "array");
                s.putObject("items").put("type", "object");
                if (f.path("maxDateien").asInt(0) > 0) s.put("maxItems", f.path("maxDateien").asInt());
                if (pflicht(f)) s.put("minItems", 1);
            }
            case "liste" -> {
                s.put("type", "array");
                if (f.path("minEintraege").asInt(0) > 0) s.put("minItems", f.path("minEintraege").asInt());
                if (f.path("maxEintraege").asInt(0) > 0) s.put("maxItems", f.path("maxEintraege").asInt());
                ObjectNode items = s.putObject("items");
                items.put("type", "object");
                List<JsonNode> unter = new ArrayList<>();
                f.path("unterfelder").forEach(unter::add);
                ebenenSchema(items, unter, List.of(new Teil(unter, null)));
            }
            case "gruppe" -> {
                s.put("type", "object");
                ObjectNode p = s.putObject("properties");
                for (JsonNode u : f.path("unterfelder")) if (!ohneDaten(u)) p.set(u.path("name").asString(), feldSchema(u));
            }
            default -> s.put("type", "string");
        }
        return s;
    }

    private static void muster(ObjectNode s, String muster) {
        s.put("type", "string");
        s.put("pattern", muster);
    }

    private static void auswahl(ObjectNode s, List<Option> optionen) {
        if (optionen.isEmpty()) return;
        ArrayNode oneOf = s.putArray("oneOf");
        for (Option o : optionen) oneOf.addObject().put("const", o.wert()).put("title", o.text());
    }

    private List<Option> optionenFuer(JsonNode f) {
        return switch (typ(f)) {
            case "person" -> kontext.personen();
            case "kind" -> kontext.angehoerige();
            case "vorgang" -> {
                JsonNode filter = f.path("vorgangFilter");
                yield kontext.vorgaenge().stream()
                        .filter(v -> !filter.path("nurWiderspruchsfaehig").asBoolean(false) || v.widerspruchsfaehig())
                        .filter(v -> !filter.has("status") || Formularkatalog.enthaelt(filter.get("status"), v.status()))
                        .filter(v -> !filter.has("typen") || Formularkatalog.enthaelt(filter.get("typen"), v.typ()))
                        .map(v -> new Option(v.id(), v.text())).toList();
            }
            default -> Formularpruefung.optionenVon(f, heute, kontext.kontext());
        };
    }

    // ---------------------------------------------------------------- UI Schema

    private ObjectNode element(JsonNode f, String pfad) {
        String typ = typ(f);
        ObjectNode r = regel(Formularpruefung.sichtbarkeit(f));
        if ("info".equals(typ) || "anzeige".equals(typ)) {
            ObjectNode label = F.objectNode();
            label.put("type", "Label");
            label.put("text", f.path("label").asString());
            if ("anzeige".equals(typ)) {
                ObjectNode o = label.putObject("options");
                o.put("anzeige", f.path("quelle").asString());
                o.put("format", f.path("format").asString("zahl"));
                if (f.hasNonNull("hilfe")) o.put("hilfe", f.path("hilfe").asString());
            }
            if (r != null) label.set("rule", r);
            return label;
        }
        if ("gruppe".equals(typ)) {
            ObjectNode g = F.objectNode();
            g.put("type", "Group");
            g.put("label", f.path("label").asString());
            ArrayNode el = g.putArray("elements");
            for (JsonNode u : f.path("unterfelder")) el.add(element(u, pfad + f.path("name").asString() + "/properties/"));
            if (f.hasNonNull("hilfe")) g.putObject("options").put("hilfe", f.path("hilfe").asString());
            if (r != null) g.set("rule", r);
            return g;
        }
        return control(f, pfad);
    }

    private ObjectNode control(JsonNode f, String pfad) {
        String typ = typ(f);
        ObjectNode opt = F.objectNode();
        if (f.path("breit").asBoolean(false) || List.of("textarea", "mehrfach", "radio", "checkbox", "datei", "liste").contains(typ)) opt.put("breit", true);
        if (f.hasNonNull("platzhalter")) opt.put("placeholder", f.path("platzhalter").asString());
        if (f.hasNonNull("musterText")) opt.put("musterText", f.path("musterText").asString());
        switch (typ) {
            case "textarea" -> opt.put("multi", true);
            case "radio" -> opt.put("format", "radio");
            case "betrag" -> opt.put("format", "betrag");
            case "iban" -> opt.put("format", "iban");
            case "telefon" -> opt.put("format", "telefon");
            case "uhrzeit" -> opt.put("format", "uhrzeit");
            case "datei" -> opt.put("format", "dateien");
            default -> {
            }
        }
        if (List.of("person", "kind", "vorgang").contains(typ)) {
            opt.put("leerText", "vorgang".equals(typ) ? "Es gibt derzeit keinen passenden Vorgang." : "Es ist keine passende Person mitversichert.");
        }
        if (f.has("pflichtWenn")) opt.set("pflichtWenn", bedingungAlsSchema(f.get("pflichtWenn")));
        else if (pflicht(f)) opt.put("pflicht", true);
        if ("datum".equals(typ)) {
            if (f.path("nichtZukunft").asBoolean(false)) opt.put("max", heute.toString());
            if (f.path("nichtVergangenheit").asBoolean(false)) opt.put("min", heute.toString());
            if (f.has("maxTageZurueck")) opt.put("min", heute.minusDays(f.path("maxTageZurueck").asLong()).toString());
            if (f.has("maxTageVoraus")) opt.put("max", heute.plusDays(f.path("maxTageVoraus").asLong()).toString());
        }
        if ("liste".equals(typ)) {
            opt.put("eintrag", f.path("eintragBezeichnung").asString("Eintrag"));
            ObjectNode detail = opt.putObject("detail");
            detail.put("type", "VerticalLayout");
            ArrayNode el = detail.putArray("elements");
            for (JsonNode u : f.path("unterfelder")) el.add(element(u, "#/properties/"));
        }
        ObjectNode c = F.objectNode();
        c.put("type", "Control");
        c.put("scope", pfad + f.path("name").asString());
        c.put("label", f.path("label").asString());
        if (!opt.isEmpty()) c.set("options", opt);
        ObjectNode r = regel(Formularpruefung.sichtbarkeit(f));
        if (r != null) c.set("rule", r);
        return c;
    }

    private static String typ(JsonNode f) {
        return f.path("typ").asString();
    }

    private static boolean pflicht(JsonNode f) {
        return f.path("pflicht").asBoolean(false);
    }
}
