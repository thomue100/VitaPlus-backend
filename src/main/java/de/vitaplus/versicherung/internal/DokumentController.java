package de.vitaplus.versicherung.internal;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.regelwerk.Berechnungen;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.familie.FamilieRepository;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kassenwahl.Kassenwahlkontext;
import de.vitaplus.kassenwahl.Kassenwahlregeln;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.NurRolle;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Bescheinigungen zum Selbstausdrucken (Mitgliedschaft, Familienversicherung, Arbeitgeber, Hochschule, Beiträge, EHIC). */
@RestController
@RequestMapping("/api/dokumente")
public class DokumentController {

    static final List<String> EU_LAENDER = List.of("Belgien", "Bulgarien", "Dänemark", "Estland", "Finnland", "Frankreich", "Griechenland", "Irland", "Island",
            "Italien", "Kroatien", "Lettland", "Liechtenstein", "Litauen", "Luxemburg", "Malta", "Niederlande", "Norwegen", "Österreich", "Polen", "Portugal",
            "Rumänien", "Schweden", "Schweiz", "Slowakei", "Slowenien", "Spanien", "Tschechien", "Ungarn", "Zypern");

    private static final Map<String, String> VERSICHERUNGSART = Map.of("ANGESTELLT", "Pflichtversicherung (Beschäftigte)", "SELBSTSTAENDIG",
            "Freiwillige Versicherung", "STUDENT", "Versicherungspflicht als Studierende/r", "RENTNER", "Krankenversicherung der Rentner");

    private final FamilieRepository familie;
    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;
    private final Kassenwahlkontext kassenwahl;
    private final de.vitaplus.kommunikation.Postfach postfach;

    public DokumentController(FamilieRepository familie, JdbcClient jdbc, JsonMapper json, Zeit zeit, Kassenwahlkontext kassenwahl,
                              de.vitaplus.kommunikation.Postfach postfach) {
        this.postfach = postfach;
        this.kassenwahl = kassenwahl;
        this.familie = familie;
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
    }

    record Typ(String typ, String bezeichnung, String beschreibung, boolean verfuegbar) {
    }

    private List<Typ> typen(Benutzer b) {
        String beschaeftigung = String.valueOf(b.profilText("beschaeftigung"));
        boolean familienversichert = familie.alle(b.id).stream().anyMatch(f -> "AKTIV".equals(f.path("status").asString()));
        return List.of(
                new Typ("MITGLIEDSBESCHEINIGUNG", "Mitgliedsbescheinigung", "Nachweis Ihrer Mitgliedschaft, z. B. für Behörden", true),
                new Typ("FAMILIENVERSICHERUNG", "Bescheinigung über die Familienversicherung", "Für mitversicherte Angehörige", familienversichert),
                new Typ("ARBEITGEBER", "Versicherungsbestätigung für den Arbeitgeber", "Bei Aufnahme einer Beschäftigung", "ANGESTELLT".equals(beschaeftigung)),
                new Typ("STUDIUM", "Versicherungsnachweis für die Hochschule", "Zur Einschreibung oder Rückmeldung", "STUDENT".equals(beschaeftigung)),
                new Typ("BEITRAGSBESCHEINIGUNG", "Beitragsbescheinigung für das Finanzamt", "Gezahlte Beiträge eines Kalenderjahres",
                        List.of("SELBSTSTAENDIG", "STUDENT", "RENTNER").contains(beschaeftigung)),
                new Typ("EHIC", "Provisorische Ersatzbescheinigung (EHIC)", "Ersatz für die Europäische Krankenversicherungskarte", true));
    }

    @NurRolle("VERSICHERTER")
    @GetMapping
    public Map<String, Object> liste(Anfragekontext k) {
        Benutzer b = k.angemeldet();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("typen", typen(b));
        m.put("euLaender", EU_LAENDER);
        m.put("historie", jdbc.sql("select daten from dokument where benutzer_id = ?").param(b.id).query((rs, n) -> json.readTree(rs.getString(1))).list().stream()
                .sorted(Comparator.comparing((JsonNode d) -> d.path("angefordertAm").asString()).reversed()).toList());
        return m;
    }

    private static void pflicht(JsonNode p, String f) {
        JsonNode n = p.path(f);
        if (n.isMissingNode() || n.isNull() || (n.isString() && n.stringValue().isBlank())) throw new ApiFehler(400, "Pflichtfeld", f, "PFLICHTFELD");
    }

    @NurRolle("VERSICHERTER")
    @PostMapping
    @Transactional
    public Map<String, Object> erstellen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        JsonNode d = body == null ? json.createObjectNode() : body;
        String typ = d.path("typ").asString("");
        JsonNode parameter = d.path("parameter").isObject() ? d.path("parameter") : json.createObjectNode();
        Typ verf = typen(b).stream().filter(t -> t.typ().equals(typ)).findFirst().orElseThrow(() -> new ApiFehler(400, "Unbekannter Dokumenttyp"));
        if (!verf.verfuegbar()) throw new ApiFehler(403, "Dieses Dokument steht Ihnen nicht zur Verfügung.");
        LocalDate heute = zeit.heute();
        JsonNode adresse = b.profil.path("adresse");
        List<String> kopf = List.of(b.vollerName(), JsWerte.text(adresse.path("strasse")) + " " + JsWerte.text(adresse.path("hausnummer")),
                JsWerte.text(adresse.path("plz")) + " " + JsWerte.text(adresse.path("ort")), "", "Versichertennummer: " + b.versichertennummer,
                "Datum: " + Datum.format(heute), "");
        String titel = verf.bezeichnung();
        List<String> zeilen = new ArrayList<>();
        String voller = b.vollerName();
        JsonNode ablage = parameter;
        List<String> hinweise = new ArrayList<>();
        switch (typ) {
            case "MITGLIEDSBESCHEINIGUNG" -> {
                ObjectNode p = mitgliedsbescheinigungPruefen(b, parameter, heute);
                ablage = p;
                Kassenwahlregeln.Ergebnis e = Kassenwahlregeln.bescheinigung(p, kassenwahl.mitglied(b));
                hinweise.addAll(e.hinweise());
                zeilen.addAll(mitgliedsbescheinigung(b, p));
            }
            case "FAMILIENVERSICHERUNG" -> {
                String fid = parameter.path("familienmitgliedId").asString("");
                ObjectNode f = familie.finden(fid).filter(x -> b.id.equals(x.path("hauptversicherterId").asString()) && "AKTIV".equals(x.path("status").asString()))
                        .orElseThrow(() -> new ApiFehler(400, "Bitte wählen Sie eine familienversicherte Person.", "familienmitgliedId"));
                String name = f.path("vorname").asString() + " " + f.path("nachname").asString();
                titel = "Bescheinigung über die Familienversicherung – " + name;
                zeilen.addAll(List.of(name + ", geboren am " + Datum.format(f.path("geburtsdatum").asString()) + ", ist über das Mitglied",
                        voller + " beitragsfrei familienversichert.", "", "Versichertennummer: " + JsWerte.text(f.path("versichertennummer")),
                        "Familienversichert seit: " + Datum.format(f.path("beantragtAm").asString(""))));
            }
            case "ARBEITGEBER" -> {
                pflicht(parameter, "arbeitgeber");
                pflicht(parameter, "beschaeftigungsbeginn");
                zeilen.addAll(List.of("Zur Vorlage bei: " + JsWerte.text(parameter.path("arbeitgeber")), "",
                        voller + " ist ab dem " + Datum.format(JsWerte.text(parameter.path("beschaeftigungsbeginn"))) + " bei der VitaPlus versichert.",
                        "Bitte melden Sie Ihre neue Mitarbeiterin bzw. Ihren neuen Mitarbeiter bei uns an.", "", "Betriebsnummer der VitaPlus: 98765432"));
            }
            case "STUDIUM" -> {
                pflicht(parameter, "hochschule");
                pflicht(parameter, "semester");
                zeilen.addAll(List.of("Zur Vorlage bei: " + JsWerte.text(parameter.path("hochschule")), "Semester: " + JsWerte.text(parameter.path("semester")), "",
                        voller + " ist bei der VitaPlus gesetzlich krankenversichert.", "Absendernummer: V9876543",
                        "Die Meldung erfolgt zusätzlich elektronisch an die Hochschule."));
                if (Datum.alterAm(b.geburtsdatum.toString(), heute) >= 30) zeilen.add("Hinweis: Die studentische Versicherung endet mit Vollendung des 30. Lebensjahres.");
            }
            case "BEITRAGSBESCHEINIGUNG" -> {
                double jahr = JsWerte.zahl(parameter.path("jahr"));
                int aktuell = heute.getYear();
                if (!(jahr >= aktuell - 4 && jahr < aktuell)) {
                    throw new ApiFehler(400, "Beitragsbescheinigungen sind für die Jahre " + (aktuell - 4) + " bis " + (aktuell - 1) + " verfügbar.", "jahr");
                }
                if (jahr < Integer.parseInt(b.profilText("mitgliedSeit").substring(0, 4))) throw new ApiFehler(400, "In diesem Jahr bestand noch keine Mitgliedschaft.", "jahr");
                Berechnungen.Beitrag e = Berechnungen.beitrag(String.valueOf(b.profilText("beschaeftigung")), b.profil.path("bruttoMonat").asDouble(0),
                        b.profil.path("kinderAnzahl").asInt(0), Datum.alterAm(b.geburtsdatum.toString(), heute), true, heute);
                String j = JsWerte.zahlText(jahr);
                titel = "Beitragsbescheinigung " + j;
                zeilen.addAll(List.of("Im Kalenderjahr " + j + " wurden folgende Beiträge gezahlt:", "",
                        "Krankenversicherung (inkl. Zusatzbeitrag): " + JsWerte.euro((e.kvAnteilVersicherter() + e.zusatzAnteilVersicherter()) * 12),
                        "davon Anteil für Krankengeld (4 %): " + JsWerte.euro(e.kvAnteilVersicherter() * 12 * 0.04),
                        "Pflegeversicherung: " + JsWerte.euro(e.pvAnteilVersicherter() * 12), "", "Summe: " + JsWerte.euro(e.summeVersicherter() * 12), "",
                        "Diese Bescheinigung wurde maschinell erstellt und ist ohne Unterschrift gültig."));
            }
            case "EHIC" -> {
                pflicht(parameter, "land");
                pflicht(parameter, "von");
                pflicht(parameter, "bis");
                String land = JsWerte.text(parameter.path("land")), von = JsWerte.text(parameter.path("von")), bis = JsWerte.text(parameter.path("bis"));
                if (!EU_LAENDER.contains(land)) throw new ApiFehler(400, "Die Ersatzbescheinigung gilt nur in Ländern der EU, des EWR und der Schweiz.", "land");
                if (Datum.parse(von).isBefore(heute)) throw new ApiFehler(400, "Der Reisebeginn darf nicht in der Vergangenheit liegen.", "von");
                if (Datum.parse(bis).isBefore(Datum.parse(von))) throw new ApiFehler(400, "Das Reiseende darf nicht vor dem Beginn liegen.", "bis");
                if (Datum.tageZwischen(von, bis) > 90) throw new ApiFehler(400, "Die Ersatzbescheinigung kann für höchstens 90 Tage ausgestellt werden.", "bis");
                if (Datum.parse(von).isAfter(heute.plusDays(30))) throw new ApiFehler(400, "Die Bescheinigung kann frühestens 30 Tage vor Reisebeginn angefordert werden.", "von");
                String kartennummer = jdbc.sql("select daten ->> 'kartennummer' from gesundheitskarte where benutzer_id = ? and familienmitglied_id is null order by nr limit 1")
                        .param(b.id).query(String.class).optional().orElse("-");
                zeilen.addAll(List.of("Reiseland: " + land, "Gültig von " + Datum.format(von) + " bis " + Datum.format(bis), "",
                        "Kennnummer des Trägers: 102030405 – VitaPlus", "Kartennummer: " + kartennummer, "",
                        "Diese Bescheinigung berechtigt zur Inanspruchnahme medizinisch notwendiger Leistungen während eines vorübergehenden Aufenthalts."));
            }
            default -> {
            }
        }
        String dateiname = titel.replaceAll("[^A-Za-z0-9ÄÖÜäöüß]+", "_").replaceAll("_+$", "") + "_" + heute + ".pdf";
        ObjectNode doc = json.createObjectNode();
        doc.put("id", Ids.neu("d"));
        doc.put("benutzerId", b.id);
        doc.put("typ", typ);
        doc.put("bezeichnung", titel);
        doc.put("angefordertAm", zeit.jetztIso());
        doc.put("dateiname", dateiname);
        doc.set("parameter", ablage);
        jdbc.sql("insert into dokument (id, benutzer_id, daten) values (?, ?, cast(? as jsonb))").params(doc.path("id").asString(), b.id, json.writeValueAsString(doc)).update();
        List<String> alle = new ArrayList<>(kopf);
        alle.addAll(zeilen);
        alle.addAll(List.of("", "Mit freundlichen Grüßen", "Ihre VitaPlus Krankenkasse"));
        // Zusätzlich ins Postfach: Der Anhang öffnet die Bescheinigung (PDF aus dem Nachrichtentext)
        ArrayNode anhang = json.createArrayNode();
        anhang.addObject().put("id", "bd" + doc.path("id").asString()).put("name", dateiname).put("groesseBytes", 24000)
                .put("mimeType", "application/pdf").put("hochgeladenAm", zeit.jetztUtc());
        postfach.nachricht(b, titel, String.join("\n", alle),
                de.vitaplus.kommunikation.Postfach.Optionen.von("MITGLIEDSCHAFT", "VitaPlus Mitgliedschaft").mitAnhaengen(anhang));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("titel", titel);
        m.put("dateiname", dateiname);
        m.put("zeilen", alle);
        m.put("hinweise", hinweise);
        return m;
    }

    /** Zwecke der Mitgliedsbescheinigung und ihr Text in der Bescheinigung */
    static final Map<String, String> ZWECKE = Map.of("BEHOERDE", "Vorlage bei einer Behörde", "ARBEITGEBER", "Vorlage beim Arbeitgeber", "HOCHSCHULE",
            "Vorlage bei der Hochschule", "VERMIETER", "Vorlage bei Vermieter oder Bank", "SONSTIGES", "Sonstiges");

    /**
     * Angaben zur Mitgliedsbescheinigung je Zweck prüfen; Angaben, die zum Zweck nicht gehören, werden verworfen.
     * Fehler mit Feldbezug wie im Formular.
     */
    private ObjectNode mitgliedsbescheinigungPruefen(Benutzer b, JsonNode p, LocalDate heute) {
        String zweck = wert(p, "zweck");
        if (!ZWECKE.containsKey(zweck)) throw new ApiFehler(400, "Bitte wählen Sie, wofür Sie die Bescheinigung benötigen.", "zweck", "PFLICHTFELD");
        ObjectNode r = json.createObjectNode().put("zweck", zweck);
        // Zur Vorlage bei: Pflicht für Behörde und Hochschule, sonst freiwillig; beim Arbeitgeber nicht vorgesehen
        if (!"ARBEITGEBER".equals(zweck)) {
            String empfaenger = wert(p, "empfaenger").trim();
            if (empfaenger.isEmpty() && List.of("BEHOERDE", "HOCHSCHULE").contains(zweck)) {
                throw new ApiFehler(400, "Bitte geben Sie an, wem Sie die Bescheinigung vorlegen.", "empfaenger", "PFLICHTFELD");
            }
            if (!empfaenger.isEmpty()) r.put("empfaenger", kuerzen(empfaenger));
        }
        if ("BEHOERDE".equals(zweck)) {
            String az = wert(p, "aktenzeichen").trim();
            if (!az.isEmpty()) r.put("aktenzeichen", kuerzen(az));
            if (JsWerte.wahr(p.path("mitFamilie"))) r.put("mitFamilie", true);
        }
        if ("HOCHSCHULE".equals(zweck)) {
            String nr = wert(p, "matrikelnummer").trim();
            if (!nr.isEmpty()) r.put("matrikelnummer", kuerzen(nr));
        }
        if ("SONSTIGES".equals(zweck)) {
            String text = wert(p, "sonstigerZweck").trim();
            if (text.isEmpty()) throw new ApiFehler(400, "Bitte beschreiben Sie kurz, wofür Sie die Bescheinigung benötigen.", "sonstigerZweck", "PFLICHTFELD");
            r.put("sonstigerZweck", kuerzen(text));
        }
        String stichtag = wert(p, "stichtag");
        if (!stichtag.isEmpty()) {
            if (!stichtag.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}.*")) throw new ApiFehler(400, "Bitte geben Sie ein gültiges Datum an.", "stichtag");
            LocalDate s = Datum.parse(stichtag);
            String seitText = b.profilText("mitgliedSeit");
            LocalDate seit = seitText == null || seitText.isEmpty() ? null : Datum.parse(seitText);
            String bisText = b.profilText("mitgliedBis");
            if (s.isAfter(heute)) throw new ApiFehler(400, "Der Stichtag darf nicht in der Zukunft liegen.", "stichtag");
            if (seit != null && s.isBefore(seit)) throw new ApiFehler(400, "Am Stichtag waren Sie noch nicht Mitglied der VitaPlus (Mitglied seit " + Datum.format(seit) + ").", "stichtag");
            if (bisText != null && !bisText.isEmpty() && s.isAfter(Datum.parse(bisText))) {
                throw new ApiFehler(400, "Am Stichtag waren Sie nicht mehr Mitglied der VitaPlus.", "stichtag");
            }
            if (!s.equals(heute)) r.put("stichtag", s.toString());
        }
        Kassenwahlregeln.Ergebnis e = Kassenwahlregeln.bescheinigung(r, kassenwahl.mitglied(b));
        e.ausschluss().ifPresent(g -> {
            throw new ApiFehler(400, g.text(), g.feld() == null ? "zweck" : g.feld());
        });
        return r;
    }

    /** Text eines Felds; fehlend oder leer ergibt „“ */
    private static String wert(JsonNode p, String feld) {
        JsonNode n = p.path(feld);
        return n.isValueNode() && !n.isNull() ? n.asString() : "";
    }

    private static String kuerzen(String s) {
        return s.length() > 120 ? s.substring(0, 120) : s;
    }

    /** Text der Mitgliedsbescheinigung */
    private List<String> mitgliedsbescheinigung(Benutzer b, JsonNode p) {
        String voller = b.vollerName();
        String zweck = p.path("zweck").asString();
        List<String> z = new ArrayList<>();
        if (p.hasNonNull("empfaenger")) z.add("Zur Vorlage bei: " + p.path("empfaenger").asString());
        if (p.hasNonNull("aktenzeichen")) z.add("Ihr Zeichen: " + p.path("aktenzeichen").asString());
        z.add("Verwendungszweck: " + ("SONSTIGES".equals(zweck) ? p.path("sonstigerZweck").asString() : ZWECKE.get(zweck)));
        z.add("");
        z.add("Hiermit bestätigen wir, dass " + voller + ", geboren am " + Datum.format(b.geburtsdatum) + ",");
        String seit = Datum.format(b.profilText("mitgliedSeit"));
        z.add(p.hasNonNull("stichtag")
                ? "am " + Datum.format(p.path("stichtag").asString()) + " Mitglied der VitaPlus Krankenkasse war (Mitglied seit dem " + seit + ")."
                : "seit dem " + seit + " Mitglied der VitaPlus Krankenkasse ist.");
        if (p.hasNonNull("matrikelnummer")) z.add("Matrikelnummer: " + p.path("matrikelnummer").asString());
        String tarif = VersicherungController.TARIFE.getOrDefault(String.valueOf(b.profilText("tarif")), VersicherungController.TARIFE.get("BASIS"))[0];
        z.addAll(List.of("", "Versicherungsart: " + VERSICHERUNGSART.getOrDefault(String.valueOf(b.profilText("beschaeftigung")), "undefined"), "Tarif: " + tarif));
        if (p.path("mitFamilie").asBoolean(false)) {
            List<ObjectNode> angehoerige = familie.alle(b.id).stream().filter(f -> "AKTIV".equals(f.path("status").asString()))
                    .sorted(Comparator.comparing((ObjectNode f) -> f.path("geburtsdatum").asString())).toList();
            z.add("");
            if (angehoerige.isEmpty()) z.add("Über das Mitglied ist niemand familienversichert.");
            else {
                z.add("Über das Mitglied beitragsfrei familienversichert:");
                for (ObjectNode f : angehoerige) {
                    z.add("- " + f.path("vorname").asString() + " " + f.path("nachname").asString() + ", geboren am " + Datum.format(f.path("geburtsdatum").asString()));
                }
            }
        }
        z.add("");
        String bis = b.profilText("mitgliedBis");
        z.add(bis == null || bis.isEmpty() ? "Die Mitgliedschaft besteht ungekündigt fort." : "Die Mitgliedschaft endet am " + Datum.format(bis) + ".");
        return z;
    }
}
