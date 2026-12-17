package de.vitaplus.marketing;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.Kalender;
import de.vitaplus.gemeinsam.Pruefregeln;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.gesundheit.Gesundheitsangebote;
import de.vitaplus.kommunikation.Benachrichtigungen;
import de.vitaplus.kommunikation.Versand;
import de.vitaplus.konto.Einwilligungen;
import de.vitaplus.marketing.Zielgruppen.Person;
import de.vitaplus.marketing.internal.MarketingRepository;
import de.vitaplus.vertrieb.Partnerverwaltung;
import de.vitaplus.vertrieb.Vertriebstrichter;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Marketing Automation (Modul 5): Kampagnen mit Freigabe durch Compliance, Vorlagen, Kommunikationsstrecken, Versand je Kanal mit
 * Prüfung von Einwilligung bzw. Widerspruch zum Versandzeitpunkt, Reaktionen (Klick, Abmeldung, Zielaktion, Antwort) und
 * Erfolgsmessung ab {@link Marketingregeln#MIN_AUSWERTUNG} Empfängerinnen und Empfängern. Zeitgesteuerte Sendungen (geplante
 * Kampagnen, Streckenschritte) werden beim Aufruf der Marketingübersicht ausgeführt – der kostenlose Betrieb hat keinen Zeitplaner.
 */
@Service
public class Marketing {

    private static final String KAMPAGNE = "KAMPAGNE", STRECKE = "STRECKE", VORLAGE = "VORLAGE", WIDERSPRUCH = "WERBEWIDERSPRUCH";

    private final MarketingRepository repo;
    private final Zielgruppen zielgruppen;
    private final Versand versand;
    private final Benachrichtigungen benachrichtigungen;
    private final Einwilligungen einwilligungen;
    private final Vertriebstrichter trichter;
    private final Gesundheitsangebote angebote;
    private final Partnerverwaltung revision;
    private final Zeit zeit;
    private final JsonMapper json;
    private final String frontendUrl;

    public Marketing(MarketingRepository repo, Zielgruppen zielgruppen, Versand versand, Benachrichtigungen benachrichtigungen, Einwilligungen einwilligungen,
                     Vertriebstrichter trichter, Gesundheitsangebote angebote, Partnerverwaltung revision, Zeit zeit, JsonMapper json,
                     @Value("${vitaplus.email.frontend-url:}") String frontendUrl) {
        this.repo = repo;
        this.zielgruppen = zielgruppen;
        this.versand = versand;
        this.benachrichtigungen = benachrichtigungen;
        this.einwilligungen = einwilligungen;
        this.trichter = trichter;
        this.angebote = angebote;
        this.revision = revision;
        this.zeit = zeit;
        this.json = json;
        this.frontendUrl = frontendUrl.strip().replaceAll("/+$", "");
    }

    private static String t(JsonNode n, String f) {
        JsonNode x = n.path(f);
        return x.isString() ? x.asString().strip() : "";
    }

    private static LocalDate tag(String iso) {
        return iso == null || iso.length() < 10 ? null : LocalDate.parse(iso.substring(0, 10));
    }

    private static ObjectNode wer(ObjectNode o, String feld, Benutzer b, String jetzt) {
        return o.putObject(feld).put("id", b.id).put("name", b.vollerName()).put("am", jetzt);
    }

    private void protokoll(String objekt, String id, String aktion, Benutzer b, String text) {
        revision.revisionEintragen(objekt, id, aktion, b, text, null);
    }

    private static void nurMarketing(Benutzer b) {
        if (!Marketingregeln.marketing(b)) throw new ApiFehler(403, "Diese Aktion ist dem Marketing vorbehalten.", null, "NUR_MARKETING");
    }

    private static void nurCompliance(Benutzer b) {
        if (!Marketingregeln.compliance(b)) throw new ApiFehler(403, "Die Freigabe erteilt Compliance.", null, "NUR_COMPLIANCE");
    }

    // ------------------------------------------------------------------ Kataloge

    public ObjectNode kataloge() {
        ObjectNode o = json.createObjectNode();
        o.set("zwecke", json.valueToTree(Marketingregeln.ZWECKE));
        o.set("kanaele", json.valueToTree(Marketingregeln.KANAELE));
        o.set("personenkreise", json.valueToTree(Marketingregeln.PERSONENKREISE));
        o.set("beschaeftigung", json.valueToTree(Marketingregeln.BESCHAEFTIGUNG));
        o.set("bonus", json.valueToTree(Marketingregeln.BONUS));
        o.set("bundeslaender", json.valueToTree(new java.util.TreeMap<>(Kalender.LAENDER)));
        o.set("zielgruppen", json.valueToTree(Marketingregeln.ZIELGRUPPEN));
        o.set("zielaktionen", json.valueToTree(Marketingregeln.ZIELAKTIONEN));
        o.set("linkziele", json.valueToTree(Marketingregeln.LINKZIELE));
        o.set("status", json.valueToTree(Marketingregeln.STATUS));
        o.set("streckenstatus", json.valueToTree(Marketingregeln.STRECKENSTATUS));
        o.set("ausloeser", json.valueToTree(Marketingregeln.AUSLOESER));
        o.set("ausschlussgruende", json.valueToTree(Marketingregeln.AUSSCHLUSSGRUENDE));
        o.set("platzhalter", json.valueToTree(Marketingregeln.PLATZHALTER));
        o.put("maxKontakte", Marketingregeln.MAX_KONTAKTE).put("kontaktTage", Marketingregeln.KONTAKT_TAGE)
                .put("minAuswertung", Marketingregeln.MIN_AUSWERTUNG).put("minAntworten", Marketingregeln.MIN_ANTWORTEN)
                .put("aufbewahrungMonate", Marketingregeln.AUFBEWAHRUNG_MONATE);
        return o;
    }

    // ------------------------------------------------------------------ Inhalt (Vorlage, Kampagne, Streckenschritt)

    /** Prüft Zweck, Kanal und Inhalt; liefert eine bereinigte Kopie. */
    private ObjectNode inhalt(JsonNode e, String personenkreis) {
        List<String[]> f = new ArrayList<>();
        ObjectNode o = json.createObjectNode();
        String zweck = t(e, "zweck"), kanal = t(e, "kanal");
        if (!Marketingregeln.ZWECKE.containsKey(zweck)) f.add(new String[]{"zweck", "Bitte wählen Sie den Zweck."});
        if (!Marketingregeln.KANAELE.containsKey(kanal)) f.add(new String[]{"kanal", "Bitte wählen Sie den Kanal."});
        String betreff = t(e, "betreff"), text = e.path("text").isString() ? e.path("text").asString().strip() : "";
        if (betreff.isEmpty()) f.add(new String[]{"betreff", "PUSH".equals(kanal) ? "Bitte geben Sie den Titel der Mitteilung an." : "Bitte geben Sie den Betreff an."});
        else if (betreff.length() > Marketingregeln.MAX_BETREFF) f.add(new String[]{"betreff", "Der Betreff ist zu lang (höchstens " + Marketingregeln.MAX_BETREFF + " Zeichen)."});
        int max = "PUSH".equals(kanal) ? Marketingregeln.MAX_PUSH_TEXT : Marketingregeln.MAX_TEXT;
        if (text.isEmpty()) f.add(new String[]{"text", "Bitte geben Sie den Text an."});
        else if (text.length() > max) f.add(new String[]{"text", "Der Text ist zu lang (höchstens " + max + " Zeichen" + ("PUSH".equals(kanal) ? " für eine App-Mitteilung" : "") + ")."});
        List<String> unbekannt = new ArrayList<>(Marketingregeln.unbekanntePlatzhalter(betreff));
        unbekannt.addAll(Marketingregeln.unbekanntePlatzhalter(text));
        if (!unbekannt.isEmpty()) f.add(new String[]{"text", "Unbekannter Platzhalter: " + String.join(", ", unbekannt) + ". Möglich sind {anrede}, {vorname}, {nachname}."});
        String ziel = t(e, "linkZiel"), linkText = t(e, "linkText");
        if ("BEFRAGUNG".equals(zweck)) {
            String frage = t(e, "frage");
            if (frage.isEmpty()) f.add(new String[]{"frage", "Bitte geben Sie die Frage der Befragung an."});
            else if (frage.length() > 200) f.add(new String[]{"frage", "Die Frage ist zu lang (höchstens 200 Zeichen)."});
            o.put("frage", frage);
            o.put("linkText", linkText.isEmpty() ? "Zur Befragung" : linkText);
        } else if (!ziel.isEmpty()) {
            if (!Marketingregeln.LINKZIELE.containsKey(ziel)) f.add(new String[]{"linkZiel", "Bitte wählen Sie ein Linkziel aus der Liste."});
            o.put("linkZiel", ziel).put("linkText", linkText.isEmpty() ? Marketingregeln.LINKZIELE.getOrDefault(ziel, "Mehr erfahren") : linkText);
        }
        if (personenkreis != null && f.isEmpty()) {
            if ("INTERESSENTEN".equals(personenkreis)) {
                if (!"WERBUNG".equals(zweck)) f.add(new String[]{"zweck", "Interessentinnen und Interessenten erhalten nur Werbung mit ihrer Einwilligung."});
                else if (!"EMAIL".equals(kanal)) f.add(new String[]{"kanal", "Interessentinnen und Interessenten sind nur per E-Mail erreichbar (Einwilligung aus dem Vertrieb)."});
            }
        }
        if (!f.isEmpty()) throw new ApiFehler(400, f.getFirst()[1], f.getFirst()[0], "VALIDIERUNG",
                f.stream().map(x -> Map.of("feld", x[0], "meldung", x[1])).toList());
        o.put("zweck", zweck).put("kanal", kanal).put("betreff", betreff).put("text", text);
        return o;
    }

    private static String name(JsonNode e) {
        String n = t(e, "name");
        if (n.isEmpty()) throw new ApiFehler(400, "Bitte geben Sie einen Namen an.", "name");
        if (n.length() > Marketingregeln.MAX_NAME) throw new ApiFehler(400, "Der Name ist zu lang.", "name");
        return n;
    }

    // ------------------------------------------------------------------ Vorlagen

    public List<ObjectNode> vorlagen() {
        return repo.vorlagen();
    }

    @Transactional
    public ObjectNode vorlageAnlegen(JsonNode e, Benutzer b) {
        nurMarketing(b);
        ObjectNode v = inhalt(e, null);
        String id = String.format("VL-%03d", repo.anzahlVorlagen() + 1);
        while (repo.vorlage(id).isPresent()) id = "VL-" + Ids.zufall(5);
        v.put("id", id).put("name", name(e)).put("aktiv", true);
        wer(v, "geaendert", b, zeit.jetztIso());
        repo.vorlageSpeichern(v);
        protokoll(VORLAGE, id, "ANGELEGT", b, "Vorlage „" + v.path("name").asString() + "“ angelegt");
        return v;
    }

    @Transactional
    public ObjectNode vorlageAendern(String id, JsonNode e, Benutzer b) {
        nurMarketing(b);
        ObjectNode alt = repo.vorlage(id).orElseThrow(() -> new ApiFehler(404, "Vorlage nicht gefunden."));
        ObjectNode v = inhalt(e, null);
        v.put("id", id).put("name", name(e)).put("aktiv", e.path("aktiv").asBoolean(alt.path("aktiv").asBoolean(true)));
        wer(v, "geaendert", b, zeit.jetztIso());
        repo.vorlageSpeichern(v);
        protokoll(VORLAGE, id, "GEAENDERT", b, "Vorlage „" + v.path("name").asString() + "“ geändert");
        return v;
    }

    // ------------------------------------------------------------------ Zielgruppe, Vorschau

    private record Auswahl(int treffer, List<Person> erreichbar, Map<String, Integer> gruende) {
    }

    /** Marketingsendungen je Person in den letzten {@link Marketingregeln#KONTAKT_TAGE} Tagen */
    private Map<String, Long> kontakte() {
        String ab = zeit.heute().minusDays(Marketingregeln.KONTAKT_TAGE).toString();
        Map<String, Long> m = new HashMap<>();
        for (ObjectNode v : repo.versandAlle()) if (t(v, "am").compareTo(ab) >= 0) m.merge(t(v, "kundenId"), 1L, Long::sum);
        return m;
    }

    private Auswahl auswaehlen(String zweck, String kanal, JsonNode zielgruppe, Map<String, Long> kontakte) {
        List<Person> treffer = zielgruppen.treffer(zielgruppe, zeit.heute());
        List<Person> erreichbar = new ArrayList<>();
        Map<String, Integer> gruende = Zielgruppen.gruende();
        for (Person p : treffer) {
            Optional<String> grund = zielgruppen.ausschluss(p, zweck, kanal, kontakte.getOrDefault(p.kundenId(), 0L));
            if (grund.isPresent()) gruende.merge(grund.get(), 1, Integer::sum);
            else erreichbar.add(p);
        }
        return new Auswahl(treffer.size(), erreichbar, gruende);
    }

    private ObjectNode zaehlung(Auswahl a) {
        ObjectNode o = json.createObjectNode();
        o.put("treffer", a.treffer()).put("erreichbar", a.erreichbar().size());
        o.set("ausgeschlossen", json.valueToTree(a.gruende()));
        return o;
    }

    /** Vorschau einer Zielgruppe: nur Anzahlen mit Gründen, keine Personen. */
    public ObjectNode vorschau(JsonNode e) {
        ObjectNode z = zielgruppen.pruefen(e.path("zielgruppe"));
        String zweck = t(e, "zweck"), kanal = t(e, "kanal");
        if (!Marketingregeln.ZWECKE.containsKey(zweck)) throw new ApiFehler(400, "Bitte wählen Sie den Zweck.", "zweck");
        if (!Marketingregeln.KANAELE.containsKey(kanal)) throw new ApiFehler(400, "Bitte wählen Sie den Kanal.", "kanal");
        return zaehlung(auswaehlen(zweck, kanal, z, kontakte()));
    }

    // ------------------------------------------------------------------ Kampagnen

    private ObjectNode kampagneOderFehler(String id) {
        return repo.kampagne(id).orElseThrow(() -> new ApiFehler(404, "Kampagne nicht gefunden."));
    }

    private ObjectNode kampagneEingabe(ObjectNode k, JsonNode e) {
        ObjectNode z = zielgruppen.pruefen(e.path("zielgruppe"));
        String kreis = t(z, "personenkreis");
        ObjectNode i = inhalt(e, kreis);
        String aktion = t(e, "zielaktion");
        if (aktion.isEmpty()) aktion = "BEFRAGUNG".equals(t(i, "zweck")) ? "ANTWORT" : "KEINE";
        if (!Marketingregeln.ZIELAKTIONEN.containsKey(aktion)) throw new ApiFehler(400, "Bitte wählen Sie die Zielaktion.", "zielaktion");
        if ("ANTWORT".equals(aktion) != "BEFRAGUNG".equals(t(i, "zweck"))) {
            throw new ApiFehler(400, "„Antwort auf die Befragung“ ist die Zielaktion von Befragungen – und nur von diesen.", "zielaktion");
        }
        if ("MITGLIEDSCHAFT".equals(aktion) && !"INTERESSENTEN".equals(kreis)) throw new ApiFehler(400, "Die Zielaktion Mitgliedsantrag gibt es nur bei Interessenten.", "zielaktion");
        if (List.of("BONUS_ANMELDUNG", "KURSBUCHUNG").contains(aktion) && !"VERSICHERTE".equals(kreis)) {
            throw new ApiFehler(400, "Diese Zielaktion gibt es nur bei Versicherten.", "zielaktion");
        }
        String geplant = t(e, "geplantAm");
        if (!geplant.isEmpty()) {
            Optional<LocalDate> d = Pruefregeln.datum(geplant);
            if (d.isEmpty() || d.get().isBefore(zeit.heute())) throw new ApiFehler(400, "Bitte wählen Sie einen Versandtag ab heute.", "geplantAm");
            if (d.get().isAfter(zeit.heute().plusYears(1))) throw new ApiFehler(400, "Kampagnen werden höchstens ein Jahr im Voraus geplant.", "geplantAm");
        }
        String ziel = t(e, "ziel");
        if (ziel.length() > 500) throw new ApiFehler(400, "Die Zielbeschreibung ist zu lang.", "ziel");
        k.put("name", name(e)).put("ziel", ziel);
        k.setAll(i);
        if (!i.has("linkZiel")) k.remove("linkZiel");
        if (!i.has("frage")) k.remove("frage");
        if (!i.has("linkText")) k.remove("linkText");
        k.put("zielaktion", aktion);
        if (geplant.isEmpty()) k.remove("geplantAm");
        else k.put("geplantAm", geplant);
        k.set("zielgruppe", z);
        String vorlage = t(e, "vorlageId");
        if (!vorlage.isEmpty() && repo.vorlage(vorlage).isPresent()) k.put("vorlageId", vorlage);
        else k.remove("vorlageId");
        return k;
    }

    /** Liste aller Kampagnen (vorher fällige Sendungen ausführen) */
    @Transactional
    public List<ObjectNode> kampagnen() {
        ausfuehren();
        List<ObjectNode> l = new ArrayList<>(repo.kampagnen());
        l.sort(Comparator.comparing((ObjectNode k) -> t(k.path("angelegt"), "am")).reversed());
        return l;
    }

    @Transactional
    public ObjectNode kampagne(String id) {
        ObjectNode k = kampagneOderFehler(id).deepCopy();
        if ("VERSANDT".equals(t(k, "status"))) {
            k.set("auswertung", auswertung(id, t(k, "zweck")));
        } else if (!"ABGEBROCHEN".equals(t(k, "status"))) {
            k.set("vorschau", zaehlung(auswaehlen(t(k, "zweck"), t(k, "kanal"), k.path("zielgruppe"), kontakte())));
        }
        return k;
    }

    @Transactional
    public ObjectNode anlegen(JsonNode e, Benutzer b) {
        nurMarketing(b);
        int jahr = zeit.heute().getYear();
        ObjectNode k = kampagneEingabe(json.createObjectNode(), e);
        long n = repo.kampagnenImJahr(jahr) + 1;
        String id = String.format("KA-%d-%03d", jahr, n);
        while (repo.kampagne(id).isPresent()) id = String.format("KA-%d-%03d", jahr, ++n);
        k.put("id", id).put("status", "ENTWURF");
        wer(k, "angelegt", b, zeit.jetztIso());
        verlauf(k, "ANGELEGT", b, null);
        repo.kampagneSpeichern(k);
        protokoll(KAMPAGNE, id, "ANGELEGT", b, "Kampagne „" + t(k, "name") + "“ angelegt");
        return kampagne(id);
    }

    private void verlauf(ObjectNode k, String aktion, Benutzer b, String text) {
        ArrayNode a = k.has("verlauf") ? (ArrayNode) k.get("verlauf") : k.putArray("verlauf");
        ObjectNode v = a.addObject().put("am", zeit.jetztIso()).put("aktion", aktion).put("von", b == null ? "System" : b.vollerName());
        if (text != null) v.put("text", text);
    }

    private static void imStatus(ObjectNode k, String... erlaubt) {
        if (!List.of(erlaubt).contains(t(k, "status"))) {
            throw new ApiFehler(409, "Das ist im Status „" + Marketingregeln.STATUS.getOrDefault(t(k, "status"), t(k, "status")) + "“ nicht möglich.", null, "STATUS");
        }
    }

    @Transactional
    public ObjectNode aendern(String id, JsonNode e, Benutzer b) {
        nurMarketing(b);
        ObjectNode k = kampagneOderFehler(id);
        imStatus(k, "ENTWURF", "ZURUECKGEGEBEN");
        kampagneEingabe(k, e);
        verlauf(k, "GEAENDERT", b, null);
        repo.kampagneSpeichern(k);
        protokoll(KAMPAGNE, id, "GEAENDERT", b, "Kampagne „" + t(k, "name") + "“ geändert");
        return kampagne(id);
    }

    @Transactional
    public ObjectNode einreichen(String id, Benutzer b) {
        nurMarketing(b);
        ObjectNode k = kampagneOderFehler(id);
        imStatus(k, "ENTWURF", "ZURUECKGEGEBEN");
        Auswahl a = auswaehlen(t(k, "zweck"), t(k, "kanal"), k.path("zielgruppe"), Map.of());
        if (a.erreichbar().isEmpty()) {
            throw new ApiFehler(409, "Mit dieser Zielgruppe ist niemand erreichbar (Einwilligung, Widerspruch oder Kontaktdaten fehlen).", "zielgruppe", "NIEMAND_ERREICHBAR");
        }
        k.put("status", "EINGEREICHT");
        wer(k, "eingereicht", b, zeit.jetztIso());
        verlauf(k, "EINGEREICHT", b, null);
        repo.kampagneSpeichern(k);
        protokoll(KAMPAGNE, id, "EINGEREICHT", b, "Kampagne „" + t(k, "name") + "“ zur Freigabe eingereicht");
        return kampagne(id);
    }

    @Transactional
    public ObjectNode freigeben(String id, JsonNode e, Benutzer b) {
        nurCompliance(b);
        ObjectNode k = kampagneOderFehler(id);
        imStatus(k, "EINGEREICHT");
        String text = t(e, "text");
        if (text.length() > Marketingregeln.MAX_ANTWORTTEXT) throw new ApiFehler(400, "Die Anmerkung ist zu lang.", "text");
        k.put("status", "FREIGEGEBEN");
        ObjectNode f = wer(k, "freigabe", b, zeit.jetztIso());
        if (!text.isEmpty()) f.put("text", text);
        k.remove("rueckgabe");
        verlauf(k, "FREIGEGEBEN", b, text.isEmpty() ? null : text);
        repo.kampagneSpeichern(k);
        protokoll(KAMPAGNE, id, "FREIGEGEBEN", b, "Kampagne „" + t(k, "name") + "“ freigegeben" + (text.isEmpty() ? "" : ": " + text));
        ausfuehren();
        return kampagne(id);
    }

    @Transactional
    public ObjectNode zurueckgeben(String id, JsonNode e, Benutzer b) {
        nurCompliance(b);
        ObjectNode k = kampagneOderFehler(id);
        imStatus(k, "EINGEREICHT");
        String grund = t(e, "grund");
        if (grund.isEmpty()) throw new ApiFehler(400, "Bitte begründen Sie die Rückgabe.", "grund");
        if (grund.length() > Marketingregeln.MAX_ANTWORTTEXT) throw new ApiFehler(400, "Die Begründung ist zu lang.", "grund");
        k.put("status", "ZURUECKGEGEBEN");
        wer(k, "rueckgabe", b, zeit.jetztIso()).put("grund", grund);
        verlauf(k, "ZURUECKGEGEBEN", b, grund);
        repo.kampagneSpeichern(k);
        protokoll(KAMPAGNE, id, "ZURUECKGEGEBEN", b, "Kampagne „" + t(k, "name") + "“ zurückgegeben: " + grund);
        return kampagne(id);
    }

    @Transactional
    public ObjectNode versenden(String id, Benutzer b) {
        nurMarketing(b);
        ObjectNode k = kampagneOderFehler(id);
        imStatus(k, "FREIGEGEBEN");
        kampagneVersenden(k, b);
        return kampagne(id);
    }

    @Transactional
    public ObjectNode abbrechen(String id, Benutzer b) {
        nurMarketing(b);
        ObjectNode k = kampagneOderFehler(id);
        imStatus(k, "ENTWURF", "EINGEREICHT", "ZURUECKGEGEBEN", "FREIGEGEBEN");
        k.put("status", "ABGEBROCHEN");
        verlauf(k, "ABGEBROCHEN", b, null);
        repo.kampagneSpeichern(k);
        protokoll(KAMPAGNE, id, "ABGEBROCHEN", b, "Kampagne „" + t(k, "name") + "“ abgebrochen");
        return kampagne(id);
    }

    /** Versand an alle zum Versandzeitpunkt erreichbaren Personen; Einwilligung und Widerspruch werden jetzt erneut geprüft. */
    private void kampagneVersenden(ObjectNode k, Benutzer b) {
        Map<String, Long> kontakte = kontakte();
        Auswahl a = auswaehlen(t(k, "zweck"), t(k, "kanal"), k.path("zielgruppe"), kontakte);
        Set<String> schon = new HashSet<>();
        for (ObjectNode v : repo.versandZu(t(k, "id"))) schon.add(t(v, "kundenId"));
        int n = 0;
        for (Person p : a.erreichbar()) {
            if (!schon.add(p.kundenId())) continue;
            zustellen(p, k, t(k, "id"), KAMPAGNE, t(k, "name"), t(k, "zielaktion"));
            n++;
        }
        k.put("status", "VERSANDT");
        ObjectNode v = k.putObject("versand");
        v.put("am", zeit.jetztIso()).put("empfaenger", n).put("treffer", a.treffer());
        v.set("ausgeschlossen", json.valueToTree(a.gruende()));
        verlauf(k, "VERSANDT", b, n + " Empfänger/innen");
        repo.kampagneSpeichern(k);
        protokoll(KAMPAGNE, t(k, "id"), "VERSANDT", b, "Kampagne „" + t(k, "name") + "“ versandt an " + n + " Personen");
    }

    private String absolut(String pfad) {
        return frontendUrl.isEmpty() ? pfad : frontendUrl + pfad;
    }

    /** Eine Sendung an eine Person: Text mit Platzhaltern, Kampagnenlink und Abmeldemöglichkeit; Eintrag im Versandprotokoll. */
    private void zustellen(Person p, JsonNode inhalt, String quelleId, String quelleArt, String quelleName, String zielaktion) {
        String token = Ids.zufall(24);
        String kanal = t(inhalt, "kanal"), zweck = t(inhalt, "zweck");
        String betreff = Marketingregeln.einsetzen(t(inhalt, "betreff"), p.anrede(), p.vorname(), p.nachname());
        String text = Marketingregeln.einsetzen(inhalt.path("text").asString(""), p.anrede(), p.vorname(), p.nachname());
        boolean befragung = "BEFRAGUNG".equals(zweck);
        String linkZiel = befragung ? "/k/" + token + "/befragung" : inhalt.has("linkZiel") ? "/k/" + token : null;
        Versand.Link link = linkZiel == null ? null : new Versand.Link(t(inhalt, "linkText"), linkZiel);
        String abmelden = "/k/" + token + "/abmelden";
        String hinweis = switch (zweck) {
            case "WERBUNG" -> "Sie erhalten diese Nachricht, weil Sie in Werbung über diesen Weg eingewilligt haben.";
            case "BEFRAGUNG" -> "Sie erhalten diese Nachricht, weil Sie in Kundenbefragungen eingewilligt haben.";
            default -> "Sie erhalten diese Information als Mitglied der VitaPlus.";
        };
        String fuss = "\n\n" + hinweis + " Keine solchen Nachrichten mehr? Abmelden: " + absolut(abmelden);
        if ("PUSH".equals(kanal)) {
            benachrichtigungen.benachrichtigen(p.konto(), "ANGEBOT", betreff, text, linkZiel != null ? linkZiel : abmelden);
            versand.versenden(Versand.Kanal.PUSH, p.konto().vollerName(), betreff, text + fuss, link, p.konto().id, false);
        } else if ("BRIEF".equals(kanal)) {
            String t2 = link != null ? text + "\n\n" + link.text() + ": " + absolut(linkZiel) : text;
            versand.versenden(Versand.Kanal.BRIEF, p.anschrift(), betreff, t2 + fuss, null, p.konto() != null ? p.konto().id : null, false);
        } else {
            versand.versenden(Versand.Kanal.EMAIL, p.email(), betreff, text + fuss, link, p.konto() != null ? p.konto().id : null, false);
        }
        ObjectNode v = json.createObjectNode();
        LocalDate zustellung = "BRIEF".equals(kanal)
                ? Kalender.plusWerktage(zeit.heute(), Kalender.POSTLAUFZEIT_WERKTAGE, Kalender.ausPlz(p.plz()).orElse(Kalender.STANDARD)) : zeit.heute();
        v.put("id", Ids.neu("mv")).put("quelleId", quelleId).put("quelleArt", quelleArt).put("quelleName", quelleName).put("kundenId", p.kundenId())
                .put("zweck", zweck).put("kanal", kanal).put("betreff", betreff).put("am", zeit.jetztIso()).put("zustellungAm", zustellung.toString())
                .put("token", token).put("zielaktion", zielaktion == null ? "KEINE" : zielaktion).put("klicks", 0);
        if (inhalt.has("linkZiel") && !befragung) v.put("linkZiel", t(inhalt, "linkZiel"));
        repo.versandSpeichern(v);
    }

    // ------------------------------------------------------------------ Auswertung

    /** Ist die Zielaktion inzwischen erreicht? (einmal festgestellt, bleibt sie gespeichert) */
    private boolean zielaktion(ObjectNode v) {
        if (v.has("zielaktionAm")) return true;
        String z = t(v, "zielaktion");
        if ("KEINE".equals(z) || z.isEmpty()) return false;
        LocalDate am = tag(t(v, "am"));
        boolean erreicht = switch (z) {
            case "ANTWORT" -> v.has("beantwortetAm");
            case "MITGLIEDSCHAFT" -> t(v, "kundenId").startsWith(Zielgruppen.INTERESSENTEN)
                    && trichter.lead(t(v, "kundenId").substring(2)).map(l -> "GEWONNEN".equals(t(l, "status"))).orElse(false);
            case "BONUS_ANMELDUNG" -> zielgruppen.person(t(v, "kundenId")).map(p -> p.bonusSeit() != null && !p.bonusSeit().isBefore(am)).orElse(false);
            case "KURSBUCHUNG" -> zielgruppen.person(t(v, "kundenId")).map(p -> p.konto() != null && angebote.kursGebuchtSeit(p.konto().id, am)).orElse(false);
            default -> false;
        };
        if (erreicht) {
            v.put("zielaktionAm", zeit.jetztIso());
            repo.versandSpeichern(v);
        }
        return erreicht;
    }

    private static double quote(long teil, long ganz) {
        return ganz == 0 ? 0 : Math.round(teil * 1000.0 / ganz) / 10.0;
    }

    /** Zusammengefasste Reaktionen einer Kampagne bzw. eines Streckenschritts – erst ab 10 Empfängerinnen und Empfängern. */
    private ObjectNode auswertung(String quelleId, String zweck) {
        List<ObjectNode> l = repo.versandZu(quelleId);
        ObjectNode o = json.createObjectNode();
        o.put("empfaenger", l.size()).put("mindestens", Marketingregeln.MIN_AUSWERTUNG);
        if (l.size() < Marketingregeln.MIN_AUSWERTUNG) {
            o.put("zuWenige", true);
            return o;
        }
        String heute = zeit.heute().toString();
        long zugestellt = l.stream().filter(v -> t(v, "zustellungAm").compareTo(heute) <= 0).count();
        long geklickt = l.stream().filter(v -> v.path("klicks").asInt(0) > 0).count();
        long abgemeldet = l.stream().filter(v -> v.has("abgemeldetAm")).count();
        long ziel = l.stream().filter(this::zielaktion).count();
        o.put("zugestellt", zugestellt).put("geklickt", geklickt).put("klickquote", quote(geklickt, l.size())).put("abmeldungen", abgemeldet)
                .put("abmeldequote", quote(abgemeldet, l.size())).put("zielaktionen", ziel).put("zielquote", quote(ziel, l.size()));
        if ("BEFRAGUNG".equals(zweck)) {
            ObjectNode k = repo.kampagne(quelleId).orElse(null);
            ArrayNode antworten = k == null ? json.createArrayNode() : (ArrayNode) k.path("antworten");
            ObjectNode b = o.putObject("befragung");
            b.put("antworten", antworten.size()).put("mindestens", Marketingregeln.MIN_ANTWORTEN);
            if (antworten.size() >= Marketingregeln.MIN_ANTWORTEN) {
                int[] verteilung = new int[5];
                int summe = 0;
                ArrayNode texte = b.putArray("texte");
                for (JsonNode a : antworten) {
                    int s = a.path("sterne").asInt();
                    verteilung[s - 1]++;
                    summe += s;
                    if (!t(a, "text").isEmpty()) texte.add(t(a, "text"));
                }
                b.set("verteilung", json.valueToTree(verteilung));
                b.put("durchschnitt", Math.round(summe * 10.0 / antworten.size()) / 10.0);
            } else {
                b.put("zuWenige", true);
            }
        }
        return o;
    }

    // ------------------------------------------------------------------ Strecken

    public List<ObjectNode> strecken() {
        List<ObjectNode> l = new ArrayList<>();
        for (ObjectNode s : repo.strecken()) {
            ObjectNode x = s.deepCopy();
            ArrayNode schritte = (ArrayNode) x.path("schritte");
            for (int i = 0; i < schritte.size(); i++) {
                ObjectNode sc = (ObjectNode) schritte.get(i);
                repo.vorlage(t(sc, "vorlageId")).ifPresent(v -> sc.put("vorlageName", t(v, "name")).put("kanal", t(v, "kanal")).put("zweck", t(v, "zweck")));
                if (x.has("freigegebenerInhalt")) sc.set("auswertung", auswertung(t(x, "id") + "/" + (i + 1), null));
            }
            l.add(x);
        }
        return l;
    }

    private ObjectNode streckeOderFehler(String id) {
        return repo.strecke(id).orElseThrow(() -> new ApiFehler(404, "Strecke nicht gefunden."));
    }

    private static String kreis(String ausloeser) {
        return "NEUER_INTERESSENT".equals(ausloeser) ? "INTERESSENTEN" : "VERSICHERTE";
    }

    private ObjectNode streckeEingabe(ObjectNode s, JsonNode e) {
        String ausloeser = t(e, "ausloeser");
        if (!Marketingregeln.AUSLOESER.containsKey(ausloeser)) throw new ApiFehler(400, "Bitte wählen Sie den Auslöser.", "ausloeser");
        JsonNode schritte = e.path("schritte");
        if (!schritte.isArray() || schritte.isEmpty()) throw new ApiFehler(400, "Bitte legen Sie mindestens einen Schritt an.", "schritte");
        if (schritte.size() > Marketingregeln.MAX_SCHRITTE) throw new ApiFehler(400, "Höchstens " + Marketingregeln.MAX_SCHRITTE + " Schritte.", "schritte");
        ArrayNode a = json.createArrayNode();
        int vorher = -1;
        for (JsonNode x : schritte) {
            JsonNode tg = x.path("tag");
            if (!tg.isIntegralNumber() || tg.asInt() < 0 || tg.asInt() > Marketingregeln.MAX_TAG) {
                throw new ApiFehler(400, "Bitte geben Sie für jeden Schritt den Tag nach dem Auslöser an (0 bis " + Marketingregeln.MAX_TAG + ").", "schritte");
            }
            if (tg.asInt() <= vorher) throw new ApiFehler(400, "Die Schritte müssen zeitlich aufeinander folgen.", "schritte");
            vorher = tg.asInt();
            ObjectNode v = repo.vorlage(t(x, "vorlageId")).orElseThrow(() -> new ApiFehler(400, "Bitte wählen Sie für jeden Schritt eine Vorlage.", "schritte"));
            if (!v.path("aktiv").asBoolean(true)) throw new ApiFehler(400, "Die Vorlage „" + t(v, "name") + "“ ist nicht aktiv.", "schritte");
            inhalt(v, kreis(ausloeser));
            a.addObject().put("tag", tg.asInt()).put("vorlageId", t(v, "id"));
        }
        s.put("name", name(e)).put("ausloeser", ausloeser);
        s.set("schritte", a);
        return s;
    }

    @Transactional
    public ObjectNode streckeAnlegen(JsonNode e, Benutzer b) {
        nurMarketing(b);
        ObjectNode s = streckeEingabe(json.createObjectNode(), e);
        String id = String.format("ST-%03d", repo.anzahlStrecken() + 1);
        while (repo.strecke(id).isPresent()) id = "ST-" + Ids.zufall(5);
        s.put("id", id).put("status", "ENTWURF");
        wer(s, "angelegt", b, zeit.jetztIso());
        verlauf(s, "ANGELEGT", b, null);
        repo.streckeSpeichern(s);
        protokoll(STRECKE, id, "ANGELEGT", b, "Strecke „" + t(s, "name") + "“ angelegt");
        return s;
    }

    @Transactional
    public ObjectNode streckeAendern(String id, JsonNode e, Benutzer b) {
        nurMarketing(b);
        ObjectNode s = streckeOderFehler(id);
        if ("EINGEREICHT".equals(t(s, "status"))) throw new ApiFehler(409, "Die Strecke liegt Compliance zur Freigabe vor.", null, "STATUS");
        streckeEingabe(s, e);
        // Nach einer Änderung läuft die Strecke erst nach erneuter Freigabe; bis dahin ruht sie.
        s.put("status", "ENTWURF");
        verlauf(s, "GEAENDERT", b, null);
        repo.streckeSpeichern(s);
        protokoll(STRECKE, id, "GEAENDERT", b, "Strecke „" + t(s, "name") + "“ geändert");
        return s;
    }

    @Transactional
    public ObjectNode streckeEinreichen(String id, Benutzer b) {
        nurMarketing(b);
        ObjectNode s = streckeOderFehler(id);
        imStatus(s, "ENTWURF", "ZURUECKGEGEBEN");
        // Inhalte festschreiben: freigegeben wird genau, was später versandt wird
        ArrayNode inhalt = json.createArrayNode();
        for (JsonNode x : s.path("schritte")) {
            ObjectNode v = repo.vorlage(t(x, "vorlageId")).orElseThrow(() -> new ApiFehler(409, "Eine Vorlage der Strecke gibt es nicht mehr.", "schritte"));
            ObjectNode c = inhalt(v, kreis(t(s, "ausloeser")));
            c.put("tag", x.path("tag").asInt()).put("vorlageId", t(v, "id")).put("vorlageName", t(v, "name"));
            inhalt.add(c);
        }
        s.set("eingereichterInhalt", inhalt);
        s.put("status", "EINGEREICHT");
        wer(s, "eingereicht", b, zeit.jetztIso());
        verlauf(s, "EINGEREICHT", b, null);
        repo.streckeSpeichern(s);
        protokoll(STRECKE, id, "EINGEREICHT", b, "Strecke „" + t(s, "name") + "“ zur Freigabe eingereicht");
        return s;
    }

    @Transactional
    public ObjectNode streckeFreigeben(String id, JsonNode e, Benutzer b) {
        nurCompliance(b);
        ObjectNode s = streckeOderFehler(id);
        imStatus(s, "EINGEREICHT");
        String text = t(e, "text");
        if (text.length() > Marketingregeln.MAX_ANTWORTTEXT) throw new ApiFehler(400, "Die Anmerkung ist zu lang.", "text");
        s.set("freigegebenerInhalt", s.get("eingereichterInhalt"));
        s.remove("eingereichterInhalt");
        s.put("status", "AKTIV").put("aktivSeit", zeit.heute().toString());
        ObjectNode f = wer(s, "freigabe", b, zeit.jetztIso());
        if (!text.isEmpty()) f.put("text", text);
        s.remove("rueckgabe");
        verlauf(s, "FREIGEGEBEN", b, text.isEmpty() ? null : text);
        repo.streckeSpeichern(s);
        protokoll(STRECKE, id, "FREIGEGEBEN", b, "Strecke „" + t(s, "name") + "“ freigegeben und aktiviert");
        return s;
    }

    @Transactional
    public ObjectNode streckeZurueckgeben(String id, JsonNode e, Benutzer b) {
        nurCompliance(b);
        ObjectNode s = streckeOderFehler(id);
        imStatus(s, "EINGEREICHT");
        String grund = t(e, "grund");
        if (grund.isEmpty()) throw new ApiFehler(400, "Bitte begründen Sie die Rückgabe.", "grund");
        if (grund.length() > Marketingregeln.MAX_ANTWORTTEXT) throw new ApiFehler(400, "Die Begründung ist zu lang.", "grund");
        s.remove("eingereichterInhalt");
        s.put("status", "ZURUECKGEGEBEN");
        wer(s, "rueckgabe", b, zeit.jetztIso()).put("grund", grund);
        verlauf(s, "ZURUECKGEGEBEN", b, grund);
        repo.streckeSpeichern(s);
        protokoll(STRECKE, id, "ZURUECKGEGEBEN", b, "Strecke „" + t(s, "name") + "“ zurückgegeben: " + grund);
        return s;
    }

    @Transactional
    public ObjectNode streckePausieren(String id, boolean pausieren, Benutzer b) {
        nurMarketing(b);
        ObjectNode s = streckeOderFehler(id);
        imStatus(s, pausieren ? "AKTIV" : "PAUSIERT");
        s.put("status", pausieren ? "PAUSIERT" : "AKTIV");
        if (!pausieren) s.put("aktivSeit", zeit.heute().toString());
        verlauf(s, pausieren ? "PAUSIERT" : "FORTGESETZT", b, null);
        repo.streckeSpeichern(s);
        protokoll(STRECKE, id, pausieren ? "PAUSIERT" : "FORTGESETZT", b, "Strecke „" + t(s, "name") + "“ " + (pausieren ? "pausiert" : "fortgesetzt"));
        return s;
    }

    private static LocalDate ausloesetag(Person p, String ausloeser) {
        return switch (ausloeser) {
            case "NEUES_MITGLIED" -> p.mitgliedSeit();
            case "NEUER_INTERESSENT" -> p.leadSeit();
            case "BONUS_TEILNAHME" -> p.bonusSeit();
            default -> null;
        };
    }

    // ------------------------------------------------------------------ Ausführung

    /**
     * Fällige Sendungen: freigegebene Kampagnen mit erreichtem Versandtag, fällige Schritte aktiver Strecken (nur Auslöser ab
     * Aktivierung, höchstens {@link Marketingregeln#NACHHOLTAGE} Tage nachgeholt); Löschfrist des Versandprotokolls.
     */
    @Transactional
    public void ausfuehren() {
        LocalDate heute = zeit.heute();
        repo.versandLoeschenVor(heute.minusMonths(Marketingregeln.AUFBEWAHRUNG_MONATE).toString());
        for (ObjectNode k : repo.kampagnen()) {
            if ("FREIGEGEBEN".equals(t(k, "status")) && !t(k, "geplantAm").isEmpty() && t(k, "geplantAm").compareTo(heute.toString()) <= 0) {
                kampagneVersenden(k, null);
            }
        }
        Map<String, Long> kontakte = null;
        for (ObjectNode s : repo.strecken()) {
            if (!"AKTIV".equals(t(s, "status"))) continue;
            LocalDate aktivSeit = tag(t(s, "aktivSeit"));
            String ausloeser = t(s, "ausloeser");
            JsonNode inhalt = s.path("freigegebenerInhalt");
            List<Person> personen = zielgruppen.personen(kreis(ausloeser));
            for (int i = 0; i < inhalt.size(); i++) {
                JsonNode schritt = inhalt.get(i);
                String quelleId = t(s, "id") + "/" + (i + 1);
                Set<String> schon = new HashSet<>();
                for (ObjectNode v : repo.versandZu(quelleId)) schon.add(t(v, "kundenId"));
                for (Person p : personen) {
                    LocalDate start = ausloesetag(p, ausloeser);
                    if (start == null || start.isBefore(aktivSeit) || schon.contains(p.kundenId())) continue;
                    LocalDate faellig = start.plusDays(schritt.path("tag").asInt());
                    if (faellig.isAfter(heute) || faellig.isBefore(heute.minusDays(Marketingregeln.NACHHOLTAGE))) continue;
                    if (kontakte == null) kontakte = kontakte();
                    if (zielgruppen.ausschluss(p, t(schritt, "zweck"), t(schritt, "kanal"), kontakte.getOrDefault(p.kundenId(), 0L)).isPresent()) continue;
                    zustellen(p, schritt, quelleId, STRECKE, t(s, "name") + " – Schritt " + (i + 1), null);
                    kontakte.merge(p.kundenId(), 1L, Long::sum);
                    schon.add(p.kundenId());
                }
            }
        }
    }

    // ------------------------------------------------------------------ Einwilligungen und Abmeldungen (Übersicht, nur Anzahlen)

    public ObjectNode einwilligungsuebersicht() {
        ObjectNode o = json.createObjectNode();
        List<Person> versicherte = zielgruppen.personen("VERSICHERTE");
        List<Person> konten = versicherte.stream().filter(p -> p.konto() != null).toList();
        o.put("versicherte", versicherte.size()).put("mitKonto", konten.size());
        ObjectNode e = o.putObject("einwilligungen");
        for (String code : List.of("WERBUNG_EMAIL", "WERBUNG_POST", "WERBUNG_PUSH", "KUNDENBEFRAGUNG")) {
            e.put(code, konten.stream().filter(p -> einwilligungen.erteilt(p.konto().id, code)).count());
        }
        Set<String> kreis = new HashSet<>();
        for (Person p : versicherte) kreis.add(p.kundenId());
        o.put("widersprueche", repo.widersprueche().stream().filter(w -> w.path("aktiv").asBoolean(false) && kreis.contains(t(w, "kundenId"))).count());
        List<Person> interessenten = zielgruppen.personen("INTERESSENTEN");
        o.put("interessenten", interessenten.size()).put("interessentenMitEinwilligung", interessenten.stream().filter(p -> "JA".equals(p.leadEinwilligung())).count());
        Map<String, Long> abmeldungen = new LinkedHashMap<>();
        for (String k : Marketingregeln.KANAELE.keySet()) abmeldungen.put(k, 0L);
        String ab = zeit.heute().minusDays(90).toString();
        for (ObjectNode v : repo.versandAlle()) if (t(v, "abgemeldetAm").compareTo(ab) >= 0) abmeldungen.merge(t(v, "kanal"), 1L, Long::sum);
        o.set("abmeldungen90Tage", json.valueToTree(abmeldungen));
        return o;
    }

    // ------------------------------------------------------------------ Kampagnenlink (öffentlich, über das Token)

    private ObjectNode versandOderFehler(String token) {
        if (token == null || !token.matches("[A-Za-z0-9]{10,40}")) throw new ApiFehler(404, "Dieser Link ist ungültig oder abgelaufen.");
        return repo.versandMitToken(token).orElseThrow(() -> new ApiFehler(404, "Dieser Link ist ungültig oder abgelaufen."));
    }

    private String abmeldeText(ObjectNode v) {
        if (t(v, "kundenId").startsWith(Zielgruppen.INTERESSENTEN)) return "Wir widerrufen Ihre Einwilligung in Werbung der VitaPlus. Sie erhalten keine Werbung mehr.";
        return switch (t(v, "zweck")) {
            case "WERBUNG" -> "Wir widerrufen Ihre Einwilligung in Werbung per " + Marketingregeln.KANAELE.get(t(v, "kanal")) + ".";
            case "BEFRAGUNG" -> "Wir widerrufen Ihre Einwilligung in Kundenbefragungen.";
            default -> "Wir vermerken Ihren Widerspruch: Sie erhalten keine allgemeinen Informationen der VitaPlus mehr (Bonusprogramm, Vorsorge, "
                    + "Satzungsleistungen). Bescheide und Nachrichten zu Ihren Anliegen erhalten Sie weiterhin.";
        };
    }

    /** Was hinter einem Kampagnenlink steht (ohne Personenangaben) */
    public ObjectNode link(String token) {
        ObjectNode v = versandOderFehler(token);
        ObjectNode o = json.createObjectNode();
        o.put("name", t(v, "quelleName")).put("zweck", t(v, "zweck")).put("kanal", t(v, "kanal")).put("kanalText", Marketingregeln.KANAELE.get(t(v, "kanal")))
                .put("abgemeldet", v.has("abgemeldetAm")).put("abmeldeText", abmeldeText(v)).put("beantwortet", v.has("beantwortetAm"));
        if ("BEFRAGUNG".equals(t(v, "zweck"))) repo.kampagne(t(v, "quelleId")).ifPresent(k -> o.put("frage", t(k, "frage")));
        return o;
    }

    @Transactional
    public ObjectNode klick(String token) {
        ObjectNode v = versandOderFehler(token);
        v.put("klicks", v.path("klicks").asInt(0) + 1);
        if (!v.has("ersterKlick")) v.put("ersterKlick", zeit.jetztIso());
        repo.versandSpeichern(v);
        return json.createObjectNode().put("ziel", v.has("linkZiel") ? t(v, "linkZiel") : "/");
    }

    @Transactional
    public ObjectNode abmelden(String token) {
        ObjectNode v = versandOderFehler(token);
        if (v.has("abgemeldetAm")) return link(token);
        String kundenId = t(v, "kundenId");
        String kanal = "Abmeldelink (" + t(v, "quelleName") + ")";
        if (kundenId.startsWith(Zielgruppen.INTERESSENTEN)) {
            trichter.werbeeinwilligungWiderrufen(kundenId.substring(2), kanal);
        } else {
            Optional<Person> p = zielgruppen.person(kundenId);
            switch (t(v, "zweck")) {
                case "WERBUNG" -> p.map(Person::konto).ifPresent(k -> einwilligungen.setzen(k.id, Marketingregeln.WERBEEINWILLIGUNG.get(t(v, "kanal")), false, kanal));
                case "BEFRAGUNG" -> p.map(Person::konto).ifPresent(k -> einwilligungen.setzen(k.id, Marketingregeln.BEFRAGUNGSEINWILLIGUNG, false, kanal));
                default -> widerspruchEintragen(kundenId, true, kanal, null);
            }
        }
        v.put("abgemeldetAm", zeit.jetztIso());
        repo.versandSpeichern(v);
        protokoll(KAMPAGNE, t(v, "quelleId"), "ABMELDUNG", null, "Abmeldung über den Kampagnenlink (" + Marketingregeln.ZWECKE.get(t(v, "zweck")) + ")");
        return link(token);
    }

    /** Antwort auf eine Feedbackbefragung: Sterne und Freitext ohne Bezug zur Person an der Kampagne, im Versand nur „beantwortet“. */
    @Transactional
    public ObjectNode antworten(String token, JsonNode e) {
        ObjectNode v = versandOderFehler(token);
        if (!"BEFRAGUNG".equals(t(v, "zweck"))) throw new ApiFehler(404, "Zu diesem Link gibt es keine Befragung.");
        if (v.has("beantwortetAm")) throw new ApiFehler(409, "Vielen Dank – Sie haben bereits geantwortet.", null, "BEREITS_BEANTWORTET");
        JsonNode s = e.path("sterne");
        if (!s.isIntegralNumber() || s.asInt() < 1 || s.asInt() > 5) throw new ApiFehler(400, "Bitte vergeben Sie ein bis fünf Sterne.", "sterne");
        String text = t(e, "text");
        if (text.length() > Marketingregeln.MAX_ANTWORTTEXT) throw new ApiFehler(400, "Ihr Kommentar ist zu lang (höchstens " + Marketingregeln.MAX_ANTWORTTEXT + " Zeichen).", "text");
        ObjectNode k = repo.kampagne(t(v, "quelleId")).orElseThrow(() -> new ApiFehler(404, "Die Befragung ist beendet."));
        ArrayNode a = k.has("antworten") ? (ArrayNode) k.get("antworten") : k.putArray("antworten");
        ObjectNode x = a.addObject().put("sterne", s.asInt());
        if (!text.isEmpty()) x.put("text", text);
        repo.kampagneSpeichern(k);
        v.put("beantwortetAm", zeit.heute().toString());
        repo.versandSpeichern(v);
        return link(token);
    }

    // ------------------------------------------------------------------ Widerspruch gegen Informationen

    public boolean widerspruch(String kundenId) {
        return repo.widerspruch(kundenId).map(w -> w.path("aktiv").asBoolean(false)).orElse(false);
    }

    private void widerspruchEintragen(String kundenId, boolean aktiv, String kanal, Benutzer b) {
        ObjectNode w = repo.widerspruch(kundenId).orElseGet(() -> {
            ObjectNode n = json.createObjectNode().put("kundenId", kundenId);
            n.putArray("verlauf");
            return n;
        });
        if (w.path("aktiv").asBoolean(false) == aktiv && w.has("am")) return;
        String jetzt = zeit.jetztIso();
        w.put("aktiv", aktiv).put("am", jetzt);
        ((ArrayNode) w.path("verlauf")).addObject().put("am", jetzt).put("aktiv", aktiv).put("kanal", kanal).put("von", b == null ? "Versicherte Person" : b.vollerName());
        repo.widerspruchSpeichern(w);
        protokoll(WIDERSPRUCH, kundenId, aktiv ? "WIDERSPRUCH_ERFASST" : "WIDERSPRUCH_AUFGEHOBEN", b, "Widerspruch gegen Informationen " + (aktiv ? "erfasst" : "zurückgenommen") + " (" + kanal + ")");
    }

    /** Widerspruch der versicherten Person (Online-Geschäftsstelle) bzw. durch den Kundenservice im Auftrag der Person */
    @Transactional
    public boolean widerspruchSetzen(String kundenId, boolean aktiv, String kanal, Benutzer b) {
        if (kundenId == null || !kundenId.startsWith(Zielgruppen.VERSICHERTE) || zielgruppen.person(kundenId).isEmpty()) {
            throw new ApiFehler(404, "Person nicht gefunden.");
        }
        widerspruchEintragen(kundenId, aktiv, kanal, b != null && b.istVersicherter() ? null : b);
        return widerspruch(kundenId);
    }

    // ------------------------------------------------------------------ Kampagnenhistorie (Versichertenübersicht 360°)

    /** Kampagnenhistorie einer Person: was wann über welchen Kanal versandt wurde und wie sie reagiert hat. */
    @Transactional
    public List<ObjectNode> historie(String kundenId) {
        List<ObjectNode> l = new ArrayList<>();
        for (ObjectNode v : repo.versandAn(kundenId)) {
            ObjectNode o = json.createObjectNode();
            o.put("name", t(v, "quelleName")).put("typ", t(v, "quelleArt")).put("zweck", t(v, "zweck")).put("kanal", t(v, "kanal")).put("am", t(v, "am"))
                    .put("betreff", t(v, "betreff")).put("geklickt", v.path("klicks").asInt(0) > 0).put("abgemeldet", v.has("abgemeldetAm"))
                    .put("zielaktion", zielaktion(v)).put("beantwortet", v.has("beantwortetAm"));
            l.add(o);
        }
        return l;
    }
}
