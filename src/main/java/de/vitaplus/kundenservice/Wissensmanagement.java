package de.vitaplus.kundenservice;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import de.vitaplus.assistenz.Fundstellensuche;
import de.vitaplus.assistenz.KiProtokoll;
import de.vitaplus.assistenz.KiVerzeichnis;
import de.vitaplus.assistenz.Textaufbereitung;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Kalender;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kundenservice.internal.KundenRepository;
import de.vitaplus.vertrieb.Partnerverwaltung;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Wissensmanagement (VitaSale Modul 7, Pflichtenheft Abschnitt 9): zentrale Wissensplattform für Mitarbeitende mit
 * Leistungsinformationen, Prozessbeschreibungen, Gesprächsleitfäden, Arbeitsanweisungen, häufigen Fragen, rechtlichen
 * Grundlagen und dem Zuständigkeitsverzeichnis.
 *
 * Ein Artikel (WA-Nummer) hat Fassungen: ENTWURF → ZUR_FREIGABE → FREIGEGEBEN (eine zweite Person gibt frei) bzw. zurück in
 * den Entwurf; eine neue Fassung ersetzt die vorige ab ihrem Gültigkeitsbeginn. Je Artikel gibt es höchstens eine offene Fassung.
 * Lesende sehen die heute gültige Fassung, sofern sie für ihre Rolle bestimmt ist; regionale Besonderheiten stehen als Hinweise je
 * Bundesland in der Fassung oder beschränken den ganzen Artikel auf Bundesländer. Veraltete Inhalte werden gekennzeichnet:
 * abgelaufene Gültigkeit, überfällige Überprüfung oder eine offene Meldung von Mitarbeitenden. Jeder Schritt steht im Verlauf
 * des Artikels und im Revisionsprotokoll (Objekt WISSENSARTIKEL).
 */
@Service
public class Wissensmanagement {

    private static final String OBJEKT = "WISSENSARTIKEL";
    public static final Map<String, String> ANSICHTEN = Map.of("GUELTIG", "Gültige Artikel", "ALLE", "Alle Artikel (auch nicht mehr gültige)",
            "ENTWUERFE", "Entwürfe", "FREIGABE", "Zur Freigabe", "PRUEFUNG", "Überprüfung fällig", "MELDUNGEN", "Gemeldete Artikel", "ZURUECKGEZOGEN", "Zurückgezogen");
    private static final Set<String> REDAKTIONSANSICHTEN = Set.of("ENTWUERFE", "FREIGABE", "PRUEFUNG", "MELDUNGEN", "ZURUECKGEZOGEN");

    private final KundenRepository repo;
    private final Partnerverwaltung revision;
    private final JsonMapper json;
    private final Zeit zeit;
    private final KiProtokoll ki;

    public Wissensmanagement(KundenRepository repo, Partnerverwaltung revision, KiProtokoll ki, JsonMapper json, Zeit zeit) {
        this.ki = ki;
        this.repo = repo;
        this.revision = revision;
        this.json = json;
        this.zeit = zeit;
    }

    // ------------------------------------------------------------------ Hilfen

    private static String t(JsonNode n, String feld) {
        JsonNode x = n.path(feld);
        return x.isString() ? x.asString().strip() : "";
    }

    private static String pflicht(JsonNode d, String feld, int max, String bezeichnung, String fehlt) {
        String s = d == null ? "" : t(d, feld);
        if (s.isEmpty()) throw new ApiFehler(400, fehlt, feld);
        if (s.length() > max) throw new ApiFehler(400, bezeichnung + " darf höchstens " + max + " Zeichen lang sein.", feld);
        return s;
    }

    private LocalDate heute() {
        return zeit.heute();
    }

    private void verlauf(ObjectNode a, String text, Benutzer b) {
        a.withArray("verlauf").addObject().put("zeitpunkt", zeit.jetztIso()).put("text", text).put("von", b == null ? "System" : b.vollerName());
    }

    private void protokoll(String id, String aktion, Benutzer b, String text) {
        revision.revisionEintragen(OBJEKT, id, aktion, b, text, null);
    }

    private static List<ObjectNode> fassungen(JsonNode a) {
        List<ObjectNode> l = new ArrayList<>();
        for (JsonNode f : a.path("versionen")) l.add((ObjectNode) f);
        return l;
    }

    private static ObjectNode fassung(JsonNode a, int nr) {
        for (ObjectNode f : fassungen(a)) if (f.path("nr").asInt() == nr) return f;
        return null;
    }

    private static boolean freigegeben(JsonNode f) {
        return "FREIGEGEBEN".equals(t(f, "status"));
    }

    /** Die heute gültige freigegebene Fassung (bei Überschneidung die jüngste). */
    private ObjectNode aktuelle(JsonNode a) {
        ObjectNode r = null;
        for (ObjectNode f : fassungen(a)) if (freigegeben(f) && Wissensregeln.gilt(f, heute()) && (r == null || f.path("nr").asInt() > r.path("nr").asInt())) r = f;
        return r;
    }

    /** Die nächste freigegebene Fassung, die erst künftig gilt. */
    private ObjectNode geplante(JsonNode a) {
        ObjectNode r = null;
        for (ObjectNode f : fassungen(a)) {
            if (!freigegeben(f) || !LocalDate.parse(t(f, "gueltigAb")).isAfter(heute())) continue;
            if (r == null || t(f, "gueltigAb").compareTo(t(r, "gueltigAb")) < 0) r = f;
        }
        return r;
    }

    /** Die zuletzt gültige Fassung, deren Gültigkeit abgelaufen ist. */
    private ObjectNode abgelaufene(JsonNode a) {
        ObjectNode r = null;
        for (ObjectNode f : fassungen(a)) {
            if (!freigegeben(f) || t(f, "gueltigBis").isEmpty() || !LocalDate.parse(t(f, "gueltigBis")).isBefore(heute())) continue;
            if (r == null || t(f, "gueltigBis").compareTo(t(r, "gueltigBis")) > 0) r = f;
        }
        return r;
    }

    private static ObjectNode offene(JsonNode a) {
        for (ObjectNode f : fassungen(a)) if ("ENTWURF".equals(t(f, "status")) || "ZUR_FREIGABE".equals(t(f, "status"))) return f;
        return null;
    }

    /** Maßgebliche Fassung für die Anzeige: gültig, sonst geplant, sonst abgelaufen. */
    private ObjectNode massgeblich(JsonNode a) {
        ObjectNode f = aktuelle(a);
        if (f == null) f = geplante(a);
        if (f == null) f = abgelaufene(a);
        return f;
    }

    private String zustand(JsonNode a) {
        if (a.path("zurueckgezogen").isObject()) return "ZURUECKGEZOGEN";
        if (aktuelle(a) != null) return "GUELTIG";
        if (geplante(a) != null) return "GEPLANT";
        if (abgelaufene(a) != null) return "ABGELAUFEN";
        return "NICHT_FREIGEGEBEN";
    }

    private boolean pruefungUeberfaellig(JsonNode a, JsonNode f) {
        if (f == null || !"GUELTIG".equals(zustand(a))) return false;
        String letzte = t(a.path("letztePruefung"), "am");
        if (letzte.isEmpty()) return false;
        int monate = f.path("pruefintervallMonate").asInt(Wissensregeln.STANDARD_PRUEFINTERVALL);
        return Wissensregeln.naechstePruefung(LocalDate.parse(letzte.substring(0, 10)), monate).isBefore(heute());
    }

    private static long offeneMeldungen(JsonNode a) {
        long n = 0;
        for (JsonNode m : a.path("meldungen")) if (m.path("offen").asBoolean(false)) n++;
        return n;
    }

    /** Darf die Person den Artikel lesen? Redaktion alles, sonst freigegeben, nicht zurückgezogen und für die Rolle bestimmt. */
    private boolean sichtbar(JsonNode a, Benutzer b) {
        if (Wissensregeln.redigiert(b)) return true;
        if (!Wissensregeln.liest(b) || a.path("zurueckgezogen").isObject()) return false;
        ObjectNode f = massgeblich(a);
        return f != null && Wissensregeln.fuerRolle(f, b.rolle);
    }

    private ObjectNode artikelOderFehler(String id, Benutzer b) {
        ObjectNode a = repo.wissensartikel(id).orElseThrow(() -> new ApiFehler(404, "Diesen Artikel gibt es nicht.", null, "NICHT_GEFUNDEN"));
        if (!sichtbar(a, b)) {
            if (!a.path("zurueckgezogen").isObject() && massgeblich(a) != null) {
                throw new ApiFehler(403, "Dieser Artikel ist für Ihre Rolle nicht bestimmt.", null, "NICHT_FUER_ROLLE");
            }
            throw new ApiFehler(404, "Diesen Artikel gibt es nicht.", null, "NICHT_GEFUNDEN");
        }
        return a;
    }

    private static void nurRedaktion(Benutzer b) {
        if (!Wissensregeln.redigiert(b)) throw new ApiFehler(403, "Wissensartikel pflegt die Wissensredaktion.", null, "NUR_REDAKTION");
    }

    private Map<String, String> vorgangsarten() {
        Map<String, String> m = new LinkedHashMap<>();
        for (ObjectNode a : repo.konfiguration("vorgangsart")) m.put(t(a, "code"), t(a, "name"));
        return m;
    }

    // ------------------------------------------------------------------ Kataloge

    public ObjectNode kataloge(Benutzer b) {
        ObjectNode o = json.createObjectNode();
        o.set("arten", json.valueToTree(Wissensregeln.ARTEN));
        o.set("rollen", json.valueToTree(Wissensregeln.LESERROLLEN));
        o.set("regionen", json.valueToTree(Wissensregeln.REGIONEN));
        o.set("status", json.valueToTree(Wissensregeln.STATUS));
        o.set("anliegen", json.valueToTree(Kontaktregeln.ANLIEGEN));
        o.set("vorgangsarten", json.valueToTree(vorgangsarten()));
        o.set("bausteinSprachen", json.valueToTree(Wissensregeln.BAUSTEINSPRACHEN));
        o.put("eigeneRegion", Kalender.bundesland(b));
        o.putObject("rechte").put("redaktion", Wissensregeln.redigiert(b));
        o.putObject("grenzen").put("titel", Wissensregeln.MAX_TITEL).put("zusammenfassung", Wissensregeln.MAX_ZUSAMMENFASSUNG)
                .put("abschnitte", Wissensregeln.MAX_ABSCHNITTE).put("ueberschrift", Wissensregeln.MAX_UEBERSCHRIFT).put("abschnitt", Wissensregeln.MAX_ABSCHNITT)
                .put("schlagwoerter", Wissensregeln.MAX_SCHLAGWOERTER).put("fundstelle", Wissensregeln.MAX_FUNDSTELLE).put("hinweis", Wissensregeln.MAX_HINWEIS)
                .put("begruendung", Wissensregeln.MAX_BEGRUENDUNG).put("antwortbaustein", Wissensregeln.MAX_ANTWORTBAUSTEIN).put("pruefvermerk", Wissensregeln.MAX_PRUEFVERMERK).put("frage", Wissensregeln.MAX_FRAGE).put("pruefintervallMin", Wissensregeln.MIN_PRUEFINTERVALL)
                .put("pruefintervallMax", Wissensregeln.MAX_PRUEFINTERVALL).put("pruefintervall", Wissensregeln.STANDARD_PRUEFINTERVALL);
        return o;
    }

    // ------------------------------------------------------------------ Lesen

    /** Kurzansicht für Listen; {@code f} ist die angezeigte Fassung (maßgeblich bzw. für die Redaktion ggf. der Entwurf). */
    private ObjectNode kurz(ObjectNode a, Benutzer b) {
        ObjectNode o = json.createObjectNode();
        String zustand = zustand(a);
        ObjectNode m = massgeblich(a), off = offene(a);
        ObjectNode f = m != null ? m : off;
        o.put("id", t(a, "id")).put("art", t(a, "art")).put("artText", Wissensregeln.ARTEN.getOrDefault(t(a, "art"), t(a, "art"))).put("zustand", zustand);
        if (f != null) {
            o.put("titel", t(f, "titel")).put("zusammenfassung", t(f, "zusammenfassung")).put("version", f.path("nr").asInt());
            o.set("regionen", f.path("regionen").isArray() ? f.get("regionen") : json.createArrayNode());
            o.set("rollen", f.path("rollen").isArray() ? f.get("rollen") : json.createArrayNode());
            o.put("gueltigAb", t(f, "gueltigAb")).put("gueltigBis", t(f, "gueltigBis"));
            if (f.path("freigegeben").isObject()) o.put("stand", t(f.path("freigegeben"), "am"));
        }
        ObjectNode g = geplante(a);
        if (g != null && "GUELTIG".equals(zustand)) o.put("neueFassungAb", t(g, "gueltigAb"));
        boolean pruefung = pruefungUeberfaellig(a, m);
        long meldungen = offeneMeldungen(a);
        o.put("pruefungUeberfaellig", pruefung).put("offeneMeldungen", meldungen);
        o.put("veraltet", "ABGELAUFEN".equals(zustand) || pruefung || meldungen > 0);
        if (a.path("letztePruefung").isObject() && m != null) {
            String letzte = t(a.path("letztePruefung"), "am");
            if (!letzte.isEmpty()) {
                o.put("naechstePruefung", Wissensregeln.naechstePruefung(LocalDate.parse(letzte.substring(0, 10)),
                        m.path("pruefintervallMonate").asInt(Wissensregeln.STANDARD_PRUEFINTERVALL)).toString());
            }
        }
        if (Wissensregeln.redigiert(b) && off != null) o.putObject("offeneFassung").put("nr", off.path("nr").asInt()).put("status", t(off, "status"))
                .put("statusText", Wissensregeln.STATUS.get(t(off, "status"))).put("autor", t(off, "autor")).put("titel", t(off, "titel"));
        return o;
    }

    /**
     * Suche und Ansichten. Lesende: GUELTIG (Standard) oder ALLE (auch geplante und nicht mehr gültige). Die Redaktion hat
     * zusätzlich Arbeitslisten: Entwürfe, zur Freigabe, Überprüfung fällig, gemeldete und zurückgezogene Artikel.
     */
    public ObjectNode suche(Benutzer b, String q, String art, String region, String ansicht) {
        String a = ansicht == null || ansicht.isEmpty() ? "GUELTIG" : ansicht;
        if (!ANSICHTEN.containsKey(a)) throw new ApiFehler(400, "Unbekannte Ansicht.", "ansicht");
        boolean redaktion = Wissensregeln.redigiert(b);
        if (REDAKTIONSANSICHTEN.contains(a)) nurRedaktion(b);
        if (art != null && !art.isEmpty() && !Wissensregeln.ARTEN.containsKey(art)) throw new ApiFehler(400, "Unbekannte Artikelart.", "art");
        if (region != null && !region.isEmpty() && !Wissensregeln.REGIONEN.containsKey(region)) throw new ApiFehler(400, "Unbekanntes Bundesland.", "region");
        List<String> begriffe = Wissensregeln.begriffe(q);
        List<ObjectNode> treffer = new ArrayList<>();
        Map<String, Long> zaehler = new LinkedHashMap<>();
        for (String x : List.of("ENTWUERFE", "FREIGABE", "PRUEFUNG", "MELDUNGEN")) zaehler.put(x, 0L);
        if (redaktion) zaehler.put("LUECKEN", repo.offeneWissensluecken());
        for (ObjectNode x : repo.wissensartikel()) {
            if (!sichtbar(x, b)) continue;
            String zustand = zustand(x);
            ObjectNode m = massgeblich(x), off = offene(x);
            boolean zurueck = "ZURUECKGEZOGEN".equals(zustand);
            boolean pruefung = pruefungUeberfaellig(x, m);
            if (redaktion) {
                if (off != null && "ENTWURF".equals(t(off, "status"))) zaehler.merge("ENTWUERFE", 1L, Long::sum);
                if (off != null && "ZUR_FREIGABE".equals(t(off, "status"))) zaehler.merge("FREIGABE", 1L, Long::sum);
                if (pruefung && !zurueck) zaehler.merge("PRUEFUNG", 1L, Long::sum);
                if (offeneMeldungen(x) > 0 && !zurueck) zaehler.merge("MELDUNGEN", 1L, Long::sum);
            }
            boolean passt = switch (a) {
                case "GUELTIG" -> "GUELTIG".equals(zustand);
                case "ALLE" -> !zurueck && m != null;
                case "ENTWUERFE" -> off != null && "ENTWURF".equals(t(off, "status"));
                case "FREIGABE" -> off != null && "ZUR_FREIGABE".equals(t(off, "status"));
                case "PRUEFUNG" -> pruefung && !zurueck;
                case "MELDUNGEN" -> offeneMeldungen(x) > 0 && !zurueck;
                case "ZURUECKGEZOGEN" -> zurueck;
                default -> false;
            };
            if (!passt) continue;
            if (art != null && !art.isEmpty() && !art.equals(t(x, "art"))) continue;
            ObjectNode f = REDAKTIONSANSICHTEN.contains(a) && off != null && m == null ? off : (m != null ? m : off);
            if (f == null || !Wissensregeln.fuerRegion(f, region)) continue;
            // Lesende sehen nur Fassungen für ihre Rolle (die Redaktion alles)
            if (!redaktion && !Wissensregeln.fuerRolle(f, b.rolle)) continue;
            int g = Wissensregeln.gewicht(f, begriffe);
            if (g == 0) continue;
            ObjectNode k = kurz(x, b);
            k.put("gewicht", g);
            treffer.add(k);
        }
        treffer.sort(Comparator.comparing((ObjectNode k) -> -k.path("gewicht").asInt()).thenComparing(k -> t(k, "titel").toLowerCase()));
        ObjectNode o = json.createObjectNode();
        o.put("ansicht", a);
        o.set("artikel", json.valueToTree(treffer));
        if (redaktion) o.set("zaehler", json.valueToTree(zaehler));
        return o;
    }

    /** Gültige Artikel zu einer Vorgangsart oder einem Kontaktanliegen (Leitfäden und Informationen am Vorgang bzw. Kontakt). */
    public ArrayNode passend(Benutzer b, String vorgangsart, String anliegen) {
        ArrayNode l = json.createArrayNode();
        for (ObjectNode x : repo.wissensartikel()) {
            if (!sichtbar(x, b)) continue;
            ObjectNode f = aktuelle(x);
            if (f == null || x.path("zurueckgezogen").isObject() || !Wissensregeln.fuerRolle(f, b.rolle)) continue;
            boolean passt = false;
            for (JsonNode v : f.path("bezuege").path("vorgangsarten")) if (vorgangsart != null && vorgangsart.equals(v.asString(""))) passt = true;
            for (JsonNode v : f.path("bezuege").path("anliegen")) if (anliegen != null && anliegen.equals(v.asString(""))) passt = true;
            if (passt) l.add(kurz(x, b));
        }
        return l;
    }

    /**
     * Gesprächsleitfäden für ein Telefonat (Modul 4): freigegebene, gültige Leitfäden für die Rolle, die zum Anliegen passen
     * oder für alle Anliegen gelten (ohne Bezug); jeder Abschnitt ist ein Schritt.
     */
    public ArrayNode leitfaeden(Benutzer b, String anliegen) {
        ArrayNode l = json.createArrayNode();
        for (ObjectNode x : repo.wissensartikel()) {
            if (!"LEITFADEN".equals(t(x, "art")) || !sichtbar(x, b) || x.path("zurueckgezogen").isObject()) continue;
            ObjectNode f = aktuelle(x);
            if (f == null || !Wissensregeln.fuerRolle(f, b.rolle)) continue;
            JsonNode bezug = f.path("bezuege").path("anliegen");
            boolean allgemein = !bezug.isArray() || bezug.isEmpty(), passt = false;
            for (JsonNode v : bezug) if (anliegen != null && anliegen.equals(v.asString(""))) passt = true;
            if (!allgemein && !passt) continue;
            ObjectNode o = l.addObject().put("id", t(x, "id")).put("version", f.path("nr").asInt()).put("titel", t(f, "titel")).put("passend", passt);
            ArrayNode schritte = o.putArray("schritte");
            for (JsonNode ab : f.path("abschnitte")) schritte.addObject().put("ueberschrift", t(ab, "ueberschrift")).put("text", t(ab, "text"));
        }
        return l;
    }

    /** Fassung für die Ausgabe (ohne interne Personenkennungen). */
    private ObjectNode fassungAusgabe(ObjectNode f) {
        ObjectNode o = f.deepCopy();
        o.remove("bearbeiterIds");
        o.put("statusText", Wissensregeln.STATUS.getOrDefault(t(f, "status"), t(f, "status")));
        String baustein = t(f, "antwortbaustein");
        for (JsonNode x : o.path("antwortbausteinSprachen")) {
            ObjectNode y = (ObjectNode) x;
            y.put("spracheText", Wissensregeln.BAUSTEINSPRACHEN.getOrDefault(t(y, "sprache"), t(y, "sprache"))).put("aktuell", Wissensregeln.fassungAktuell(y, baustein));
            if (y.path("demo").asBoolean(false)) y.put("demoHinweis", Wissensregeln.DEMO_UEBERSETZUNG);
            y.remove("basis");
        }
        return o;
    }

    public ObjectNode detail(String id, Integer version, Benutzer b) {
        ObjectNode a = artikelOderFehler(id, b);
        boolean redaktion = Wissensregeln.redigiert(b);
        ObjectNode o = kurz(a, b);
        ObjectNode f;
        if (version != null) {
            f = fassung(a, version);
            if (f == null || (!redaktion && !(freigegeben(f) || "ERSETZT".equals(t(f, "status"))))) {
                throw new ApiFehler(404, "Diese Fassung gibt es nicht.", null, "NICHT_GEFUNDEN");
            }
        } else {
            f = massgeblich(a);
            if (f == null) f = offene(a);
        }
        if (f != null) {
            o.set("fassung", fassungAusgabe(f));
            boolean angezeigtGilt = freigegeben(f) && Wissensregeln.gilt(f, heute());
            o.put("angezeigtGilt", angezeigtGilt);
        }
        ArrayNode versionen = o.putArray("versionen");
        List<ObjectNode> alle = new ArrayList<>(fassungen(a));
        alle.sort(Comparator.comparing((ObjectNode x) -> -x.path("nr").asInt()));
        for (ObjectNode x : alle) {
            String st = t(x, "status");
            if (!redaktion && !("FREIGEGEBEN".equals(st) || "ERSETZT".equals(st))) continue;
            ObjectNode v = versionen.addObject().put("nr", x.path("nr").asInt()).put("status", st).put("statusText", Wissensregeln.STATUS.getOrDefault(st, st))
                    .put("titel", t(x, "titel")).put("gueltigAb", t(x, "gueltigAb")).put("gueltigBis", t(x, "gueltigBis")).put("aenderungsgrund", t(x, "aenderungsgrund"))
                    .put("autor", t(x, "autor")).put("gilt", freigegeben(x) && Wissensregeln.gilt(x, heute()));
            if (x.path("freigegeben").isObject()) v.set("freigegeben", x.get("freigegeben"));
        }
        if (a.path("letztePruefung").isObject()) o.set("letztePruefung", a.get("letztePruefung"));
        if (a.path("zurueckgezogen").isObject()) o.set("zurueckgezogen", a.get("zurueckgezogen"));
        ArrayNode meldungen = o.putArray("meldungen");
        boolean selbstGemeldet = false;
        for (JsonNode m : a.path("meldungen")) {
            boolean eigene = b.id.equals(t(m, "vonId"));
            if (eigene && m.path("offen").asBoolean(false)) selbstGemeldet = true;
            if (!redaktion && !eigene) continue;
            ObjectNode x = ((ObjectNode) m).deepCopy();
            x.remove("vonId");
            meldungen.add(x);
        }
        if (redaktion) o.set("verlauf", a.path("verlauf").isArray() ? a.get("verlauf") : json.createArrayNode());
        ObjectNode off = offene(a);
        boolean darf = redaktion && !a.path("zurueckgezogen").isObject();
        ObjectNode r = o.putObject("rechte");
        r.put("redaktion", redaktion);
        r.put("neueFassung", darf && off == null);
        r.put("bearbeiten", darf && off != null && "ENTWURF".equals(t(off, "status")));
        r.put("einreichen", darf && off != null && "ENTWURF".equals(t(off, "status")));
        r.put("freigeben", darf && off != null && "ZUR_FREIGABE".equals(t(off, "status")) && !bearbeitetVon(off, b));
        r.put("zurueckweisen", darf && off != null && "ZUR_FREIGABE".equals(t(off, "status")));
        r.put("verwerfen", darf && off != null && "ENTWURF".equals(t(off, "status")));
        r.put("pruefen", darf && aktuelle(a) != null);
        r.put("zurueckziehen", darf && massgeblich(a) != null);
        r.put("reaktivieren", redaktion && a.path("zurueckgezogen").isObject());
        r.put("melden", !a.path("zurueckgezogen").isObject() && massgeblich(a) != null && !selbstGemeldet);
        r.put("vierAugen", off != null && "ZUR_FREIGABE".equals(t(off, "status")) && bearbeitetVon(off, b));
        return o;
    }

    private static boolean bearbeitetVon(JsonNode f, Benutzer b) {
        for (JsonNode x : f.path("bearbeiterIds")) if (b.id.equals(x.asString(""))) return true;
        return false;
    }

    // ------------------------------------------------------------------ Redaktion

    private static ArrayNode strings(JsonNode quelle, ArrayNode ziel) {
        Set<String> schon = new HashSet<>();
        if (quelle != null && quelle.isArray()) {
            for (JsonNode x : quelle) {
                String s = x.isString() ? x.asString().strip() : "";
                if (!s.isEmpty() && schon.add(s)) ziel.add(s);
            }
        }
        return ziel;
    }

    /** Übernimmt die inhaltlichen Felder einer Fassung aus der Anfrage (alles andere bleibt). */
    private void inhaltSetzen(ObjectNode f, JsonNode d, String art, Benutzer b) {
        Wissensregeln.fassungPruefen(art, d, false);
        sprachfassungenSetzen(f, d, b);
        Map<String, String> va = vorgangsarten();
        for (JsonNode v : d.path("bezuege").path("vorgangsarten")) {
            if (!va.containsKey(v.asString(""))) throw new ApiFehler(400, "Unbekannte Vorgangsart.", "bezuege");
        }
        f.put("titel", t(d, "titel")).put("zusammenfassung", t(d, "zusammenfassung")).put("fundstelle", t(d, "fundstelle")).put("antwortbaustein", t(d, "antwortbaustein"))
                .put("gueltigAb", t(d, "gueltigAb")).put("gueltigBis", t(d, "gueltigBis")).put("aenderungsgrund", t(d, "aenderungsgrund"));
        f.put("pruefintervallMonate", d.path("pruefintervallMonate").isIntegralNumber() ? d.path("pruefintervallMonate").asInt() : Wissensregeln.STANDARD_PRUEFINTERVALL);
        ArrayNode abschnitte = f.putArray("abschnitte");
        for (JsonNode x : d.path("abschnitte")) abschnitte.addObject().put("ueberschrift", t(x, "ueberschrift")).put("text", t(x, "text"));
        strings(d.path("schlagwoerter"), f.putArray("schlagwoerter"));
        strings(d.path("rollen"), f.putArray("rollen"));
        strings(d.path("regionen"), f.putArray("regionen"));
        ArrayNode hinweise = f.putArray("regionaleHinweise");
        for (JsonNode x : d.path("regionaleHinweise")) hinweise.addObject().put("region", t(x, "region")).put("text", t(x, "text"));
        ObjectNode bz = f.putObject("bezuege");
        strings(d.path("bezuege").path("vorgangsarten"), bz.putArray("vorgangsarten"));
        strings(d.path("bezuege").path("anliegen"), bz.putArray("anliegen"));
    }

    /**
     * Sprachfassungen des Antwortbausteins übernehmen. Eine bestätigte Prüfung bleibt mit ihrer Bezugsfassung erhalten, solange der
     * Text gleich bleibt; neuer Text, eine neue Bestätigung oder „erneut bestätigen“ binden sie an den aktuellen deutschen Baustein.
     * Der Demo-Vermerk bleibt nur, solange die Fassung unverändert ist.
     */
    private void sprachfassungenSetzen(ObjectNode f, JsonNode d, Benutzer b) {
        Map<String, JsonNode> vorher = new java.util.HashMap<>();
        for (JsonNode x : f.path("antwortbausteinSprachen")) vorher.put(t(x, "sprache"), x);
        String kennung = t(d, "antwortbaustein").isEmpty() ? "" : Wissensregeln.bausteinKennung(t(d, "antwortbaustein"));
        ArrayNode neu = json.createArrayNode();
        for (JsonNode x : d.path("antwortbausteinSprachen")) {
            String sp = t(x, "sprache"), text = t(x, "text");
            ObjectNode y = neu.addObject().put("sprache", sp).put("text", text).put("vermerk", t(x, "vermerk"));
            boolean geprueft = x.path("geprueft").asBoolean(false);
            y.put("geprueft", geprueft);
            if (!geprueft) continue;
            JsonNode alt = vorher.get(sp);
            if (alt != null && alt.path("geprueft").asBoolean(false) && text.equals(t(alt, "text")) && !x.path("erneutBestaetigen").asBoolean(false)) {
                y.put("basis", t(alt, "basis")).put("bestaetigtAm", t(alt, "bestaetigtAm")).put("bestaetigtVon", t(alt, "bestaetigtVon"));
                if (alt.path("demo").asBoolean(false)) y.put("demo", true);
            } else {
                y.put("basis", kennung).put("bestaetigtAm", heute().toString()).put("bestaetigtVon", b.vollerName());
            }
        }
        f.set("antwortbausteinSprachen", neu);
    }

    private void bearbeiter(ObjectNode f, Benutzer b) {
        ArrayNode ids = f.withArray("bearbeiterIds");
        for (JsonNode x : ids) if (b.id.equals(x.asString(""))) return;
        ids.add(b.id);
        ArrayNode namen = f.withArray("bearbeitet");
        namen.add(b.vollerName());
    }

    @Transactional
    public ObjectNode anlegen(JsonNode d, Benutzer b) {
        nurRedaktion(b);
        if (d == null) throw new ApiFehler(400, "Die Anfrage ist unvollständig.");
        String art = t(d, "art");
        if (!Wissensregeln.ARTEN.containsKey(art)) throw new ApiFehler(400, "Bitte wählen Sie die Art des Artikels.", "art");
        ObjectNode a = json.createObjectNode();
        String id = repo.naechsteArtikelnummer();
        a.put("id", id).put("art", art).put("erstellt", zeit.jetztIso()).put("erstelltVon", b.vollerName());
        ObjectNode f = a.putArray("versionen").addObject();
        f.put("nr", 1).put("status", "ENTWURF").put("autor", b.vollerName()).put("erstellt", zeit.jetztIso());
        inhaltSetzen(f, d, art, b);
        bearbeiter(f, b);
        verlauf(a, "Artikel angelegt (Fassung 1, Entwurf)", b);
        repo.wissensartikelSpeichern(a);
        protokoll(id, "ANGELEGT", b, "Wissensartikel angelegt: " + t(f, "titel"));
        return detail(id, null, b);
    }

    /** Neue Fassung als Entwurf auf Grundlage der maßgeblichen (sonst jüngsten) Fassung. */
    @Transactional
    public ObjectNode neueFassung(String id, Benutzer b) {
        nurRedaktion(b);
        ObjectNode a = artikelOderFehler(id, b);
        if (a.path("zurueckgezogen").isObject()) throw new ApiFehler(409, "Der Artikel ist zurückgezogen.", null, "ZURUECKGEZOGEN");
        ObjectNode off = offene(a);
        if (off != null) throw new ApiFehler(409, "Es gibt bereits eine offene Fassung (" + off.path("nr").asInt() + ").", null, "FASSUNG_OFFEN");
        ObjectNode basis = massgeblich(a);
        int nr = 0;
        for (ObjectNode x : fassungen(a)) nr = Math.max(nr, x.path("nr").asInt());
        ObjectNode f = basis == null ? json.createObjectNode() : basis.deepCopy();
        for (String feld : List.of("freigegeben", "eingereicht", "rueckmeldungen", "bearbeiterIds", "bearbeitet", "ersetztDurch", "aenderungsgrund")) f.remove(feld);
        f.put("nr", nr + 1).put("status", "ENTWURF").put("autor", b.vollerName()).put("erstellt", zeit.jetztIso()).put("basis", basis == null ? 0 : basis.path("nr").asInt());
        f.put("gueltigAb", heute().toString()).put("gueltigBis", "");
        bearbeiter(f, b);
        a.withArray("versionen").add(f);
        verlauf(a, "Neue Fassung " + (nr + 1) + " als Entwurf angelegt", b);
        repo.wissensartikelSpeichern(a);
        protokoll(id, "FASSUNG_ANGELEGT", b, "Fassung " + (nr + 1));
        return detail(id, nr + 1, b);
    }

    private ObjectNode offeneOderFehler(ObjectNode a, String status) {
        ObjectNode f = offene(a);
        if (f == null) throw new ApiFehler(409, "Es gibt keine offene Fassung.", null, "KEINE_OFFENE_FASSUNG");
        if (!status.equals(t(f, "status"))) {
            throw new ApiFehler(409, "ENTWURF".equals(status) ? "Die Fassung liegt zur Freigabe vor und lässt sich nicht mehr ändern." : "Die Fassung ist noch ein Entwurf.",
                    null, "ENTWURF".equals(status) ? "ZUR_FREIGABE" : "ENTWURF");
        }
        return f;
    }

    @Transactional
    public ObjectNode entwurfSpeichern(String id, JsonNode d, Benutzer b) {
        nurRedaktion(b);
        if (d == null) throw new ApiFehler(400, "Die Anfrage ist unvollständig.");
        ObjectNode a = artikelOderFehler(id, b);
        ObjectNode f = offeneOderFehler(a, "ENTWURF");
        inhaltSetzen(f, d, t(a, "art"), b);
        bearbeiter(f, b);
        f.put("geaendert", zeit.jetztIso());
        verlauf(a, "Entwurf (Fassung " + f.path("nr").asInt() + ") bearbeitet", b);
        repo.wissensartikelSpeichern(a);
        protokoll(id, "ENTWURF_GEAENDERT", b, "Fassung " + f.path("nr").asInt());
        return detail(id, f.path("nr").asInt(), b);
    }

    private void vollstaendigPruefen(ObjectNode a, ObjectNode f) {
        Wissensregeln.fassungPruefen(t(a, "art"), f, true);
        if (LocalDate.parse(t(f, "gueltigAb")).isBefore(heute())) {
            throw new ApiFehler(400, "Eine Fassung gilt frühestens ab heute – rückwirkende Änderungen sind nicht möglich.", "gueltigAb");
        }
        if (f.path("nr").asInt() > 1 && t(f, "aenderungsgrund").isEmpty()) {
            throw new ApiFehler(400, "Bitte beschreiben Sie, was sich gegenüber der vorigen Fassung ändert.", "aenderungsgrund");
        }
    }

    @Transactional
    public ObjectNode einreichen(String id, Benutzer b) {
        nurRedaktion(b);
        ObjectNode a = artikelOderFehler(id, b);
        ObjectNode f = offeneOderFehler(a, "ENTWURF");
        vollstaendigPruefen(a, f);
        f.put("status", "ZUR_FREIGABE");
        f.putObject("eingereicht").put("am", zeit.jetztIso()).put("von", b.vollerName());
        bearbeiter(f, b);
        verlauf(a, "Fassung " + f.path("nr").asInt() + " zur Freigabe eingereicht", b);
        repo.wissensartikelSpeichern(a);
        protokoll(id, "EINGEREICHT", b, "Fassung " + f.path("nr").asInt());
        return detail(id, f.path("nr").asInt(), b);
    }

    /**
     * Freigabe durch eine zweite Person (wer die Fassung bearbeitet oder eingereicht hat, gibt nicht frei). Frühere freigegebene
     * Fassungen enden am Vortag des Beginns; beginnen sie nicht früher, sind sie ersetzt. Die Freigabe gilt als Überprüfung.
     */
    @Transactional
    public ObjectNode freigeben(String id, Benutzer b) {
        nurRedaktion(b);
        ObjectNode a = artikelOderFehler(id, b);
        ObjectNode f = offeneOderFehler(a, "ZUR_FREIGABE");
        if (bearbeitetVon(f, b)) {
            throw new ApiFehler(409, "Freigeben muss eine zweite Person – Sie haben diese Fassung bearbeitet oder eingereicht.", null, "VIER_AUGEN");
        }
        vollstaendigPruefen(a, f);
        LocalDate ab = LocalDate.parse(t(f, "gueltigAb"));
        int nr = f.path("nr").asInt();
        for (ObjectNode x : fassungen(a)) {
            if (x == f || !freigegeben(x)) continue;
            LocalDate xAb = LocalDate.parse(t(x, "gueltigAb"));
            if (!xAb.isBefore(ab)) {
                x.put("status", "ERSETZT").put("ersetztDurch", nr);
                verlauf(a, "Fassung " + x.path("nr").asInt() + " durch Fassung " + nr + " ersetzt", b);
            } else if (t(x, "gueltigBis").isEmpty() || !LocalDate.parse(t(x, "gueltigBis")).isBefore(ab)) {
                x.put("gueltigBis", ab.minusDays(1).toString());
                verlauf(a, "Fassung " + x.path("nr").asInt() + " gilt bis " + Datum.format(ab.minusDays(1).toString()), b);
            }
        }
        f.put("status", "FREIGEGEBEN");
        f.putObject("freigegeben").put("am", zeit.jetztIso()).put("von", b.vollerName());
        a.putObject("letztePruefung").put("am", heute().toString()).put("von", b.vollerName()).put("anlass", "Freigabe der Fassung " + nr);
        verlauf(a, "Fassung " + nr + " freigegeben, gültig ab " + Datum.format(ab.toString()) + (t(f, "gueltigBis").isEmpty() ? "" : " bis " + Datum.format(t(f, "gueltigBis"))), b);
        repo.wissensartikelSpeichern(a);
        protokoll(id, "FREIGEGEBEN", b, "Fassung " + nr + " freigegeben, gültig ab " + ab);
        return detail(id, nr, b);
    }

    @Transactional
    public ObjectNode zurueckweisen(String id, JsonNode d, Benutzer b) {
        nurRedaktion(b);
        ObjectNode a = artikelOderFehler(id, b);
        ObjectNode f = offeneOderFehler(a, "ZUR_FREIGABE");
        String grund = pflicht(d, "begruendung", Wissensregeln.MAX_BEGRUENDUNG, "Die Begründung", "Bitte begründen Sie die Rückgabe.");
        f.put("status", "ENTWURF");
        f.remove("eingereicht");
        f.withArray("rueckmeldungen").addObject().put("am", zeit.jetztIso()).put("von", b.vollerName()).put("text", grund);
        verlauf(a, "Fassung " + f.path("nr").asInt() + " zur Überarbeitung zurückgegeben: " + grund, b);
        repo.wissensartikelSpeichern(a);
        protokoll(id, "ZURUECKGEWIESEN", b, "Fassung " + f.path("nr").asInt() + ": " + grund);
        return detail(id, f.path("nr").asInt(), b);
    }

    /** Entwurf verwerfen; ein Artikel ohne jede Fassung wird gelöscht (Antwort ohne Artikel). */
    @Transactional
    public ObjectNode verwerfen(String id, Benutzer b) {
        nurRedaktion(b);
        ObjectNode a = artikelOderFehler(id, b);
        ObjectNode f = offeneOderFehler(a, "ENTWURF");
        ArrayNode rest = json.createArrayNode();
        for (ObjectNode x : fassungen(a)) if (x != f) rest.add(x);
        int nr = f.path("nr").asInt();
        if (rest.isEmpty()) {
            repo.wissensartikelLoeschen(id);
            protokoll(id, "VERWORFEN", b, "Entwurf verworfen, Artikel gelöscht");
            return json.createObjectNode().put("geloescht", true).put("id", id);
        }
        a.set("versionen", rest);
        verlauf(a, "Entwurf (Fassung " + nr + ") verworfen", b);
        repo.wissensartikelSpeichern(a);
        protokoll(id, "VERWORFEN", b, "Fassung " + nr);
        return detail(id, null, b);
    }

    /** Regelmäßige Überprüfung bestätigen: der Inhalt ist weiter richtig (sonst neue Fassung anlegen). */
    @Transactional
    public ObjectNode pruefungBestaetigen(String id, JsonNode d, Benutzer b) {
        nurRedaktion(b);
        ObjectNode a = artikelOderFehler(id, b);
        if (a.path("zurueckgezogen").isObject()) throw new ApiFehler(409, "Der Artikel ist zurückgezogen.", null, "ZURUECKGEZOGEN");
        ObjectNode f = aktuelle(a);
        if (f == null) throw new ApiFehler(409, "Es gibt keine gültige Fassung, die sich bestätigen ließe.", null, "KEINE_GUELTIGE_FASSUNG");
        String vermerk = d == null ? "" : t(d, "vermerk");
        if (vermerk.length() > Wissensregeln.MAX_BEGRUENDUNG) throw new ApiFehler(400, "Der Vermerk ist zu lang.", "vermerk");
        a.putObject("letztePruefung").put("am", heute().toString()).put("von", b.vollerName()).put("anlass", vermerk.isEmpty() ? "Inhalt geprüft" : vermerk);
        verlauf(a, "Überprüfung bestätigt (Fassung " + f.path("nr").asInt() + ")" + (vermerk.isEmpty() ? "" : ": " + vermerk), b);
        repo.wissensartikelSpeichern(a);
        protokoll(id, "GEPRUEFT", b, "Fassung " + f.path("nr").asInt());
        return detail(id, null, b);
    }

    @Transactional
    public ObjectNode zurueckziehen(String id, JsonNode d, Benutzer b) {
        nurRedaktion(b);
        ObjectNode a = artikelOderFehler(id, b);
        if (a.path("zurueckgezogen").isObject()) throw new ApiFehler(409, "Der Artikel ist bereits zurückgezogen.", null, "ZURUECKGEZOGEN");
        if (massgeblich(a) == null) throw new ApiFehler(409, "Der Artikel wurde nie freigegeben – verwerfen Sie den Entwurf.", null, "NICHT_FREIGEGEBEN");
        String grund = pflicht(d, "begruendung", Wissensregeln.MAX_BEGRUENDUNG, "Die Begründung", "Bitte begründen Sie, warum der Artikel zurückgezogen wird.");
        a.putObject("zurueckgezogen").put("am", zeit.jetztIso()).put("von", b.vollerName()).put("grund", grund);
        verlauf(a, "Artikel zurückgezogen: " + grund, b);
        repo.wissensartikelSpeichern(a);
        protokoll(id, "ZURUECKGEZOGEN", b, grund);
        return detail(id, null, b);
    }

    @Transactional
    public ObjectNode reaktivieren(String id, Benutzer b) {
        nurRedaktion(b);
        ObjectNode a = artikelOderFehler(id, b);
        if (!a.path("zurueckgezogen").isObject()) throw new ApiFehler(409, "Der Artikel ist nicht zurückgezogen.", null, "NICHT_ZURUECKGEZOGEN");
        a.remove("zurueckgezogen");
        verlauf(a, "Artikel wieder bereitgestellt", b);
        repo.wissensartikelSpeichern(a);
        protokoll(id, "REAKTIVIERT", b, "Artikel wieder bereitgestellt");
        return detail(id, null, b);
    }

    /** Mitarbeitende melden einen Artikel als veraltet oder fehlerhaft (je Person eine offene Meldung). */
    @Transactional
    public ObjectNode melden(String id, JsonNode d, Benutzer b) {
        ObjectNode a = artikelOderFehler(id, b);
        if (a.path("zurueckgezogen").isObject() || massgeblich(a) == null) throw new ApiFehler(409, "Dieser Artikel ist nicht veröffentlicht.", null, "NICHT_VEROEFFENTLICHT");
        for (JsonNode m : a.path("meldungen")) {
            if (m.path("offen").asBoolean(false) && b.id.equals(t(m, "vonId"))) {
                throw new ApiFehler(409, "Sie haben diesen Artikel bereits gemeldet; die Redaktion kümmert sich darum.", null, "SCHON_GEMELDET");
            }
        }
        String text = pflicht(d, "text", Wissensregeln.MAX_HINWEIS, "Die Meldung", "Bitte beschreiben Sie, was nicht mehr stimmt.");
        String mid = "m" + (a.path("meldungen").size() + 1);
        ObjectNode f = massgeblich(a);
        a.withArray("meldungen").addObject().put("id", mid).put("am", zeit.jetztIso()).put("von", b.vollerName()).put("vonId", b.id).put("text", text)
                .put("fassung", f.path("nr").asInt()).put("offen", true);
        verlauf(a, "Als veraltet gemeldet: " + text, b);
        repo.wissensartikelSpeichern(a);
        protokoll(id, "GEMELDET", b, text);
        return detail(id, null, b);
    }

    @Transactional
    public ObjectNode meldungErledigen(String id, String meldungId, JsonNode d, Benutzer b) {
        nurRedaktion(b);
        ObjectNode a = artikelOderFehler(id, b);
        ObjectNode m = null;
        for (JsonNode x : a.path("meldungen")) if (meldungId.equals(t(x, "id"))) m = (ObjectNode) x;
        if (m == null) throw new ApiFehler(404, "Diese Meldung gibt es nicht.", null, "NICHT_GEFUNDEN");
        if (!m.path("offen").asBoolean(false)) throw new ApiFehler(409, "Die Meldung ist bereits erledigt.", null, "ERLEDIGT");
        String vermerk = pflicht(d, "vermerk", Wissensregeln.MAX_BEGRUENDUNG, "Der Vermerk", "Bitte halten Sie fest, wie die Meldung erledigt wurde.");
        m.put("offen", false).putObject("erledigt").put("am", zeit.jetztIso()).put("von", b.vollerName()).put("vermerk", vermerk);
        verlauf(a, "Meldung erledigt: " + vermerk, b);
        repo.wissensartikelSpeichern(a);
        protokoll(id, "MELDUNG_ERLEDIGT", b, vermerk);
        return detail(id, null, b);
    }

    // ------------------------------------------------------------------ KI: Wissensassistent, Antwortbausteine, Lücken (Modul 8)

    /** Heute gültige Fassungen der Artikel, die die Person lesen darf (Redaktion: nur ihre Leserrolle zählt nicht – sie sieht alle). */
    private List<ObjectNode[]> gueltigFuer(Benutzer b) {
        List<ObjectNode[]> l = new ArrayList<>();
        for (ObjectNode x : repo.wissensartikel()) {
            if (!sichtbar(x, b) || x.path("zurueckgezogen").isObject()) continue;
            ObjectNode f = aktuelle(x);
            if (f == null || (!Wissensregeln.redigiert(b) && !Wissensregeln.fuerRolle(f, b.rolle))) continue;
            l.add(new ObjectNode[]{x, f});
        }
        return l;
    }

    private static String kopf(JsonNode f) {
        StringBuilder s = new StringBuilder(t(f, "titel"));
        for (JsonNode w : f.path("schlagwoerter")) s.append(' ').append(w.asString(""));
        return s.toString();
    }

    /**
     * Wissensassistent: zu einer Frage die passenden Abschnitte gültiger Artikel (Fundstellen, keine frei formulierten Antworten).
     * Ins KI-Protokoll kommen nur Person und gezeigte Artikel, nicht die Frage.
     */
    @Transactional
    public ObjectNode assistent(JsonNode d, Benutzer b) {
        if (!Wissensregeln.liest(b)) throw new ApiFehler(403, "Das Wissen ist für Ihre Rolle nicht freigegeben.", null, "KEIN_ZUGRIFF");
        String frage = pflicht(d, "frage", Wissensregeln.MAX_FRAGE, "Die Frage", "Bitte geben Sie Ihre Frage ein.");
        Map<String, ObjectNode[]> artikel = new LinkedHashMap<>();
        List<Fundstellensuche.Abschnitt> abschnitte = new ArrayList<>();
        for (ObjectNode[] af : gueltigFuer(b)) {
            String id = t(af[0], "id");
            artikel.put(id, af);
            String kopf = kopf(af[1]);
            int i = 0;
            for (JsonNode ab : af[1].path("abschnitte")) abschnitte.add(new Fundstellensuche.Abschnitt(id, i++, kopf, t(ab, "ueberschrift") + " " + t(ab, "text")));
            // Die Zusammenfassung zuletzt: bei gleichem Wert gewinnt der Abschnitt
            if (!t(af[1], "zusammenfassung").isEmpty()) abschnitte.add(new Fundstellensuche.Abschnitt(id, -1, kopf, t(af[1], "zusammenfassung")));
        }
        List<Fundstellensuche.Treffer> treffer = Fundstellensuche.suchen(frage, abschnitte, 3, Fundstellensuche.FUNDSTELLE_AB);
        ObjectNode o = json.createObjectNode();
        ArrayNode liste = o.putArray("treffer");
        ObjectNode vorschlag = json.createObjectNode().put("vonId", b.id).put("von", b.vollerName());
        ArrayNode gezeigt = vorschlag.putArray("artikel");
        List<String> begruendung = new ArrayList<>();
        for (Fundstellensuche.Treffer x : treffer) {
            ObjectNode a = artikel.get(x.dokument())[0], f = artikel.get(x.dokument())[1];
            ObjectNode e = liste.addObject().put("id", t(a, "id")).put("version", f.path("nr").asInt()).put("titel", t(f, "titel")).put("art", t(a, "art"))
                    .put("artText", Wissensregeln.ARTEN.getOrDefault(t(a, "art"), t(a, "art"))).put("wert", x.wert()).put("fundstelle", t(f, "fundstelle"));
            e.set("woerter", json.valueToTree(x.woerter()));
            ObjectNode ab = e.putObject("abschnitt").put("nr", x.nr());
            if (x.nr() < 0) ab.put("ueberschrift", "Zusammenfassung").put("text", t(f, "zusammenfassung"));
            else ab.put("ueberschrift", t(f.path("abschnitte").get(x.nr()), "ueberschrift")).put("text", t(f.path("abschnitte").get(x.nr()), "text"));
            gezeigt.addObject().put("id", t(a, "id")).put("version", f.path("nr").asInt()).put("wert", x.wert());
            begruendung.add(t(a, "id") + " „" + t(f, "titel") + "“, " + ("Zusammenfassung".equals(t(ab, "ueberschrift")) ? "Zusammenfassung" : "Abschnitt „" + t(ab, "ueberschrift") + "“")
                    + ": " + Math.round(x.wert() * 100) + " % der Frage, passende Wörter " + String.join(", ", x.woerter()));
        }
        if (treffer.isEmpty()) begruendung.add("Kein Abschnitt deckt mindestens " + Math.round(Fundstellensuche.FUNDSTELLE_AB * 100) + " % der Frage ab.");
        ObjectNode v = ki.erfassen(KiVerzeichnis.WISSENSASSISTENT, "WISSEN", "ASSISTENT", vorschlag, begruendung, "Fundstellensuche Version 1");
        o.put("kiId", t(v, "id")).put("modell", "Fundstellensuche Version 1");
        o.set("begruendung", json.valueToTree(begruendung));
        o.put("hinweis", treffer.isEmpty() ? "Dazu gibt es keinen passenden gültigen Artikel. Fehlt Wissen, melden Sie der Redaktion die Lücke."
                : "Fundstellen aus freigegebenen Artikeln – lesen Sie den Artikel, bevor Sie Auskunft geben.");
        return o;
    }

    /** Rückmeldung zum Wissensassistenten: ein gezeigter Artikel hat geholfen oder nichts passte. */
    @Transactional
    public ObjectNode assistentRueckmeldung(String kiId, JsonNode d, Benutzer b) {
        ObjectNode v = ki.lesen(kiId).filter(x -> KiVerzeichnis.WISSENSASSISTENT.equals(t(x, "komponente")))
                .orElseThrow(() -> new ApiFehler(404, "Diese Suche gibt es nicht (mehr).", null, "NICHT_GEFUNDEN"));
        if (!b.id.equals(t(v.path("vorschlag"), "vonId"))) throw new ApiFehler(403, "Rückmeldungen gibt nur die Person, die gefragt hat.", null, "NICHT_EIGENE");
        String entscheidung = d == null ? "" : t(d, "entscheidung");
        if ("GEHOLFEN".equals(entscheidung)) {
            String artikel = t(d, "artikel");
            boolean gezeigt = false;
            for (JsonNode a : v.path("vorschlag").path("artikel")) if (artikel.equals(t(a, "id"))) gezeigt = true;
            if (!gezeigt) throw new ApiFehler(400, "Dieser Artikel wurde zu der Frage nicht gezeigt.", "artikel");
            ki.entscheiden(kiId, KiProtokoll.UEBERNOMMEN, json.createObjectNode().put("artikel", artikel), null, b);
            return json.createObjectNode().put("status", KiProtokoll.UEBERNOMMEN);
        }
        if ("NICHTS_PASSENDES".equals(entscheidung)) {
            ki.entscheiden(kiId, KiProtokoll.ABGELEHNT, null, null, b);
            return json.createObjectNode().put("status", KiProtokoll.ABGELEHNT);
        }
        throw new ApiFehler(400, "Bitte geben Sie an, ob ein Artikel geholfen hat.", "entscheidung");
    }

    /**
     * Freigegebene, heute gültige Antwortbausteine für Versicherte, die die Person lesen darf – mit dem Text, an dem die Auswahl
     * die Ähnlichkeit misst (Titel, Schlagwörter, Zusammenfassung, Baustein) und den geprüften Fassungen in weiteren Sprachen.
     */
    public List<ObjectNode> antwortbausteine(Benutzer b) {
        List<ObjectNode> l = new ArrayList<>();
        for (ObjectNode[] af : gueltigFuer(b)) {
            String baustein = t(af[1], "antwortbaustein");
            if (baustein.isEmpty()) continue;
            ObjectNode o = json.createObjectNode().put("id", t(af[0], "id")).put("version", af[1].path("nr").asInt()).put("titel", t(af[1], "titel"))
                    .put("baustein", baustein).put("vergleich", kopf(af[1]) + " " + t(af[1], "zusammenfassung") + " " + baustein);
            o.set("anliegen", af[1].path("bezuege").path("anliegen").isArray() ? af[1].path("bezuege").path("anliegen").deepCopy() : json.createArrayNode());
            // nur geprüfte Sprachfassungen, die zur gültigen deutschen Fassung passen
            ObjectNode sprachen = o.putObject("sprachen");
            for (JsonNode x : af[1].path("antwortbausteinSprachen")) {
                if (!Wissensregeln.fassungAktuell(x, baustein)) continue;
                sprachen.putObject(t(x, "sprache")).put("text", t(x, "text")).put("demo", x.path("demo").asBoolean(false));
            }
            l.add(o);
        }
        return l;
    }

    /** Eine Wissenslücke an die Redaktion melden – nur das Thema, ohne Personendaten. */
    @Transactional
    public ObjectNode lueckeMelden(JsonNode d, Benutzer b) {
        if (!Wissensregeln.liest(b)) throw new ApiFehler(403, "Das Wissen ist für Ihre Rolle nicht freigegeben.", null, "KEIN_ZUGRIFF");
        String text = pflicht(d, "text", Wissensregeln.MAX_HINWEIS, "Die Meldung", "Bitte beschreiben Sie, welches Wissen fehlt.");
        if (Textaufbereitung.enthaeltKennungen(text)) {
            throw new ApiFehler(400, "Bitte ohne Versichertennummer, IBAN, E-Mail-Adresse oder Telefonnummer – beschreiben Sie nur das Thema.", "text", "PERSONENDATEN");
        }
        ObjectNode l = json.createObjectNode().put("id", repo.naechsteLueckennummer()).put("am", zeit.jetztIso()).put("von", b.vollerName()).put("vonId", b.id)
                .put("text", text).put("offen", true);
        repo.wissenslueckeSpeichern(l, zeit.jetzt());
        revision.revisionEintragen("WISSENSLUECKE", t(l, "id"), "GEMELDET", b, "Wissenslücke gemeldet", null);
        String kiId = d == null ? "" : t(d, "kiId");
        if (!kiId.isEmpty()) {
            ki.lesen(kiId).filter(v -> KiVerzeichnis.WISSENSASSISTENT.equals(t(v, "komponente")) && KiProtokoll.OFFEN.equals(t(v, "status"))
                    && b.id.equals(t(v.path("vorschlag"), "vonId"))).ifPresent(v -> ki.entscheiden(kiId, KiProtokoll.ABGELEHNT, null, "Lücke gemeldet (" + t(l, "id") + ")", b));
        }
        ObjectNode o = l.deepCopy();
        o.remove("vonId");
        return o;
    }

    /** Gemeldete Lücken für die Redaktion: offene, dann die zuletzt erledigten. */
    public ObjectNode luecken(Benutzer b) {
        nurRedaktion(b);
        ArrayNode a = json.createArrayNode();
        for (ObjectNode l : repo.wissensluecken(20)) {
            ObjectNode x = l.deepCopy();
            x.remove("vonId");
            a.add(x);
        }
        ObjectNode o = json.createObjectNode();
        o.set("luecken", a);
        return o;
    }

    @Transactional
    public ObjectNode lueckeErledigen(String id, JsonNode d, Benutzer b) {
        nurRedaktion(b);
        ObjectNode l = repo.wissensluecke(id).orElseThrow(() -> new ApiFehler(404, "Diese Meldung gibt es nicht.", null, "NICHT_GEFUNDEN"));
        if (!l.path("offen").asBoolean(false)) throw new ApiFehler(409, "Die Meldung ist bereits erledigt.", null, "ERLEDIGT");
        String vermerk = pflicht(d, "vermerk", Wissensregeln.MAX_BEGRUENDUNG, "Der Vermerk", "Bitte halten Sie fest, wie die Lücke geschlossen wurde.");
        String artikel = d == null ? "" : t(d, "artikel");
        if (!artikel.isEmpty() && repo.wissensartikel(artikel).isEmpty()) throw new ApiFehler(400, "Diesen Artikel gibt es nicht.", "artikel");
        l.put("offen", false);
        ObjectNode e = l.putObject("erledigt").put("am", zeit.jetztIso()).put("von", b.vollerName()).put("vermerk", vermerk);
        if (!artikel.isEmpty()) e.put("artikel", artikel);
        repo.wissenslueckeSpeichern(l, zeit.jetzt());
        revision.revisionEintragen("WISSENSLUECKE", id, "ERLEDIGT", b, vermerk, null);
        return luecken(b);
    }
}
