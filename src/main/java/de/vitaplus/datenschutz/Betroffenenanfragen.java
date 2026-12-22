package de.vitaplus.datenschutz;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.datenschutz.internal.DatenschutzRepository;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Kalender;
import de.vitaplus.gemeinsam.Kundenauskunft;
import de.vitaplus.gemeinsam.PdfSchreiber;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kundenservice.KontaktWeitergeleitet;
import de.vitaplus.vertrieb.Partnerverwaltung;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Anfragen von Betroffenen (Art. 12–21 DSGVO, §§ 81 ff. SGB X): Vorgang mit Monatsfrist (Art. 12 Abs. 3 DSGVO), Identitätsprüfung
 * (Art. 12 Abs. 6), einmalige Verlängerung um zwei Monate mit Begründung, Auskunft aus allen Fachmodulen
 * ({@link Kundenauskunft}) und Umsetzung von Löschung, Einschränkung und Widerspruch durch die Fachmodule selbst.
 * An den Datenschutz weitergeleitete Kontakte werden automatisch zur Anfrage; die Frist beginnt mit dem Eingang beim Kontaktcenter.
 */
@Service
public class Betroffenenanfragen {

    public static final Map<String, String> ARTEN = geordnet(
            "AUSKUNFT", "Auskunft (Art. 15 DSGVO)",
            "BERICHTIGUNG", "Berichtigung (Art. 16 DSGVO)",
            "LOESCHUNG", "Löschung (Art. 17 DSGVO)",
            "EINSCHRAENKUNG", "Einschränkung der Verarbeitung (Art. 18 DSGVO)",
            "DATENUEBERTRAGBARKEIT", "Datenübertragbarkeit (Art. 20 DSGVO)",
            "WIDERSPRUCH", "Widerspruch (Art. 21 DSGVO)");
    public static final Map<String, String> IDENTITAET = geordnet(
            "ONLINE", "Angemeldet in der Online-Geschäftsstelle",
            "RUECKRUF", "Rückruf an die hinterlegte Telefonnummer",
            "POST", "Antwort nur an die hinterlegte Anschrift",
            "PERSOENLICH", "Persönlich mit Ausweis");
    public static final Map<String, String> KANAELE = geordnet("EMAIL", "E-Mail", "BRIEF", "Brief", "TELEFON", "Telefon", "POSTFACH", "Postfach (App)",
            "PERSOENLICH", "Persönlich");
    public static final String EINGEGANGEN = "EINGEGANGEN", IN_BEARBEITUNG = "IN_BEARBEITUNG", ERLEDIGT = "ERLEDIGT", ABGELEHNT = "ABGELEHNT";
    public static final Map<String, String> STATUS = geordnet(EINGEGANGEN, "Eingegangen", IN_BEARBEITUNG, "In Bearbeitung", ERLEDIGT, "Erledigt",
            ABGELEHNT, "Abgelehnt");
    /** Gelbe Ampel: so viele Tage vor Fristende */
    public static final int WARNUNG_TAGE = 7;
    public static final int MAX_TEXT = 2000, MIN_BEGRUENDUNG = 10;
    static final String OBJEKT = "DATENSCHUTZANFRAGE";
    static final String AUFSICHT = "Der oder die Bundesbeauftragte für den Datenschutz und die Informationsfreiheit (BfDI), Graurheindorfer Straße 153, 53117 Bonn"
            + " – bei landesunmittelbaren Krankenkassen die Datenschutzaufsicht des Landes";

    private final List<Kundenauskunft> module;
    private final DatenschutzRepository repo;
    private final Partnerverwaltung revision;
    private final JsonMapper json;
    private final Zeit zeit;

    public Betroffenenanfragen(List<Kundenauskunft> module, DatenschutzRepository repo, Partnerverwaltung revision, JsonMapper json, Zeit zeit) {
        this.module = module;
        this.repo = repo;
        this.revision = revision;
        this.json = json;
        this.zeit = zeit;
    }

    private static Map<String, String> geordnet(String... p) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < p.length; i += 2) m.put(p[i], p[i + 1]);
        return java.util.Collections.unmodifiableMap(m);
    }

    // ------------------------------------------------------------------ Fristen

    /**
     * Fristende nach Art. 3 VO (EWG, Euratom) Nr. 1182/71: gleicher Tag im Folgemonat (gibt es ihn nicht, der letzte Tag des Monats);
     * fällt das Ende auf einen Samstag, Sonntag oder Feiertag, endet die Frist mit dem nächsten Arbeitstag.
     */
    public static LocalDate fristende(LocalDate beginn, int monate) {
        LocalDate d = beginn.plusMonths(monate);
        while (!Kalender.istArbeitstag(d, Kalender.STANDARD)) d = d.plusDays(1);
        return d;
    }

    /** Art aus dem Text der Person erkennen – feste Schlagwörter, nachvollziehbar; {@code null}, wenn keines passt. */
    static String artErkennen(String text) {
        String t = text == null ? "" : text.toLowerCase(Locale.ROOT);
        if (t.matches("(?s).*(lösch|loesch|entfern|vergessen).*")) return "LOESCHUNG";
        if (t.matches("(?s).*(übertrag|uebertrag|maschinenlesbar|export|anderen krankenkasse übermitteln).*")) return "DATENUEBERTRAGBARKEIT";
        if (t.matches("(?s).*(einschränk|einschraenk|sperren|sperrung).*")) return "EINSCHRAENKUNG";
        if (t.matches("(?s).*(berichtig|korrigier|falsch gespeichert|ist falsch|stimmt nicht).*")) return "BERICHTIGUNG";
        if (t.matches("(?s).*(widersprech|widerspruch|keine werbung).*")) return "WIDERSPRUCH";
        if (t.matches("(?s).*(auskunft|welche daten|art\\. ?15|kopie meiner daten|gespeicherten daten).*")) return "AUSKUNFT";
        return null;
    }

    private Optional<String> name(String kundenId) {
        for (Kundenauskunft m : module) {
            Optional<String> n = m.name(kundenId);
            if (n.isPresent()) return n;
        }
        return Optional.empty();
    }

    private static String t(JsonNode n, String f) {
        return n.path(f).isString() ? n.path(f).asString() : "";
    }

    private static String text(JsonNode d, String feld, int max, String bezeichnung) {
        String s = d.path(feld).isString() ? d.path(feld).asString().strip() : "";
        if (s.length() > max) throw new ApiFehler(400, bezeichnung + " darf höchstens " + max + " Zeichen lang sein.", feld);
        return s;
    }

    private void verlauf(ObjectNode a, String text, String von) {
        a.withArray("verlauf").addObject().put("zeitpunkt", zeit.jetztIso()).put("von", von).put("text", text);
    }

    private static boolean offen(JsonNode a) {
        return !ERLEDIGT.equals(t(a, "status")) && !ABGELEHNT.equals(t(a, "status"));
    }

    // ------------------------------------------------------------------ Anlegen

    private ObjectNode neu(String kundenId, String name, String art, boolean erkannt, String kanal, LocalDate eingang, String text, boolean leistungsbezug,
                           String von) {
        ObjectNode a = json.createObjectNode();
        a.put("id", repo.naechsteNummer(eingang.getYear())).put("kundenId", kundenId).put("name", name).put("art", art).put("artErkannt", erkannt)
                .put("kanal", kanal).put("eingang", eingang.toString()).put("frist", fristende(eingang, 1).toString())
                .put("fristUrspruenglich", fristende(eingang, 1).toString()).put("status", EINGEGANGEN).put("text", text).put("leistungsbezug", leistungsbezug)
                .put("erfasst", zeit.jetztIso()).put("erfasstVon", von);
        a.putArray("verlauf");
        return a;
    }

    /** Ein an den Datenschutz weitergeleiteter Kontakt wird zur Anfrage (einmal je Kontakt). */
    @EventListener
    public void kontaktWeitergeleitet(KontaktWeitergeleitet e) {
        if (!"DATENSCHUTZ".equals(e.abteilung()) || e.kundenId() == null || e.kundenId().isBlank() || repo.anfrageZumKontakt(e.kontaktId())) return;
        String gesamt = (e.betreff() + " " + e.text()).strip();
        String art = artErkennen(gesamt);
        LocalDate eingang = e.eingang() != null && e.eingang().length() >= 10 ? LocalDate.parse(e.eingang().substring(0, 10)) : zeit.heute();
        String kanal = KANAELE.containsKey(e.kanal()) ? e.kanal() : "TELEFON".equals(e.kanal()) || "ANRUF".equals(e.kanal()) ? "TELEFON" : "EMAIL";
        ObjectNode a = neu(e.kundenId(), e.kundenName(), art == null ? "AUSKUNFT" : art, art != null, kanal, eingang,
                e.leistungsbezug() ? "" : (e.betreff().isBlank() ? "" : e.betreff() + ": ") + e.text(), e.leistungsbezug(), e.von());
        if (a.path("text").asString().length() > MAX_TEXT) a.put("text", a.path("text").asString().substring(0, MAX_TEXT));
        a.putObject("quelle").put("kontaktId", e.kontaktId());
        verlauf(a, "Aus dem Kontaktcenter weitergeleitet (" + e.kontaktId() + ")" + (art == null ? "; Art bitte prüfen" : "; Art erkannt: " + ARTEN.get(art)), e.von());
        repo.anfrageSpeichern(a);
        revision.revisionEintragen(OBJEKT, a.path("id").asString(), "ANGELEGT", null, ARTEN.get(t(a, "art")) + " – Frist " + Datum.format(t(a, "frist")),
                json.createObjectNode().put("kontaktId", e.kontaktId()));
    }

    /** Anfrage von Hand erfassen (Brief, persönlich, E-Mail an den Datenschutz). */
    @Transactional
    public ObjectNode anlegen(JsonNode eingabe, Benutzer b) {
        JsonNode d = eingabe == null ? json.createObjectNode() : eingabe;
        String kunde = t(d, "kundenId").strip().toUpperCase(Locale.ROOT);
        if (kunde.isEmpty()) throw new ApiFehler(400, "Bitte geben Sie die Kundennummer oder Versichertennummer an.", "kundenId");
        if (!kunde.startsWith("K-") && !kunde.startsWith("I-")) kunde = "K-" + kunde;
        String kundenId = kunde;
        String name = name(kundenId).orElseThrow(() -> new ApiFehler(400, "Zu dieser Nummer gibt es keine Person.", "kundenId"));
        String art = t(d, "art");
        if (!ARTEN.containsKey(art)) throw new ApiFehler(400, "Bitte wählen Sie die Art der Anfrage.", "art");
        String kanal = t(d, "kanal");
        if (!KANAELE.containsKey(kanal)) throw new ApiFehler(400, "Bitte wählen Sie den Eingangskanal.", "kanal");
        LocalDate eingang = t(d, "eingang").isEmpty() ? zeit.heute()
                : de.vitaplus.gemeinsam.Pruefregeln.datum(t(d, "eingang")).orElseThrow(() -> new ApiFehler(400, "Bitte geben Sie ein gültiges Datum an.", "eingang"));
        if (eingang.isAfter(zeit.heute())) throw new ApiFehler(400, "Der Eingang darf nicht in der Zukunft liegen.", "eingang");
        if (eingang.isBefore(zeit.heute().minusMonths(3))) throw new ApiFehler(400, "Der Eingang liegt mehr als drei Monate zurück.", "eingang");
        ObjectNode a = neu(kundenId, name, art, false, kanal, eingang, text(d, "text", MAX_TEXT, "Der Text"), false, b.vollerName());
        verlauf(a, "Anfrage erfasst (" + KANAELE.get(kanal) + ")", b.vollerName());
        repo.anfrageSpeichern(a);
        revision.revisionEintragen(OBJEKT, a.path("id").asString(), "ANGELEGT", b, ARTEN.get(art) + " – Frist " + Datum.format(t(a, "frist")), null);
        return detail(a.path("id").asString(), b);
    }

    // ------------------------------------------------------------------ Lesen

    private ObjectNode anfrage(String id) {
        return repo.anfrage(id).orElseThrow(() -> new ApiFehler(404, "Anfrage nicht gefunden."));
    }

    private ObjectNode kurz(ObjectNode a) {
        ObjectNode o = a.deepCopy();
        o.remove(List.of("verlauf", "text"));
        LocalDate heute = zeit.heute();
        o.put("artName", ARTEN.get(t(a, "art"))).put("statusName", STATUS.get(t(a, "status"))).put("kanalName", KANAELE.getOrDefault(t(a, "kanal"), t(a, "kanal")));
        if (offen(a)) {
            long rest = Datum.tageZwischen(heute, LocalDate.parse(t(a, "frist")));
            o.put("restTage", rest).put("ampel", rest < 0 ? "ROT" : rest <= WARNUNG_TAGE ? "GELB" : "GRUEN");
        } else {
            o.put("verspaetet", t(a, "abgeschlossen").compareTo(t(a, "frist")) > 0);
        }
        return o;
    }

    @Transactional(readOnly = true)
    public ObjectNode liste(Benutzer b) {
        List<ObjectNode> alle = repo.anfragen();
        ObjectNode o = json.createObjectNode();
        ArrayNode l = o.putArray("anfragen");
        int offen = 0, gelb = 0, rot = 0, imJahr = 0, verspaetet = 0;
        int jahr = zeit.heute().getYear();
        for (ObjectNode a : alle) {
            ObjectNode k = kurz(a);
            l.add(k);
            if (offen(a)) {
                offen++;
                if ("GELB".equals(t(k, "ampel"))) gelb++;
                if ("ROT".equals(t(k, "ampel"))) rot++;
            } else if (t(a, "abgeschlossen").startsWith(String.valueOf(jahr))) {
                imJahr++;
                if (k.path("verspaetet").asBoolean()) verspaetet++;
            }
        }
        o.putObject("kennzahlen").put("offen", offen).put("baldFaellig", gelb).put("ueberfaellig", rot).put("abgeschlossenImJahr", imJahr)
                .put("verspaetetImJahr", verspaetet);
        o.put("heute", zeit.heute().toString()).put("warnungTage", WARNUNG_TAGE);
        o.set("arten", json.valueToTree(ARTEN));
        o.set("kanaele", json.valueToTree(KANAELE));
        o.set("identitaet", json.valueToTree(IDENTITAET));
        o.putObject("rechte").put("bearbeiten", Benutzer.DATENSCHUTZ.equals(b.rolle));
        return o;
    }

    /** Auskunft zur Person aus allen Fachmodulen */
    private List<Kundenauskunft.Bereich> bereiche(String kundenId) {
        List<Kundenauskunft.Bereich> l = new ArrayList<>();
        for (Kundenauskunft m : module) l.addAll(m.fuer(kundenId));
        List<String> reihe = List.of("STAMMDATEN", "KONTAKTE", "VORGAENGE", "HINWEISE", "MARKETING");
        l.sort(java.util.Comparator.comparingInt((Kundenauskunft.Bereich x) -> reihe.indexOf(x.code()) < 0 ? 99 : reihe.indexOf(x.code())));
        return l;
    }

    @Transactional
    public ObjectNode detail(String id, Benutzer b) {
        ObjectNode a = anfrage(id);
        ObjectNode o = kurz(a);
        o.set("verlauf", a.path("verlauf"));
        o.put("text", t(a, "text"));
        boolean ds = Benutzer.DATENSCHUTZ.equals(b.rolle);
        o.putObject("rechte").put("bearbeiten", ds && offen(a)).put("verlaengern", ds && offen(a) && !a.has("verlaengert")
                && !zeit.heute().isAfter(LocalDate.parse(t(a, "fristUrspruenglich")))).put("schreiben", ds && a.path("identitaet").path("geprueft").asBoolean(false));
        if (ds) {
            o.set("bereiche", json.valueToTree(bereiche(t(a, "kundenId"))));
            revision.revisionEintragen(OBJEKT, id, "ANGESEHEN", b, "Anfrage mit Auskunft zur Person geöffnet", null);
        }
        return o;
    }

    // ------------------------------------------------------------------ Bearbeiten

    private ObjectNode bearbeitbar(String id) {
        ObjectNode a = anfrage(id);
        if (!offen(a)) throw new ApiFehler(409, "Die Anfrage ist abgeschlossen.", null, "ABGESCHLOSSEN");
        return a;
    }

    @Transactional
    public ObjectNode artAendern(String id, JsonNode eingabe, Benutzer b) {
        ObjectNode a = bearbeitbar(id);
        String art = t(eingabe == null ? json.createObjectNode() : eingabe, "art");
        if (!ARTEN.containsKey(art)) throw new ApiFehler(400, "Bitte wählen Sie die Art der Anfrage.", "art");
        if (art.equals(t(a, "art"))) return detail(id, b);
        String alt = t(a, "art");
        a.put("art", art).put("artErkannt", false);
        if (EINGEGANGEN.equals(t(a, "status"))) a.put("status", IN_BEARBEITUNG);
        verlauf(a, "Art geändert: " + ARTEN.get(alt) + " → " + ARTEN.get(art), b.vollerName());
        repo.anfrageSpeichern(a);
        revision.revisionEintragen(OBJEKT, id, "ART", b, "Art geändert: " + ARTEN.get(alt) + " → " + ARTEN.get(art), null);
        return detail(id, b);
    }

    /** Identität bestätigen (Art. 12 Abs. 6 DSGVO): Voraussetzung für Auskunft und Umsetzung. */
    @Transactional
    public ObjectNode identitaet(String id, JsonNode eingabe, Benutzer b) {
        ObjectNode a = bearbeitbar(id);
        String art = t(eingabe == null ? json.createObjectNode() : eingabe, "art");
        if (!IDENTITAET.containsKey(art)) throw new ApiFehler(400, "Bitte wählen Sie, wie die Identität geprüft wurde.", "art");
        a.putObject("identitaet").put("geprueft", true).put("art", art).put("am", zeit.jetztIso()).put("von", b.vollerName());
        a.put("status", IN_BEARBEITUNG);
        verlauf(a, "Identität geprüft: " + IDENTITAET.get(art), b.vollerName());
        repo.anfrageSpeichern(a);
        revision.revisionEintragen(OBJEKT, id, "IDENTITAET", b, "Identität geprüft: " + IDENTITAET.get(art), null);
        return detail(id, b);
    }

    /** Einmalige Verlängerung um zwei Monate (Art. 12 Abs. 3 Satz 2, 3 DSGVO) – nur innerhalb der ersten Frist und mit Begründung. */
    @Transactional
    public ObjectNode verlaengern(String id, JsonNode eingabe, Benutzer b) {
        ObjectNode a = bearbeitbar(id);
        if (a.has("verlaengert")) throw new ApiFehler(409, "Die Frist wurde bereits verlängert.", null, "VERLAENGERT");
        LocalDate urspruenglich = LocalDate.parse(t(a, "fristUrspruenglich"));
        if (zeit.heute().isAfter(urspruenglich)) {
            throw new ApiFehler(409, "Verlängern lässt sich nur innerhalb der ersten Frist (bis " + Datum.format(urspruenglich) + ").", null, "ZU_SPAET");
        }
        String grund = text(eingabe == null ? json.createObjectNode() : eingabe, "begruendung", MAX_TEXT, "Die Begründung");
        if (grund.length() < MIN_BEGRUENDUNG) throw new ApiFehler(400, "Bitte begründen Sie die Verlängerung (Komplexität oder Anzahl der Anträge).", "begruendung");
        LocalDate neu = fristende(LocalDate.parse(t(a, "eingang")), 3);
        a.putObject("verlaengert").put("am", zeit.jetztIso()).put("von", b.vollerName()).put("begruendung", grund).put("bis", neu.toString());
        a.put("frist", neu.toString()).put("status", IN_BEARBEITUNG);
        verlauf(a, "Frist verlängert bis " + Datum.format(neu) + ": " + grund + " – Person bis " + Datum.format(urspruenglich) + " über die Verlängerung und die Gründe informieren",
                b.vollerName());
        repo.anfrageSpeichern(a);
        revision.revisionEintragen(OBJEKT, id, "VERLAENGERT", b, "Frist verlängert bis " + Datum.format(neu), null);
        return detail(id, b);
    }

    /**
     * Abschließen: {@code UMSETZEN} (bei Löschung, Einschränkung und Widerspruch setzen die Fachmodule um; was aus Rechtsgründen
     * bleibt, steht mit Begründung im Ergebnis – dann „teilweise“) oder {@code ABLEHNEN} mit Begründung.
     */
    @Transactional
    public ObjectNode abschliessen(String id, JsonNode eingabe, Benutzer b) {
        ObjectNode a = bearbeitbar(id);
        JsonNode d = eingabe == null ? json.createObjectNode() : eingabe;
        String entscheidung = t(d, "entscheidung");
        if (!List.of("UMSETZEN", "ABLEHNEN").contains(entscheidung)) throw new ApiFehler(400, "Bitte wählen Sie die Entscheidung.", "entscheidung");
        String grund = text(d, "begruendung", MAX_TEXT, "Die Begründung");
        boolean ablehnen = "ABLEHNEN".equals(entscheidung);
        if (ablehnen && grund.length() < MIN_BEGRUENDUNG) throw new ApiFehler(400, "Bitte begründen Sie die Ablehnung.", "begruendung");
        if (!ablehnen && !a.path("identitaet").path("geprueft").asBoolean(false)) {
            throw new ApiFehler(409, "Bitte prüfen Sie zuerst die Identität der Person (Art. 12 Abs. 6 DSGVO).", null, "IDENTITAET");
        }
        String art = t(a, "art");
        String kundenId = t(a, "kundenId");
        ObjectNode erg = json.createObjectNode();
        ArrayNode massnahmen = erg.putArray("massnahmen");
        ArrayNode bleibt = erg.putArray("bleibt");
        String ergebnis = ablehnen ? "ABGELEHNT" : "UMGESETZT";
        if (!ablehnen) {
            List<Kundenauskunft.Bereich> bereiche = bereiche(kundenId);
            switch (art) {
                case "AUSKUNFT", "DATENUEBERTRAGBARKEIT" -> massnahmen.add((art.equals("AUSKUNFT") ? "Auskunft" : "Datenkopie") + " erteilt: "
                        + String.join(", ", bereiche.stream().map(Kundenauskunft.Bereich::titel).toList()));
                case "BERICHTIGUNG" -> massnahmen.add("Berichtigung an die Fachabteilung übergeben");
                default -> {
                    for (Kundenauskunft m : module) for (String s : m.umsetzen(kundenId, art, id, b)) massnahmen.add(s);
                    if ("LOESCHUNG".equals(art)) {
                        for (Kundenauskunft.Bereich x : bereiche) {
                            if (!x.loeschbar()) bleibt.addObject().put("bereich", x.titel()).put("begruendung", x.loeschhinweis());
                        }
                        if (!bleibt.isEmpty()) ergebnis = "TEILWEISE";
                    }
                }
            }
        }
        erg.put("ergebnis", ergebnis).put("begruendung", grund).put("am", zeit.jetztIso()).put("von", b.vollerName());
        a.set("ergebnis", erg);
        a.put("status", ablehnen ? ABGELEHNT : ERLEDIGT).put("abgeschlossen", zeit.heute().toString());
        String satz = ablehnen ? "Abgelehnt: " + grund : "Abgeschlossen (" + ("TEILWEISE".equals(ergebnis) ? "teilweise umgesetzt" : "umgesetzt") + ")";
        verlauf(a, satz, b.vollerName());
        repo.anfrageSpeichern(a);
        revision.revisionEintragen(OBJEKT, id, ablehnen ? "ABGELEHNT" : "ABGESCHLOSSEN", b, ARTEN.get(art) + ": " + satz,
                json.createObjectNode().put("massnahmen", massnahmen.size()).put("verspaetet", zeit.heute().isAfter(LocalDate.parse(t(a, "frist")))));
        return detail(id, b);
    }

    // ------------------------------------------------------------------ Antwortschreiben

    /** Antwort an die Person als PDF – bei Auskunft mit allen Angaben nach Art. 15 Abs. 1 DSGVO. */
    @Transactional
    public byte[] schreiben(String id, Benutzer b) {
        ObjectNode a = anfrage(id);
        if (!a.path("identitaet").path("geprueft").asBoolean(false)) {
            throw new ApiFehler(409, "Das Schreiben gibt es erst nach der Identitätsprüfung.", null, "IDENTITAET");
        }
        String art = t(a, "art");
        List<String> z = new ArrayList<>();
        z.add("An: " + t(a, "name") + " (" + t(a, "kundenId") + ")");
        z.add("Ihre Anfrage vom " + Datum.format(t(a, "eingang")) + ": " + ARTEN.get(art) + " – Zeichen " + id);
        z.add("Datum: " + Datum.format(zeit.heute()));
        z.add("");
        JsonNode erg = a.path("ergebnis");
        if ("AUSKUNFT".equals(art) || "DATENUEBERTRAGBARKEIT".equals(art) || erg.isMissingNode()) {
            z.add("Wir verarbeiten folgende Daten zu Ihrer Person:");
            for (Kundenauskunft.Bereich x : bereiche(t(a, "kundenId"))) {
                z.add("");
                z.add(x.titel().toUpperCase(Locale.GERMANY));
                for (String e : x.eintraege()) z.add("  - " + e);
                z.add("  Zweck: " + x.zweck());
                z.add("  Rechtsgrundlage: " + x.rechtsgrundlage());
                z.add("  Empfänger: " + x.empfaenger());
                z.add("  Speicherdauer: " + x.speicherdauer());
                z.add("  Herkunft: " + x.herkunft());
            }
            z.add("");
            z.add("Inhalte zu Leistungen (z. B. Anträge, Bescheide, Gesundheitsdaten) senden wir Ihnen gesondert durch die Fachabteilung;"
                    + " in der Online-Geschäftsstelle können Sie sie jederzeit selbst einsehen und als Datenkopie herunterladen.");
            z.add("Eine ausschließlich automatisierte Entscheidung nach Art. 22 DSGVO findet nicht statt; Vorschläge der KI-Assistenz prüft immer ein Mensch.");
        }
        if (!erg.isMissingNode()) {
            z.add("");
            String e = t(erg, "ergebnis");
            z.add("ERGEBNIS: " + ("ABGELEHNT".equals(e) ? "Wir können Ihrem Antrag nicht entsprechen." : "TEILWEISE".equals(e) ? "Wir haben Ihrem Antrag teilweise entsprochen."
                    : "Wir haben Ihrem Antrag entsprochen."));
            for (JsonNode m : erg.path("massnahmen")) z.add("  - " + m.asString());
            for (JsonNode x : erg.path("bleibt")) z.add("  - Gespeichert bleibt: " + t(x, "bereich") + " – " + t(x, "begruendung"));
            if (!t(erg, "begruendung").isEmpty()) z.add("  Begründung: " + t(erg, "begruendung"));
        }
        z.add("");
        z.add("Ihre Rechte: Auskunft (Art. 15), Berichtigung (Art. 16), Löschung (Art. 17), Einschränkung (Art. 18), Datenübertragbarkeit (Art. 20)"
                + " und Widerspruch (Art. 21 DSGVO), jeweils mit den Besonderheiten der §§ 82 bis 84 SGB X.");
        z.add("Beschwerderecht (Art. 77 DSGVO): " + AUFSICHT + ".");
        z.add("Kontakt Datenschutz: " + b.vollerName() + ", Datenschutz der VitaPlus Krankenkasse.");
        revision.revisionEintragen(OBJEKT, id, "SCHREIBEN", b, "Antwortschreiben erzeugt", null);
        return PdfSchreiber.erzeugen("Datenschutz – " + ARTEN.get(art), z);
    }

    // ------------------------------------------------------------------ Startdaten

    /** Beispielanfragen für den Demo-Bestand; Datumsangaben relativ zu heute. */
    @Transactional
    public void startdatenLaden(JsonNode anfragen) {
        for (JsonNode x : anfragen) {
            ObjectNode a = (ObjectNode) x.deepCopy();
            LocalDate eingang = LocalDate.parse(t(a, "eingang"));
            a.put("id", repo.naechsteNummer(eingang.getYear()));
            name(t(a, "kundenId")).ifPresent(n -> a.put("name", n));
            if (!a.has("name")) continue;
            a.put("frist", fristende(eingang, 1).toString()).put("fristUrspruenglich", fristende(eingang, 1).toString()).put("artErkannt", a.path("artErkannt").asBoolean(false))
                    .put("leistungsbezug", false).put("erfasst", eingang + "T09:00:00").put("text", t(a, "text"));
            if (!a.has("verlauf")) a.putArray("verlauf").addObject().put("zeitpunkt", eingang + "T09:00:00").put("von", t(a, "erfasstVon")).put("text", "Anfrage erfasst");
            if (!a.has("status")) a.put("status", EINGEGANGEN);
            repo.anfrageSpeichern(a);
        }
    }
}
