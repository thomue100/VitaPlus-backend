package de.vitaplus.familie;

import java.time.LocalDate;
import java.util.List;

import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.JsWerte;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Angaben aus Geburtsmeldung, Fragebogen und Mitgliedsantrag als Person im Sinne der {@link Familienregeln} – damit
 * alle Formulare zur Familienversicherung nach denselben Regeln und Grenzwerten geprüft werden
 * (wie {@code backend/familienangaben.ts} der Simulation).
 */
public final class Familienangaben {

    private static final JsonNodeFactory F = JsonNodeFactory.instance;

    private Familienangaben() {
    }

    private static String text(JsonNode d, String feld) {
        JsonNode n = d.path(feld);
        return n.isMissingNode() || n.isNull() ? "" : n.asString("");
    }

    private static double zahl(JsonNode d, String feld) {
        double n = JsWerte.zahl(d.path(feld));
        return Double.isNaN(n) ? 0 : n;
    }

    /** Geburt melden: Kind ab Geburt, anderer Elternteil aus Versicherung, Ehe und Einkommen */
    public static ObjectNode ausGeburt(JsonNode d) {
        ObjectNode p = F.objectNode();
        p.put("beziehung", "KIND").set("vorname", d.path("vorname"));
        p.set("nachname", d.path("nachname"));
        p.set("geburtsdatum", d.path("geburtsdatum"));
        p.put("wohnsitzDeutschland", true).put("vorversicherung", "KEINE").set("beginn", d.path("geburtsdatum"));
        String art = text(d, "anderesElternteilVersicherung");
        if (!art.isEmpty() && !"KEINE".equals(art)) {
            ObjectNode a = p.putObject("andererElternteil");
            a.put("verheiratetMitMitglied", d.path("verheiratet").isBoolean() && d.path("verheiratet").booleanValue());
            a.put("versicherung", "PKV".equals(art) ? "PRIVAT" : "GESETZLICH");
            a.put("einkommenMonat", zahl(d, "einkommenAnderesElternteil"));
            if (!text(d, "versicherungUeber").isEmpty()) a.put("wahl", text(d, "versicherungUeber"));
        }
        return p;
    }

    /** Feld der Geburtsmeldung zu einem Grund */
    public static String geburtFeld(Familienregeln.Grund g) {
        return switch (g.feld()) {
            case "andererElternteil.einkommenMonat" -> "einkommenAnderesElternteil";
            case "andererElternteil.wahl" -> "versicherungUeber";
            default -> null;
        };
    }

    /** Angaben, die bei der Anmeldung geprüft und gespeichert wurden und die der Fragebogen nicht erneut abfragt */
    static final List<String> GESPEICHERTE_VORAUSSETZUNGEN = List.of("imHaushalt", "ueberwiegendUnterhalten", "elternteilFamilienversichert",
            "pflegeLangfristig", "pflegeBerufsmaessig", "adoptionEinwilligung", "adoptionAufnahmedatum", "dienste", "andererElternteil");

    /**
     * Gespeicherte Voraussetzungen übernehmen: Haushalt und Unterhalt, Pflege- und Adoptionspflegeverhältnis, Dienstzeiten,
     * anderer Elternteil. Eine gespeicherte Behinderung gilt als festgestellt, innerhalb der Altersgrenzen eingetreten und ohne
     * Fähigkeit, sich selbst zu unterhalten (so wurde sie bei der Anmeldung geprüft).
     */
    static void gespeicherteVoraussetzungen(JsonNode f, ObjectNode p) {
        for (String feld : GESPEICHERTE_VORAUSSETZUNGEN) {
            if (f.has(feld) && !f.path(feld).isNull()) p.set(feld, f.path(feld).deepCopy());
        }
        if (f.path("behinderung").asBoolean(false)) {
            p.put("behinderung", true).put("selbstUnterhalt", "NEIN");
            String seit = f.path("behinderungSeit").asString("");
            p.put("behinderungSeit", seit.length() >= 10 ? seit : f.path("geburtsdatum").asString(""));
        }
    }

    /** Fragebogen: gespeicherte Person mit den aktuellen Angaben (Status, Einkommen, Ausland, eigene Versicherung) */
    public static ObjectNode ausFragebogen(JsonNode f, JsonNode d, LocalDate heute) {
        String status = text(d, "status");
        double betrag = zahl(d, "einkommen");
        boolean volljaehrig = Datum.alterAm(f.path("geburtsdatum").asString(), heute) >= 18;
        String taetigkeit = switch (status) {
            case "AUSBILDUNG" -> "AUSBILDUNG";
            case "BESCHAEFTIGT", "SELBSTSTAENDIG" -> "ERWERBSTAETIG";
            case "SCHULE" -> volljaehrig ? "NICHT_ERWERBSTAETIG" : "SCHULE";
            default -> "NICHT_ERWERBSTAETIG";
        };
        ObjectNode p = F.objectNode();
        for (String feld : List.of("beziehung", "vorname", "nachname", "geburtsdatum")) p.set(feld, f.path(feld));
        // Nach Scheidung bzw. Aufhebung der Lebenspartnerschaft ist die Person kein Ehe- oder Lebenspartner mehr
        if (d.path("geschieden").asBoolean(false) && Familienregeln.PARTNER.contains(f.path("beziehung").asString())) p.put("beziehung", "GESCHIEDEN");
        gespeicherteVoraussetzungen(f, p);
        p.put("wohnsitzDeutschland", !(d.path("wohnsitzAusland").isBoolean() && d.path("wohnsitzAusland").booleanValue()));
        // Beschäftigte und anderweitig Versicherte haben eine eigene Versicherung
        p.put("vorversicherung", JsWerte.wahr(d.path("anderweitigVersichert")) || "BESCHAEFTIGT".equals(status) ? "GESETZLICH" : "KEINE");
        p.put("beginn", heute.toString());
        p.put("taetigkeit", taetigkeit);
        if (!text(d, "ausbildungEnde").isEmpty()) p.put("ausbildungEnde", text(d, "ausbildungEnde"));
        if ("SELBSTSTAENDIG".equals(status)) p.put("selbststaendig", true).put("wochenstunden", zahl(d, "wochenstunden"));
        ObjectNode e = p.putObject("einkommen");
        switch (status) {
            case "MINIJOB" -> e.put("minijob", betrag);
            case "SELBSTSTAENDIG" -> e.put("gewinnJahr", betrag * 12);
            default -> e.put("arbeitsentgelt", betrag);
        }
        return p;
    }

    /** Mitgliedsantrag: Eintrag der Liste „familie“ mit Beginn der Mitgliedschaft */
    public static ObjectNode ausMitgliedsantrag(JsonNode e, String beginn, LocalDate heute) {
        ObjectNode p = F.objectNode();
        for (String feld : List.of("beziehung", "vorname", "nachname", "geburtsdatum")) p.set(feld, e.path(feld));
        p.put("wohnsitzDeutschland", true).put("vorversicherung", "KEINE").put("beginn", beginn == null || beginn.isEmpty() ? heute.toString() : beginn);
        p.put("imHaushalt", e.path("imHaushalt").isBoolean() && e.path("imHaushalt").booleanValue());
        if ("PFLEGEKIND".equals(text(e, "beziehung"))) p.put("pflegeLangfristig", true);
        if (!text(e, "taetigkeit").isEmpty()) p.put("taetigkeit", text(e, "taetigkeit"));
        if (!text(e, "ausbildungEnde").isEmpty()) p.put("ausbildungEnde", text(e, "ausbildungEnde"));
        p.putObject("einkommen").put("arbeitsentgelt", zahl(e, "einkommenMonat"));
        return p;
    }

    /** Feld eines Listeneintrags im Mitgliedsantrag zu einem Grund */
    public static String mitgliedsantragFeld(Familienregeln.Grund g) {
        if (g.feld().startsWith("einkommen")) return "einkommenMonat";
        if (List.of("taetigkeit", "geburtsdatum", "beziehung").contains(g.feld())) return g.feld();
        if (List.of("imHaushalt", "ueberwiegendUnterhalten").contains(g.feld())) return "imHaushalt";
        return "beziehung";
    }
}
