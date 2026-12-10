package de.vitaplus.familie;

import java.util.ArrayList;
import java.util.List;

import de.vitaplus.formulare.Formularpruefung.FeldFehler;
import de.vitaplus.gemeinsam.JsWerte;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Anmeldung zur Familienversicherung: jede Person nach den {@link Familienregeln}, dazu der Abgleich mit gespeicherten
 * Angehörigen und innerhalb des Antrags (wie {@code backend/familienantrag.ts} der Simulation).
 */
public final class Familienantrag {

    private static final JsonNodeFactory F = JsonNodeFactory.instance;

    private Familienantrag() {
    }

    public record PersonErgebnis(int index, String vorname, String nachname, Familienregeln.Ergebnis ergebnis) {
    }

    /** Ergebnis je Person, Verstöße mit Pfad (z. B. „personen[1].einkommen.minijob“) und Hinweise */
    public record Pruefung(List<PersonErgebnis> personen, List<FeldFehler> fehler, List<String> hinweise) {
    }

    private static String text(JsonNode p, String feld) {
        JsonNode n = p.path(feld);
        return n.isMissingNode() || n.isNull() ? "" : n.asString("").strip();
    }

    private static boolean gleicherName(String a, String b) {
        return a.strip().equalsIgnoreCase(b.strip());
    }

    /** Feld im Formular zu einem Grund der Regeln (die Summe des Einkommens hängt am passenden Betragsfeld) */
    private static String feldImFormular(Familienregeln.Grund g, JsonNode p) {
        if ("einkommen".equals(g.feld())) {
            double minijob = JsWerte.zahl(p.path("einkommen").path("minijob"));
            return !Double.isNaN(minijob) && minijob > 0 ? "einkommen.minijob" : "einkommen.arbeitsentgelt";
        }
        return g.feld();
    }

    private static Familienregeln.Einstufung einstufung(List<Familienregeln.Grund> gruende) {
        if (gruende.stream().anyMatch(g -> g.art() == Familienregeln.Einstufung.NICHT_MOEGLICH)) return Familienregeln.Einstufung.NICHT_MOEGLICH;
        return gruende.isEmpty() ? Familienregeln.Einstufung.MOEGLICH : Familienregeln.Einstufung.PRUEFUNG;
    }

    public static Pruefung pruefen(JsonNode daten, Familienregeln.Kontext kontext, List<ObjectNode> laufende) {
        JsonNode personen = daten.path("personen");
        double eigenes = JsWerte.zahl(daten.path("mitgliedEinkommen"));
        double mitgliedEinkommen = kontext.mitgliedEinkommenMonat() > 0 ? kontext.mitgliedEinkommenMonat() : Double.isNaN(eigenes) ? 0 : eigenes;
        boolean partnerGesehen = kontext.partnerVorhanden();
        List<PersonErgebnis> ergebnisse = new ArrayList<>();
        List<FeldFehler> fehler = new ArrayList<>();
        List<String> hinweise = new ArrayList<>();
        for (int i = 0; personen.isArray() && i < personen.size(); i++) {
            JsonNode p = personen.get(i);
            Familienregeln.Ergebnis e = Familienregeln.pruefen(p, new Familienregeln.Kontext(kontext.heute(), mitgliedEinkommen,
                    kontext.mitgliedFamilienversichert(), partnerGesehen));
            if (Familienregeln.PARTNER.contains(text(p, "beziehung"))) partnerGesehen = true;
            List<Familienregeln.Grund> gruende = new ArrayList<>(e.gruende());
            // Abgleich mit gespeicherten Angehörigen und mit den übrigen Personen des Antrags
            String vorname = text(p, "vorname"), geburtsdatum = text(p, "geburtsdatum");
            boolean gespeichert = laufende.stream().anyMatch(f -> gleicherName(f.path("vorname").asString(""), vorname)
                    && geburtsdatum.equals(f.path("geburtsdatum").asString("")));
            boolean doppelt = false;
            for (int j = 0; j < i; j++) {
                JsonNode x = personen.get(j);
                if (gleicherName(text(x, "vorname"), vorname) && geburtsdatum.equals(text(x, "geburtsdatum"))) doppelt = true;
            }
            if (gespeichert) {
                gruende.add(new Familienregeln.Grund(Familienregeln.Einstufung.NICHT_MOEGLICH, "Diese Person ist bei Ihnen bereits familienversichert oder angemeldet.", "vorname"));
            } else if (doppelt) {
                gruende.add(new Familienregeln.Grund(Familienregeln.Einstufung.NICHT_MOEGLICH, "Diese Person ist im Antrag doppelt erfasst.", "vorname"));
            }
            if ("ENKELKIND".equals(text(p, "beziehung")) && p.path("elternteilFamilienversichert").isBoolean() && p.path("elternteilFamilienversichert").booleanValue()
                    && laufende.stream().noneMatch(f -> "KIND".equals(f.path("beziehung").asString()) && "AKTIV".equals(f.path("status").asString()))) {
                gruende.add(new Familienregeln.Grund(Familienregeln.Einstufung.PRUEFUNG,
                        "Bei Ihnen ist kein Kind familienversichert. Wir prüfen, ob der Elternteil des Enkelkindes familienversichert ist.", "elternteilFamilienversichert"));
            }
            Familienregeln.Ergebnis gesamt = new Familienregeln.Ergebnis(einstufung(gruende), gruende, e.hinweise(), e.beginn(), e.alterBeiBeginn(),
                    e.gesamteinkommen(), e.grenze(), e.endeVoraussichtlich(), e.nachweise(), e.grenzwerte());
            ergebnisse.add(new PersonErgebnis(i, vorname, text(p, "nachname"), gesamt));
            String name = vorname.isEmpty() ? "Person " + (i + 1) : vorname;
            for (Familienregeln.Grund g : gruende) {
                if (g.art() == Familienregeln.Einstufung.NICHT_MOEGLICH) fehler.add(new FeldFehler("personen[" + i + "]." + feldImFormular(g, p), name + ": " + g.text()));
                else hinweise.add(name + ": " + g.text());
            }
            for (String h : e.hinweise()) hinweise.add(name + ": " + h);
        }
        return new Pruefung(ergebnisse, fehler, hinweise);
    }

    /** Vorprüfung je Person für den Vorgang (Sachbearbeitung) */
    public static ArrayNode vorpruefung(Pruefung p) {
        ArrayNode a = F.arrayNode();
        for (PersonErgebnis pe : p.personen()) {
            ObjectNode o = a.addObject();
            o.put("index", pe.index()).put("vorname", pe.vorname()).put("nachname", pe.nachname()).put("einstufung", pe.ergebnis().einstufung().name());
            ArrayNode g = o.putArray("gruende");
            for (Familienregeln.Grund x : pe.ergebnis().gruende()) g.addObject().put("art", x.art().name()).put("text", x.text()).put("feld", x.feld());
            o.put("beginn", pe.ergebnis().beginn() == null ? null : pe.ergebnis().beginn().toString());
            o.put("endeVoraussichtlich", pe.ergebnis().endeVoraussichtlich() == null ? null : pe.ergebnis().endeVoraussichtlich().toString());
            ArrayNode n = o.putArray("nachweise");
            pe.ergebnis().nachweise().forEach(n::add);
        }
        return a;
    }

    /** Gespeicherte Angaben zu einer angemeldeten Person (Status beantragt) */
    public static ObjectNode mitglied(JsonNode p, JsonNode vorpruefung) {
        ObjectNode f = F.objectNode();
        for (String feld : List.of("vorname", "nachname", "geburtsdatum", "geschlecht", "beziehung")) f.set(feld, p.path(feld));
        String beginn = vorpruefung.path("beginn").asString(text(p, "beginn"));
        f.put("einkommenMonat", Familienregeln.gesamteinkommen(p, de.vitaplus.gemeinsam.Datum.parse(beginn)));
        f.put("inAusbildung", Familienregeln.AUSBILDUNG.contains(text(p, "taetigkeit")));
        f.put("anderweitigVersichert", false);
        f.put("beginn", beginn);
        f.set("endeVoraussichtlich", vorpruefung.path("endeVoraussichtlich").isMissingNode() ? F.nullNode() : vorpruefung.path("endeVoraussichtlich"));
        if (!text(p, "ausbildungEnde").isEmpty()) f.put("ausbildungEnde", text(p, "ausbildungEnde"));
        if (!text(p, "taetigkeit").isEmpty()) f.put("taetigkeit", text(p, "taetigkeit"));
        // Ohne Altersgrenze nur bei Behinderung, wenn sich die Person nicht selbst unterhalten kann
        JsonNode selbst = p.path("selbstUnterhalt");
        boolean behinderung = p.path("behinderung").asBoolean(false) && !(selbst.isBoolean() ? selbst.booleanValue() : "JA".equals(text(p, "selbstUnterhalt")));
        f.put("behinderung", behinderung);
        if (behinderung && !text(p, "behinderungSeit").isEmpty()) f.put("behinderungSeit", text(p, "behinderungSeit"));
        // Voraussetzungen für die spätere Bestandsprüfung (Familienangaben.ausFragebogen)
        for (String feld : Familienangaben.GESPEICHERTE_VORAUSSETZUNGEN) {
            if (p.has(feld) && !p.path(feld).isNull()) f.set(feld, p.path(feld).deepCopy());
        }
        long tage = Familienregeln.dienstTage(p);
        if (tage > 0) f.put("dienstTage", tage);
        return f;
    }
}
