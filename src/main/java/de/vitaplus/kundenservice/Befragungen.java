package de.vitaplus.kundenservice;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.Postfach;
import de.vitaplus.kundenservice.Versichertenuebersicht.Person;
import de.vitaplus.kundenservice.internal.KundenRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Zufriedenheitsbefragung nach dem Abschluss einer Beschwerde (Pflichtenheft 8.1). Einladung ins Postfach der Online-Geschäftsstelle
 * (ohne Online-Konto keine Befragung), Antwort freiwillig mit 1–5 Sternen und einem Satz, 30 Tage lang. Gespeichert werden nur
 * Kategorie, Eingangskanal und Ergebnis der Beschwerde – kein Vorgang, keine Bearbeitung; der Bezug zur Person (nur für die
 * Berechtigung) entfällt mit der Antwort oder dem Fristablauf. Löschung nach zwölf Monaten. Ausgewertet wird nur zusammengefasst
 * ab {@link Beschwerderegeln#MIN_ANTWORTEN} Antworten.
 */
@Service
public class Befragungen {

    private final KundenRepository repo;
    private final Versichertenuebersicht uebersicht;
    private final Postfach postfach;
    private final JsonMapper json;
    private final Zeit zeit;

    public Befragungen(KundenRepository repo, Versichertenuebersicht uebersicht, Postfach postfach, JsonMapper json, Zeit zeit) {
        this.repo = repo;
        this.uebersicht = uebersicht;
        this.postfach = postfach;
        this.json = json;
        this.zeit = zeit;
    }

    private static String t(JsonNode n, String feld) {
        JsonNode x = n.path(feld);
        return x.isString() ? x.asString().strip() : "";
    }

    /** Fristen durchsetzen: Löschung nach zwölf Monaten, Personenbezug nach Fristablauf entfernen. */
    @Transactional
    public void aufraeumen() {
        LocalDate heute = zeit.heute();
        repo.abgelaufeneBefragungenLoeschen(heute);
        repo.befragungenAnonymisieren(heute);
    }

    /**
     * Lädt nach dem Abschluss einer Beschwerde zur Befragung ein (einmal je Beschwerde, auch nach Wiedereröffnung nicht erneut) und
     * vermerkt das an der Beschwerde. Liefert den Text für die Historie.
     */
    String einladen(ObjectNode v) {
        ObjectNode bs = v.withObject("beschwerde");
        if (bs.has("befragung")) return null;
        LocalDate heute = zeit.heute();
        Benutzer konto = null;
        try {
            Person p = uebersicht.person(t(v, "kundenId"));
            konto = p.konto();
        } catch (ApiFehler e) {
            // Person nicht mehr vorhanden
        }
        if (konto == null) {
            bs.putObject("befragung").put("eingeladen", false).put("grund", "Ohne Online-Konto keine Befragung");
            return "Keine Zufriedenheitsbefragung (ohne Online-Konto)";
        }
        String id = "BF-" + Ids.zufall(12);
        ObjectNode f = json.createObjectNode();
        f.put("id", id).put("benutzerId", konto.id).put("kategorie", t(bs, "kategorie")).put("kanal", t(bs, "kanal"))
                .put("ergebnis", t(bs.path("loesung"), "ergebnis")).put("eingeladen", heute.toString())
                .put("antwortBis", heute.plusDays(Beschwerderegeln.BEFRAGUNG_ANTWORT_TAGE).toString()).put("beantwortet", false)
                .put("loeschenAm", Datum.plusMonate(heute, Beschwerderegeln.BEFRAGUNG_AUFBEWAHRUNG_MONATE).toString());
        repo.befragungSpeichern(f);
        String text = Postfach.anrede(konto) + ",\n\nIhre Beschwerde (" + t(v, "nummer") + ") haben wir abgeschlossen. Wie zufrieden sind Sie mit der "
                + "Bearbeitung? Die Befragung ist freiwillig und dauert eine Minute. Ihre Antwort speichern wir ohne Bezug zu Ihrer Person und "
                + "zu Ihrer Beschwerde und werten sie nur zusammen mit anderen Antworten aus. Sie können bis zum "
                + Datum.format(t(f, "antwortBis")) + " antworten.\n\nIhre VitaPlus";
        postfach.nachricht(konto, "Ihre Meinung zur Bearbeitung Ihrer Beschwerde", text, Postfach.Optionen.von("KONTAKT", "Beschwerdemanagement VitaPlus"),
                new Postfach.Verweis("/befragung/" + id, "Zur Befragung"));
        bs.putObject("befragung").put("eingeladen", true).put("am", heute.toString());
        return "Zur Zufriedenheitsbefragung eingeladen (Postfach)";
    }

    private ObjectNode eigene(String id, Benutzer b) {
        aufraeumen();
        ObjectNode f = repo.befragung(id).orElseThrow(() -> new ApiFehler(404, "Diese Befragung gibt es nicht (mehr).", null, "NICHT_GEFUNDEN"));
        if (f.path("beantwortet").asBoolean(false)) {
            throw new ApiFehler(409, "Diese Befragung ist bereits beantwortet. Vielen Dank!", null, "SCHON_BEANTWORTET");
        }
        if (!b.id.equals(t(f, "benutzerId"))) {
            if (t(f, "benutzerId").isEmpty()) throw new ApiFehler(409, "Die Frist für diese Befragung ist abgelaufen.", null, "ABGELAUFEN");
            throw new ApiFehler(404, "Diese Befragung gibt es nicht (mehr).", null, "NICHT_GEFUNDEN");
        }
        return f;
    }

    /** Befragung für die eingeladene Person (Online-Geschäftsstelle). */
    @Transactional
    public ObjectNode ansehen(String id, Benutzer b) {
        ObjectNode f = eigene(id, b);
        ObjectNode o = json.createObjectNode();
        o.put("id", id).put("antwortBis", t(f, "antwortBis")).put("maxText", Beschwerderegeln.MAX_BEFRAGUNGSTEXT);
        o.set("sterne", json.valueToTree(Beschwerderegeln.STERNE));
        return o;
    }

    @Transactional
    public ObjectNode antworten(String id, JsonNode d, Benutzer b) {
        ObjectNode f = eigene(id, b);
        JsonNode s = d.path("sterne");
        if (!s.isIntegralNumber() || s.asInt() < 1 || s.asInt() > 5) throw new ApiFehler(400, "Bitte wählen Sie 1 bis 5 Sterne.", "sterne");
        String text = t(d, "text");
        if (text.length() > Beschwerderegeln.MAX_BEFRAGUNGSTEXT) {
            throw new ApiFehler(400, "Der Text darf höchstens " + Beschwerderegeln.MAX_BEFRAGUNGSTEXT + " Zeichen lang sein.", "text");
        }
        f.remove("benutzerId");
        f.put("beantwortet", true);
        f.putObject("antwort").put("sterne", s.asInt()).put("text", text).put("am", zeit.heute().toString());
        repo.befragungSpeichern(f);
        return json.createObjectNode().put("beantwortet", true);
    }

    /** Zusammengefasste Auswertung der im Zeitraum versandten Befragungen; Einzelwerte erst ab der Mindestzahl Antworten. */
    ObjectNode auswertung(LocalDate von, LocalDate bis) {
        aufraeumen();
        List<ObjectNode> l = new ArrayList<>();
        for (ObjectNode f : repo.befragungen()) {
            LocalDate e = LocalDate.parse(t(f, "eingeladen"));
            if (!e.isBefore(von) && !e.isAfter(bis)) l.add(f);
        }
        List<ObjectNode> antw = l.stream().filter(f -> f.path("beantwortet").asBoolean(false)).toList();
        ObjectNode o = json.createObjectNode();
        o.put("eingeladen", l.size()).put("beantwortet", antw.size()).put("mindestAntworten", Beschwerderegeln.MIN_ANTWORTEN);
        o.put("ruecklaufquote", l.isEmpty() ? null : Math.round(1000.0 * antw.size() / l.size()) / 10.0);
        boolean genug = antw.size() >= Beschwerderegeln.MIN_ANTWORTEN;
        o.put("ausreichend", genug);
        if (!genug) return o;
        int[] vert = new int[5];
        double summe = 0;
        for (ObjectNode f : antw) {
            int s = f.path("antwort").path("sterne").asInt();
            vert[s - 1]++;
            summe += s;
        }
        o.put("durchschnitt", Math.round(10.0 * summe / antw.size()) / 10.0);
        o.put("zufrieden", Math.round(1000.0 * (vert[3] + vert[4]) / antw.size()) / 10.0);
        ArrayNode v = o.putArray("verteilung");
        for (int i = 0; i < 5; i++) v.addObject().put("sterne", i + 1).put("text", Beschwerderegeln.STERNE.get(i)).put("anzahl", vert[i]);
        // Freitexte ohne Datum und ohne Bezug, nach Sternen geordnet
        ArrayNode texte = o.putArray("texte");
        antw.stream().filter(f -> !t(f.path("antwort"), "text").isEmpty())
                .sorted(Comparator.comparing((ObjectNode f) -> f.path("antwort").path("sterne").asInt()).thenComparing(f -> t(f.path("antwort"), "text")))
                .limit(20).forEach(f -> texte.addObject().put("sterne", f.path("antwort").path("sterne").asInt()).put("text", t(f.path("antwort"), "text")));
        return o;
    }
}
