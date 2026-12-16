package de.vitaplus.vertrieb;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.dateien.Dateiablage;
import de.vitaplus.formulare.Formularpruefung.FeldFehler;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.PdfSchreiber;
import de.vitaplus.gemeinsam.Pruefregeln;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.Versand;
import de.vitaplus.vertrieb.Portalkonten.Kontext;
import de.vitaplus.vertrieb.internal.PartnerRepository;
import de.vitaplus.vertrieb.internal.PortalRepository;
import de.vitaplus.vertrieb.internal.VerguetungRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Partnerportal: Vermittlungen übermitteln und verfolgen, Abrechnungen, Stammdaten und Nachweise, Dokumentbibliothek, Nachrichten
 * und Benachrichtigungen für externe Konten – dazu die Gegenstücke in VitaSale (Nachrichteneingang, Bibliothek pflegen).
 *
 * <p>Berechtigung ({@link Kontext}): Das Unternehmenskonto sieht alles seines Partners, ein Vermittlerkonto nur die eigenen
 * Vermittlungen, Positionen und Nachrichten. Mitgliedschafts- und Gesundheitsdaten (Versichertennummer, Beginn, Prüfangaben)
 * verlassen VitaSale nicht; das Portal zeigt Stufen.
 */
@Service
public class Partnerportal {

    /** Version der Einwilligungserklärung, die das Portal zeigt; die Übermittlung muss sie bestätigen. */
    public static final String EINWILLIGUNG_VERSION = "PP-2026-12";
    public static final String EINWILLIGUNG_TEXT = "Ich bin damit einverstanden, dass mein Name und meine Kontaktdaten (E-Mail-Adresse, Telefonnummer, Postleitzahl "
            + "und Ort) an die VitaPlus Krankenkasse übermittelt werden und dass die VitaPlus mich per Telefon, E-Mail oder Post zu einer Mitgliedschaft berät. "
            + "Die Einwilligung ist freiwillig. Ich kann sie jederzeit ohne Angabe von Gründen gegenüber der VitaPlus widerrufen (z. B. per E-Mail an "
            + "datenschutz@vitaplus.example); die bis dahin erfolgte Verarbeitung bleibt rechtmäßig.";
    public static final Map<String, String> EINWILLIGUNGSARTEN = Map.of("SCHRIFTLICH", "Unterschriebene Einwilligungserklärung", "ELEKTRONISCH",
            "Elektronisch erteilt (z. B. bestätigte E-Mail oder Online-Formular)");
    /** Eine Einwilligung, die älter ist, wird nicht mehr angenommen (Aktualität der Einwilligung, § 7 Abs. 2 Nr. 1 UWG). */
    static final int EINWILLIGUNG_MAX_MONATE = 12;
    public static final Map<String, String> THEMEN = Map.of("KONTAKT", "Kontakt", "RUECKFRAGE", "Rückfrage", "SUPPORT", "Support");
    public static final Map<String, String> NACHRICHTSTATUS = Map.of("OFFEN", "Offen", "BEANTWORTET", "Beantwortet", "ERLEDIGT", "Erledigt");
    public static final Map<String, String> KATEGORIEN = new LinkedHashMap<>();

    static {
        KATEGORIEN.put("VERTRAG", "Vertragsunterlagen");
        KATEGORIEN.put("WERBEMATERIAL", "Werbematerial");
        KATEGORIEN.put("INFORMATION", "Informationsmaterial");
        KATEGORIEN.put("RICHTLINIE", "Richtlinien und Verhaltensvorgaben");
        KATEGORIEN.put("ABRECHNUNG", "Abrechnungsdokumente");
    }

    private final Portalkonten konten;
    private final Vertriebstrichter trichter;
    private final Verguetung verguetung;
    private final VerguetungRepository verguetungRepo;
    private final Partnerverwaltung partner;
    private final PartnerRepository partnerRepo;
    private final PortalRepository portal;
    private final BenutzerRepository benutzer;
    private final Dateiablage dateien;
    private final ObjectProvider<Versand> versand;
    private final Zeit zeit;
    private final JsonMapper json;

    public Partnerportal(Portalkonten konten, Vertriebstrichter trichter, Verguetung verguetung, VerguetungRepository verguetungRepo, Partnerverwaltung partner,
                         PartnerRepository partnerRepo, PortalRepository portal, BenutzerRepository benutzer, Dateiablage dateien, ObjectProvider<Versand> versand,
                         Zeit zeit, JsonMapper json) {
        this.konten = konten;
        this.trichter = trichter;
        this.verguetung = verguetung;
        this.verguetungRepo = verguetungRepo;
        this.partner = partner;
        this.partnerRepo = partnerRepo;
        this.portal = portal;
        this.benutzer = benutzer;
        this.dateien = dateien;
        this.versand = versand;
        this.zeit = zeit;
        this.json = json;
    }

    private static String t(JsonNode d, String feld) {
        return Partnerregeln.t(d, feld);
    }

    private static ApiFehler validierung(List<FeldFehler> f) {
        return new ApiFehler(400, f.size() == 1 ? f.get(0).meldung() : "Bitte prüfen Sie Ihre Angaben.", f.get(0).feld(), "VALIDIERUNG", f);
    }

    private static ApiFehler nichtGefunden(String was) {
        return new ApiFehler(404, was + " nicht gefunden.", null, "NICHT_GEFUNDEN");
    }

    private static void aendernErlaubt(Kontext k) {
        if (k.nurLesen()) throw new ApiFehler(409, "Ihr Zugang ist gesperrt. Sie können Ihre Daten ansehen, aber nichts übermitteln oder ändern.", null, "GESPERRT");
    }

    private static void nurUnternehmen(Kontext k) {
        if (!k.unternehmen()) throw new ApiFehler(403, "Diese Funktion steht dem Unternehmenskonto Ihres Partners zur Verfügung.");
    }

    private Optional<Dateiablage.Datei> eigeneDatei(JsonNode e, Kontext k) {
        String id = t(e, "dateiId");
        return id.isEmpty() ? Optional.empty() : dateien.eigene(id, k.konto().id);
    }

    private void protokoll(String partnerId, String objekt, String objektId, String aktion, Benutzer b, String text) {
        partnerRepo.protokollieren(partner.protokoll(partnerId, objekt, objektId, aktion, b, text));
    }

    private void mailAn(Benutzer an, String betreff, String text, String link) {
        if (an == null || an.gesperrt) return;
        versand.ifAvailable(v -> v.versenden(Versand.Kanal.EMAIL, an.email, betreff, text, new Versand.Link("Öffnen", link), an.id, true));
    }

    private Optional<Benutzer> betreuung(JsonNode p) {
        return benutzer.nachId(t(p, "betreuerId"));
    }

    // ================================================================== Startseite

    /** Kennzahlen der Startseite: offene Vermittlungen, offene Vergütung, Rückfragen, Richtlinien, ungelesene Benachrichtigungen. */
    public ObjectNode start(Kontext k) {
        ObjectNode o = konten.ich(k);
        List<ObjectNode> vm = sichtbareVermittlungen(k);
        o.put("vermittlungen", vm.size());
        o.put("vermittlungenLaufend", vm.stream().filter(v -> Verguetungsregeln.LAUFEND.contains(t(v, "status"))).count());
        long offen = offenePositionen(k).stream().mapToLong(x -> x.path("betragCent").asLong()).sum();
        o.put("offeneVerguetung", Verguetungsregeln.euro(offen));
        o.put("offeneRueckfragen", sichtbareNachrichten(k).stream().filter(n -> "BEANTWORTET".equals(t(n, "status")) || ("OFFEN".equals(t(n, "status"))
                && "INTERN".equals(t(n, "letzteSeite")))).count());
        o.put("offeneRichtlinien", dokumente(k).stream().filter(d -> d.path("bestaetigungOffen").asBoolean(false)).count());
        o.put("ungelesen", portal.benachrichtigungen(k.konto().id).stream().filter(x -> !x.path("gelesen").asBoolean()).count());
        return o;
    }

    // ================================================================== Vermittlungen

    private List<ObjectNode> sichtbareVermittlungen(Kontext k) {
        return verguetungRepo.vermittlungenVon(k.partnerId()).stream().filter(v -> k.siehtVermittler(t(v, "vermittlerId"))).toList();
    }

    private ObjectNode sichtbareVermittlung(Kontext k, String id) {
        return verguetungRepo.vermittlung(id).filter(v -> k.partnerId().equals(t(v, "partnerId")) && k.siehtVermittler(t(v, "vermittlerId")))
                .orElseThrow(() -> nichtGefunden("Vermittlung"));
    }

    /** Mängel für das Portal: ohne Hinweise auf andere Vermittlungen und Partner. */
    private static List<String> portalMaengel(JsonNode v) {
        List<String> l = new ArrayList<>();
        for (JsonNode m : v.path("maengel")) {
            String s = m.asString("");
            if (s.startsWith("Für diese Person wird bereits")) s = "Für diese Person besteht bereits eine vergütete Vermittlung";
            if (!l.contains(s)) l.add(s);
        }
        return l;
    }

    /** Vermittlung, wie das Portal sie zeigt: Stufe, Vergütung, Verlauf, Nachweise – keine Mitgliedschafts- oder Prüfangaben. */
    private ObjectNode portalSicht(ObjectNode v, boolean detail) {
        ObjectNode o = json.createObjectNode();
        String status = t(v, "status");
        o.put("id", t(v, "id")).put("interessent", t(v, "interessent")).put("uebermitteltAm", t(v, "uebermitteltAm")).put("vermittlerId", t(v, "vermittlerId"))
                .put("vermittlerName", t(v, "vermittlerName")).put("stand", t(v, "leadStatus"))
                .put("verguetung", Verguetungsregeln.PORTALSTATUS.getOrDefault(status, "Noch offen")).put("status", status);
        if (v.path("grundlage").isObject() && (Verguetungsregeln.VERGUETET.contains(status) || "STORNIERT".equals(status))) {
            o.put("betrag", Verguetungsregeln.euro(v.path("grundlage").path("betragCent").asLong()));
        }
        if (!t(v, "abrechnungId").isEmpty()) o.put("abrechnungId", t(v, "abrechnungId"));
        Optional<ObjectNode> lead = trichter.lead(t(v, "leadId"));
        Optional<String> gesperrt = lead.isEmpty() ? Optional.of("Keine Korrektur möglich.") : Vertriebstrichter.portalKorrekturGesperrt(lead.get());
        boolean korrigierbar = gesperrt.isEmpty() && Verguetungsregeln.LAUFEND.contains(status);
        o.put("korrigierbar", korrigierbar);
        if (!detail) return o;
        if ("NICHT_VERGUETUNGSFAEHIG".equals(status)) portalMaengel(v).forEach(o.putArray("maengel")::add);
        if ("STORNIERT".equals(status)) o.put("stornoGrund", t(v, "stornoGrund"));
        if (!korrigierbar) o.put("korrekturGesperrt", gesperrt.orElse("Die Vermittlung ist abgeschlossen."));
        // Kontaktdaten nur, solange sie sich korrigieren lassen (danach gehören sie zur Bearbeitung in der Kasse)
        if (korrigierbar) {
            ObjectNode kd = o.putObject("kontakt");
            for (String f : Vertriebstrichter.PORTAL_FELDER) kd.put(f, t(lead.get(), f));
        }
        if (v.path("einwilligung").isObject()) o.set("einwilligung", v.path("einwilligung").deepCopy());
        ArrayNode verlauf = o.putArray("verlauf");
        for (JsonNode e : v.path("portalVerlauf")) verlauf.add(e.deepCopy());
        ArrayNode n = o.putArray("nachweise");
        for (JsonNode x : v.path("nachweise")) n.addObject().put("dateiname", t(x, "dateiname")).put("art", t(x, "art")).put("am", t(x, "am")).put("von", t(x, "von"));
        return o;
    }

    public ArrayNode vermittlungen(Kontext k) {
        ArrayNode l = json.createArrayNode();
        sichtbareVermittlungen(k).forEach(v -> l.add(portalSicht(v, false)));
        return l;
    }

    public ObjectNode vermittlung(Kontext k, String id) {
        return portalSicht(sichtbareVermittlung(k, id), true);
    }

    /** Formulardaten: Einwilligungstext, Arten der Einwilligung und die Vermittler, für die übermittelt werden kann. */
    public ObjectNode formular(Kontext k) {
        ObjectNode o = json.createObjectNode();
        o.put("einwilligungVersion", EINWILLIGUNG_VERSION).put("einwilligungText", EINWILLIGUNG_TEXT).put("einwilligungMaxMonate", EINWILLIGUNG_MAX_MONATE);
        ObjectNode arten = o.putObject("einwilligungsarten");
        EINWILLIGUNGSARTEN.forEach(arten::put);
        ArrayNode vm = o.putArray("vermittler");
        ObjectNode typ = partner.typ(t(k.partner(), "typ"));
        for (ObjectNode v : partnerRepo.vermittlerVon(k.partnerId())) {
            if (!k.siehtVermittler(t(v, "id")) || "INAKTIV".equals(t(v, "status"))) continue;
            Optional<String> grund = Partnerregeln.vermittlungAbgelehnt(k.partner(), v, typ, zeit.heute());
            ObjectNode x = vm.addObject().put("id", t(v, "id")).put("name", t(v, "vorname") + " " + t(v, "nachname")).put("zulaessig", grund.isEmpty());
            grund.ifPresent(g -> x.put("grund", g));
        }
        return o;
    }

    /**
     * Neuen Interessenten übermitteln. Voraussetzung ist eine aktuelle, nachweisbare Werbeeinwilligung der Person in der Fassung des
     * Portals; die VitaPlus informiert die Person danach selbst über die Datenerhebung (Art. 14 DSGVO).
     */
    public ObjectNode uebermitteln(Kontext k, JsonNode e) {
        aendernErlaubt(k);
        LocalDate heute = zeit.heute();
        List<FeldFehler> f = new ArrayList<>();
        String vid = k.unternehmen() ? t(e, "vermittlerId").toUpperCase(java.util.Locale.ROOT) : t(k.vermittler(), "id");
        if (vid.isEmpty()) f.add(new FeldFehler("vermittlerId", "Bitte wählen Sie den Vermittler, der den Kontakt hergestellt hat."));
        else if (!k.siehtVermittler(vid) || partnerRepo.vermittler(vid).filter(x -> k.partnerId().equals(t(x, "partnerId"))).isEmpty()) {
            f.add(new FeldFehler("vermittlerId", "Dieser Vermittler gehört nicht zu Ihrem Unternehmen."));
        }
        if (!e.path("einwilligung").asBoolean(false)) {
            f.add(new FeldFehler("einwilligung", "Eine Übermittlung ist nur mit Einwilligung der Person möglich."));
        }
        String art = t(e, "einwilligungsart");
        if (!EINWILLIGUNGSARTEN.containsKey(art)) f.add(new FeldFehler("einwilligungsart", "Bitte geben Sie an, wie die Einwilligung erteilt wurde."));
        Optional<LocalDate> am = Pruefregeln.datum(t(e, "einwilligungAm"));
        if (am.isEmpty() || am.get().isAfter(heute)) f.add(new FeldFehler("einwilligungAm", "Bitte geben Sie an, wann die Einwilligung erteilt wurde."));
        else if (am.get().isBefore(heute.minusMonths(EINWILLIGUNG_MAX_MONATE))) {
            f.add(new FeldFehler("einwilligungAm", "Die Einwilligung ist älter als " + EINWILLIGUNG_MAX_MONATE + " Monate. Bitte holen Sie eine aktuelle Einwilligung ein."));
        }
        if (!EINWILLIGUNG_VERSION.equals(t(e, "einwilligungVersion"))) {
            f.add(new FeldFehler("einwilligung", "Bitte verwenden Sie die aktuelle Einwilligungserklärung (Fassung " + EINWILLIGUNG_VERSION + ")."));
        }
        Optional<Dateiablage.Datei> datei = eigeneDatei(e, k);
        if ("SCHRIFTLICH".equals(art) && datei.isEmpty()) {
            f.add(new FeldFehler("datei", "Bitte laden Sie die unterschriebene Einwilligungserklärung hoch (PDF, JPG oder PNG)."));
        }
        if (!e.path("informiert").asBoolean(false)) {
            f.add(new FeldFehler("informiert", "Bitte bestätigen Sie, dass Sie die Person über die Übermittlung an die VitaPlus informiert haben."));
        }
        String hinweis = t(e, "hinweis");
        if (hinweis.length() > 500) f.add(new FeldFehler("hinweis", "Höchstens 500 Zeichen."));
        ObjectNode d = json.createObjectNode();
        for (String feld : Vertriebstrichter.PORTAL_FELDER) if (!t(e, feld).isEmpty()) d.put(feld, t(e, feld));
        d.put("quelle", "VERMITTLER").put("kanal", "ONLINE").put("vermittlerId", vid);
        d.put("herkunft", "Übermittlung im Partnerportal: " + t(k.partner(), "name") + " (" + vid + "), " + k.konto().vollerName());
        d.put("einwilligung", "JA");
        am.ifPresent(x -> d.put("einwilligungAm", x.toString()));
        d.put("einwilligungNachweis", EINWILLIGUNGSARTEN.getOrDefault(art, art) + " – Einwilligungserklärung Fassung " + EINWILLIGUNG_VERSION
                + datei.map(x -> ", Datei " + x.name()).orElse("") + ", übermittelt im Partnerportal");
        // Angaben der Person zuerst prüfen, damit alle Fehler gemeinsam am Formular erscheinen
        Leadregeln.angabenPruefen(d, heute, false).stream().filter(x -> !"vermittlerId".equals(x.feld())).forEach(f::add);
        if (!f.isEmpty()) throw validierung(f);
        ObjectNode pd = d.putObject("portal");
        pd.put("kontoId", k.konto().id).put("konto", k.konto().vollerName()).put("einwilligungsart", art).put("einwilligungVersion", EINWILLIGUNG_VERSION);
        datei.ifPresent(x -> pd.put("dateiId", x.id()).put("dateiname", x.name()));
        ObjectNode lead = trichter.ausPortal(d, hinweis, k.konto());
        ObjectNode v = verguetung.zumLead(t(lead, "id")).orElseThrow();
        v.putObject("einwilligung").put("art", EINWILLIGUNGSARTEN.get(art)).put("am", am.get().toString()).put("fassung", EINWILLIGUNG_VERSION);
        datei.ifPresent(x -> v.withArray("nachweise").addObject().put("dateiId", x.id()).put("dateiname", x.name()).put("art", "Einwilligungserklärung")
                .put("am", zeit.jetztIso()).put("von", k.konto().vollerName()));
        verguetungRepo.vermittlungSpeichern(v);
        art14(lead, k);
        return portalSicht(v, true);
    }

    /** Information der Person über die Datenerhebung beim Dritten (Art. 14 DSGVO): per E-Mail, sonst beim ersten Kontakt. */
    private void art14(ObjectNode lead, Kontext k) {
        String email = t(lead, "email");
        if (email.isEmpty()) return;
        versand.ifAvailable(x -> x.versenden(Versand.Kanal.EMAIL, email, "Ihre Daten bei der VitaPlus", "Guten Tag " + t(lead, "vorname") + " " + t(lead, "nachname")
                + ",\n\nmit Ihrer Einwilligung hat uns " + t(k.partner(), "name") + " Ihren Namen und Ihre Kontaktdaten übermittelt, damit wir Sie zu einer "
                + "Mitgliedschaft in der VitaPlus beraten. Verantwortlich ist die VitaPlus Krankenkasse. Rechtsgrundlage ist Ihre Einwilligung "
                + "(Art. 6 Abs. 1 Buchstabe a DSGVO). Wir verwenden die Daten nur für diese Beratung und löschen sie, wenn keine Mitgliedschaft zustande "
                + "kommt, spätestens nach zwölf Monaten.\n\nSie können Ihre Einwilligung jederzeit widerrufen und haben das Recht auf Auskunft, Berichtigung, "
                + "Löschung, Einschränkung und Widerspruch sowie auf Beschwerde bei einer Datenschutzaufsichtsbehörde. Schreiben Sie dazu an "
                + "datenschutz@vitaplus.example.\n\nIhre VitaPlus", null, null, true));
    }

    /** Fehlerhafte Angaben korrigieren, solange niemand Kontakt aufgenommen hat; die Zuordnung zum Vermittler bleibt. */
    public ObjectNode korrigieren(Kontext k, String id, JsonNode e) {
        aendernErlaubt(k);
        ObjectNode v = sichtbareVermittlung(k, id);
        if (!Verguetungsregeln.LAUFEND.contains(t(v, "status"))) throw new ApiFehler(409, "Die Vermittlung ist abgeschlossen.", null, "KORREKTUR_NICHT_MOEGLICH");
        if (e.has("vermittlerId") && !t(e, "vermittlerId").equalsIgnoreCase(t(v, "vermittlerId"))) {
            throw new ApiFehler(409, "Die Zuordnung zum Vermittler lässt sich nicht ändern. Bitte schreiben Sie uns eine Nachricht.", "vermittlerId", "ZUORDNUNG_FEST");
        }
        String emailVorher = trichter.lead(t(v, "leadId")).map(l -> t(l, "email")).orElse("");
        List<String> geaendert = trichter.ausPortalKorrigieren(t(v, "leadId"), e, k.konto());
        if (!geaendert.isEmpty()) {
            ObjectNode lead = trichter.lead(t(v, "leadId")).orElseThrow();
            v.put("interessent", (t(lead, "vorname") + " " + t(lead, "nachname")).strip());
            v.withArray("verlauf").addObject().put("zeitpunkt", zeit.jetztIso()).put("wer", k.konto().vollerName() + " (Partnerportal)")
                    .put("text", "Angaben korrigiert: " + String.join(", ", geaendert));
            v.withArray("portalVerlauf").addObject().put("zeitpunkt", zeit.jetztIso()).put("text", "Angaben korrigiert");
            verguetungRepo.vermittlungSpeichern(v);
            protokoll(k.partnerId(), "VERMITTLUNG", id, "KORRIGIERT", k.konto(), "Vermittlung " + id + ": Angaben im Partnerportal korrigiert (" + String.join(", ", geaendert) + ")");
            if (!t(lead, "email").isEmpty() && !t(lead, "email").equalsIgnoreCase(emailVorher)) art14(lead, k);
        }
        return portalSicht(v, true);
    }

    /** Nachweis zur Vermittlung (z. B. Einwilligungserklärung) nachreichen. */
    public ObjectNode vermittlungNachweis(Kontext k, String id, JsonNode e) {
        aendernErlaubt(k);
        ObjectNode v = sichtbareVermittlung(k, id);
        if (List.of("ABGERECHNET", "STORNIERT", "NICHT_ZUSTANDE_GEKOMMEN").contains(t(v, "status"))) {
            throw new ApiFehler(409, "Zu einer abgeschlossenen Vermittlung werden keine Nachweise mehr angenommen.", null, "ABGESCHLOSSEN");
        }
        Dateiablage.Datei d = eigeneDatei(e, k).orElseThrow(() -> new ApiFehler(400, "Bitte laden Sie den Nachweis als PDF, JPG oder PNG hoch.", "datei"));
        String art = t(e, "art").isEmpty() ? "Nachweis" : t(e, "art");
        if (art.length() > 80) throw new ApiFehler(400, "Bitte beschreiben Sie den Nachweis kürzer (höchstens 80 Zeichen).", "art");
        v.withArray("nachweise").addObject().put("dateiId", d.id()).put("dateiname", d.name()).put("art", art).put("am", zeit.jetztIso()).put("von", k.konto().vollerName());
        v.withArray("portalVerlauf").addObject().put("zeitpunkt", zeit.jetztIso()).put("text", "Nachweis übermittelt: " + art);
        v.withArray("verlauf").addObject().put("zeitpunkt", zeit.jetztIso()).put("wer", k.konto().vollerName() + " (Partnerportal)").put("text", "Nachweis übermittelt: " + art
                + " (" + d.name() + ")");
        verguetungRepo.vermittlungSpeichern(v);
        protokoll(k.partnerId(), "VERMITTLUNG", id, "NACHWEIS", k.konto(), "Vermittlung " + id + ": Nachweis im Partnerportal übermittelt – " + art + " (" + d.name() + ")");
        return portalSicht(v, true);
    }

    // ================================================================== Abrechnung

    /** Gehört die Buchung zu dem, was die Person sehen darf? Vermittler sehen nur Positionen ihrer eigenen Vermittlungen. */
    private boolean siehtBuchung(Kontext k, JsonNode bu, Map<String, ObjectNode> vermittlungen) {
        if (k.unternehmen()) return true;
        ObjectNode v = vermittlungen.get(t(bu, "vermittlungId"));
        return v != null && k.siehtVermittler(t(v, "vermittlerId"));
    }

    private Map<String, ObjectNode> vermittlungenNachId(Kontext k) {
        Map<String, ObjectNode> m = new LinkedHashMap<>();
        verguetungRepo.vermittlungenVon(k.partnerId()).forEach(v -> m.put(t(v, "id"), v));
        return m;
    }

    private ObjectNode position(JsonNode bu, Map<String, ObjectNode> vermittlungen) {
        ObjectNode o = json.createObjectNode();
        String art = t(bu, "art");
        ObjectNode v = vermittlungen.get(t(bu, "vermittlungId"));
        o.put("art", Verguetungsregeln.BUCHUNGSARTEN.getOrDefault(art, art)).put("betrag", Verguetungsregeln.euro(bu.path("betragCent").asLong()))
                .put("betragCent", bu.path("betragCent").asLong()).put("periode", Verguetungsregeln.periodeText(t(bu, "periode")));
        if (v != null) o.put("vermittlungId", t(v, "id")).put("interessent", t(v, "interessent")).put("vermittlerName", t(v, "vermittlerName"));
        else o.put("text", "VORTRAG".equals(art) ? t(bu, "text") : Verguetungsregeln.BUCHUNGSARTEN.getOrDefault(art, art));
        return o;
    }

    /** Offene Positionen (freigegeben, noch nicht abgerechnet). */
    private List<ObjectNode> offenePositionen(Kontext k) {
        Map<String, ObjectNode> vm = vermittlungenNachId(k);
        return verguetungRepo.buchungenVon(k.partnerId()).stream().filter(bu -> "OFFEN".equals(t(bu, "status")) && siehtBuchung(k, bu, vm)).toList();
    }

    private String abrechnungsstatus(JsonNode a) {
        String s = t(a, "status");
        if ("ERSTELLT".equals(s) && "GUTSCHRIFT".equals(t(a, "abrechnungsweg"))) return "Gutschrift in Vorbereitung";
        return Verguetungsregeln.PORTAL_ABRECHNUNGSSTATUS.getOrDefault(s, s);
    }

    /** Übersicht: offene Vergütungen (in Prüfung und freigegeben) und Abrechnungen. */
    public ObjectNode abrechnungen(Kontext k) {
        ObjectNode o = json.createObjectNode();
        Map<String, ObjectNode> vm = vermittlungenNachId(k);
        ArrayNode inPruefung = o.putArray("inPruefung");
        long pruefSumme = 0;
        for (ObjectNode v : vm.values()) {
            if (!k.siehtVermittler(t(v, "vermittlerId")) || !List.of("VERGUETUNGSFAEHIG", "GEPRUEFT").contains(t(v, "status"))) continue;
            long c = v.path("grundlage").path("betragCent").asLong();
            pruefSumme += c;
            inPruefung.addObject().put("vermittlungId", t(v, "id")).put("interessent", t(v, "interessent")).put("vermittlerName", t(v, "vermittlerName"))
                    .put("betrag", Verguetungsregeln.euro(c));
        }
        o.put("inPruefungSumme", Verguetungsregeln.euro(pruefSumme));
        ArrayNode offen = o.putArray("offen");
        long offenSumme = 0;
        for (ObjectNode bu : offenePositionen(k)) {
            offenSumme += bu.path("betragCent").asLong();
            offen.add(position(bu, vm));
        }
        o.put("offenSumme", Verguetungsregeln.euro(offenSumme));
        ArrayNode l = o.putArray("abrechnungen");
        for (ObjectNode a : verguetungRepo.abrechnungenVon(k.partnerId())) {
            List<ObjectNode> pos = verguetungRepo.buchungenDerAbrechnung(t(a, "id")).stream().filter(bu -> siehtBuchung(k, bu, vm)).toList();
            if (!k.unternehmen() && pos.isEmpty()) continue;
            long summe = k.unternehmen() ? a.path("summeCent").asLong() : pos.stream().mapToLong(x -> x.path("betragCent").asLong()).sum();
            l.addObject().put("id", t(a, "id")).put("periode", Verguetungsregeln.periodeText(t(a, "periode"))).put("summe", Verguetungsregeln.euro(summe))
                    .put("positionen", pos.size()).put("status", t(a, "status")).put("statusText", abrechnungsstatus(a))
                    .put("abrechnungsweg", Verguetungsregeln.ABRECHNUNGSWEGE.getOrDefault(t(a, "abrechnungsweg"), "")).put("erstelltAm", t(a, "erstelltAm"))
                    .put("bezahltAm", t(a.path("zahlung"), "datum"));
        }
        o.put("unternehmen", k.unternehmen());
        return o;
    }

    private ObjectNode sichtbareAbrechnung(Kontext k, String id) {
        ObjectNode a = verguetungRepo.abrechnung(id).filter(x -> k.partnerId().equals(t(x, "partnerId"))).orElseThrow(() -> nichtGefunden("Abrechnung"));
        if (!k.unternehmen()) {
            Map<String, ObjectNode> vm = vermittlungenNachId(k);
            if (verguetungRepo.buchungenDerAbrechnung(id).stream().noneMatch(bu -> siehtBuchung(k, bu, vm))) throw nichtGefunden("Abrechnung");
        }
        return a;
    }

    public ObjectNode abrechnung(Kontext k, String id) {
        ObjectNode a = sichtbareAbrechnung(k, id);
        Map<String, ObjectNode> vm = vermittlungenNachId(k);
        ObjectNode o = json.createObjectNode();
        List<ObjectNode> pos = verguetungRepo.buchungenDerAbrechnung(id).stream().filter(bu -> siehtBuchung(k, bu, vm)).toList();
        long summe = k.unternehmen() ? a.path("summeCent").asLong() : pos.stream().mapToLong(x -> x.path("betragCent").asLong()).sum();
        o.put("id", id).put("periode", Verguetungsregeln.periodeText(t(a, "periode"))).put("summe", Verguetungsregeln.euro(summe)).put("status", t(a, "status"))
                .put("statusText", abrechnungsstatus(a)).put("abrechnungsweg", t(a, "abrechnungsweg"))
                .put("abrechnungswegText", Verguetungsregeln.ABRECHNUNGSWEGE.getOrDefault(t(a, "abrechnungsweg"), "")).put("erstelltAm", t(a, "erstelltAm"))
                .put("auszug", !k.unternehmen());
        ArrayNode p = o.putArray("positionen");
        pos.forEach(bu -> p.add(position(bu, vm)));
        if (k.unternehmen()) {
            if (a.path("rechnung").isObject()) {
                JsonNode r = a.path("rechnung");
                o.putObject("rechnung").put("nummer", t(r, "nummer")).put("datum", t(r, "datum")).put("betrag", t(r, "betrag")).put("dateiname", t(r, "dateiname"))
                        .put("geprueft", !t(r, "geprueftAm").isEmpty());
            }
            if (a.path("gutschrift").isObject()) {
                JsonNode g = a.path("gutschrift");
                o.putObject("gutschrift").put("nummer", t(g, "nummer")).put("datum", t(g, "datum")).put("betrag", t(g, "betrag"));
            }
            ArrayNode z = o.putArray("zurueckgewiesen");
            for (JsonNode r : a.path("zurueckgewiesen")) z.addObject().put("nummer", t(r, "nummer")).put("grund", t(r, "grund")).put("am", t(r, "zurueckgewiesenAm"));
            if (a.path("zahlung").isObject()) {
                JsonNode z2 = a.path("zahlung");
                o.putObject("zahlung").put("ibanMaskiert", t(z2, "ibanMaskiert")).put("kontoinhaber", t(z2, "kontoinhaber")).put("datum", t(z2, "datum"));
            }
            o.put("rechnungMoeglich", "ERSTELLT".equals(t(a, "status")) && "RECHNUNG".equals(t(a, "abrechnungsweg")) && !k.nurLesen());
            if (o.path("rechnungMoeglich").asBoolean()) {
                ObjectNode emp = o.putObject("rechnungAn");
                emp.put("betrag", Verguetungsregeln.euro(a.path("summeCent").asLong())).put("empfaenger", "VitaPlus Krankenkasse, Abrechnung Vertriebspartner")
                        .put("hinweis", "Bitte nennen Sie in der Rechnung die Abrechnungsnummer " + id + " und stellen Sie genau den Betrag der Abrechnung in Rechnung.");
            }
        }
        return o;
    }

    /** Rechnung zu einer Abrechnung hochladen (nur Unternehmenskonto, Abrechnungsweg Rechnung). */
    public ObjectNode rechnungEinreichen(Kontext k, String id, JsonNode e) {
        nurUnternehmen(k);
        aendernErlaubt(k);
        sichtbareAbrechnung(k, id);
        verguetung.rechnungAusPortal(id, k.partnerId(), e, k.konto());
        mailAn(betreuung(k.partner()).orElse(null), "Rechnung im Partnerportal: " + id, "Guten Tag,\n\n" + t(k.partner(), "name") + " hat zur Abrechnung " + id
                + " eine Rechnung hochgeladen. Sie wartet in VitaSale auf die Rechnungsprüfung durch die Abrechnung.", "/vertrieb/verguetung/abrechnungen/" + id);
        return abrechnung(k, id);
    }

    public record Beleg(String dateiname, byte[] inhalt) {
    }

    /** Abrechnungsbeleg als PDF (für Vermittler ein Auszug mit den eigenen Positionen). */
    public Beleg beleg(Kontext k, String id) {
        ObjectNode a = abrechnung(k, id);
        List<String> z = new ArrayList<>();
        z.add("VitaPlus Krankenkasse – Abrechnung Vertriebspartner");
        z.add("");
        z.add("Abrechnung: " + id + (a.path("auszug").asBoolean() ? " (Auszug für " + k.konto().vollerName() + ")" : ""));
        z.add("Partner: " + t(k.partner(), "name") + " (" + k.partnerId() + ")");
        z.add("Zeitraum: " + t(a, "periode"));
        z.add("Abrechnungsweg: " + t(a, "abrechnungswegText"));
        z.add("Erstellt am: " + Datum.format(t(a, "erstelltAm").length() >= 10 ? t(a, "erstelltAm").substring(0, 10) : t(a, "erstelltAm")));
        z.add("");
        z.add("# Positionen");
        for (JsonNode p : a.path("positionen")) {
            String was = p.has("vermittlungId") ? t(p, "art") + " " + t(p, "vermittlungId") + " – " + t(p, "interessent") + " (" + t(p, "vermittlerName") + ")" : t(p, "text");
            z.add(was + ": " + t(p, "betrag"));
        }
        z.add("");
        z.add("Summe: " + t(a, "summe"));
        z.add("Stand: " + t(a, "statusText"));
        if (a.path("zahlung").has("datum") && !t(a.path("zahlung"), "datum").isEmpty()) z.add("Bezahlt am: " + Datum.format(t(a.path("zahlung"), "datum")));
        z.add("");
        z.add("Die Vergütung ist eine Aufwandsentschädigung nach den Wettbewerbsgrundsätzen der Aufsichtsbehörden (§ 4a SGB V).");
        return new Beleg("Abrechnung_" + id + ".pdf", PdfSchreiber.erzeugen("Abrechnung " + id, z));
    }

    // ================================================================== Stammdaten, Vermittler, Nachweise

    private ArrayNode nachweisliste(JsonNode vorhanden, JsonNode pflicht) {
        ArrayNode l = json.createArrayNode();
        LocalDate heute = zeit.heute();
        for (JsonNode n : pflicht) {
            String art = n.asString("");
            JsonNode e = vorhanden.path(art);
            ObjectNode o = l.addObject().put("art", art).put("name", Partnerregeln.NACHWEISE.getOrDefault(art, art));
            boolean da = e.isObject() && !t(e, "dateiId").isEmpty();
            String bis = t(e, "gueltigBis");
            boolean abgelaufen = da && !bis.isEmpty() && Pruefregeln.datum(bis).map(heute::isAfter).orElse(false);
            o.put("status", !da ? "FEHLT" : abgelaufen ? "ABGELAUFEN" : "VORHANDEN").put("statusText", !da ? "Fehlt" : abgelaufen ? "Abgelaufen" : "Liegt vor");
            if (da) o.put("dateiname", t(e, "dateiname")).put("erfasstAm", t(e, "erfasstAm"));
            if (!bis.isEmpty()) o.put("gueltigBis", bis);
        }
        return l;
    }

    public ObjectNode stammdaten(Kontext k) {
        ObjectNode p = k.partner();
        ObjectNode typ = partner.typ(t(p, "typ"));
        ObjectNode o = json.createObjectNode();
        o.put("id", k.partnerId()).put("name", t(p, "name")).put("rechtsform", t(p, "rechtsform")).put("typ", t(p, "typ")).put("typName", typ.path("name").asString(""))
                .put("status", t(p, "status")).put("statusText", Partnerregeln.STATUS.getOrDefault(t(p, "status"), t(p, "status")))
                .put("email", t(p, "email")).put("telefon", t(p, "telefon")).put("website", t(p, "website")).put("unternehmen", k.unternehmen()).put("nurLesen", k.nurLesen());
        o.set("anschrift", p.path("anschrift").isObject() ? p.path("anschrift").deepCopy() : json.createObjectNode());
        if (k.unternehmen()) {
            o.set("ansprechpartner", p.path("ansprechpartner").isArray() ? p.path("ansprechpartner").deepCopy() : json.createArrayNode());
            if (p.path("bank").isObject()) {
                o.putObject("bank").put("kontoinhaber", t(p.path("bank"), "kontoinhaber")).put("ibanMaskiert", Partnerregeln.ibanMaskiert(t(p.path("bank"), "iban")))
                        .put("freigabeOffen", p.path("bank").path("freigabeOffen").asBoolean(false));
            }
            o.set("rechnung", p.path("rechnung").isObject() ? p.path("rechnung").deepCopy() : json.createObjectNode());
            o.put("verguetung", typ.path("verguetung").asBoolean(false));
            o.set("nachweise", nachweisliste(p.path("nachweise"), typ.path("nachweisePartner")));
            o.put("eingereicht", t(p.path("portalEingereicht"), "am"));
            o.put("einreichenMoeglich", "REGISTRIERUNG_BEGONNEN".equals(t(p, "status")) && !k.nurLesen());
        }
        ArrayNode vm = o.putArray("vermittler");
        for (ObjectNode v : partnerRepo.vermittlerVon(k.partnerId())) {
            if (!k.siehtVermittler(t(v, "id"))) continue;
            ObjectNode a = partner.vermittlerAnzeige(v, p, typ);
            ObjectNode x = vm.addObject();
            for (String f : List.of("id", "name", "email", "telefon", "status", "statusText", "typText", "berechtigungVon", "berechtigungBis", "vermittlungMoeglich",
                    "vermittlungGesperrtGrund")) if (a.has(f)) x.set(f, a.get(f));
            x.set("nachweise", nachweisliste(v.path("nachweise"), typ.path("nachweiseVermittler")));
            Optional<Benutzer> konto = benutzer.mitProfilwert("vermittlerId", t(v, "id")).stream().filter(b -> Benutzer.EXTERNER_VERMITTLER.equals(b.rolle)).findFirst();
            x.put("portalzugang", konto.map(b -> b.gesperrt ? "Gesperrt" : "NICHT_AKTIVIERT".equals(b.konto) ? "Eingeladen" : "Aktiv").orElse("Kein Zugang"));
            konto.ifPresent(b -> x.put("kontoId", b.id));
        }
        ObjectNode vt = o.putObject("vermittlertypen");
        Partnerregeln.VERMITTLERTYPEN.forEach(vt::put);
        return o;
    }

    /** Stammdaten pflegen (Unternehmenskonto): Kontaktdaten, Anschrift, Ansprechpartner, Bankverbindung, Rechnungsempfänger. */
    public ObjectNode stammdatenAendern(Kontext k, JsonNode e) {
        nurUnternehmen(k);
        aendernErlaubt(k);
        ObjectNode erlaubt = json.createObjectNode();
        for (String f : List.of("telefon", "website")) if (e.has(f)) erlaubt.set(f, e.get(f));
        for (String f : List.of("anschrift", "ansprechpartner", "bank", "rechnung")) if (e.has(f)) erlaubt.set(f, e.get(f));
        if (erlaubt.path("ansprechpartner").isArray()) {
            List<FeldFehler> f = new ArrayList<>();
            if (erlaubt.path("ansprechpartner").isEmpty()) f.add(new FeldFehler("ansprechpartner", "Bitte nennen Sie mindestens einen Ansprechpartner."));
            int i = 0;
            for (JsonNode a : erlaubt.path("ansprechpartner")) {
                if (t(a, "name").isEmpty()) f.add(new FeldFehler("ansprechpartner." + i + ".name", "Bitte geben Sie den Namen an."));
                if (!t(a, "email").isEmpty() && !Pruefregeln.istEmailGueltig(t(a, "email"))) {
                    f.add(new FeldFehler("ansprechpartner." + i + ".email", "Bitte geben Sie eine gültige E-Mail-Adresse an."));
                }
                i++;
            }
            if (!f.isEmpty()) throw validierung(f);
        }
        if (erlaubt.path("bank").isObject() && !t(erlaubt.path("bank"), "iban").isEmpty() && !Pruefregeln.istIbanGueltig(t(erlaubt.path("bank"), "iban").replace(" ", ""))) {
            throw new ApiFehler(400, "Die IBAN ist ungültig. Bitte prüfen Sie Ihre Eingabe.", "iban");
        }
        partner.partnerAendernIntern(k.partner(), erlaubt, k.konto());
        return stammdaten(konten.kontext(k.konto()));
    }

    /** Nachweis zum Partner (Unternehmenskonto) oder zu einem sichtbaren Vermittler hochladen. Nur verlangte Nachweisarten. */
    public ObjectNode nachweisHochladen(Kontext k, String objekt, String id, JsonNode e) {
        aendernErlaubt(k);
        ObjectNode typ = partner.typ(t(k.partner(), "typ"));
        ObjectNode ziel;
        JsonNode pflicht;
        if ("PARTNER".equals(objekt)) {
            nurUnternehmen(k);
            ziel = k.partner();
            pflicht = typ.path("nachweisePartner");
        } else {
            ziel = partnerRepo.vermittler(id).filter(v -> k.partnerId().equals(t(v, "partnerId")) && k.siehtVermittler(id)).orElseThrow(() -> nichtGefunden("Vermittler"));
            pflicht = typ.path("nachweiseVermittler");
        }
        boolean verlangt = false;
        for (JsonNode n : pflicht) if (n.asString("").equals(t(e, "art"))) verlangt = true;
        if (!verlangt) throw new ApiFehler(400, "Bitte wählen Sie einen der verlangten Nachweise.", "art");
        Dateiablage.Datei d = eigeneDatei(e, k).orElseThrow(() -> new ApiFehler(400, "Bitte laden Sie den Nachweis als PDF, JPG oder PNG hoch.", "datei"));
        ObjectNode eingabe = json.createObjectNode().put("art", t(e, "art")).put("dateiId", d.id());
        if (!t(e, "gueltigBis").isEmpty()) eingabe.put("gueltigBis", t(e, "gueltigBis"));
        partner.nachweisErfassenIntern(objekt, ziel, eingabe, k.konto());
        return stammdaten(konten.kontext(k.konto()));
    }

    /** Weiteren Vermittler melden (Unternehmenskonto): entsteht als „Registrierung begonnen“ und wird von der Kasse geprüft und freigegeben. */
    public ObjectNode vermittlerMelden(Kontext k, JsonNode e) {
        nurUnternehmen(k);
        aendernErlaubt(k);
        ObjectNode eingabe = json.createObjectNode();
        for (String f : List.of("vorname", "nachname", "email", "telefon", "typ")) if (!t(e, f).isEmpty()) eingabe.put(f, t(e, f));
        eingabe.put("berechtigungVon", zeit.heute().toString());
        if (!Partnerregeln.VERMITTLERTYPEN.containsKey(t(eingabe, "typ"))) throw new ApiFehler(400, "Bitte wählen Sie die Art der Tätigkeit.", "typ");
        ObjectNode v = partner.vermittlerAnlegenIntern(k.partner(), eingabe, k.konto());
        mailAn(betreuung(k.partner()).orElse(null), "Neuer Vermittler im Partnerportal gemeldet", "Guten Tag,\n\n" + t(k.partner(), "name") + " hat im Partnerportal "
                + t(v, "vorname") + " " + t(v, "nachname") + " (" + t(v, "id") + ") als Vermittler gemeldet. Bitte prüfen Sie die Angaben und Nachweise in VitaSale.",
                "/vertrieb/vermittler/" + t(v, "id"));
        return stammdaten(konten.kontext(k.konto()));
    }

    /** Registrierung einreichen: Nachweise vollständig, Partnerbetreuung prüft und schließt die Registrierung ab. */
    public ObjectNode einreichen(Kontext k) {
        nurUnternehmen(k);
        aendernErlaubt(k);
        ObjectNode p = k.partner();
        if (!"REGISTRIERUNG_BEGONNEN".equals(t(p, "status"))) {
            throw new ApiFehler(409, "Ihre Registrierung ist bereits eingereicht (Status „" + Partnerregeln.STATUS.get(t(p, "status")) + "“).", null, "STATUS");
        }
        ObjectNode typ = partner.typ(t(p, "typ"));
        List<String> fehlt = new ArrayList<>(Partnerregeln.nachweisMaengel(p.path("nachweise"), typ.path("nachweisePartner"), zeit.heute()));
        List<ObjectNode> vm = partnerRepo.vermittlerVon(k.partnerId()).stream().filter(v -> !"INAKTIV".equals(t(v, "status"))).toList();
        if (vm.isEmpty()) fehlt.add("Mindestens ein Vermittler");
        for (ObjectNode v : vm) {
            Partnerregeln.nachweisMaengel(v.path("nachweise"), typ.path("nachweiseVermittler"), zeit.heute())
                    .forEach(m -> fehlt.add(t(v, "vorname") + " " + t(v, "nachname") + ": " + m));
        }
        if (typ.path("verguetung").asBoolean(false) && (t(p.path("bank"), "iban").isEmpty() || t(p.path("rechnung"), "empfaenger").isEmpty())) {
            fehlt.add("Bankverbindung und Rechnungsempfänger");
        }
        if (!fehlt.isEmpty()) {
            throw new ApiFehler(409, "Es fehlen noch Angaben oder Nachweise: " + String.join("; ", fehlt) + ".", null, "UNVOLLSTAENDIG", Map.of("fehlt", fehlt));
        }
        p.putObject("portalEingereicht").put("am", zeit.jetztIso()).put("von", k.konto().vollerName());
        partnerRepo.partnerSpeichern(p);
        protokoll(k.partnerId(), "PARTNER", k.partnerId(), "PORTAL_EINGEREICHT", k.konto(), "Registrierung im Partnerportal eingereicht: Nachweise vollständig, Prüfung erbeten");
        ObjectNode n = neueNachricht(k.partnerId(), null, "KONTAKT", "Registrierung eingereicht", null);
        beitrag(n, k.konto(), "PORTAL", "Wir haben alle Nachweise hochgeladen und bitten um Prüfung unserer Registrierung.", null);
        portal.nachrichtSpeichern(n);
        mailAn(betreuung(p).orElse(null), "Registrierung eingereicht: " + t(p, "name"), "Guten Tag,\n\n" + t(p, "name") + " (" + k.partnerId() + ") hat die Registrierung im "
                + "Partnerportal eingereicht. Bitte prüfen Sie die Angaben, ergänzen Sie Kategorie und Betreuung und schließen Sie die Registrierung ab.",
                "/vertrieb/partner/" + k.partnerId());
        return stammdaten(konten.kontext(k.konto()));
    }

    // ================================================================== Dokumente

    private boolean sichtbar(Kontext k, JsonNode d) {
        if (!"AKTIV".equals(t(d, "status"))) return false;
        if (!t(d, "partnerId").isEmpty() && !k.partnerId().equals(t(d, "partnerId"))) return false;
        if (d.path("typen").isArray() && !d.path("typen").isEmpty()) {
            boolean passt = false;
            for (JsonNode x : d.path("typen")) if (x.asString("").equals(t(k.partner(), "typ"))) passt = true;
            if (!passt) return false;
        }
        return k.unternehmen() || d.path("fuerVermittler").asBoolean(true);
    }

    /** Bibliothek: Dokumente der Kasse, Vertragsunterlagen des Partners und Abrechnungsbelege. */
    public List<ObjectNode> dokumente(Kontext k) {
        List<ObjectNode> l = new ArrayList<>();
        Map<String, String> gelesen = portal.kenntnisnahmenVon(k.konto().id);
        for (ObjectNode d : portal.dokumente()) {
            if (!sichtbar(k, d)) continue;
            ObjectNode o = json.createObjectNode().put("id", t(d, "id")).put("kategorie", t(d, "kategorie")).put("kategorieText", KATEGORIEN.get(t(d, "kategorie")))
                    .put("titel", t(d, "titel")).put("beschreibung", t(d, "beschreibung")).put("version", t(d, "version")).put("dateiname", t(d, "dateiname"))
                    .put("stand", t(d, "gueltigAb").isEmpty() ? t(d, "erstelltAm") : t(d, "gueltigAb"));
            if (d.path("bestaetigungPflicht").asBoolean(false)) {
                o.put("bestaetigungPflicht", true);
                if (gelesen.containsKey(t(d, "id"))) o.put("bestaetigtAm", gelesen.get(t(d, "id")));
                else o.put("bestaetigungOffen", true);
            }
            l.add(o);
        }
        if (k.unternehmen()) {
            for (JsonNode v : k.partner().path("vertraege")) {
                if (!List.of("FREIGEGEBEN", "ABGELOEST", "GEKUENDIGT", "BEENDET").contains(t(v, "status"))) continue;
                for (JsonNode d : v.path("dokumente")) {
                    l.add(json.createObjectNode().put("id", "V:" + t(v, "id") + ":" + t(d, "dateiId")).put("kategorie", "VERTRAG").put("kategorieText", KATEGORIEN.get("VERTRAG"))
                            .put("titel", "Vertrag, Version " + v.path("version").asInt() + " (" + Partnerregeln.VERTRAGSSTATUS.getOrDefault(t(v, "status"), t(v, "status")) + ")")
                            .put("beschreibung", t(v, "verguetungsvereinbarung")).put("dateiname", t(d, "dateiname")).put("stand", t(v, "beginn")));
                }
            }
        }
        for (JsonNode a : abrechnungen(k).path("abrechnungen")) {
            l.add(json.createObjectNode().put("id", "A:" + t(a, "id")).put("kategorie", "ABRECHNUNG").put("kategorieText", KATEGORIEN.get("ABRECHNUNG"))
                    .put("titel", "Abrechnung " + t(a, "periode") + " (" + t(a, "id") + ")").put("beschreibung", t(a, "summe") + " – " + t(a, "statusText"))
                    .put("dateiname", "Abrechnung_" + t(a, "id") + ".pdf").put("stand", t(a, "erstelltAm")));
        }
        return l;
    }

    public record Inhalt(String name, String mimeType, byte[] daten) {
    }

    public Inhalt dokumentInhalt(Kontext k, String id) {
        if (id.startsWith("A:")) {
            Beleg b = beleg(k, id.substring(2));
            return new Inhalt(b.dateiname(), "application/pdf", b.inhalt());
        }
        String dateiId;
        if (id.startsWith("V:")) {
            nurUnternehmen(k);
            String[] teile = id.split(":", 3);
            dateiId = null;
            for (JsonNode v : k.partner().path("vertraege")) {
                if (!teile[1].equals(t(v, "id")) || "ENTWURF".equals(t(v, "status")) || "IN_FREIGABE".equals(t(v, "status"))) continue;
                for (JsonNode d : v.path("dokumente")) if (teile.length == 3 && teile[2].equals(t(d, "dateiId"))) dateiId = teile[2];
            }
            if (dateiId == null) throw nichtGefunden("Dokument");
        } else {
            ObjectNode d = portal.dokument(id).filter(x -> sichtbar(k, x)).orElseThrow(() -> nichtGefunden("Dokument"));
            dateiId = t(d, "dateiId");
        }
        Dateiablage.Datei datei = dateien.finden(dateiId).orElseThrow(() -> nichtGefunden("Dokument"));
        return new Inhalt(datei.name(), datei.mimeType(), dateien.inhalt(dateiId).orElseThrow());
    }

    /** Kenntnisnahme einer Richtlinie bestätigen (je Konto einmal, im Revisionsprotokoll). */
    public List<ObjectNode> kenntnisnehmen(Kontext k, String id) {
        ObjectNode d = portal.dokument(id).filter(x -> sichtbar(k, x)).orElseThrow(() -> nichtGefunden("Dokument"));
        if (!d.path("bestaetigungPflicht").asBoolean(false)) throw new ApiFehler(409, "Für dieses Dokument ist keine Bestätigung vorgesehen.", null, "KEINE_BESTAETIGUNG");
        if (portal.kenntnisnehmen(id, k.konto().id)) {
            protokoll(k.partnerId(), "DOKUMENT", id, "KENNTNISNAHME", k.konto(), "Kenntnisnahme bestätigt: " + t(d, "titel") + " (Fassung " + t(d, "version") + ")");
        }
        return dokumente(k);
    }

    // ---- VitaSale: Bibliothek pflegen

    private static void bibliothekRecht(Benutzer b) {
        if (!Partnerregeln.darfPflegen(b) && !Benutzer.COMPLIANCE.equals(b.rolle)) throw new ApiFehler(403, "Die Bibliothek pflegen Partnerbetreuung, Compliance und Vertriebsleitung.");
    }

    public List<ObjectNode> bibliothek(Benutzer b) {
        bibliothekRecht(b);
        List<ObjectNode> l = new ArrayList<>();
        for (ObjectNode d : portal.dokumente()) {
            if (!t(d, "partnerId").isEmpty() && partnerRepo.partner(t(d, "partnerId")).filter(p -> Partnerregeln.sichtbar(p, b)).isEmpty()) continue;
            ObjectNode o = d.deepCopy();
            o.put("kategorieText", KATEGORIEN.get(t(d, "kategorie")));
            if (!t(d, "partnerId").isEmpty()) partnerRepo.partner(t(d, "partnerId")).ifPresent(p -> o.put("partnerName", t(p, "name")));
            if (d.path("bestaetigungPflicht").asBoolean(false)) {
                ArrayNode kn = o.putArray("kenntnisnahmen");
                portal.kenntnisnahmenZu(t(d, "id")).forEach((kid, am) -> benutzer.nachId(kid).ifPresent(x -> kn.addObject().put("name", x.vollerName())
                        .put("partner", partnerRepo.partner(x.profilText("partnerId")).map(p -> t(p, "name")).orElse("")).put("am", am)));
            }
            l.add(o);
        }
        return l;
    }

    /** Dokument in die Bibliothek stellen: für alle Partner (ggf. nur bestimmte Typen) oder für einen Partner. Richtlinien gibt die Compliance heraus. */
    public ObjectNode dokumentAnlegen(JsonNode e, Benutzer b) {
        bibliothekRecht(b);
        List<FeldFehler> f = new ArrayList<>();
        String kat = t(e, "kategorie");
        if (!KATEGORIEN.containsKey(kat) || "ABRECHNUNG".equals(kat)) f.add(new FeldFehler("kategorie", "Bitte wählen Sie die Art des Dokuments."));
        if ("RICHTLINIE".equals(kat) && !Benutzer.COMPLIANCE.equals(b.rolle) && !Benutzer.VERTRIEBSLEITUNG.equals(b.rolle)) {
            f.add(new FeldFehler("kategorie", "Richtlinien und Verhaltensvorgaben gibt die Compliance oder die Vertriebsleitung heraus."));
        }
        if (t(e, "titel").isEmpty()) f.add(new FeldFehler("titel", "Bitte geben Sie einen Titel an."));
        Optional<Dateiablage.Datei> datei = t(e, "dateiId").isEmpty() ? Optional.empty() : dateien.finden(t(e, "dateiId"));
        if (datei.isEmpty()) f.add(new FeldFehler("datei", "Bitte laden Sie das Dokument als PDF, JPG oder PNG hoch."));
        String pid = t(e, "partnerId");
        if (!pid.isEmpty() && partnerRepo.partner(pid).filter(p -> Partnerregeln.sichtbar(p, b)).isEmpty()) f.add(new FeldFehler("partnerId", "Partner nicht gefunden."));
        if ("VERTRAG".equals(kat) && pid.isEmpty()) f.add(new FeldFehler("partnerId", "Vertragsunterlagen gehören zu einem Partner."));
        if (!f.isEmpty()) throw validierung(f);
        ObjectNode d = json.createObjectNode();
        d.put("id", portal.neueDokumentnummer()).put("kategorie", kat).put("status", "AKTIV").put("titel", t(e, "titel")).put("beschreibung", t(e, "beschreibung"))
                .put("version", t(e, "version").isEmpty() ? "1" : t(e, "version")).put("dateiId", datei.get().id()).put("dateiname", datei.get().name())
                .put("bestaetigungPflicht", "RICHTLINIE".equals(kat) && e.path("bestaetigungPflicht").asBoolean(true))
                .put("fuerVermittler", !"VERTRAG".equals(kat) && e.path("fuerVermittler").asBoolean(true))
                .put("gueltigAb", t(e, "gueltigAb").isEmpty() ? zeit.heute().toString() : t(e, "gueltigAb"))
                .put("erstelltVon", b.vollerName()).put("erstelltAm", zeit.jetztIso());
        if (!pid.isEmpty()) d.put("partnerId", pid);
        ArrayNode typen = d.putArray("typen");
        for (JsonNode x : e.path("typen")) if (partnerRepo.typ(x.asString("")).isPresent()) typen.add(x.asString());
        portal.dokumentSpeichern(d);
        protokoll(pid.isEmpty() ? null : pid, "DOKUMENT", t(d, "id"), "VEROEFFENTLICHT", b, "Dokument im Partnerportal veröffentlicht: " + t(d, "titel") + " ("
                + KATEGORIEN.get(kat) + ", Fassung " + t(d, "version") + ")" + (pid.isEmpty() ? " für alle Partner" : ""));
        // Neue Richtlinien und partnerbezogene Unterlagen kündigen wir an
        if ("RICHTLINIE".equals(kat) || !pid.isEmpty()) {
            for (ObjectNode p : partnerRepo.partner()) {
                if (!sichtbarFuerPartner(d, p)) continue;
                meldungVerteilen(new Portalmeldung(t(p, "id"), null, "Neues Dokument", ("RICHTLINIE".equals(kat) ? "Neue Richtlinie zur Kenntnisnahme: " : "Neues Dokument: ")
                        + t(d, "titel"), "/partnerportal/dokumente", !d.path("fuerVermittler").asBoolean(true)));
            }
        }
        return d;
    }

    private static boolean sichtbarFuerPartner(JsonNode d, JsonNode p) {
        if (List.of("INAKTIV").contains(t(p, "status"))) return false;
        if (!t(d, "partnerId").isEmpty() && !t(d, "partnerId").equals(t(p, "id"))) return false;
        if (d.path("typen").isArray() && !d.path("typen").isEmpty()) {
            for (JsonNode x : d.path("typen")) if (x.asString("").equals(t(p, "typ"))) return true;
            return false;
        }
        return true;
    }

    public ObjectNode dokumentZurueckziehen(String id, Benutzer b) {
        bibliothekRecht(b);
        ObjectNode d = portal.dokument(id).orElseThrow(() -> nichtGefunden("Dokument"));
        if (!"AKTIV".equals(t(d, "status"))) throw new ApiFehler(409, "Das Dokument ist bereits zurückgezogen.", null, "STATUS");
        if ("RICHTLINIE".equals(t(d, "kategorie")) && !Benutzer.COMPLIANCE.equals(b.rolle) && !Benutzer.VERTRIEBSLEITUNG.equals(b.rolle)) {
            throw new ApiFehler(403, "Richtlinien zieht die Compliance oder die Vertriebsleitung zurück.");
        }
        d.put("status", "ZURUECKGEZOGEN").put("zurueckgezogenVon", b.vollerName()).put("zurueckgezogenAm", zeit.jetztIso());
        portal.dokumentSpeichern(d);
        protokoll(t(d, "partnerId").isEmpty() ? null : t(d, "partnerId"), "DOKUMENT", id, "ZURUECKGEZOGEN", b, "Dokument im Partnerportal zurückgezogen: " + t(d, "titel"));
        return d;
    }

    // ================================================================== Nachrichten

    private ObjectNode neueNachricht(String partnerId, String vermittlerId, String thema, String betreff, String bezug) {
        ObjectNode n = json.createObjectNode();
        n.put("id", portal.neueNachrichtennummer()).put("partnerId", partnerId).put("thema", thema).put("status", "OFFEN").put("betreff", betreff)
                .put("erstelltAm", zeit.jetztIso());
        partnerRepo.partner(partnerId).ifPresent(p -> n.put("partnerName", t(p, "name")));
        if (vermittlerId != null) n.put("vermittlerId", vermittlerId);
        if (bezug != null && !bezug.isBlank()) n.put("bezug", bezug);
        n.putArray("beitraege");
        return n;
    }

    private void beitrag(ObjectNode n, Benutzer von, String seite, String text, Dateiablage.Datei datei) {
        ObjectNode b = n.withArray("beitraege").addObject().put("zeitpunkt", zeit.jetztIso()).put("von", von.vollerName()).put("vonId", von.id).put("seite", seite)
                .put("text", text);
        if (datei != null) b.put("dateiId", datei.id()).put("dateiname", datei.name());
        n.put("letzteSeite", seite).put("geaendertAm", zeit.jetztIso());
        if ("PORTAL".equals(seite)) n.put("gelesenIntern", false).put("gelesenPortal", true);
        else n.put("gelesenPortal", false).put("gelesenIntern", true);
    }

    private static String nachrichtText(JsonNode e, int max) {
        String text = t(e, "text");
        if (text.isEmpty()) throw new ApiFehler(400, "Bitte schreiben Sie eine Nachricht.", "text");
        if (text.length() > max) throw new ApiFehler(400, "Höchstens " + max + " Zeichen.", "text");
        return text;
    }

    private boolean siehtNachricht(Kontext k, JsonNode n) {
        if (!k.partnerId().equals(t(n, "partnerId"))) return false;
        if (k.unternehmen()) return true;
        if (k.vermittler() != null && t(k.vermittler(), "id").equals(t(n, "vermittlerId"))) return true;
        return t(n, "erstelltVonId").equals(k.konto().id);
    }

    private List<ObjectNode> sichtbareNachrichten(Kontext k) {
        return portal.nachrichtenVon(k.partnerId()).stream().filter(n -> siehtNachricht(k, n)).toList();
    }

    /** Nachricht für die Anzeige; Dateien der Beiträge lädt das Portal über die Nachricht. */
    private ObjectNode nachrichtAnzeige(ObjectNode n, boolean intern) {
        ObjectNode o = n.deepCopy();
        o.put("themaText", THEMEN.get(t(n, "thema"))).put("statusText", NACHRICHTSTATUS.get(t(n, "status")));
        o.put("ungelesen", !(intern ? n.path("gelesenIntern") : n.path("gelesenPortal")).asBoolean(true));
        if (!intern) {
            for (JsonNode b : o.path("beitraege")) ((ObjectNode) b).remove("vonId");
            o.remove("gelesenIntern");
        }
        return o;
    }

    public ArrayNode nachrichten(Kontext k) {
        ArrayNode l = json.createArrayNode();
        sichtbareNachrichten(k).forEach(n -> {
            ObjectNode o = nachrichtAnzeige(n, false);
            o.remove("beitraege");
            o.put("anzahl", n.path("beitraege").size());
            l.add(o);
        });
        return l;
    }

    public ObjectNode nachricht(Kontext k, String id) {
        ObjectNode n = portal.nachricht(id).filter(x -> siehtNachricht(k, x)).orElseThrow(() -> nichtGefunden("Nachricht"));
        if (!n.path("gelesenPortal").asBoolean(true)) {
            n.put("gelesenPortal", true);
            portal.nachrichtSpeichern(n);
        }
        return nachrichtAnzeige(n, false);
    }

    /** Neue Nachricht aus dem Portal: Kontakt, Rückfrage (mit Bezug auf Vermittlung oder Abrechnung) oder Support. */
    public ObjectNode nachrichtSenden(Kontext k, JsonNode e) {
        String thema = t(e, "thema");
        List<FeldFehler> f = new ArrayList<>();
        if (!THEMEN.containsKey(thema)) f.add(new FeldFehler("thema", "Bitte wählen Sie das Thema."));
        String betreff = t(e, "betreff");
        if (betreff.isEmpty()) f.add(new FeldFehler("betreff", "Bitte geben Sie einen Betreff an."));
        else if (betreff.length() > 120) f.add(new FeldFehler("betreff", "Höchstens 120 Zeichen."));
        String text = t(e, "text");
        if (text.isEmpty()) f.add(new FeldFehler("text", "Bitte schreiben Sie eine Nachricht."));
        else if (text.length() > 4000) f.add(new FeldFehler("text", "Höchstens 4000 Zeichen."));
        String bezug = t(e, "bezug").toUpperCase(java.util.Locale.ROOT);
        if (!bezug.isEmpty()) {
            boolean ok = bezug.startsWith("AB-") ? verguetungRepo.abrechnung(bezug).filter(a -> k.partnerId().equals(t(a, "partnerId"))).isPresent()
                    : verguetungRepo.vermittlung(bezug).filter(v -> k.partnerId().equals(t(v, "partnerId")) && k.siehtVermittler(t(v, "vermittlerId"))).isPresent();
            if (!ok) f.add(new FeldFehler("bezug", "Diese Vermittlung oder Abrechnung gibt es in Ihrem Portal nicht."));
        } else if ("RUECKFRAGE".equals(thema)) {
            f.add(new FeldFehler("bezug", "Bitte nennen Sie die Vermittlung oder Abrechnung, zu der Sie eine Frage haben."));
        }
        Optional<Dateiablage.Datei> datei = eigeneDatei(e, k);
        if (!t(e, "dateiId").isEmpty() && datei.isEmpty()) f.add(new FeldFehler("datei", "Der Anhang wurde nicht gefunden – bitte erneut hochladen."));
        if (!f.isEmpty()) throw validierung(f);
        ObjectNode n = neueNachricht(k.partnerId(), k.vermittler() == null ? null : t(k.vermittler(), "id"), thema, betreff, bezug);
        n.put("erstelltVonId", k.konto().id).put("erstelltVon", k.konto().vollerName());
        beitrag(n, k.konto(), "PORTAL", text, datei.orElse(null));
        portal.nachrichtSpeichern(n);
        protokoll(k.partnerId(), "NACHRICHT", t(n, "id"), "EINGEGANGEN", k.konto(), "Nachricht aus dem Partnerportal (" + THEMEN.get(thema) + "): " + betreff);
        mailAn(betreuung(k.partner()).orElse(null), "Neue Nachricht im Partnerportal: " + t(n, "id"), "Guten Tag,\n\n" + t(k.partner(), "name") + " hat im Partnerportal "
                + "eine Nachricht geschrieben (" + THEMEN.get(thema) + ": " + betreff + "). Sie finden sie im Nachrichteneingang von VitaSale.", "/vertrieb/portalnachrichten/" + t(n, "id"));
        return nachrichtAnzeige(n, false);
    }

    public ObjectNode antworten(Kontext k, String id, JsonNode e) {
        ObjectNode n = portal.nachricht(id).filter(x -> siehtNachricht(k, x)).orElseThrow(() -> nichtGefunden("Nachricht"));
        String text = nachrichtText(e, 4000);
        Optional<Dateiablage.Datei> datei = eigeneDatei(e, k);
        if (!t(e, "dateiId").isEmpty() && datei.isEmpty()) throw new ApiFehler(400, "Der Anhang wurde nicht gefunden – bitte erneut hochladen.", "datei");
        beitrag(n, k.konto(), "PORTAL", text, datei.orElse(null));
        n.put("status", "OFFEN");
        portal.nachrichtSpeichern(n);
        mailAn(betreuung(k.partner()).orElse(null), "Antwort im Partnerportal: " + id, "Guten Tag,\n\n" + t(k.partner(), "name") + " hat auf die Nachricht " + id + " („"
                + t(n, "betreff") + "“) geantwortet.", "/vertrieb/portalnachrichten/" + id);
        return nachrichtAnzeige(n, false);
    }

    /** Anhang eines Beitrags (eigene Nachricht des Partners): Dateien beider Seiten. */
    public Inhalt nachrichtAnhang(Kontext k, String id, String dateiId) {
        ObjectNode n = portal.nachricht(id).filter(x -> siehtNachricht(k, x)).orElseThrow(() -> nichtGefunden("Nachricht"));
        return anhang(n, dateiId);
    }

    private Inhalt anhang(JsonNode n, String dateiId) {
        for (JsonNode b : n.path("beitraege")) {
            if (dateiId.equals(t(b, "dateiId"))) {
                Dateiablage.Datei d = dateien.finden(dateiId).orElseThrow(() -> nichtGefunden("Anhang"));
                return new Inhalt(d.name(), d.mimeType(), dateien.inhalt(dateiId).orElseThrow());
            }
        }
        throw nichtGefunden("Anhang");
    }

    // ---- VitaSale: Nachrichteneingang der Partnerbetreuung

    private static void eingangRecht(Benutzer b) {
        if (!Partnerregeln.darfPflegen(b) && !Benutzer.COMPLIANCE.equals(b.rolle)) throw new ApiFehler(403, "Den Nachrichteneingang bearbeiten Partnerbetreuung, Compliance und Vertriebsleitung.");
    }

    private ObjectNode sichtbareNachrichtIntern(String id, Benutzer b) {
        ObjectNode n = portal.nachricht(id).orElseThrow(() -> nichtGefunden("Nachricht"));
        partner.sichtbarerPartner(t(n, "partnerId"), b);
        return n;
    }

    public ArrayNode eingang(Benutzer b) {
        eingangRecht(b);
        ArrayNode l = json.createArrayNode();
        for (ObjectNode n : portal.nachrichten()) {
            if (partnerRepo.partner(t(n, "partnerId")).filter(p -> Partnerregeln.sichtbar(p, b)).isEmpty()) continue;
            ObjectNode o = nachrichtAnzeige(n, true);
            o.remove("beitraege");
            o.put("anzahl", n.path("beitraege").size());
            l.add(o);
        }
        return l;
    }

    public ObjectNode nachrichtIntern(String id, Benutzer b) {
        eingangRecht(b);
        ObjectNode n = sichtbareNachrichtIntern(id, b);
        if (!n.path("gelesenIntern").asBoolean(true)) {
            n.put("gelesenIntern", true);
            portal.nachrichtSpeichern(n);
        }
        return nachrichtAnzeige(n, true);
    }

    /** Neue Rückfrage oder Mitteilung an einen Partner (optional an einen bestimmten Vermittler). */
    public ObjectNode nachrichtAnPartner(String partnerId, JsonNode e, Benutzer b) {
        eingangRecht(b);
        ObjectNode p = partner.sichtbarerPartner(partnerId, b);
        List<FeldFehler> f = new ArrayList<>();
        String thema = t(e, "thema").isEmpty() ? "RUECKFRAGE" : t(e, "thema");
        if (!THEMEN.containsKey(thema)) f.add(new FeldFehler("thema", "Bitte wählen Sie das Thema."));
        if (t(e, "betreff").isEmpty()) f.add(new FeldFehler("betreff", "Bitte geben Sie einen Betreff an."));
        if (t(e, "text").isEmpty()) f.add(new FeldFehler("text", "Bitte schreiben Sie eine Nachricht."));
        else if (t(e, "text").length() > 4000) f.add(new FeldFehler("text", "Höchstens 4000 Zeichen."));
        String vid = t(e, "vermittlerId");
        if (!vid.isEmpty() && partnerRepo.vermittler(vid).filter(v -> partnerId.equals(t(v, "partnerId"))).isEmpty()) {
            f.add(new FeldFehler("vermittlerId", "Dieser Vermittler gehört nicht zum Partner."));
        }
        Optional<Dateiablage.Datei> datei = t(e, "dateiId").isEmpty() ? Optional.empty() : dateien.finden(t(e, "dateiId"));
        if (!f.isEmpty()) throw validierung(f);
        ObjectNode n = neueNachricht(partnerId, vid.isEmpty() ? null : vid, thema, t(e, "betreff"), t(e, "bezug"));
        n.put("erstelltVonId", b.id).put("erstelltVon", b.vollerName());
        beitrag(n, b, "INTERN", t(e, "text"), datei.orElse(null));
        n.put("status", "BEANTWORTET");
        portal.nachrichtSpeichern(n);
        protokoll(partnerId, "NACHRICHT", t(n, "id"), "GESENDET", b, "Nachricht an den Partner (" + THEMEN.get(thema) + "): " + t(e, "betreff"));
        meldungVerteilen(new Portalmeldung(partnerId, vid.isEmpty() ? null : vid, "Neue Nachricht der VitaPlus", t(e, "betreff"), "/partnerportal/nachrichten/" + t(n, "id"),
                vid.isEmpty()));
        return nachrichtAnzeige(n, true);
    }

    public ObjectNode antwortenIntern(String id, JsonNode e, Benutzer b) {
        eingangRecht(b);
        ObjectNode n = sichtbareNachrichtIntern(id, b);
        String text = nachrichtText(e, 4000);
        Optional<Dateiablage.Datei> datei = t(e, "dateiId").isEmpty() ? Optional.empty() : dateien.finden(t(e, "dateiId"));
        beitrag(n, b, "INTERN", text, datei.orElse(null));
        n.put("status", e.path("erledigt").asBoolean(false) ? "ERLEDIGT" : "BEANTWORTET");
        portal.nachrichtSpeichern(n);
        protokoll(t(n, "partnerId"), "NACHRICHT", id, "BEANTWORTET", b, "Nachricht " + id + " beantwortet");
        meldungVerteilen(new Portalmeldung(t(n, "partnerId"), t(n, "vermittlerId").isEmpty() ? null : t(n, "vermittlerId"), "Antwort der VitaPlus",
                "Antwort auf Ihre Nachricht „" + t(n, "betreff") + "“", "/partnerportal/nachrichten/" + id, t(n, "vermittlerId").isEmpty() && t(n, "erstelltVonId").isEmpty()));
        // Eine Nachricht eines Vermittlerkontos erreicht auch dieses Konto, wenn es keinen Vermittler-Bezug hat
        benutzer.nachId(t(n, "erstelltVonId")).filter(Benutzer::istExtern).filter(x -> t(n, "vermittlerId").isEmpty() && Benutzer.EXTERNER_VERMITTLER.equals(x.rolle))
                .ifPresent(x -> benachrichtigeKonto(x, "Antwort der VitaPlus", "Antwort auf Ihre Nachricht „" + t(n, "betreff") + "“", "/partnerportal/nachrichten/" + id));
        return nachrichtAnzeige(n, true);
    }

    public ObjectNode nachrichtErledigt(String id, Benutzer b) {
        eingangRecht(b);
        ObjectNode n = sichtbareNachrichtIntern(id, b);
        n.put("status", "ERLEDIGT").put("gelesenIntern", true);
        portal.nachrichtSpeichern(n);
        protokoll(t(n, "partnerId"), "NACHRICHT", id, "ERLEDIGT", b, "Nachricht " + id + " als erledigt markiert");
        return nachrichtAnzeige(n, true);
    }

    public Inhalt nachrichtAnhangIntern(String id, String dateiId, Benutzer b) {
        eingangRecht(b);
        return anhang(sichtbareNachrichtIntern(id, b), dateiId);
    }

    public ArrayNode nachrichtenZumPartner(String partnerId, Benutzer b) {
        eingangRecht(b);
        partner.sichtbarerPartner(partnerId, b);
        ArrayNode l = json.createArrayNode();
        portal.nachrichtenVon(partnerId).forEach(n -> {
            ObjectNode o = nachrichtAnzeige(n, true);
            o.remove("beitraege");
            o.put("anzahl", n.path("beitraege").size());
            l.add(o);
        });
        return l;
    }

    // ================================================================== Benachrichtigungen

    public ObjectNode benachrichtigungen(Kontext k) {
        List<ObjectNode> l = portal.benachrichtigungen(k.konto().id);
        ObjectNode o = json.createObjectNode();
        o.put("ungelesen", l.stream().filter(x -> !x.path("gelesen").asBoolean()).count());
        ArrayNode a = o.putArray("eintraege");
        l.forEach(a::add);
        return o;
    }

    public ObjectNode gelesen(Kontext k, String id) {
        portal.gelesen(k.konto().id, id);
        return benachrichtigungen(k);
    }

    private void benachrichtigeKonto(Benutzer b, String titel, String text, String link) {
        portal.benachrichtigen(b.id, titel, text, link);
        // Die E-Mail nennt keine Inhalte, nur dass es Neues gibt
        versand.ifAvailable(v -> v.versenden(Versand.Kanal.EMAIL, b.email, "Neuigkeit im Partnerportal der VitaPlus", "Guten Tag " + b.vollerName()
                + ",\n\nin Ihrem Partnerportal gibt es eine Neuigkeit (" + titel + "). Bitte melden Sie sich an, um sie zu lesen.\n\nIhre VitaPlus Partnerbetreuung",
                new Versand.Link("Zum Partnerportal", link), b.id, false));
    }

    /** Verteilt eine Neuigkeit an die aktiven Konten des Partners (Unternehmen; Vermittler, wenn genannt und nicht nur fürs Unternehmen). */
    @EventListener
    public void meldungVerteilen(Portalmeldung m) {
        for (Benutzer b : benutzer.mitProfilwert("partnerId", m.partnerId())) {
            if (!b.istExtern() || b.gesperrt || !"AKTIV".equals(b.konto)) continue;
            boolean an = Benutzer.EXTERNER_PARTNER.equals(b.rolle)
                    || (!m.nurUnternehmen() && m.vermittlerId() != null && m.vermittlerId().equals(b.profilText("vermittlerId")));
            if (an) benachrichtigeKonto(b, m.titel(), m.text(), m.link());
        }
    }
}
