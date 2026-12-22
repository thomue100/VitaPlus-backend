package de.vitaplus.kundenservice;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import de.vitaplus.assistenz.Kernsaetze;
import de.vitaplus.assistenz.KiProtokoll;
import de.vitaplus.assistenz.KiVerzeichnis;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kundenservice.internal.KundenRepository;
import de.vitaplus.vertrieb.Partnerverwaltung;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * KI-Zusammenfassung der Kontakthistorie einer Person (Modul 8) für die Kundensicht und das Kontaktcenter: Kontakte der letzten
 * {@value #TAGE} Tage, offene Vorgänge und Beschwerden, wiederkehrende Anliegen und die Kernsätze der letzten Nachrichten. Extraktiv:
 * jede Aussage stammt aus dem Verlauf und verweist auf ihre Quelle. Sie zeigt nur, was die Rolle ohnehin sehen darf; Inhalte mit
 * Leistungsbezug erscheinen für Rollen ohne Leistungsbezug nur als „Anliegen mit Leistungsbezug“ mit Datum. Das KI-Protokoll hält
 * fest, dass zusammengefasst wurde und wie die Person die Zusammenfassung bewertet – ohne Inhalte.
 */
@Service
public class Verlaufszusammenfassung {

    public static final int TAGE = 90;
    private static final int TAGE_ANLIEGEN = 365;
    private static final int MAX_KERNSAETZE = 3;
    private static final int MAX_VORGAENGE = 3;
    private static final int MAX_SATZ = 220;
    private static final String MODELL = "Extraktive Zusammenfassung Version 1";

    private static final Map<String, String> WEITERE_KANAELE = Map.of("APP", "App-Postfach", "ONLINE", "Online-Geschäftsstelle", "FILIALE", "Geschäftsstelle",
            "SMS", "SMS", "POSTFACH", "Postfach", "VERTRIEB", "Vertrieb", "KONTAKT", "Kontakt");

    private final Versichertenuebersicht uebersicht;
    private final Vorgangsmanagement vorgaenge;
    private final KundenRepository repo;
    private final KiProtokoll ki;
    private final Partnerverwaltung revision;
    private final JsonMapper json;
    private final Zeit zeit;

    public Verlaufszusammenfassung(Versichertenuebersicht uebersicht, Vorgangsmanagement vorgaenge, KundenRepository repo, KiProtokoll ki,
                                   Partnerverwaltung revision, JsonMapper json, Zeit zeit) {
        this.uebersicht = uebersicht;
        this.vorgaenge = vorgaenge;
        this.repo = repo;
        this.ki = ki;
        this.revision = revision;
        this.json = json;
        this.zeit = zeit;
    }

    private static String t(JsonNode n, String feld) {
        JsonNode x = n.path(feld);
        return x.isString() ? x.asString().strip() : "";
    }

    private static String kanal(String code) {
        return Kontaktregeln.KANAELE.getOrDefault(code, WEITERE_KANAELE.getOrDefault(code, code));
    }

    private static String datum(String iso) {
        return iso.length() >= 10 ? Datum.format(iso.substring(0, 10)) : iso;
    }

    private static String anliegen(String code) {
        return Kontaktregeln.ANLIEGEN.getOrDefault(code, code);
    }

    private void aussage(ArrayNode l, String art, String text, String quelleArt, String quelleId, String quelleText) {
        ObjectNode a = l.addObject().put("art", art).put("text", text);
        if (quelleArt != null) a.putObject("quelle").put("art", quelleArt).put("id", quelleId).put("text", quelleText);
    }

    /**
     * Zusammenfassung erstellen. {@code kontaktId} (optional) ist der gerade geöffnete Kontakt: Er zählt nicht zu den „bisherigen“
     * Kontakten (Kurzfassung im Kontaktcenter).
     */
    @Transactional
    public ObjectNode erstellen(String kundenId, JsonNode d, Benutzer b) {
        String ohne = d == null ? "" : t(d, "kontaktId");
        ObjectNode u = vorgaenge.inUebersicht(uebersicht.verlaufsdaten(kundenId, b), b);
        boolean leistung = u.path("rechte").path("leistungsbezug").asBoolean(false);
        LocalDate heute = zeit.heute();
        String seit = heute.minusDays(TAGE).toString(), seitAnliegen = heute.minusDays(TAGE_ANLIEGEN).toString();
        ArrayNode aussagen = json.createArrayNode();
        List<String> quellen = new ArrayList<>();
        boolean ausgeblendet = false;

        // Kontakte der letzten Tage
        List<JsonNode> kontakte = new ArrayList<>();
        for (JsonNode e : u.path("kontaktverlauf")) {
            if (t(e, "zeitpunkt").compareTo(seit) < 0 || (!ohne.isEmpty() && ohne.equals(t(e, "kontaktId")))) continue;
            if ("INTERN".equals(t(e, "richtung"))) continue;
            kontakte.add(e);
        }
        if (kontakte.isEmpty()) {
            aussage(aussagen, "KONTAKTE", "Keine " + (ohne.isEmpty() ? "" : "weiteren ") + "Kontakte in den letzten " + TAGE + " Tagen.", null, null, null);
        } else {
            Map<String, Integer> jeKanal = new LinkedHashMap<>();
            for (JsonNode e : kontakte) jeKanal.merge(kanal(t(e, "kanal")), 1, Integer::sum);
            List<String> teile = new ArrayList<>();
            jeKanal.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).forEach(x -> teile.add(x.getKey() + " " + x.getValue()));
            JsonNode letzter = kontakte.get(0);
            aussage(aussagen, "KONTAKTE", kontakte.size() + (kontakte.size() == 1 ? " Kontakt" : " Kontakte") + " in den letzten " + TAGE + " Tagen ("
                            + String.join(", ", teile) + "); zuletzt am " + datum(t(letzter, "zeitpunkt")) + " über " + kanal(t(letzter, "kanal")) + ": „" + t(letzter, "betreff") + "“.",
                    t(letzter, "kontaktId").isEmpty() ? "VERLAUF" : "KONTAKT", t(letzter, "kontaktId"), t(letzter, "betreff"));
            if (letzter.path("geschuetzt").asBoolean(false)) ausgeblendet = true;
        }

        // Offene Vorgänge im Kundenservice und im Fachsystem
        int n = 0;
        for (JsonNode v : u.path("servicevorgaenge").path("offen")) {
            if (Beschwerderegeln.ART.equals(t(v, "art"))) continue;
            if (n >= MAX_VORGAENGE) break;
            n++;
            String frist = t(v, "frist").isEmpty() ? "" : ", Frist " + datum(t(v, "frist")) + (v.path("ueberfaellig").asBoolean(false) ? " (überfällig)" : "");
            aussage(aussagen, "VORGANG", "Offener Vorgang " + t(v, "nummer") + ": " + t(v, "artText") + (t(v, "titel").isEmpty() ? "" : " – " + t(v, "titel"))
                    + " (" + t(v, "schrittText") + frist + ").", "VORGANG", t(v, "nummer"), t(v, "nummer"));
            quellen.add(t(v, "nummer"));
        }
        int verborgen = u.path("servicevorgaenge").path("mitLeistungsbezugAusgeblendet").asInt(0);
        if (verborgen > 0) {
            ausgeblendet = true;
            aussage(aussagen, "VORGANG", verborgen + (verborgen == 1 ? " Vorgang" : " Vorgänge") + " mit Leistungsbezug – nur für die Kundenberatung sichtbar.", null, null, null);
        }
        int f = 0;
        for (JsonNode v : u.path("vorgaenge").path("offen")) {
            if (f++ >= MAX_VORGAENGE) break;
            aussage(aussagen, "FACHVORGANG", "Offen im Fachsystem: " + t(v, "typText") + (t(v, "titel").isEmpty() ? "" : " – " + t(v, "titel")) + " (" + t(v, "nummer")
                    + ", " + t(v, "statusText") + ").", "FACHVORGANG", t(v, "nummer"), t(v, "nummer"));
            if (v.path("geschuetzt").asBoolean(false)) ausgeblendet = true;
        }

        // Offene Beschwerden
        for (JsonNode v : u.path("beschwerden")) {
            if (!v.path("offen").asBoolean(false)) continue;
            aussage(aussagen, "BESCHWERDE", "Offene Beschwerde " + t(v, "nummer") + ": " + (t(v, "titel").isEmpty() ? t(v, "typText") : t(v, "titel")) + " (seit "
                    + datum(t(v, "erstelltAm")) + (t(v, "frist").isEmpty() ? "" : ", Frist " + datum(t(v, "frist"))) + ").", v.path("crm").asBoolean(false) ? "VORGANG" : "FACHVORGANG",
                    t(v, "nummer"), t(v, "nummer"));
            quellen.add(t(v, "nummer"));
        }

        // Wiederkehrende Anliegen (eingehende Kontakte im Kontaktcenter, letzte 12 Monate)
        List<ObjectNode> eingaenge = new ArrayList<>();
        for (ObjectNode c : repo.kontakteVon(kundenId)) {
            if (!"EIN".equals(t(c, "richtung")) || c.path("versand").asBoolean(false) || Kontaktregeln.WARTEND.equals(t(c, "status"))) continue;
            if (t(c, "eingang").compareTo(seitAnliegen) < 0 || ohne.equals(t(c, "id"))) continue;
            eingaenge.add(c);
        }
        eingaenge.sort(Comparator.comparing((ObjectNode c) -> t(c, "eingang")).reversed());
        Map<String, List<ObjectNode>> jeAnliegen = new LinkedHashMap<>();
        for (ObjectNode c : eingaenge) if (!t(c, "anliegen").isEmpty()) jeAnliegen.computeIfAbsent(t(c, "anliegen"), k -> new ArrayList<>()).add(c);
        for (Map.Entry<String, List<ObjectNode>> e : jeAnliegen.entrySet()) {
            if (e.getValue().size() < 2) continue;
            ObjectNode zuletzt = e.getValue().get(0);
            String name = Kontaktregeln.leistungsbezogenesAnliegen(e.getKey()) && !leistung ? Kontaktregeln.GESCHUETZT + " (" + anliegen(e.getKey()) + ")" : anliegen(e.getKey());
            aussage(aussagen, "ANLIEGEN", "Wiederkehrendes Anliegen: " + name + " – " + e.getValue().size() + " Kontakte in den letzten 12 Monaten, zuletzt am "
                    + datum(t(zuletzt, "eingang")) + ".", "KONTAKT", t(zuletzt, "id"), t(zuletzt, "id"));
        }

        // Kernsätze der letzten Nachrichten
        int k = 0;
        for (ObjectNode c : eingaenge) {
            if (k >= MAX_KERNSAETZE || t(c, "eingang").compareTo(seit) < 0) break;
            String quelle = datum(t(c, "eingang")) + ", " + kanal(t(c, "kanal"));
            if (Kontaktregeln.leistungsbezogen(c) && !leistung) {
                ausgeblendet = true;
                aussage(aussagen, "KERNSATZ", Kontaktregeln.GESCHUETZT + " (" + anliegen(t(c, "anliegen")) + ") am " + datum(t(c, "eingang"))
                        + " – Inhalt nur für die Kundenberatung.", "KONTAKT", t(c, "id"), quelle);
                k++;
                continue;
            }
            String satz = Kernsaetze.kernsatz(t(c, "inhalt"), MAX_SATZ);
            if (satz.isEmpty()) continue;
            aussage(aussagen, "KERNSATZ", quelle + ": „" + satz + "“", "KONTAKT", t(c, "id"), quelle);
            quellen.add(t(c, "id"));
            k++;
        }

        List<String> begruendung = new ArrayList<>();
        begruendung.add("Ausgewertet: " + kontakte.size() + " Kontakte der letzten " + TAGE + " Tage, offene Vorgänge und Beschwerden, Anliegen der letzten 12 Monate.");
        begruendung.add("Kernsatz je Nachricht: der Satz mit den meisten Inhaltswörtern und die wichtigste Frage oder Bitte – unverändert übernommen.");
        if (!leistung) begruendung.add("Inhalte mit Leistungsbezug sind für Ihre Rolle ausgeblendet.");
        ObjectNode vorschlag = json.createObjectNode().put("aussagen", aussagen.size()).put("kontakte", kontakte.size());
        vorschlag.set("quellen", json.valueToTree(quellen));
        if (!ohne.isEmpty()) vorschlag.put("kontaktId", ohne);
        ObjectNode p = ki.erfassen(KiVerzeichnis.VERLAUFSZUSAMMENFASSUNG, "PERSON", kundenId, vorschlag, begruendung, MODELL);
        revision.revisionEintragen("KUNDE", kundenId, "KI_ZUSAMMENFASSUNG", b, "KI-Zusammenfassung des Verlaufs erstellt", null);

        ObjectNode o = json.createObjectNode();
        o.put("kiId", t(p, "id")).put("erstellt", t(p, "erstellt")).put("modell", MODELL).put("tage", TAGE).put("leistungsbezugAusgeblendet", ausgeblendet && !leistung);
        o.set("aussagen", aussagen);
        o.set("begruendung", json.valueToTree(begruendung));
        return o;
    }

    /** Bewertung der Zusammenfassung: zutreffend (übernommen), in eine Notiz übernommen und geändert, oder nicht zutreffend. */
    @Transactional
    public ObjectNode entscheiden(String kundenId, String kiId, JsonNode d, Benutzer b) {
        ObjectNode v = ki.lesen(kiId).filter(x -> KiVerzeichnis.VERLAUFSZUSAMMENFASSUNG.equals(t(x, "komponente")) && kundenId.equals(t(x, "objektId")))
                .orElseThrow(() -> new ApiFehler(404, "Diese Zusammenfassung gibt es nicht (mehr).", null, "NICHT_GEFUNDEN"));
        String e = d == null ? "" : t(d, "entscheidung");
        return ki.entscheiden(t(v, "id"), e, null, d == null ? null : t(d, "grund"), b);
    }
}
