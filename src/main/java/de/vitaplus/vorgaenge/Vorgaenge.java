package de.vitaplus.vorgaenge;

import java.util.List;
import java.util.Map;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.dateien.Dateiablage;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.Zeit;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Gemeinsame Fachlogik rund um Vorgänge: Anlegen, Statuswechsel mit Verlauf, Anhänge prüfen. */
@Service
public class Vorgaenge {

    public static final List<String> OFFENE_STATUS = List.of("EINGEREICHT", "IN_BEARBEITUNG", "RUECKFRAGE");

    private static final Map<String, String> STATUS_TEXT = Map.ofEntries(
            Map.entry("ENTWURF", "Entwurf"), Map.entry("EINGEREICHT", "Eingereicht"), Map.entry("IN_BEARBEITUNG", "In Bearbeitung"),
            Map.entry("RUECKFRAGE", "Rückfrage"), Map.entry("GENEHMIGT", "Genehmigt"), Map.entry("TEILWEISE_GENEHMIGT", "Teilweise genehmigt"),
            Map.entry("ABGELEHNT", "Abgelehnt"), Map.entry("AUSGEZAHLT", "Ausgezahlt"), Map.entry("VERSENDET", "Versendet"),
            Map.entry("STORNIERT", "Storniert"));

    /** Typen, die ohne Sachbearbeitung regelbasiert entschieden werden (Dunkelverarbeitung). */
    private static final List<String> DUNKEL_TYPEN = List.of("KOSTENERSTATTUNG", "FAHRKOSTEN", "ZUZAHLUNGSBEFREIUNG", "DIGA", "DMP", "FAMILIENSTAND",
            "STAATSANGEHOERIGKEIT", "ARBEITGEBERWECHSEL", "BESCHAEFTIGUNGSENDE", "AUSBILDUNG", "STUDIUM", "AUSLAND", "EINKOMMEN", "LEISTUNGSAUSKUNFT",
            "DATENSCHUTZANFRAGE", "RUECKRUF", "MITGLIEDSANTRAG", "PFLEGEHILFSMITTEL", "ENTLASTUNGSBETRAG", "ELTERNZEIT", "KINDERKRANKENGELD",
            "HAUSHALTSHILFE", "KRANKENTRANSPORT", "AKTENEINSICHT", "BONUS_AUSZAHLUNG");

    private static final List<String> ERLAUBTE_TYPEN = List.of("application/pdf", "image/jpeg", "image/png");
    private static final long MAX_BYTES = 5L * 1024 * 1024;

    private final VorgangRepository repo;
    private final BenutzerRepository benutzer;
    private final ApplicationEventPublisher ereignisse;
    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;

    private final Dateiablage dateien;

    public Vorgaenge(VorgangRepository repo, BenutzerRepository benutzer, ApplicationEventPublisher ereignisse, JdbcClient jdbc, JsonMapper json,
                     Zeit zeit, Dateiablage dateien) {
        this.dateien = dateien;
        this.repo = repo;
        this.benutzer = benutzer;
        this.ereignisse = ereignisse;
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
    }

    public static String statusText(String status) {
        return STATUS_TEXT.getOrDefault(status, status);
    }

    public static boolean offen(JsonNode v) {
        return OFFENE_STATUS.contains(v.path("status").asString());
    }

    /** Abgelehnt, teilweise genehmigt oder mit weniger als beantragt ausgezahlt – nicht gegen Widersprüche selbst. */
    public static boolean widerspruchsfaehig(JsonNode v) {
        String typ = v.path("typ").asString(), status = v.path("status").asString();
        if ("WIDERSPRUCH".equals(typ)) return false;
        if ("ABGELEHNT".equals(status) || "TEILWEISE_GENEHMIGT".equals(status)) return true;
        return "AUSGEZAHLT".equals(status) && v.hasNonNull("betragBeantragt")
                && v.path("betragErstattet").asDouble(0) < v.path("betragBeantragt").asDouble();
    }

    public ObjectNode eigener(String id, Benutzer b) {
        return repo.eigener(id, b.id).orElseThrow(() -> new ApiFehler(404, "Vorgang nicht gefunden."));
    }

    /** Neuer Vorgang im Status „Eingereicht“ (noch ohne Verlauf). */
    public ObjectNode neu(Benutzer b, String typ, String titel, ObjectNode daten, ArrayNode anhaenge, Double betrag) {
        ObjectNode v = json.createObjectNode();
        String jetzt = zeit.jetztIso();
        v.put("id", Ids.neu("v"));
        v.put("vorgangsnummer", repo.neueNummer());
        v.put("zustaendig", List.of("FAMILIENVERSICHERUNG", "NAMENSAENDERUNG", "ERSATZKARTE").contains(typ) ? "Mitgliedschaft & Beiträge" : "Leistungen");
        v.put("benutzerId", b.id);
        v.put("typ", typ);
        v.put("titel", titel);
        v.put("status", "EINGEREICHT");
        v.put("erstelltAm", jetzt);
        v.put("geaendertAm", jetzt);
        if (betrag != null) v.put("betragBeantragt", betrag);
        v.set("daten", daten);
        v.set("anhaenge", anhaenge == null ? json.createArrayNode() : anhaenge);
        v.putArray("historie");
        return v;
    }

    /** Bundesland der versicherten Person zum Vorgang (Feiertage, Arbeitstage) */
    public String land(ObjectNode v) {
        return de.vitaplus.gemeinsam.Kalender.bundesland(benutzer.nachId(v.path("benutzerId").asString()).orElse(null));
    }

    /** Antwortfrist einer Rückfrage: 14 Tage, Ende nach § 26 SGB X auf den nächsten Arbeitstag verschoben */
    public String rueckfrageFrist(ObjectNode v) {
        return de.vitaplus.gemeinsam.Kalender.frist(zeit.heute(), de.vitaplus.regelwerk.Fachwerte.RUECKFRAGE_FRIST_TAGE, land(v)).toString();
    }

    /**
     * Statuswechsel mit Verlaufseintrag. Haben nicht die Versicherten selbst gehandelt, wird {@link VorgangStatusGeaendert} gemeldet
     * (daraus macht das Modul kommunikation eine Benachrichtigung).
     */
    public void statusSetzen(ObjectNode v, String status, String text, String von) {
        String jetzt = zeit.jetztIso();
        v.put("status", status);
        v.put("geaendertAm", jetzt);
        ObjectNode h = ((ArrayNode) v.path("historie")).addObject();
        h.put("zeitpunkt", jetzt);
        h.put("status", status);
        h.put("text", text);
        h.put("von", von);
        benutzer.nachId(v.path("benutzerId").asString()).filter(b -> !von.equals(b.vollerName())).ifPresent(b ->
                ereignisse.publishEvent(new VorgangStatusGeaendert(b, v.path("id").asString(), v.path("vorgangsnummer").asString(), status,
                        STATUS_TEXT.getOrDefault(status, status))));
    }

    /** Legt den Vorgang im Bestand an und startet – außer bei Entwürfen – die maschinelle Weiterverarbeitung. */
    public void eingangErfassen(ObjectNode v) {
        verarbeitungStarten(v);
        repo.anlegen(v);
    }

    /** Wird die Antragsart regelbasiert ohne Sachbearbeitung entschieden (Dunkelverarbeitung)? */
    public static boolean dunkel(String typ) {
        return DUNKEL_TYPEN.contains(typ);
    }

    public void verarbeitungStarten(ObjectNode v) {
        if ("ENTWURF".equals(v.path("status").asString()) || v.has("verarbeitung")) return;
        ObjectNode p = v.putObject("verarbeitung");
        p.put("eingang", zeit.jetzt().toEpochMilli());
        p.put("spur", DUNKEL_TYPEN.contains(v.path("typ").asString()) ? "DUNKEL" : "SACHBEARBEITUNG");
    }

    /**
     * Nur Dateien, die über {@code POST /api/dateien} angenommen wurden; Name, Größe und Typ kommen aus dem Bestand,
     * nicht vom Client. Liefert die bereinigte Liste.
     */
    public ArrayNode anhaengePruefen(JsonNode anhaenge, boolean pflichtig, int max) {
        ArrayNode liste = anhaenge != null && anhaenge.isArray() ? (ArrayNode) anhaenge.deepCopy() : json.createArrayNode();
        if (pflichtig && liste.isEmpty()) throw new ApiFehler(400, "Bitte laden Sie mindestens einen Beleg hoch.", "anhaenge");
        if (liste.size() > max) throw new ApiFehler(400, "Es sind höchstens " + max + " Dateien erlaubt.", "anhaenge");
        for (JsonNode d : liste) {
            String id = d.path("id").asString("");
            Dateiablage.Datei o = dateien.finden(id).orElseThrow(() -> new ApiFehler(400,
                    "Die Datei „" + d.path("name").asString("ohne Namen") + "“ liegt uns nicht vor. Bitte laden Sie sie erneut hoch.", "anhaenge", "DATEI_UNBEKANNT"));
            ObjectNode a = (ObjectNode) d;
            a.put("name", o.name());
            a.put("groesseBytes", o.groesseBytes());
            a.put("mimeType", o.mimeType());
            a.put("hochgeladenAm", o.hochgeladenAm());
            if (!ERLAUBTE_TYPEN.contains(o.mimeType())) throw new ApiFehler(415, "Der Dateityp von „" + o.name() + "“ wird nicht unterstützt.", "anhaenge");
            if (o.groesseBytes() > MAX_BYTES) throw new ApiFehler(413, "Die Datei „" + o.name() + "“ ist größer als 5 MB.", "anhaenge");
        }
        return liste;
    }
}
