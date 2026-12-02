package de.vitaplus.konto;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.PdfSchreiber;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.NachrichtController;
import de.vitaplus.kommunikation.Postfach;
import de.vitaplus.vorgaenge.VorgangRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Kopie der gespeicherten Daten (Art. 15 DSGVO): zum Herunterladen im Datenschutz-Center und – nach Bearbeitung des
 * Antrags – als JSON (maschinenlesbar, Art. 20) und als PDF (lesbare Übersicht) im Postfach.
 */
@Service
public class Datenkopie {

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final VorgangRepository vorgaenge;
    private final Postfach postfach;
    private final Zeit zeit;

    public Datenkopie(JdbcClient jdbc, JsonMapper json, VorgangRepository vorgaenge, Postfach postfach, Zeit zeit) {
        this.jdbc = jdbc;
        this.json = json;
        this.vorgaenge = vorgaenge;
        this.postfach = postfach;
        this.zeit = zeit;
    }

    private List<JsonNode> dokumente(String tabelle, String spalte, String benutzerId) {
        return jdbc.sql("select daten from " + tabelle + " where " + spalte + " = ? order by nr").param(benutzerId)
                .query((rs, n) -> json.readTree(rs.getString(1))).list();
    }

    public Map<String, Object> erstellen(Benutzer b) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("erstelltAm", zeit.jetztIso());
        m.put("stammdaten", b.alsAntwort());
        m.put("familie", dokumente("familienmitglied", "hauptversicherter_id", b.id));
        List<JsonNode> vs = new ArrayList<>();
        for (ObjectNode v : vorgaenge.vonBenutzer(b.id)) {
            ArrayNode namen = json.createArrayNode();
            v.path("anhaenge").forEach(a -> namen.add(a.path("name").asString("")));
            v.set("anhaenge", namen);
            vs.add(v);
        }
        m.put("vorgaenge", vs);
        m.put("nachrichten", jdbc.sql("select daten from nachricht where benutzer_id = ? order by datum").param(b.id).query((rs, n) -> {
            JsonNode d = json.readTree(rs.getString(1));
            return json.createObjectNode().put("datum", d.path("datum").asString()).put("betreff", d.path("betreff").asString()).put("absender", d.path("absender").asString());
        }).list());
        for (String[] bereich : Datenexport.WEITERE) m.put(bereich[0], dokumente(bereich[1], "benutzer_id", b.id));
        m.put("protokoll", jdbc.sql("select * from protokolleintrag where benutzer_id = ? order by zeitpunkt").param(b.id).query((rs, n) -> {
            Map<String, Object> p = new LinkedHashMap<>();
            for (String[] s : new String[][]{{"id", "id"}, {"benutzerId", "benutzer_id"}, {"akteurId", "akteur_id"}, {"zeitpunkt", "zeitpunkt"},
                    {"ereignis", "ereignis"}, {"details", "details"}, {"geraet", "geraet"}, {"stufe", "stufe"}}) {
                if (rs.getString(s[1]) != null) p.put(s[0], rs.getString(s[1]));
            }
            return p;
        }).list());
        return m;
    }

    private static final Map<String, String> BEREICHE = Map.ofEntries(Map.entry("familie", "Familienversicherte Angehörige"),
            Map.entry("vorgaenge", "Vorgänge und Anträge"), Map.entry("nachrichten", "Nachrichten im Postfach"), Map.entry("bonus", "Bonusprogramm"),
            Map.entry("gesundheitskarten", "Gesundheitskarten"), Map.entry("termine", "Termine"), Map.entry("beitragskonto", "Beitragskonto"),
            Map.entry("zuzahlungen", "Zuzahlungen"), Map.entry("leistungsdaten", "Abgerechnete Leistungen"), Map.entry("einwilligungen", "Einwilligungen"),
            Map.entry("vollmachten", "Vollmachten"), Map.entry("protokoll", "Protokoll der Zugriffe und Anmeldungen"));

    /** PDF-Übersicht der Datenkopie */
    byte[] pdf(Benutzer b, Map<String, Object> kopie) {
        List<String> z = new ArrayList<>();
        z.add("Auskunft nach Art. 15 DSGVO für " + b.vollerName() + ", Versichertennummer " + b.versichertennummer);
        z.add("Erstellt am " + Datum.format(zeit.heute()));
        z.add("");
        z.add("# Gespeicherte Stammdaten");
        JsonNode s = json.valueToTree(kopie.get("stammdaten"));
        for (String f : List.of("anrede", "vorname", "nachname", "geburtsdatum", "email", "telefon", "mobil", "tarif", "beschaeftigung", "mitgliedSeit")) {
            if (s.hasNonNull(f)) z.add(f + ": " + s.path(f).asString());
        }
        JsonNode a = s.path("adresse");
        if (a.isObject()) z.add("Anschrift: " + a.path("strasse").asString("") + " " + a.path("hausnummer").asString("") + ", " + a.path("plz").asString("") + " " + a.path("ort").asString(""));
        z.add("");
        z.add("# Umfang der gespeicherten Daten");
        for (var e : kopie.entrySet()) {
            if (e.getValue() instanceof List<?> l && BEREICHE.containsKey(e.getKey())) z.add(BEREICHE.get(e.getKey()) + ": " + l.size() + " Einträge");
        }
        z.add("");
        z.add("# Vorgänge");
        for (Object o : (List<?>) kopie.get("vorgaenge")) {
            JsonNode v = (JsonNode) o;
            z.add(Datum.format(v.path("erstelltAm").asString("")) + "  " + v.path("vorgangsnummer").asString() + "  " + v.path("titel").asString() + " – " + v.path("status").asString());
        }
        z.add("");
        z.add("# Zwecke, Empfänger, Speicherdauer");
        z.add("Wir verarbeiten Ihre Daten zur Durchführung der Kranken- und Pflegeversicherung (§§ 284 ff. SGB V, § 94 SGB XI).");
        z.add("Empfänger sind u. a. Leistungserbringer, der Medizinische Dienst, Rentenversicherung und Arbeitgeber im gesetzlichen Rahmen.");
        z.add("Sozialdaten bewahren wir nach den gesetzlichen Fristen auf (in der Regel bis zu zehn Jahre, § 304 SGB V).");
        z.add("Sie haben das Recht auf Berichtigung, Löschung, Einschränkung, Widerspruch und Beschwerde bei der Aufsichtsbehörde.");
        z.add("Die vollständige Kopie aller Datensätze enthält die beigefügte JSON-Datei (maschinenlesbar, Art. 20 DSGVO).");
        return PdfSchreiber.erzeugen("Ihre Datenauskunft", z);
    }

    private ObjectNode datei(Benutzer b, String name, String typ, byte[] inhalt) {
        String id = Ids.neu("d");
        String jetzt = zeit.jetztUtc();
        jdbc.sql("insert into datei (id, name, groesse_bytes, mime_type, hochgeladen_am, benutzer_id, inhalt, pruefsumme) values (?, ?, ?, ?, ?, ?, ?, ?)")
                .params(id, name, (long) inhalt.length, typ, jetzt, b.id, inhalt, de.vitaplus.erstattung.Belegleser.pruefsumme(inhalt)).update();
        return json.createObjectNode().put("id", id).put("name", name).put("groesseBytes", inhalt.length).put("mimeType", typ).put("hochgeladenAm", jetzt);
    }

    /** Auskunft bereitstellen: JSON und PDF als Dateien der versicherten Person, Nachricht mit beiden Anhängen */
    public ArrayNode bereitstellen(Benutzer b, ObjectNode vorgang) {
        Map<String, Object> kopie = erstellen(b);
        String tag = zeit.heute().toString();
        ArrayNode anhaenge = json.createArrayNode();
        anhaenge.add(datei(b, "Datenauskunft_" + tag + ".json", "application/json", json.writerWithDefaultPrettyPrinter().writeValueAsBytes(kopie)));
        anhaenge.add(datei(b, "Datenauskunft_" + tag + ".pdf", "application/pdf", pdf(b, kopie)));
        postfach.nachricht(b, "Ihre Datenauskunft nach Art. 15 DSGVO", NachrichtController.anrede(b) + ",\n\nwie beantragt erhalten Sie eine Kopie Ihrer bei uns "
                        + "gespeicherten Daten: als PDF zum Lesen und als JSON-Datei, die Sie in andere Programme übernehmen können. Bitte bewahren Sie die Dateien "
                        + "sicher auf – sie enthalten Gesundheits- und Sozialdaten.\n\nMit freundlichen Grüßen\nIhre VitaPlus – Datenschutz",
                Postfach.Optionen.von("SICHERHEIT", "VitaPlus Datenschutz").zumVorgang(vorgang.path("id").asString()).alsWichtig().mitAnhaengen(anhaenge));
        return anhaenge;
    }
}
