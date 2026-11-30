package de.vitaplus.formulare;

import java.time.LocalDate;
import java.util.List;

import de.vitaplus.formulare.Formularpruefung.Option;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Liefert für ein Formular ein JSON Schema (Datenmodell und Regeln) und ein UI Schema (Schritte, Anordnung,
 * Ein-/Ausblendregeln) für JSON Forms im Frontend – wie {@code backend/formularservice.ts} der Simulation.
 */
public final class Formularbeschreibung {

    /** Auswahlwerte, die vom Konto abhängen: Personen, Angehörige und eigene Vorgänge. */
    public record Auswahlkontext(List<Option> personen, List<Option> angehoerige, List<VorgangOption> vorgaenge) {
        public static Auswahlkontext leer() {
            return new Auswahlkontext(List.of(), List.of(), List.of());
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
        List<JsonNode> felder = Formularkatalog.alleFelder(def).stream().filter(f -> !"info".equals(typ(f))).toList();
        ObjectNode schema = F.objectNode();
        schema.put("$schema", "http://json-schema.org/draft-07/schema#");
        schema.put("$id", "https://api.vitaplus.de/formulare/" + def.path("code").asString() + ".schema.json");
        schema.put("title", def.path("titel").asString());
        schema.put("type", "object");
        ObjectNode props = schema.putObject("properties");
        for (JsonNode f : felder) props.set(f.path("name").asString(), feldSchema(f));
        ArrayNode required = schema.putArray("required");
        felder.stream().filter(f -> pflicht(f) && !f.has("sichtbarWenn")).forEach(f -> required.add(f.path("name").asString()));
        List<JsonNode> bedingt = felder.stream().filter(f -> pflicht(f) && f.has("sichtbarWenn")).toList();
        if (!bedingt.isEmpty()) {
            ArrayNode allOf = schema.putArray("allOf");
            bedingt.forEach(f -> allOf.add(bedingtePflicht(f)));
        }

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
            ArrayNode el = k.putArray("elements");
            for (JsonNode f : s.path("felder")) {
                if ("info".equals(typ(f))) {
                    ObjectNode label = el.addObject();
                    label.put("type", "Label");
                    label.put("text", f.path("label").asString());
                    ObjectNode r = regel(f);
                    if (r != null) label.set("rule", r);
                } else {
                    el.add(control(f, "#/properties/"));
                }
            }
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
            for (JsonNode f : s.path("felder")) if (!"info".equals(typ(f))) namen.add(f.path("name").asString());
        }
        o.set("schema", schema);
        o.set("uischema", uischema);
        return o;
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
                auswahl(items, Formularpruefung.optionenVon(f, heute));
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
                ObjectNode p = items.putObject("properties");
                ArrayNode req = F.arrayNode();
                for (JsonNode u : f.path("unterfelder")) {
                    p.set(u.path("name").asString(), feldSchema(u));
                    if (pflicht(u)) req.add(u.path("name").asString());
                }
                items.set("required", req);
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
            default -> Formularpruefung.optionenVon(f, heute);
        };
    }

    private static ObjectNode bedingungSchema(JsonNode b) {
        ObjectNode s = F.objectNode();
        if (b.has("gesetzt")) {
            ArrayNode leer = F.arrayNode().add(false).add("").addNull();
            if (b.path("gesetzt").asBoolean()) s.putObject("not").set("enum", leer);
            else s.set("enum", leer);
        } else if (b.has("gleich")) {
            s.set("const", b.get("gleich"));
        } else if (b.has("ungleich")) {
            s.putObject("not").set("const", b.get("ungleich"));
        } else if (b.has("in")) {
            s.set("enum", b.get("in"));
        }
        return s;
    }

    /** Ein-/Ausblendregel für das UI Schema. */
    private static ObjectNode regel(JsonNode f) {
        List<JsonNode> liste = Formularpruefung.bedingungen(f);
        if (liste.isEmpty()) return null;
        ObjectNode r = F.objectNode();
        r.put("effect", "SHOW");
        if (liste.size() == 1) {
            r.set("condition", einzeln(liste.getFirst()));
        } else {
            ObjectNode c = r.putObject("condition");
            c.put("type", "AND");
            ArrayNode cs = c.putArray("conditions");
            liste.forEach(b -> cs.add(einzeln(b)));
        }
        return r;
    }

    private static ObjectNode einzeln(JsonNode b) {
        ObjectNode c = F.objectNode();
        c.put("scope", "#/properties/" + b.path("feld").asString());
        c.set("schema", bedingungSchema(b));
        c.put("failWhenUndefined", !b.has("ungleich") && !(b.has("gesetzt") && !b.path("gesetzt").asBoolean()));
        return c;
    }

    /** Pflichtangabe, die nur gilt, wenn das Feld eingeblendet ist (if/then im JSON Schema). */
    private static ObjectNode bedingtePflicht(JsonNode f) {
        List<JsonNode> liste = Formularpruefung.bedingungen(f);
        ObjectNode o = F.objectNode();
        if (liste.size() == 1) {
            o.set("if", wenn(liste.getFirst()));
        } else {
            ArrayNode allOf = o.putObject("if").putArray("allOf");
            liste.forEach(b -> allOf.add(wenn(b)));
        }
        o.putObject("then").putArray("required").add(f.path("name").asString());
        return o;
    }

    private static ObjectNode wenn(JsonNode b) {
        String feld = b.path("feld").asString();
        ObjectNode o = F.objectNode();
        boolean negiert = b.has("ungleich") || (b.has("gesetzt") && !b.path("gesetzt").asBoolean());
        if (negiert) {
            ObjectNode not = o.putObject("not");
            not.putObject("properties").putObject(feld).set("not", bedingungSchema(b));
            not.putArray("required").add(feld);
        } else {
            o.putObject("properties").set(feld, bedingungSchema(b));
            o.putArray("required").add(feld);
        }
        return o;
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
            for (JsonNode u : f.path("unterfelder")) el.add(control(u, "#/properties/"));
        }
        ObjectNode c = F.objectNode();
        c.put("type", "Control");
        c.put("scope", pfad + f.path("name").asString());
        c.put("label", f.path("label").asString());
        if (!opt.isEmpty()) c.set("options", opt);
        ObjectNode r = regel(f);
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
