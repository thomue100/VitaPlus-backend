package de.vitaplus.vertrieb;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.dateien.Dateiablage;
import de.vitaplus.formulare.Formularpruefung.FeldFehler;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Pruefregeln;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.vertrieb.internal.LeadRepository;
import de.vitaplus.vertrieb.internal.PartnerRepository;
import de.vitaplus.vertrieb.internal.VerguetungRepository;
import de.vitaplus.vorgaenge.VorgangRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Vergütung (VitaSale): Vermittlungen mit eindeutiger Zuordnung, Bewertung nach den Voraussetzungen der Vergütungsfähigkeit,
 * Prüfung und Freigabe durch zwei Personen, Abrechnung je Partner und Monat mit Rechnung oder Gutschrift, Zahlungsfreigabe,
 * Storno und Korrekturbuchungen, versionierte Vergütungsmodelle mit Compliance-Freigabe und Compliance-Kontrollen. Prüfungen und
 * Freigaben stehen im Revisionsprotokoll. Fälliges (Bewertung, Storno, Periodenabschluss) wird ohne Timer nachgeholt.
 */
@Service
public class Verguetung {

    /** Häufung: so viele Vermittlungen eines Vermittlers in 30 Tagen gelten als auffällig. */
    static final int HAEUFUNG_30_TAGE = 5;
    /** Stornoquote ab diesem Anteil (in Prozent) bei mindestens {@link #STORNO_MINDESTENS} vergüteten Vermittlungen. */
    static final int STORNOQUOTE_PROZENT = 30;
    static final int STORNO_MINDESTENS = 3;
    /** Abgelehnte Vermittlungsversuche über gesperrte oder nicht freigegebene Partner in 30 Tagen. */
    static final int ABGELEHNTE_VERSUCHE = 3;
    static final long MITGLIEDER_VORGABE = 250_000;

    private final VerguetungRepository repo;
    private final PartnerRepository partner;
    private final LeadRepository leads;
    private final VorgangRepository vorgaenge;
    private final BenutzerRepository benutzer;
    private final Dateiablage dateien;
    private final Zeit zeit;
    private final JsonMapper json;
    private final ApplicationEventPublisher ereignisse;

    public Verguetung(VerguetungRepository repo, PartnerRepository partner, LeadRepository leads, VorgangRepository vorgaenge, BenutzerRepository benutzer,
                      Dateiablage dateien, Zeit zeit, JsonMapper json, ApplicationEventPublisher ereignisse) {
        this.ereignisse = ereignisse;
        this.repo = repo;
        this.partner = partner;
        this.leads = leads;
        this.vorgaenge = vorgaenge;
        this.benutzer = benutzer;
        this.dateien = dateien;
        this.zeit = zeit;
        this.json = json;
    }

    private static String t(JsonNode d, String feld) {
        return Partnerregeln.t(d, feld);
    }

    private static ApiFehler validierung(List<FeldFehler> fehler) {
        return new ApiFehler(400, fehler.getFirst().meldung(), fehler.getFirst().feld(), "VALIDIERUNG", fehler);
    }

    private static ApiFehler feld(String feld, String meldung) {
        return validierung(List.of(new FeldFehler(feld, meldung)));
    }

    private static ApiFehler konflikt(String meldung, String code) {
        return new ApiFehler(409, meldung, null, code);
    }

    private static ApiFehler keinRecht(String meldung) {
        return new ApiFehler(403, meldung);
    }

    private static boolean rolle(Benutzer b, String... rollen) {
        for (String r : rollen) if (r.equals(b.rolle)) return true;
        return false;
    }

    private static void vierAugen(String vorherId, Benutzer b, String was) {
        if (b.id.equals(vorherId)) throw new ApiFehler(409, was + " muss eine zweite Person vornehmen (Vier-Augen-Prinzip).", null, "VIER_AUGEN");
    }

    private ObjectNode protokoll(String partnerId, String objekt, String objektId, String aktion, Benutzer b, String text) {
        ObjectNode e = json.createObjectNode();
        e.put("zeitpunkt", zeit.jetztIso());
        if (partnerId != null) e.put("partnerId", partnerId);
        e.put("objekt", objekt);
        if (objektId != null) e.put("objektId", objektId);
        e.put("aktion", aktion);
        if (b != null) e.put("werId", b.id).put("wer", b.vollerName()).put("rolle", b.rolle);
        else e.put("wer", "System");
        if (text != null) e.put("text", text);
        partner.protokollieren(e);
        return e;
    }

    private ObjectNode wer(ObjectNode o, String praefix, Benutzer b) {
        o.put(praefix + "VonId", b.id).put(praefix + "Von", b.vollerName()).put(praefix + "Am", zeit.jetztIso());
        return o;
    }

    private String partnername(String partnerId) {
        return partner.partner(partnerId).map(p -> t(p, "name")).orElse(partnerId);
    }

    // ================================================================== Vermittlungen erfassen

    /**
     * Legt beim Lead mit Vermittler-ID die Vermittlung an und schreibt den Stand des Partners zum Zeitpunkt der Übermittlung fest
     * (Status, Vertrag, Nachweise, Erlaubnis). Mehrfachmeldungen und bestehende Interessentenbeziehungen gehen in die Klärung.
     *
     * @param nachtraeglich die Vermittler-ID wurde an einem bereits erfassten Lead eingetragen
     */
    public Optional<ObjectNode> erfassen(ObjectNode lead, Benutzer b, boolean nachtraeglich) {
        String vid = t(lead, "vermittlerId");
        if (vid.isEmpty() || repo.vermittlungZumLead(t(lead, "id")).isPresent()) return Optional.empty();
        ObjectNode vm = partner.vermittler(vid).orElseThrow();
        ObjectNode p = partner.partner(t(vm, "partnerId")).orElseThrow();
        ObjectNode typ = partner.typ(t(p, "typ")).orElse(json.createObjectNode());
        LocalDate heute = zeit.heute();
        ObjectNode v = json.createObjectNode();
        v.put("id", repo.neueVermittlungsnummer());
        v.put("leadId", t(lead, "id")).put("leadNummer", t(lead, "nummer"));
        v.put("interessent", (t(lead, "vorname") + " " + t(lead, "nachname")).strip());
        v.put("partnerId", t(p, "id")).put("partnerName", t(p, "name")).put("vermittlerId", vid).put("vermittlerName", t(vm, "vorname") + " " + t(vm, "nachname"));
        v.put("uebermitteltAm", zeit.jetztIso());
        v.set("stand", stand(p, vm, typ, heute));
        ObjectNode herkunft = v.putObject("herkunft");
        herkunft.put("quelle", Leadregeln.QUELLEN.getOrDefault(t(lead, "quelle"), t(lead, "quelle")));
        if (!t(lead, "kanal").isEmpty()) herkunft.put("kanal", Leadregeln.KANAELE.getOrDefault(t(lead, "kanal"), t(lead, "kanal")));
        herkunft.put("erfasstVon", b == null ? "System" : b.vollerName()).put("leadErfasstAm", t(lead, "erstelltAm"));
        List<String> hinweise = klaerungsbedarf(lead, nachtraeglich);
        v.put("zuordnung", hinweise.isEmpty() ? "EINDEUTIG" : "KLAERUNG");
        ArrayNode h = v.putArray("hinweise");
        hinweise.forEach(h::add);
        v.put("status", hinweise.isEmpty() ? "OFFEN" : "KLAERUNG");
        v.put("leadStatus", Verguetungsregeln.leadstatus(t(lead, "status"), null, false, t(v, "status")));
        v.putArray("verlauf");
        verlauf(v, b, "Vermittlung übermittelt (Lead " + t(lead, "nummer") + ")");
        portalVerlauf(v, "Interessent übermittelt" + (hinweise.isEmpty() ? "" : " – die Zuordnung wird geprüft"));
        repo.vermittlungAnlegen(v, null);
        protokoll(t(p, "id"), "VERMITTLUNG", t(v, "id"), "ERFASST", b, "Vermittlung " + t(v, "id") + " erfasst: Lead " + t(lead, "nummer") + " über " + t(v, "vermittlerName")
                + " (" + vid + ")" + (hinweise.isEmpty() ? "" : " – Klärung nötig: " + String.join("; ", hinweise)));
        return Optional.of(v);
    }

    /** Stand des Partners und Vermittlers in diesem Moment (für die Vergütungsfähigkeit maßgeblich). */
    private ObjectNode stand(JsonNode p, JsonNode vm, JsonNode typ, LocalDate heute) {
        ObjectNode s = json.createObjectNode();
        s.put("zeitpunkt", zeit.jetztIso());
        s.put("partnerStatus", t(p, "status")).put("vermittlerStatus", t(vm, "status"));
        s.put("typ", t(p, "typ")).put("typName", typ.path("name").asString(t(p, "typ"))).put("vermittlerTyp", t(vm, "typ"));
        s.put("klasse", Verguetungsregeln.klasse(t(p, "typ"), typ, t(vm, "typ")).orElse(""));
        s.put("vertragPflicht", typ.path("vertragPflicht").asBoolean(false));
        s.put("vertragsstatus", Partnerregeln.vertragsstatus(p, heute));
        Partnerregeln.gueltigerVertrag(p).ifPresent(g -> s.put("vertragVersion", g.path("version").asInt()).put("verguetungsvereinbarung", t(g, "verguetungsvereinbarung")));
        ArrayNode m = s.putArray("nachweisMaengel");
        Partnerregeln.nachweisMaengel(p.path("nachweise"), typ.path("nachweisePartner"), heute).forEach(x -> m.add("Partner: " + x));
        Partnerregeln.nachweisMaengel(vm.path("nachweise"), typ.path("nachweiseVermittler"), heute).forEach(x -> m.add("Vermittler: " + x));
        s.put("erlaubnis", Partnerregeln.nachweisMaengel(p.path("nachweise"), json.createArrayNode().add("ERLAUBNIS_GEWERBE"), heute).isEmpty());
        return s;
    }

    /** Mehrfachmeldung (dieselbe Person über mehrere Vermittlungen) und bestehende Interessentenbeziehung. */
    private List<String> klaerungsbedarf(ObjectNode lead, boolean nachtraeglich) {
        List<String> h = new ArrayList<>();
        for (ObjectNode andere : repo.vermittlungen()) {
            if (List.of("NICHT_ZUSTANDE_GEKOMMEN", "STORNIERT").contains(t(andere, "status"))) continue;
            Optional<ObjectNode> l = leads.finden(t(andere, "leadId"));
            if (l.isEmpty() || t(l.get(), "id").equals(t(lead, "id"))) continue;
            Leadregeln.dublette(lead, l.get()).ifPresent(d -> h.add("Mehrfachmeldung: dieselbe Person wurde bereits als " + t(andere, "id") + " über "
                    + t(andere, "vermittlerName") + " (" + t(andere, "partnerName") + ") übermittelt (" + d[2] + ")"));
        }
        // Bestand vor der Vermittlung: der Lead war schon erfasst, bevor die Vermittler-ID eingetragen wurde
        String erfasst = t(lead, "erstelltAm");
        if (nachtraeglich && !erfasst.isEmpty()) {
            h.add("Bestehende Interessentenbeziehung: der Lead war seit " + Datum.format(erfasst.substring(0, 10)) + " erfasst (Quelle „"
                    + Leadregeln.QUELLEN.getOrDefault(t(lead, "quelle"), t(lead, "quelle")) + "“), bevor die Vermittlung eingetragen wurde");
        }
        for (ObjectNode l : leads.alle()) {
            if (t(l, "id").equals(t(lead, "id")) || !t(l, "vermittlerId").isEmpty()) continue;
            Leadregeln.dublette(lead, l).ifPresent(d -> h.add("Bestehende Interessentenbeziehung: Lead " + t(l, "nummer") + " ohne Vermittler ("
                    + Leadregeln.STATUS.getOrDefault(t(l, "status"), t(l, "status")) + ", " + d[2] + ")"));
        }
        return h;
    }

    private void verlauf(ObjectNode v, Benutzer b, String text) {
        ArrayNode a = v.path("verlauf").isArray() ? (ArrayNode) v.path("verlauf") : v.putArray("verlauf");
        a.addObject().put("zeitpunkt", zeit.jetztIso()).put("wer", b == null ? "System" : b.vollerName()).put("text", text);
    }

    /** Verlauf, wie ihn das Partnerportal zeigt: nur Stufen, ohne Mitgliedschafts- und interne Prüfangaben. */
    private void portalVerlauf(ObjectNode v, String text) {
        if (text == null) return;
        ArrayNode a = v.path("portalVerlauf").isArray() ? (ArrayNode) v.path("portalVerlauf") : v.putArray("portalVerlauf");
        if (!a.isEmpty() && text.equals(a.get(a.size() - 1).path("text").asString())) return;
        a.addObject().put("zeitpunkt", zeit.jetztIso()).put("text", text);
    }

    private void status(ObjectNode v, String neu, Benutzer b, String aktion, String text) {
        String alt = t(v, "status");
        v.put("status", neu);
        verlauf(v, b, text);
        String portal = Verguetungsregeln.PORTALSTATUS.get(neu);
        if (portal != null && !portal.equals(Verguetungsregeln.PORTALSTATUS.get(alt))) {
            portalVerlauf(v, "Vergütung: " + portal);
            ereignisse.publishEvent(new Portalmeldung(t(v, "partnerId"), t(v, "vermittlerId"), "Vermittlung " + t(v, "id"), "Neuer Stand der Vergütung: " + portal,
                    "/partnerportal/vermittlungen/" + t(v, "id"), false));
        }
        repo.vermittlungSpeichern(v);
        ObjectNode pr = protokoll(t(v, "partnerId"), "VERMITTLUNG", t(v, "id"), aktion, b, "Vermittlung " + t(v, "id") + ": " + text);
        pr.put("vorStatus", alt).put("nachStatus", neu);
    }

    /** Die Vermittlung zu einem Lead (für die Anzeige am Lead). */
    public Optional<ObjectNode> zumLead(String leadId) {
        return repo.vermittlungZumLead(leadId);
    }

    // ================================================================== Lesen

    private void lesenPruefen(Benutzer b) {
        if (!rolle(b, Benutzer.ABRECHNUNG, Benutzer.COMPLIANCE, Benutzer.VERTRIEBSLEITUNG)) throw keinRecht("Keine Berechtigung für die Vergütung.");
    }

    public List<ObjectNode> vermittlungen(Benutzer b) {
        lesenPruefen(b);
        return repo.vermittlungen().stream().map(this::anzeige).toList();
    }

    public ObjectNode vermittlung(String id, Benutzer b) {
        lesenPruefen(b);
        ObjectNode v = repo.vermittlung(id).orElseThrow(() -> new ApiFehler(404, "Vermittlung nicht gefunden.", null, "NICHT_GEFUNDEN"));
        ObjectNode o = anzeige(v);
        ArrayNode bu = o.putArray("buchungen");
        repo.buchungenZurVermittlung(id).forEach(x -> bu.add(buchungAnzeige(x)));
        return o;
    }

    public ObjectNode anzeige(ObjectNode v) {
        ObjectNode o = v.deepCopy();
        o.put("statusText", Verguetungsregeln.VERMITTLUNGSSTATUS.getOrDefault(t(v, "status"), t(v, "status")));
        o.put("klasseText", Verguetungsregeln.KLASSEN.getOrDefault(t(v.path("stand"), "klasse"), "Keine Vergütung"));
        if (v.path("grundlage").isObject()) o.put("betrag", Verguetungsregeln.euro(v.path("grundlage").path("betragCent").asLong()));
        return o;
    }

    /** Vermittlungen, Buchungen und Abrechnungen eines Partners (Reiter „Vergütung“ im Partner-Detail). */
    public ObjectNode fuerPartner(String partnerId) {
        ObjectNode o = json.createObjectNode();
        ArrayNode v = o.putArray("vermittlungen");
        repo.vermittlungenVon(partnerId).forEach(x -> v.add(anzeige(x)));
        ArrayNode bu = o.putArray("buchungen");
        repo.buchungenVon(partnerId).forEach(x -> bu.add(buchungAnzeige(x)));
        ArrayNode a = o.putArray("abrechnungen");
        repo.abrechnungenVon(partnerId).forEach(x -> a.add(abrechnungAnzeige(x, false)));
        long offen = repo.buchungenVon(partnerId).stream().filter(x -> "OFFEN".equals(t(x, "status"))).mapToLong(x -> x.path("betragCent").asLong()).sum();
        o.put("offen", Verguetungsregeln.euro(offen));
        return o;
    }

    // ================================================================== Bewertung (nachgeholt)

    /** Bewertet eine Vermittlung, deren Lead gewonnen ist: Voraussetzungen, Betrag, Berechnungsgrundlage. */
    private void bewerten(ObjectNode v, ObjectNode lead, Benutzer b) {
        String vnr = t(lead, "versichertennummer");
        LocalDate ab = Pruefregeln.datum(t(lead, "mitgliedAb")).orElse(null);
        if (!vnr.isEmpty()) v.put("versichertennummer", vnr);
        if (ab != null) v.put("mitgliedAb", ab.toString());
        JsonNode stand = v.path("stand");
        String klasse = t(stand, "klasse");
        JsonNode modell = ab == null ? null : Verguetungsregeln.gueltigesModell(repo.modelle(), t(stand, "typ"), ab).orElse(null);
        String doppelt = null;
        if (!vnr.isEmpty()) {
            for (ObjectNode x : repo.vermittlungenFuerVersicherten(vnr)) {
                if (!t(x, "id").equals(t(v, "id")) && Verguetungsregeln.VERGUETET.contains(t(x, "status"))) doppelt = t(x, "id");
            }
        }
        boolean gesperrt = partner.partner(t(v, "partnerId")).map(p -> "GESPERRT".equals(t(p, "status"))).orElse(true);
        List<String> maengel = Verguetungsregeln.maengel(stand, t(v, "zuordnung"), vnr.isEmpty() ? null : ab, modell, doppelt, gesperrt);
        v.remove("maengel");
        v.remove("grundlage");
        v.put("bewertetAm", zeit.jetztIso());
        if (!maengel.isEmpty()) {
            ArrayNode m = v.putArray("maengel");
            maengel.forEach(m::add);
            status(v, "NICHT_VERGUETUNGSFAEHIG", b, "BEWERTET", "nicht vergütungsfähig – " + String.join("; ", maengel));
            return;
        }
        long modellCent = Verguetungsregeln.centAus(modell.path("betrag")).orElse(0L);
        long grenze = Verguetungsregeln.hoechstbetragCent(klasse, ab);
        long betrag = Math.min(modellCent, grenze);
        int haftung = modell.path("haftungMonate").asInt();
        ObjectNode g = v.putObject("grundlage");
        g.put("stichtag", ab.toString()).put("modellId", t(modell, "id")).put("modellGueltigAb", t(modell, "gueltigAb"))
                .put("modellBetragCent", modellCent).put("klasse", klasse).put("hoechstbetragCent", grenze)
                .put("herleitung", Verguetungsregeln.hoechstbetragHerleitung(klasse, ab)).put("betragCent", betrag).put("gekappt", modellCent > grenze)
                .put("haftungMonate", haftung).put("haftungBis", Verguetungsregeln.haftungBis(ab, haftung).toString())
                .put("abrechnungsweg", t(modell, "abrechnungsweg")).put("versichertennummer", vnr);
        g.put("text", "Modell " + t(modell, "id") + " (gültig ab " + Datum.format(t(modell, "gueltigAb")) + "): " + Verguetungsregeln.euro(modellCent)
                + "; Höchstbetrag: " + Verguetungsregeln.hoechstbetragHerleitung(klasse, ab) + "; vergütet: " + Verguetungsregeln.euro(betrag)
                + (modellCent > grenze ? " (auf den Höchstbetrag begrenzt)" : ""));
        status(v, "VERGUETUNGSFAEHIG", b, "BEWERTET", "vergütungsfähig mit " + Verguetungsregeln.euro(betrag) + " – Mitgliedschaft seit " + Datum.format(ab)
                + ", Versichertennummer " + vnr);
    }

    /** Erneut bewerten (z. B. nachdem ein Vergütungsmodell freigegeben wurde). */
    public ObjectNode neuBewerten(String id, Benutzer b) {
        if (!rolle(b, Benutzer.ABRECHNUNG, Benutzer.COMPLIANCE)) throw keinRecht("Neu bewerten kann nur die Abrechnung oder die Compliance.");
        ObjectNode v = vorhanden(id);
        if (!"NICHT_VERGUETUNGSFAEHIG".equals(t(v, "status"))) throw konflikt("Neu bewertet werden nur nicht vergütungsfähige Vermittlungen.", "STATUS");
        if ("VERWORFEN".equals(t(v, "zuordnung"))) throw konflikt("Die Zuordnung wurde verworfen; die Vermittlung bleibt ohne Vergütung.", "VERWORFEN");
        ObjectNode lead = leads.finden(t(v, "leadId")).filter(l -> "GEWONNEN".equals(t(l, "status")))
                .orElseThrow(() -> konflikt("Die Mitgliedschaft ist noch nicht bestätigt.", "NICHT_BESTAETIGT"));
        bewerten(v, lead, b);
        return anzeige(v);
    }

    private ObjectNode vorhanden(String id) {
        return repo.vermittlung(id).orElseThrow(() -> new ApiFehler(404, "Vermittlung nicht gefunden.", null, "NICHT_GEFUNDEN"));
    }

    // ================================================================== Prüfung, Freigabe, Zurückweisung

    /**
     * Aktionen an einer Vermittlung: PRUEFEN (Abrechnung), FREIGEBEN (zweite Person aus Abrechnung oder Compliance),
     * ZURUECKWEISEN (mit Grund), STORNIEREN (mit Grund).
     */
    public ObjectNode aktion(String id, JsonNode e, Benutzer b) {
        ObjectNode v = vorhanden(id);
        String aktion = t(e, "aktion"), grund = t(e, "grund"), status = t(v, "status");
        switch (aktion) {
            case "PRUEFEN" -> {
                if (!rolle(b, Benutzer.ABRECHNUNG)) throw keinRecht("Prüfen kann nur die Abrechnung.");
                if (!"VERGUETUNGSFAEHIG".equals(status)) throw konflikt("Geprüft werden vergütungsfähige Vermittlungen.", "STATUS");
                wer(v.putObject("pruefung"), "geprueft", b).put("ergebnis", "Voraussetzungen und Berechnungsgrundlage geprüft");
                status(v, "GEPRUEFT", b, "GEPRUEFT", "Vergütung geprüft (" + Verguetungsregeln.euro(v.path("grundlage").path("betragCent").asLong()) + ")");
            }
            case "FREIGEBEN" -> {
                if (!rolle(b, Benutzer.ABRECHNUNG, Benutzer.COMPLIANCE)) throw keinRecht("Freigeben kann nur die Abrechnung oder die Compliance.");
                if (!"GEPRUEFT".equals(status)) throw konflikt("Freigegeben werden geprüfte Vermittlungen.", "STATUS");
                vierAugen(t(v.path("pruefung"), "geprueftVonId"), b, "Die Freigabe");
                if (partner.partner(t(v, "partnerId")).map(p -> "GESPERRT".equals(t(p, "status"))).orElse(true)) {
                    throw konflikt("Der Partner ist gesperrt; Vergütungen werden nicht freigegeben.", "PARTNER_GESPERRT");
                }
                Optional<String> doppelt = doppelteVerguetung(v);
                if (doppelt.isPresent()) throw konflikt("Für diese Person ist bereits die Vermittlung " + doppelt.get() + " freigegeben oder abgerechnet.", "DOPPELT");
                wer(v.putObject("freigabe"), "freigegeben", b);
                long betrag = v.path("grundlage").path("betragCent").asLong();
                ObjectNode d = json.createObjectNode().put("text", "Vergütung " + t(v, "id") + " (Lead " + t(v, "leadNummer") + ")")
                        .put("periode", Verguetungsregeln.periode(zeit.heute())).put("abrechnungsweg", t(v.path("grundlage"), "abrechnungsweg"));
                wer(d, "erfasst", b);
                long nr = repo.buchen(t(v, "partnerId"), t(v, "id"), "VERGUETUNG", "OFFEN", betrag, d);
                v.put("buchungNr", nr);
                status(v, "FREIGEGEBEN", b, "FREIGEGEBEN", "Vergütung freigegeben (" + Verguetungsregeln.euro(betrag) + ") – Abrechnung mit der Periode "
                        + Verguetungsregeln.periodeText(Verguetungsregeln.periode(zeit.heute())));
            }
            case "ZURUECKWEISEN" -> {
                if (!rolle(b, Benutzer.ABRECHNUNG, Benutzer.COMPLIANCE)) throw keinRecht("Zurückweisen kann nur die Abrechnung oder die Compliance.");
                if (!List.of("VERGUETUNGSFAEHIG", "GEPRUEFT").contains(status)) throw konflikt("Zurückgewiesen werden vergütungsfähige oder geprüfte Vermittlungen.", "STATUS");
                if (grund.length() < 10) throw feld("grund", "Bitte begründen Sie die Zurückweisung (mindestens 10 Zeichen).");
                ArrayNode m = v.putArray("maengel");
                m.add("Zurückgewiesen: " + grund);
                status(v, "NICHT_VERGUETUNGSFAEHIG", b, "ZURUECKGEWIESEN", "zurückgewiesen – " + grund);
            }
            case "STORNIEREN" -> {
                if (!rolle(b, Benutzer.ABRECHNUNG)) throw keinRecht("Stornieren kann nur die Abrechnung.");
                if (grund.length() < 10) throw feld("grund", "Bitte begründen Sie das Storno (mindestens 10 Zeichen).");
                stornieren(v, b, grund);
            }
            default -> throw feld("aktion", "Unbekannte Aktion.");
        }
        return vermittlung(id, b);
    }

    private Optional<String> doppelteVerguetung(ObjectNode v) {
        String vnr = t(v, "versichertennummer");
        if (vnr.isEmpty()) return Optional.empty();
        return repo.vermittlungenFuerVersicherten(vnr).stream()
                .filter(x -> !t(x, "id").equals(t(v, "id")) && List.of("FREIGEGEBEN", "ABGERECHNET").contains(t(x, "status"))).map(x -> t(x, "id")).findFirst();
    }

    /**
     * Storno: vor der Abrechnung entfällt die Buchung; nach der Abrechnung entsteht eine Rückforderung für die nächste Periode.
     */
    private void stornieren(ObjectNode v, Benutzer b, String grund) {
        String status = t(v, "status");
        if (!Verguetungsregeln.VERGUETET.contains(status)) throw konflikt("Storniert werden vergütungsfähige, geprüfte, freigegebene oder abgerechnete Vermittlungen.", "STATUS");
        // Nicht Abgerechnetes entfällt; zurückgefordert wird genau das bereits Abgerechnete (Saldo der Vermittlung danach 0 €)
        long abgerechnet = 0;
        int entfallen = 0;
        for (ObjectNode bu : repo.buchungenZurVermittlung(t(v, "id"))) {
            long nr = bu.path("nr").asLong();
            String bs = t(bu, "status");
            if ("ABGERECHNET".equals(bs)) abgerechnet += bu.path("betragCent").asLong();
            else if ("OFFEN".equals(bs) || "BEANTRAGT".equals(bs)) {
                bu.put("entfallenGrund", "Storno: " + grund);
                repo.buchungSpeichern(nr, "ENTFALLEN", null, bu);
                entfallen++;
            }
        }
        String folge = entfallen > 0 ? " – " + entfallen + " nicht abgerechnete Buchung(en) entfallen" : "";
        if (abgerechnet > 0) {
            ObjectNode d = json.createObjectNode().put("text", "Storno " + t(v, "id") + " (Lead " + t(v, "leadNummer") + "): " + grund)
                    .put("periode", Verguetungsregeln.periode(zeit.heute()));
            if (b != null) wer(d, "erfasst", b);
            else d.put("erfasstVon", "System").put("erfasstAm", zeit.jetztIso());
            repo.buchen(t(v, "partnerId"), t(v, "id"), "STORNO", "OFFEN", -abgerechnet, d);
            folge += " – Rückforderung " + Verguetungsregeln.euro(abgerechnet) + " in der nächsten Abrechnung";
        }
        v.put("stornoGrund", grund);
        status(v, "STORNIERT", b, "STORNIERT", "storniert – " + grund + folge);
    }

    // ================================================================== Klärung und Korrektur der Zuordnung (Compliance)

    /**
     * Zuordnung klären oder korrigieren (nur Compliance, mit Grund): BESTAETIGEN (eindeutig), VERWERFEN (keine Vergütung) oder
     * KORRIGIEREN (anderer Vermittler). Eine korrigierte Zuordnung ist danach gesperrt.
     */
    public ObjectNode zuordnung(String id, JsonNode e, Benutzer b) {
        if (!rolle(b, Benutzer.COMPLIANCE)) throw keinRecht("Die Zuordnung klärt nur die Compliance.");
        ObjectNode v = vorhanden(id);
        String aktion = t(e, "aktion"), grund = t(e, "grund");
        if (grund.length() < 10) throw feld("grund", "Bitte begründen Sie die Entscheidung (mindestens 10 Zeichen).");
        if (!List.of("OFFEN", "KLAERUNG", "VERGUETUNGSFAEHIG", "NICHT_VERGUETUNGSFAEHIG").contains(t(v, "status"))) {
            throw konflikt("Nach der Prüfung durch die Abrechnung lässt sich die Zuordnung nicht mehr ändern; ggf. stornieren.", "STATUS");
        }
        if (v.path("korrektur").isObject()) throw konflikt("Die Zuordnung wurde bereits korrigiert und ist gesperrt.", "GESPERRT");
        ObjectNode k = wer(v.putObject("korrektur"), "entschieden", b).put("aktion", aktion).put("grund", grund);
        switch (aktion) {
            case "BESTAETIGEN" -> {
                v.put("zuordnung", "EINDEUTIG");
                verlauf(v, b, "Zuordnung bestätigt: " + grund);
                protokoll(t(v, "partnerId"), "VERMITTLUNG", id, "ZUORDNUNG_BESTAETIGT", b, "Vermittlung " + id + ": Zuordnung zu " + t(v, "vermittlerName") + " bestätigt – " + grund);
                if ("KLAERUNG".equals(t(v, "status"))) v.put("status", "OFFEN");
                repo.vermittlungSpeichern(v);
            }
            case "VERWERFEN" -> {
                v.put("zuordnung", "VERWORFEN");
                v.putArray("maengel").add("Zuordnung verworfen: " + grund);
                status(v, "NICHT_VERGUETUNGSFAEHIG", b, "ZUORDNUNG_VERWORFEN", "Zuordnung verworfen – " + grund);
            }
            case "KORRIGIEREN" -> {
                String nr = t(e, "vermittlerId").toUpperCase(java.util.Locale.ROOT);
                ObjectNode vm = partner.vermittler(nr).orElseThrow(() -> feld("vermittlerId", "Die Vermittler-ID " + nr + " ist nicht bekannt."));
                if (nr.equals(t(v, "vermittlerId"))) throw feld("vermittlerId", "Das ist bereits der zugeordnete Vermittler.");
                ObjectNode p = partner.partner(t(vm, "partnerId")).orElseThrow();
                ObjectNode typ = partner.typ(t(p, "typ")).orElse(json.createObjectNode());
                k.put("vorherVermittlerId", t(v, "vermittlerId")).put("vorherVermittler", t(v, "vermittlerName")).put("vorherPartnerId", t(v, "partnerId"))
                        .put("vorherPartner", t(v, "partnerName"));
                k.set("vorherStand", v.path("stand"));
                String alterPartner = t(v, "partnerId");
                v.put("partnerId", t(p, "id")).put("partnerName", t(p, "name")).put("vermittlerId", nr).put("vermittlerName", t(vm, "vorname") + " " + t(vm, "nachname"));
                ObjectNode s = stand(p, vm, typ, zeit.heute());
                s.put("hinweis", "Stand bei der Korrektur der Zuordnung");
                v.set("stand", s);
                v.put("zuordnung", "EINDEUTIG");
                if ("KLAERUNG".equals(t(v, "status"))) v.put("status", "OFFEN");
                verlauf(v, b, "Zuordnung korrigiert: " + k.path("vorherVermittler").asString() + " → " + t(v, "vermittlerName") + " – " + grund);
                repo.vermittlungSpeichern(v);
                leads.finden(t(v, "leadId")).ifPresent(l -> {
                    l.put("vermittlerId", nr).put("vermittlerName", t(v, "vermittlerName")).put("partnerId", t(p, "id")).put("partnerName", t(p, "name"));
                    leads.speichern(l);
                });
                String text = "Vermittlung " + id + ": Zuordnung korrigiert von " + k.path("vorherVermittler").asString() + " (" + k.path("vorherVermittlerId").asString()
                        + ") auf " + t(v, "vermittlerName") + " (" + nr + ") – " + grund;
                protokoll(alterPartner, "VERMITTLUNG", id, "ZUORDNUNG_KORRIGIERT", b, text);
                if (!alterPartner.equals(t(p, "id"))) protokoll(t(p, "id"), "VERMITTLUNG", id, "ZUORDNUNG_KORRIGIERT", b, text);
            }
            default -> throw feld("aktion", "Unbekannte Aktion.");
        }
        // Eine bereits bewertete Vermittlung wird mit der neuen Zuordnung neu bewertet
        if (List.of("VERGUETUNGSFAEHIG", "NICHT_VERGUETUNGSFAEHIG").contains(t(v, "status")) && !"VERWORFEN".equals(t(v, "zuordnung"))) {
            leads.finden(t(v, "leadId")).filter(l -> "GEWONNEN".equals(t(l, "status"))).ifPresent(l -> bewerten(v, l, b));
        }
        return vermittlung(id, b);
    }

    // ================================================================== Vergütungsmodelle (Regelwerk)

    public ObjectNode regelwerk(Benutzer b) {
        lesenPruefen(b);
        ObjectNode o = json.createObjectNode();
        LocalDate heute = zeit.heute();
        ArrayNode grenzen = o.putArray("grenzen");
        for (int jahr : List.of(heute.getYear(), heute.getYear() + 1)) {
            LocalDate s = LocalDate.of(jahr, 1, 1);
            ObjectNode g = grenzen.addObject().put("jahr", jahr).put("bezugsgroesse", Verguetungsregeln.euro(Verguetungsregeln.bezugsgroesseCent(s)));
            for (String k : Verguetungsregeln.KLASSEN.keySet()) {
                g.putObject(k).put("betrag", Verguetungsregeln.euro(Verguetungsregeln.hoechstbetragCent(k, s))).put("herleitung", Verguetungsregeln.hoechstbetragHerleitung(k, s));
            }
        }
        ArrayNode typen = o.putArray("typen");
        List<ObjectNode> modelle = repo.modelle();
        for (ObjectNode typ : partner.typen()) {
            String s = t(typ, "schluessel");
            ObjectNode x = typen.addObject().put("schluessel", s).put("name", t(typ, "name"));
            Optional<String> k = Verguetungsregeln.klasse(s, typ);
            x.put("klasse", k.orElse("")).put("klasseText", k.map(Verguetungsregeln.KLASSEN::get).orElse("Keine Vergütung je Vermittlung"));
            k.ifPresent(kl -> x.put("hoechstbetrag", Verguetungsregeln.euro(Verguetungsregeln.hoechstbetragCent(kl, heute))));
            Verguetungsregeln.gueltigesModell(modelle, s, heute).ifPresent(m -> x.set("gueltig", modellAnzeige((ObjectNode) m)));
        }
        ArrayNode m = o.putArray("modelle");
        modelle.stream().sorted(Comparator.comparing((ObjectNode x) -> t(x, "beantragtAm")).reversed()).forEach(x -> m.add(modellAnzeige(x)));
        o.set("abrechnungswege", json.valueToTree(Verguetungsregeln.ABRECHNUNGSWEGE));
        return o;
    }

    private ObjectNode modellAnzeige(ObjectNode m) {
        ObjectNode o = m.deepCopy();
        o.put("statusText", Verguetungsregeln.REGELSTATUS.getOrDefault(t(m, "status"), t(m, "status")));
        o.put("betragText", Verguetungsregeln.euro(Verguetungsregeln.centAus(m.path("betrag")).orElse(0L)));
        o.put("abrechnungswegText", Verguetungsregeln.ABRECHNUNGSWEGE.getOrDefault(t(m, "abrechnungsweg"), ""));
        return o;
    }

    /** Neues Vergütungsmodell (neue Version) beantragen: Abrechnung oder Vertriebsleitung; wirksam erst mit Compliance-Freigabe. */
    public ObjectNode modellBeantragen(JsonNode e, Benutzer b) {
        if (!rolle(b, Benutzer.ABRECHNUNG, Benutzer.VERTRIEBSLEITUNG)) throw keinRecht("Vergütungsmodelle beantragen die Abrechnung oder die Vertriebsleitung.");
        ObjectNode typ = partner.typ(t(e, "typ")).orElse(null);
        List<FeldFehler> f = Verguetungsregeln.modellPruefen(e, typ, zeit.heute());
        if (!f.isEmpty()) throw validierung(f);
        ObjectNode m = json.createObjectNode();
        m.put("id", repo.neueModellnummer()).put("typ", t(e, "typ")).put("typName", t(typ, "name")).put("gueltigAb", t(e, "gueltigAb"));
        long cent = Verguetungsregeln.centAus(e.path("betrag")).orElseThrow();
        m.put("betrag", cent / 100.0).put("haftungMonate", Integer.parseInt(t(e, "haftungMonate"))).put("abrechnungsweg", t(e, "abrechnungsweg"))
                .put("begruendung", t(e, "begruendung")).put("status", "BEANTRAGT");
        wer(m, "beantragt", b);
        repo.modellSpeichern(m);
        protokoll(null, "VERGUETUNGSMODELL", t(m, "id"), "BEANTRAGT", b, "Vergütungsmodell " + t(m, "id") + " beantragt: " + t(typ, "name") + ", "
                + Verguetungsregeln.euro(cent) + " je bestätigter Mitgliedschaft ab " + Datum.format(t(m, "gueltigAb")) + " – " + t(e, "begruendung"));
        return modellAnzeige(m);
    }

    /** Compliance-Prüfung eines Antrags: FREIGEBEN (zweite Person, nicht die antragstellende), ABLEHNEN (mit Grund); ZURUECKZIEHEN durch die antragstellende Person. */
    public ObjectNode modellEntscheiden(String id, JsonNode e, Benutzer b) {
        ObjectNode m = repo.modell(id).orElseThrow(() -> new ApiFehler(404, "Vergütungsmodell nicht gefunden.", null, "NICHT_GEFUNDEN"));
        if (!"BEANTRAGT".equals(t(m, "status"))) throw konflikt("Über dieses Modell ist bereits entschieden.", "STATUS");
        String aktion = t(e, "aktion"), grund = t(e, "grund");
        switch (aktion) {
            case "FREIGEBEN" -> {
                if (!rolle(b, Benutzer.COMPLIANCE)) throw keinRecht("Vergütungsmodelle gibt die Compliance frei.");
                vierAugen(t(m, "beantragtVonId"), b, "Die Freigabe");
                LocalDate ab = Datum.parse(t(m, "gueltigAb"));
                if (ab.isBefore(zeit.heute())) throw konflikt("Das Modell sollte ab " + Datum.format(ab) + " gelten; dieser Tag ist vorbei. Bitte neu beantragen.", "ABGELAUFEN");
                // Rechtsgrenze zum Zeitpunkt der Freigabe erneut prüfen
                List<FeldFehler> f = Verguetungsregeln.modellPruefen(m, partner.typ(t(m, "typ")).orElse(null), zeit.heute());
                if (!f.isEmpty()) throw konflikt("Das Modell entspricht nicht mehr den Regeln: " + f.getFirst().meldung(), "UNZULAESSIG");
                m.put("status", "FREIGEGEBEN");
                wer(m, "freigegeben", b).put("pruefvermerk", grund.isEmpty() ? "Höchstbetrag, keine Staffel- oder Mengenanreize, keine Zusatzzahlungen geprüft" : grund);
                // Ein freigegebenes Modell mit demselben „gültig ab“ wird abgelöst
                for (ObjectNode alt : repo.modelle()) {
                    if (!t(alt, "id").equals(id) && t(alt, "typ").equals(t(m, "typ")) && "FREIGEGEBEN".equals(t(alt, "status")) && t(alt, "gueltigAb").equals(t(m, "gueltigAb"))) {
                        alt.put("status", "ABGELEHNT").put("abgeloestDurch", id);
                        repo.modellSpeichern(alt);
                    }
                }
            }
            case "ABLEHNEN" -> {
                if (!rolle(b, Benutzer.COMPLIANCE)) throw keinRecht("Über Vergütungsmodelle entscheidet die Compliance.");
                if (grund.length() < 10) throw feld("grund", "Bitte begründen Sie die Ablehnung (mindestens 10 Zeichen).");
                m.put("status", "ABGELEHNT");
                wer(m, "abgelehnt", b).put("ablehnungsgrund", grund);
            }
            case "ZURUECKZIEHEN" -> {
                if (!b.id.equals(t(m, "beantragtVonId"))) throw keinRecht("Zurückziehen kann nur, wer das Modell beantragt hat.");
                m.put("status", "ZURUECKGEZOGEN");
                wer(m, "zurueckgezogen", b);
            }
            default -> throw feld("aktion", "Unbekannte Aktion.");
        }
        repo.modellSpeichern(m);
        protokoll(null, "VERGUETUNGSMODELL", id, t(m, "status"), b, "Vergütungsmodell " + id + " (" + t(m, "typName") + "): "
                + Verguetungsregeln.REGELSTATUS.get(t(m, "status")) + (grund.isEmpty() ? "" : " – " + grund));
        return modellAnzeige(m);
    }

    // ================================================================== Buchungen und Korrekturen

    private ObjectNode buchungAnzeige(ObjectNode bu) {
        ObjectNode o = bu.deepCopy();
        o.put("betrag", Verguetungsregeln.euro(bu.path("betragCent").asLong()));
        o.put("artText", Verguetungsregeln.BUCHUNGSARTEN.getOrDefault(t(bu, "art"), t(bu, "art")));
        o.put("statusText", Verguetungsregeln.BUCHUNGSSTATUS.getOrDefault(t(bu, "status"), t(bu, "status")));
        return o;
    }

    public List<ObjectNode> buchungen(Benutzer b) {
        lesenPruefen(b);
        return repo.buchungen().stream().map(this::buchungAnzeige).toList();
    }

    /**
     * Korrekturbuchung zu einer abgerechneten Vermittlung beantragen (Abrechnung, mit Grund). Die Summe der Buchungen einer
     * Vermittlung bleibt zwischen 0 € und dem Betrag der Berechnungsgrundlage: Zusatzzahlungen über den Höchstbetrag sind ausgeschlossen.
     */
    public ObjectNode korrekturBeantragen(JsonNode e, Benutzer b) {
        if (!rolle(b, Benutzer.ABRECHNUNG)) throw keinRecht("Korrekturbuchungen beantragt die Abrechnung.");
        List<FeldFehler> f = new ArrayList<>();
        Optional<ObjectNode> v = repo.vermittlung(t(e, "vermittlungId"));
        if (v.isEmpty()) f.add(new FeldFehler("vermittlungId", "Bitte geben Sie die Vermittlung an (VN-…)."));
        Optional<Long> betrag = Verguetungsregeln.centAus(e.path("betrag"));
        if (betrag.isEmpty() || betrag.get() == 0) f.add(new FeldFehler("betrag", "Bitte geben Sie den Korrekturbetrag in Euro an (negativ für eine Rückforderung)."));
        if (t(e, "grund").length() < 10) f.add(new FeldFehler("grund", "Bitte begründen Sie die Korrektur (mindestens 10 Zeichen)."));
        if (!f.isEmpty()) throw validierung(f);
        ObjectNode vm = v.get();
        if (!List.of("ABGERECHNET", "STORNIERT").contains(t(vm, "status")) || !vm.path("grundlage").isObject()) {
            throw feld("vermittlungId", "Korrigiert werden abgerechnete oder stornierte Vermittlungen; davor gilt die Berechnungsgrundlage.");
        }
        long summe = 0;
        for (ObjectNode bu : repo.buchungenZurVermittlung(t(vm, "id"))) if (List.of("OFFEN", "ABGERECHNET", "BEANTRAGT").contains(t(bu, "status"))) summe += bu.path("betragCent").asLong();
        long grenze = "STORNIERT".equals(t(vm, "status")) ? 0 : vm.path("grundlage").path("betragCent").asLong();
        long neu = summe + betrag.get();
        if (neu < 0 || neu > grenze) {
            throw feld("betrag", "Nach der Korrektur stünden " + Verguetungsregeln.euro(neu) + " für diese Vermittlung; zulässig sind 0,00 € bis " + Verguetungsregeln.euro(grenze)
                    + " (keine Zusatzzahlungen über die Berechnungsgrundlage).");
        }
        ObjectNode d = json.createObjectNode().put("text", "Korrektur " + t(vm, "id") + ": " + t(e, "grund")).put("grund", t(e, "grund"));
        wer(d, "beantragt", b);
        long nr = repo.buchen(t(vm, "partnerId"), t(vm, "id"), "KORREKTUR", "BEANTRAGT", betrag.get(), d);
        protokoll(t(vm, "partnerId"), "BUCHUNG", String.valueOf(nr), "KORREKTUR_BEANTRAGT", b, "Korrekturbuchung " + nr + " zu " + t(vm, "id") + " beantragt: "
                + Verguetungsregeln.euro(betrag.get()) + " – " + t(e, "grund"));
        return buchungAnzeige(repo.buchung(nr).orElseThrow());
    }

    /** Korrekturbuchung freigeben (zweite Person aus Abrechnung oder Compliance) oder ablehnen. */
    public ObjectNode korrekturEntscheiden(long nr, JsonNode e, Benutzer b) {
        if (!rolle(b, Benutzer.ABRECHNUNG, Benutzer.COMPLIANCE)) throw keinRecht("Über Korrekturbuchungen entscheiden Abrechnung oder Compliance.");
        ObjectNode bu = repo.buchung(nr).orElseThrow(() -> new ApiFehler(404, "Buchung nicht gefunden.", null, "NICHT_GEFUNDEN"));
        if (!"BEANTRAGT".equals(t(bu, "status"))) throw konflikt("Über diese Buchung ist bereits entschieden.", "STATUS");
        vierAugen(t(bu, "beantragtVonId"), b, "Die Entscheidung über eine Korrekturbuchung");
        String aktion = t(e, "aktion"), grund = t(e, "grund");
        String neu;
        if ("FREIGEBEN".equals(aktion)) {
            neu = "OFFEN";
            wer(bu, "freigegeben", b);
            bu.put("periode", Verguetungsregeln.periode(zeit.heute()));
        } else if ("ABLEHNEN".equals(aktion)) {
            if (grund.length() < 10) throw feld("grund", "Bitte begründen Sie die Ablehnung (mindestens 10 Zeichen).");
            neu = "ABGELEHNT";
            wer(bu, "abgelehnt", b).put("ablehnungsgrund", grund);
        } else throw feld("aktion", "Unbekannte Aktion.");
        repo.buchungSpeichern(nr, neu, null, bu);
        protokoll(t(bu, "partnerId"), "BUCHUNG", String.valueOf(nr), "OFFEN".equals(neu) ? "KORREKTUR_FREIGEGEBEN" : "KORREKTUR_ABGELEHNT", b,
                "Korrekturbuchung " + nr + " (" + Verguetungsregeln.euro(bu.path("betragCent").asLong()) + "): " + ("OFFEN".equals(neu) ? "freigegeben" : "abgelehnt – " + grund));
        return buchungAnzeige(repo.buchung(nr).orElseThrow());
    }

    // ================================================================== Abrechnungen

    private ObjectNode abrechnungAnzeige(ObjectNode a, boolean mitBuchungen) {
        ObjectNode o = a.deepCopy();
        o.put("statusText", Verguetungsregeln.ABRECHNUNGSSTATUS.getOrDefault(t(a, "status"), t(a, "status")));
        o.put("summe", Verguetungsregeln.euro(a.path("summeCent").asLong()));
        o.put("periodeText", Verguetungsregeln.periodeText(t(a, "periode")));
        o.put("abrechnungswegText", Verguetungsregeln.ABRECHNUNGSWEGE.getOrDefault(t(a, "abrechnungsweg"), ""));
        if (mitBuchungen) {
            ArrayNode bu = o.putArray("buchungen");
            repo.buchungenDerAbrechnung(t(a, "id")).forEach(x -> bu.add(buchungAnzeige(x)));
            partner.partner(t(a, "partnerId")).ifPresent(p -> {
                ObjectNode bank = o.putObject("bank");
                if (p.path("bank").isObject()) {
                    bank.put("kontoinhaber", t(p.path("bank"), "kontoinhaber")).put("ibanMaskiert", Partnerregeln.ibanMaskiert(t(p.path("bank"), "iban")))
                            .put("freigabeOffen", p.path("bank").path("freigabeOffen").asBoolean(false)).put("geaendertVon", t(p.path("bank"), "geaendertVon"))
                            .put("geaendertAm", t(p.path("bank"), "geaendertAm"));
                }
                o.put("partnerStatus", t(p, "status")).put("partnerStatusText", Partnerregeln.STATUS.getOrDefault(t(p, "status"), t(p, "status")));
            });
        }
        return o;
    }

    public List<ObjectNode> abrechnungen(Benutzer b) {
        lesenPruefen(b);
        return repo.abrechnungen().stream().map(a -> abrechnungAnzeige(a, false)).toList();
    }

    public ObjectNode abrechnung(String id, Benutzer b) {
        lesenPruefen(b);
        return abrechnungAnzeige(repo.abrechnung(id).orElseThrow(() -> new ApiFehler(404, "Abrechnung nicht gefunden.", null, "NICHT_GEFUNDEN")), true);
    }

    /**
     * Schritte einer Abrechnung (nur Abrechnung): RECHNUNG (Rechnungseingang mit Nummer, Datum, Betrag und Datei), GUTSCHRIFT
     * (Gutschrift durch die Kasse), PRUEFEN (Rechnungsprüfung), ZURUECKWEISEN (Rechnung mit Grund), ZAHLUNG_FREIGEBEN (zweite
     * Person, freigegebene Bankverbindung) und BEZAHLT (Zahlungsdatum).
     */
    public ObjectNode abrechnungSchritt(String id, JsonNode e, Benutzer b) {
        if (!rolle(b, Benutzer.ABRECHNUNG)) throw keinRecht("Abrechnungen bearbeitet die Abrechnung.");
        ObjectNode a = repo.abrechnung(id).orElseThrow(() -> new ApiFehler(404, "Abrechnung nicht gefunden.", null, "NICHT_GEFUNDEN"));
        String aktion = t(e, "aktion"), status = t(a, "status");
        long summe = a.path("summeCent").asLong();
        String text;
        switch (aktion) {
            case "RECHNUNG" -> text = rechnungErfassen(a, e, b, dateien.finden(t(e, "dateiId").isEmpty() ? "-" : t(e, "dateiId")));
            case "GUTSCHRIFT" -> {
                if (!"ERSTELLT".equals(status)) throw konflikt("Eine Gutschrift wird zu einer erstellten Abrechnung erstellt.", "STATUS");
                if (!"GUTSCHRIFT".equals(t(a, "abrechnungsweg"))) throw konflikt("Dieser Partner stellt eine Rechnung.", "ABRECHNUNGSWEG");
                ObjectNode g = wer(a.putObject("gutschrift"), "erstellt", b);
                g.put("nummer", "GS-" + t(a, "id").substring(3)).put("datum", zeit.heute().toString()).put("betragCent", summe).put("betrag", Verguetungsregeln.euro(summe));
                a.put("status", "GUTSCHRIFT_ERSTELLT");
                text = "Gutschrift " + t(g, "nummer") + " über " + Verguetungsregeln.euro(summe) + " erstellt";
            }
            case "PRUEFEN" -> {
                if (!"RECHNUNG_EINGEGANGEN".equals(status)) throw konflikt("Geprüft wird eine eingegangene Rechnung.", "STATUS");
                long rb = a.path("rechnung").path("betragCent").asLong();
                if (rb != summe) {
                    throw konflikt("Der Rechnungsbetrag " + Verguetungsregeln.euro(rb) + " weicht von der Abrechnung (" + Verguetungsregeln.euro(summe)
                            + ") ab. Bitte die Rechnung zurückweisen.", "BETRAG_ABWEICHEND");
                }
                wer((ObjectNode) a.path("rechnung"), "geprueft", b);
                a.put("status", "GEPRUEFT");
                text = "Rechnung " + t(a.path("rechnung"), "nummer") + " geprüft: Betrag und Vermittlungen stimmen";
            }
            case "ZURUECKWEISEN" -> {
                if (!"RECHNUNG_EINGEGANGEN".equals(status)) throw konflikt("Zurückgewiesen wird eine eingegangene Rechnung.", "STATUS");
                if (t(e, "grund").length() < 10) throw feld("grund", "Bitte begründen Sie die Zurückweisung (mindestens 10 Zeichen).");
                ObjectNode r = ((ObjectNode) a.path("rechnung")).deepCopy();
                wer(r, "zurueckgewiesen", b).put("grund", t(e, "grund"));
                (a.path("zurueckgewiesen").isArray() ? (ArrayNode) a.path("zurueckgewiesen") : a.putArray("zurueckgewiesen")).add(r);
                a.remove("rechnung");
                a.put("status", "ERSTELLT");
                text = "Rechnung " + t(r, "nummer") + " zurückgewiesen – " + t(e, "grund");
                ereignisse.publishEvent(new Portalmeldung(t(a, "partnerId"), null, "Rechnung zurückgewiesen", "Ihre Rechnung " + t(r, "nummer") + " zur Abrechnung " + id
                        + " wurde zurückgewiesen: " + t(e, "grund") + ". Bitte stellen Sie eine neue Rechnung.", "/partnerportal/abrechnungen/" + id, true));
            }
            case "ZAHLUNG_FREIGEBEN" -> {
                if (!List.of("GEPRUEFT", "GUTSCHRIFT_ERSTELLT").contains(status)) throw konflikt("Zur Zahlung freigegeben wird eine geprüfte Rechnung oder eine Gutschrift.", "STATUS");
                String vorher = "GEPRUEFT".equals(status) ? t(a.path("rechnung"), "geprueftVonId") : t(a.path("gutschrift"), "erstelltVonId");
                vierAugen(vorher, b, "Die Zahlungsfreigabe");
                ObjectNode p = partner.partner(t(a, "partnerId")).orElseThrow();
                if ("GESPERRT".equals(t(p, "status"))) throw konflikt("Der Partner ist gesperrt; Zahlungen werden nicht freigegeben.", "PARTNER_GESPERRT");
                JsonNode bank = p.path("bank");
                if (!bank.isObject() || !Pruefregeln.istIbanGueltig(t(bank, "iban"))) throw konflikt("Für den Partner ist keine gültige Bankverbindung hinterlegt.", "KEINE_BANK");
                if (bank.path("freigabeOffen").asBoolean(false)) {
                    throw konflikt("Die Bankverbindung wurde am " + Datum.format(t(bank, "geaendertAm").substring(0, 10)) + " geändert und ist noch nicht freigegeben.", "BANK_NICHT_FREIGEGEBEN");
                }
                ObjectNode z = wer(a.putObject("zahlung"), "freigegeben", b);
                z.put("kontoinhaber", t(bank, "kontoinhaber")).put("ibanMaskiert", Partnerregeln.ibanMaskiert(t(bank, "iban")));
                a.put("status", "ZAHLUNG_FREIGEGEBEN");
                text = "Zahlung über " + Verguetungsregeln.euro(summe) + " freigegeben an " + t(bank, "kontoinhaber") + " (" + Partnerregeln.ibanMaskiert(t(bank, "iban")) + ")";
            }
            case "BEZAHLT" -> {
                if (!"ZAHLUNG_FREIGEGEBEN".equals(status)) throw konflikt("Als bezahlt gilt eine Abrechnung nach der Zahlungsfreigabe.", "STATUS");
                Optional<LocalDate> d = Pruefregeln.datum(t(e, "zahlungsdatum"));
                if (d.isEmpty() || d.get().isAfter(zeit.heute())) throw feld("zahlungsdatum", "Bitte geben Sie das Zahlungsdatum an (heute oder früher).");
                wer((ObjectNode) a.path("zahlung"), "gebucht", b).put("datum", d.get().toString());
                a.put("status", "BEZAHLT");
                text = "Zahlung am " + Datum.format(d.get()) + " ausgeführt";
                ereignisse.publishEvent(new Portalmeldung(t(a, "partnerId"), null, "Zahlung ausgeführt", "Die Zahlung zur Abrechnung " + id + " über "
                        + Verguetungsregeln.euro(summe) + " wurde am " + Datum.format(d.get()) + " ausgeführt.", "/partnerportal/abrechnungen/" + id, true));
            }
            default -> throw feld("aktion", "Unbekannte Aktion.");
        }
        verlauf(a, b, text);
        repo.abrechnungSpeichern(a);
        protokoll(t(a, "partnerId"), "ABRECHNUNG", id, aktion, b, "Abrechnung " + id + ": " + text);
        return abrechnung(id, b);
    }

    /** Rechnungseingang erfassen (Abrechnung oder Partnerportal): Nummer, Datum, Betrag und Datei; danach Rechnungsprüfung. */
    private String rechnungErfassen(ObjectNode a, JsonNode e, Benutzer b, Optional<Dateiablage.Datei> datei) {
        if (!"ERSTELLT".equals(t(a, "status"))) throw konflikt("Eine Rechnung wird zu einer erstellten Abrechnung erfasst.", "STATUS");
        if (!"RECHNUNG".equals(t(a, "abrechnungsweg"))) throw konflikt("Für diesen Partner erstellt die Kasse eine Gutschrift.", "ABRECHNUNGSWEG");
        List<FeldFehler> f = new ArrayList<>();
        if (t(e, "rechnungsnummer").isEmpty()) f.add(new FeldFehler("rechnungsnummer", "Bitte geben Sie die Rechnungsnummer an."));
        Optional<LocalDate> datum = Pruefregeln.datum(t(e, "rechnungsdatum"));
        if (datum.isEmpty()) f.add(new FeldFehler("rechnungsdatum", "Bitte geben Sie das Rechnungsdatum an."));
        else if (datum.get().isAfter(zeit.heute())) f.add(new FeldFehler("rechnungsdatum", "Das Rechnungsdatum liegt in der Zukunft."));
        Optional<Long> betrag = Verguetungsregeln.centAus(e.path("betrag"));
        if (betrag.isEmpty() || betrag.get() <= 0) f.add(new FeldFehler("betrag", "Bitte geben Sie den Rechnungsbetrag in Euro an."));
        if (datei.isEmpty()) f.add(new FeldFehler("datei", "Bitte laden Sie die Rechnung als PDF, JPG oder PNG hoch."));
        if (!f.isEmpty()) throw validierung(f);
        ObjectNode r = wer(a.putObject("rechnung"), "erfasst", b);
        r.put("nummer", t(e, "rechnungsnummer")).put("datum", datum.get().toString()).put("betragCent", betrag.get()).put("betrag", Verguetungsregeln.euro(betrag.get()))
                .put("dateiId", datei.get().id()).put("dateiname", datei.get().name());
        if (b.istExtern()) r.put("ueberPortal", true);
        a.put("status", "RECHNUNG_EINGEGANGEN");
        return "Rechnung " + t(e, "rechnungsnummer") + " über " + Verguetungsregeln.euro(betrag.get()) + " eingegangen" + (b.istExtern() ? " (Partnerportal)" : "");
    }

    /**
     * Rechnung aus dem Partnerportal: Das Unternehmenskonto lädt sie zu einer erstellten Abrechnung hoch; sie landet in der
     * Rechnungsprüfung der Abrechnung. Die Datei muss das Konto selbst hochgeladen haben.
     */
    public ObjectNode rechnungAusPortal(String id, String partnerId, JsonNode e, Benutzer konto) {
        ObjectNode a = repo.abrechnung(id).filter(x -> partnerId.equals(t(x, "partnerId")))
                .orElseThrow(() -> new ApiFehler(404, "Abrechnung nicht gefunden.", null, "NICHT_GEFUNDEN"));
        String text = rechnungErfassen(a, e, konto, t(e, "dateiId").isEmpty() ? Optional.empty() : dateien.eigene(t(e, "dateiId"), konto.id));
        verlauf(a, konto, text);
        repo.abrechnungSpeichern(a);
        protokoll(partnerId, "ABRECHNUNG", id, "RECHNUNG", konto, "Abrechnung " + id + ": " + text);
        return a;
    }

    /** Bankverbindung eines Partners freigeben (Abrechnung, nicht die Person, die sie geändert hat). */
    public ObjectNode bankFreigeben(String partnerId, Benutzer b) {
        if (!rolle(b, Benutzer.ABRECHNUNG)) throw keinRecht("Bankverbindungen gibt die Abrechnung frei.");
        ObjectNode p = partner.partner(partnerId).orElseThrow(() -> new ApiFehler(404, "Partner nicht gefunden.", null, "NICHT_GEFUNDEN"));
        if (!p.path("bank").isObject() || !p.path("bank").path("freigabeOffen").asBoolean(false)) throw konflikt("Es wartet keine Bankverbindung auf Freigabe.", "KEINE_FREIGABE");
        ObjectNode bank = (ObjectNode) p.path("bank");
        vierAugen(t(bank, "geaendertVonId"), b, "Die Freigabe der Bankverbindung");
        if (!Pruefregeln.istIbanGueltig(t(bank, "iban"))) throw konflikt("Die IBAN ist ungültig.", "IBAN");
        bank.remove("freigabeOffen");
        bank.put("freigegebenVon", b.vollerName()).put("freigegebenAm", zeit.jetztIso());
        partner.partnerSpeichern(p);
        protokoll(partnerId, "PARTNER", partnerId, "BANK_FREIGEGEBEN", b, "Bankverbindung freigegeben: " + t(bank, "kontoinhaber") + " (" + Partnerregeln.ibanMaskiert(t(bank, "iban"))
                + "), geändert von " + t(bank, "geaendertVon"));
        return json.createObjectNode().put("partnerId", partnerId).put("freigegebenVon", b.vollerName());
    }

    /** Partner mit Bankverbindungen, die auf Freigabe warten. */
    public List<ObjectNode> offeneBankfreigaben(Benutzer b) {
        lesenPruefen(b);
        List<ObjectNode> l = new ArrayList<>();
        for (ObjectNode p : partner.partner()) {
            JsonNode bank = p.path("bank");
            if (!bank.isObject() || !bank.path("freigabeOffen").asBoolean(false)) continue;
            l.add(json.createObjectNode().put("partnerId", t(p, "id")).put("partnerName", t(p, "name")).put("kontoinhaber", t(bank, "kontoinhaber"))
                    .put("ibanMaskiert", Partnerregeln.ibanMaskiert(t(bank, "iban"))).put("geaendertVon", t(bank, "geaendertVon")).put("geaendertAm", t(bank, "geaendertAm"))
                    .put("eigeneAenderung", b.id.equals(t(bank, "geaendertVonId"))));
        }
        return l;
    }

    /**
     * Export an die Finanzbuchhaltung: Abrechnungen mit freigegebener oder ausgeführter Zahlung einer Periode als CSV (Semikolon,
     * UTF-8 mit BOM). Die IBAN steht vollständig darin, weil die Zahlung sie braucht.
     */
    public String export(String periode, Benutzer b) {
        if (!rolle(b, Benutzer.ABRECHNUNG)) throw keinRecht("Den Export erstellt die Abrechnung.");
        if (!periode.matches("^\\d{4}-(0[1-9]|1[0-2])$")) throw feld("periode", "Bitte wählen Sie die Periode (JJJJ-MM).");
        StringBuilder s = new StringBuilder("﻿Belegnummer;Belegart;Belegdatum;Periode;Kreditor;Partner;Kontoinhaber;IBAN;Betrag;Zahlungsstatus;Zahlungsdatum;Buchungstext\r\n");
        int n = 0;
        for (ObjectNode a : repo.abrechnungen()) {
            if (!periode.equals(t(a, "periode")) || !List.of("ZAHLUNG_FREIGEGEBEN", "BEZAHLT").contains(t(a, "status"))) continue;
            JsonNode beleg = a.path("rechnung").isObject() ? a.path("rechnung") : a.path("gutschrift");
            JsonNode bank = partner.partner(t(a, "partnerId")).map(p -> p.path("bank")).orElse(json.createObjectNode());
            long c = a.path("summeCent").asLong();
            String betrag = (c / 100) + "," + String.format(java.util.Locale.ROOT, "%02d", Math.abs(c % 100));
            s.append(String.join(";", csv(t(beleg, "nummer")), a.path("rechnung").isObject() ? "Rechnung" : "Gutschrift", csv(t(beleg, "datum")), periode, csv(t(a, "partnerId")),
                    csv(t(a, "partnerName")), csv(t(bank, "kontoinhaber")), csv(t(bank, "iban")), betrag, "BEZAHLT".equals(t(a, "status")) ? "bezahlt" : "freigegeben",
                    csv(t(a.path("zahlung"), "datum")), csv("Vermittlungsvergütung " + Verguetungsregeln.periodeText(periode) + " " + t(a, "id")))).append("\r\n");
            n++;
        }
        protokoll(null, "ABRECHNUNG", periode, "EXPORT", b, "Export an die Finanzbuchhaltung für " + Verguetungsregeln.periodeText(periode) + ": " + n + " Abrechnung(en)");
        return s.toString();
    }

    private static String csv(String s) {
        if (s == null) return "";
        String x = s.replace("\"", "\"\"");
        // Formeln in Tabellenprogrammen verhindern (CSV-Injection)
        if (!x.isEmpty() && "=+-@".indexOf(x.charAt(0)) >= 0) x = "'" + x;
        return x.contains(";") || x.contains("\"") || x.contains("\n") ? "\"" + x + "\"" : x;
    }

    // ================================================================== Nachholen (ohne Timer)

    /**
     * Fälliges nachholen: Vermittlungen dem Lead folgen lassen und bei bestätigter Mitgliedschaft bewerten, Mitgliedschaften,
     * die innerhalb der Haftungszeit enden, stornieren, und abgelaufene Perioden je Partner abrechnen.
     */
    int durchlauf() {
        int n = 0;
        for (ObjectNode v : repo.vermittlungenMitStatus(Verguetungsregeln.LAUFEND)) {
            Optional<ObjectNode> l = leads.finden(t(v, "leadId"));
            if (l.isEmpty()) continue;
            ObjectNode lead = l.get();
            String vorgangStatus = t(lead, "vorgangId").isEmpty() ? null : vorgaenge.finden(t(lead, "vorgangId")).map(x -> t(x, "status")).orElse(null);
            String ls = Verguetungsregeln.leadstatus(t(lead, "status"), vorgangStatus, !t(lead, "mitgliedAb").isEmpty(), t(v, "status"));
            boolean geaendert = !ls.equals(t(v, "leadStatus"));
            v.put("leadStatus", ls);
            if (geaendert) portalVerlauf(v, ls);
            if ("VERLOREN".equals(t(lead, "status"))) {
                status(v, "NICHT_ZUSTANDE_GEKOMMEN", null, "NICHT_ZUSTANDE_GEKOMMEN", "Mitgliedschaft nicht zustande gekommen ("
                        + Leadregeln.VERLUSTGRUENDE.getOrDefault(t(lead, "verlustgrund"), t(lead, "verlustgrund")) + ")");
                n++;
            } else if ("GEWONNEN".equals(t(lead, "status")) && "OFFEN".equals(t(v, "status"))) {
                bewerten(v, lead, null);
                n++;
            } else if (geaendert) {
                repo.vermittlungSpeichern(v);
                n++;
            }
        }
        n += stornosPruefen();
        n += periodenAbschliessen();
        return n;
    }

    /** Ende der Mitgliedschaft innerhalb der Haftungszeit: Storno (vor der Abrechnung entfällt die Buchung, danach Rückforderung). */
    private int stornosPruefen() {
        int n = 0;
        for (ObjectNode v : repo.vermittlungenMitStatus(Verguetungsregeln.VERGUETET)) {
            String vnr = t(v, "versichertennummer");
            JsonNode g = v.path("grundlage");
            if (vnr.isEmpty() || !g.isObject()) continue;
            Optional<Benutzer> m = benutzer.nachVersichertennummer(vnr);
            String bis = m.map(x -> x.profilText("mitgliedBis")).orElse("");
            if (bis == null || bis.isEmpty()) continue;
            LocalDate ende = Datum.parse(bis), haftung = Datum.parse(t(g, "haftungBis"));
            if (ende.isAfter(haftung) || ende.isAfter(zeit.heute().plusYears(1))) continue;
            stornieren(v, null, "Mitgliedschaft endet am " + Datum.format(ende) + " innerhalb der Haftungszeit bis " + Datum.format(haftung));
            n++;
        }
        return n;
    }

    /**
     * Periodenabschluss: offene Buchungen aus abgelaufenen Monaten werden je Partner und Monat abgerechnet. Ein negativer Saldo
     * wird ohne Zahlung in die nächste Periode vorgetragen.
     */
    private int periodenAbschliessen() {
        String aktuell = Verguetungsregeln.periode(zeit.heute());
        Map<String, Map<String, List<ObjectNode>>> jePartner = new TreeMap<>();
        for (ObjectNode bu : repo.offeneBuchungen()) {
            String p = t(bu, "periode").isEmpty() ? aktuell : t(bu, "periode");
            if (p.compareTo(aktuell) >= 0) continue;
            jePartner.computeIfAbsent(t(bu, "partnerId"), x -> new TreeMap<>()).computeIfAbsent(p, x -> new ArrayList<>()).add(bu);
        }
        int n = 0;
        for (var ep : jePartner.entrySet()) {
            for (var pe : ep.getValue().entrySet()) {
                abrechnen(ep.getKey(), pe.getKey(), pe.getValue());
                n++;
            }
        }
        return n;
    }

    private void abrechnen(String partnerId, String periode, List<ObjectNode> buchungen) {
        if (repo.abrechnungVorhanden(partnerId, periode)) {
            // Nachzügler (z. B. nach Zurücksetzen der Demo-Zeit) gehen in die aktuelle Periode
            for (ObjectNode bu : buchungen) {
                bu.put("periode", Verguetungsregeln.periode(zeit.heute()));
                repo.buchungSpeichern(bu.path("nr").asLong(), "OFFEN", null, bu);
            }
            return;
        }
        ObjectNode a = json.createObjectNode();
        String id = repo.neueAbrechnungsnummer(periode);
        long summe = buchungen.stream().mapToLong(x -> x.path("betragCent").asLong()).sum();
        String weg = buchungen.stream().map(x -> t(x, "abrechnungsweg")).filter(x -> !x.isEmpty()).findFirst().orElse("RECHNUNG");
        a.put("id", id).put("partnerId", partnerId).put("partnerName", partnername(partnerId)).put("periode", periode).put("summeCent", summe)
                .put("anzahl", buchungen.size()).put("abrechnungsweg", weg).put("erstelltAm", zeit.jetztIso());
        a.putArray("verlauf");
        String text;
        if (summe > 0) {
            a.put("status", "ERSTELLT");
            text = "Abrechnung " + Verguetungsregeln.periodeText(periode) + " erstellt: " + buchungen.size() + " Buchung(en), " + Verguetungsregeln.euro(summe)
                    + ("GUTSCHRIFT".equals(weg) ? " – Gutschrift durch die Kasse" : " – Rechnung des Partners erwartet");
        } else {
            a.put("status", "VERRECHNET");
            text = "Abrechnung " + Verguetungsregeln.periodeText(periode) + " ohne Zahlung: Saldo " + Verguetungsregeln.euro(summe)
                    + (summe < 0 ? " wird in die nächste Periode vorgetragen" : "");
        }
        verlauf(a, null, text);
        repo.abrechnungSpeichern(a);
        for (ObjectNode bu : buchungen) {
            repo.buchungSpeichern(bu.path("nr").asLong(), "ABGERECHNET", id, bu);
            String vid = t(bu, "vermittlungId");
            if ("VERGUETUNG".equals(t(bu, "art")) && !vid.isEmpty()) {
                repo.vermittlung(vid).filter(v -> "FREIGEGEBEN".equals(t(v, "status"))).ifPresent(v -> {
                    v.put("abrechnungId", id);
                    v.put("leadStatus", "Abgeschlossen");
                    status(v, "ABGERECHNET", null, "ABGERECHNET", "abgerechnet mit " + id + " (" + Verguetungsregeln.periodeText(periode) + ")");
                });
            }
        }
        if (summe < 0) {
            ObjectNode d = json.createObjectNode().put("text", "Vortrag aus " + id + " (" + Verguetungsregeln.periodeText(periode) + ")")
                    .put("periode", Verguetungsregeln.periode(zeit.heute())).put("erfasstVon", "System").put("erfasstAm", zeit.jetztIso());
            repo.buchen(partnerId, null, "VORTRAG", "OFFEN", summe, d);
        }
        protokoll(partnerId, "ABRECHNUNG", id, "ERSTELLT", null, text);
        ereignisse.publishEvent(new Portalmeldung(partnerId, null, "Abrechnung " + Verguetungsregeln.periodeText(periode),
                summe > 0 && "RECHNUNG".equals(weg) ? "Ihre Abrechnung über " + Verguetungsregeln.euro(summe) + " liegt vor. Bitte stellen Sie Ihre Rechnung."
                        : summe > 0 ? "Ihre Abrechnung über " + Verguetungsregeln.euro(summe) + " liegt vor; die Gutschrift erstellen wir."
                        : "Ihre Abrechnung liegt vor (ohne Zahlung).", "/partnerportal/abrechnungen/" + id, true));
    }

    // ================================================================== Compliance-Kontrollen

    /**
     * Kontrollen: Häufungen je Vermittler, gleiche Kontaktdaten (auch mit dem Vermittler selbst), hohe Stornoquote, wiederholte
     * Versuche über gesperrte oder nicht freigegebene Partner, Laienwerber-Entschädigungen gegen das Werbebudget; dazu Kennzahlen.
     */
    public ObjectNode kontrollen(Benutzer b) {
        lesenPruefen(b);
        LocalDate heute = zeit.heute();
        ObjectNode o = json.createObjectNode();
        ArrayNode auff = o.putArray("auffaelligkeiten");
        List<ObjectNode> alle = repo.vermittlungen();
        Map<String, ObjectNode> leadJeId = new LinkedHashMap<>();
        for (ObjectNode l : leads.alle()) leadJeId.put(t(l, "id"), l);

        // Häufung je Vermittler in 30 Tagen
        Map<String, List<ObjectNode>> jeVermittler = new TreeMap<>();
        for (ObjectNode v : alle) {
            if (Datum.parse(t(v, "uebermitteltAm").substring(0, 10)).isBefore(heute.minusDays(30))) continue;
            jeVermittler.computeIfAbsent(t(v, "vermittlerId"), x -> new ArrayList<>()).add(v);
        }
        jeVermittler.forEach((vid, l) -> {
            if (l.size() >= HAEUFUNG_30_TAGE) {
                auffaelligkeit(auff, "HAEUFUNG", t(l.getFirst(), "partnerId"), t(l.getFirst(), "partnerName"), l.size() + " Vermittlungen in 30 Tagen über "
                        + t(l.getFirst(), "vermittlerName") + " (" + vid + ") – Schwelle " + HAEUFUNG_30_TAGE, l.stream().map(x -> t(x, "id")).toList());
            }
        });

        // Gleiche Kontaktdaten: zwischen verschiedenen Interessenten und zwischen Interessent und Vermittler
        Map<String, List<ObjectNode>> jeKontakt = new LinkedHashMap<>();
        for (ObjectNode v : alle) {
            ObjectNode l = leadJeId.get(t(v, "leadId"));
            if (l == null) continue;
            String tel = Leadregeln.normTelefon(t(l, "telefon")), mail = t(l, "email").toLowerCase(java.util.Locale.ROOT);
            if (tel.length() >= 6) jeKontakt.computeIfAbsent("Telefon " + t(l, "telefon"), x -> new ArrayList<>()).add(v);
            if (!mail.isEmpty()) jeKontakt.computeIfAbsent("E-Mail " + mail, x -> new ArrayList<>()).add(v);
            Optional<ObjectNode> vm = partner.vermittler(t(v, "vermittlerId"));
            if (vm.isPresent()) {
                boolean gleich = (!mail.isEmpty() && mail.equalsIgnoreCase(t(vm.get(), "email")))
                        || (tel.length() >= 6 && tel.equals(Leadregeln.normTelefon(t(vm.get(), "telefon"))));
                if (gleich) {
                    auffaelligkeit(auff, "SELBSTVERMITTLUNG", t(v, "partnerId"), t(v, "partnerName"), "Kontaktdaten des Interessenten in " + t(v, "id")
                            + " stimmen mit denen des Vermittlers " + t(v, "vermittlerName") + " überein", List.of(t(v, "id")));
                }
            }
        }
        jeKontakt.forEach((k, l) -> {
            long personen = l.stream().map(x -> t(x, "interessent").toLowerCase(java.util.Locale.ROOT)).distinct().count();
            if (personen >= 2) {
                auffaelligkeit(auff, "GLEICHE_KONTAKTDATEN", t(l.getFirst(), "partnerId"), t(l.getFirst(), "partnerName"), k + " bei " + personen
                        + " verschiedenen Interessenten", l.stream().map(x -> t(x, "id")).toList());
            }
        });

        // Stornoquote je Partner
        Map<String, long[]> quote = new TreeMap<>();
        for (ObjectNode v : alle) {
            boolean storno = "STORNIERT".equals(t(v, "status"));
            if (!storno && !List.of("FREIGEGEBEN", "ABGERECHNET").contains(t(v, "status"))) continue;
            long[] q = quote.computeIfAbsent(t(v, "partnerId"), x -> new long[2]);
            q[0]++;
            if (storno) q[1]++;
        }
        quote.forEach((pid, q) -> {
            if (q[0] >= STORNO_MINDESTENS && q[1] * 100 >= q[0] * STORNOQUOTE_PROZENT) {
                auffaelligkeit(auff, "STORNOQUOTE", pid, partnername(pid), "Stornoquote " + (q[1] * 100 / q[0]) + " % (" + q[1] + " von " + q[0]
                        + " vergüteten Vermittlungen) – Schwelle " + STORNOQUOTE_PROZENT + " %", List.of());
            }
        });

        // Versuche über gesperrte oder nicht freigegebene Partner
        Map<String, Long> versuche = new TreeMap<>();
        for (ObjectNode e : partner.protokoll(null, "VERMITTLER", "VERMITTLUNG_ABGELEHNT", heute.minusDays(30), heute, 1000)) {
            versuche.merge(t(e, "partnerId"), 1L, Long::sum);
        }
        versuche.forEach((pid, anzahl) -> {
            if (anzahl >= ABGELEHNTE_VERSUCHE) {
                auffaelligkeit(auff, "GESPERRTE_VERSUCHE", pid, partnername(pid), anzahl + " abgelehnte Vermittlungsversuche in 30 Tagen (gesperrt oder nicht freigegeben)", List.of());
            }
        });

        // Werbebudget (Laienwerber-Entschädigungen zählen dazu)
        long mitglieder = repo.einstellung("mitglieder").map(x -> x.path("anzahl").asLong(MITGLIEDER_VORGABE)).orElse(MITGLIEDER_VORGABE);
        int jahr = heute.getYear();
        long laien = 0;
        for (ObjectNode bu : repo.buchungen()) {
            if (!List.of("OFFEN", "ABGERECHNET").contains(t(bu, "status")) || !t(bu, "erstellt").startsWith(String.valueOf(jahr))) continue;
            String vid = t(bu, "vermittlungId");
            if (vid.isEmpty()) continue;
            boolean laie = repo.vermittlung(vid).map(v -> Verguetungsregeln.LAIE.equals(t(v.path("stand"), "klasse"))).orElse(false);
            if (laie) laien += bu.path("betragCent").asLong();
        }
        long budget = Verguetungsregeln.werbebudgetCent(jahr, mitglieder);
        ObjectNode w = o.putObject("werbebudget");
        w.put("jahr", jahr).put("mitglieder", mitglieder).put("budget", Verguetungsregeln.euro(budget)).put("laienwerber", Verguetungsregeln.euro(laien))
                .put("anteilProzent", budget == 0 ? 0 : Math.round(laien * 1000.0 / budget) / 10.0)
                .put("herleitung", "0,075 % der monatlichen Bezugsgröße " + jahr + " (" + Verguetungsregeln.euro(Verguetungsregeln.bezugsgroesseCent(LocalDate.of(jahr, 1, 1)))
                        + ") × " + mitglieder + " Mitglieder (§ 4a Abs. 3 SGB V)");
        if (laien > budget) {
            auffaelligkeit(auff, "WERBEBUDGET", null, null, "Laienwerber-Entschädigungen " + jahr + " (" + Verguetungsregeln.euro(laien) + ") übersteigen das Werbebudget ("
                    + Verguetungsregeln.euro(budget) + ")", List.of());
        }

        // Kennzahlen
        ObjectNode k = o.putObject("kennzahlen");
        Map<String, Long> jeStatus = new LinkedHashMap<>();
        for (String s : Verguetungsregeln.VERMITTLUNGSSTATUS.keySet()) jeStatus.put(s, alle.stream().filter(v -> s.equals(t(v, "status"))).count());
        k.set("jeStatus", json.valueToTree(jeStatus));
        long ausgezahlt = repo.abrechnungen().stream().filter(a -> "BEZAHLT".equals(t(a, "status"))).mapToLong(a -> a.path("summeCent").asLong()).sum();
        long offen = repo.buchungen().stream().filter(x -> "OFFEN".equals(t(x, "status"))).mapToLong(x -> x.path("betragCent").asLong()).sum();
        k.put("ausgezahlt", Verguetungsregeln.euro(ausgezahlt)).put("offen", Verguetungsregeln.euro(offen));
        k.put("klaerung", jeStatus.get("KLAERUNG")).put("korrekturenOffen", repo.buchungen().stream().filter(x -> "BEANTRAGT".equals(t(x, "status"))).count());
        k.put("modelleOffen", repo.modelle().stream().filter(m -> "BEANTRAGT".equals(t(m, "status"))).count());
        k.put("bankfreigabenOffen", offeneBankfreigaben(b).size());

        ArrayNode doku = o.putArray("dokumentiert");
        partner.protokoll(null, "KONTROLLE", null, null, null, 20).forEach(doku::add);
        return o;
    }

    private void auffaelligkeit(ArrayNode a, String art, String partnerId, String partnerName, String text, List<String> vermittlungen) {
        ObjectNode x = a.addObject().put("art", art).put("text", text);
        if (partnerId != null) x.put("partnerId", partnerId).put("partnerName", partnerName);
        ArrayNode v = x.putArray("vermittlungen");
        vermittlungen.forEach(v::add);
    }

    /** Ergebnis einer Kontrolle dokumentieren (Compliance), z. B. „Häufung geprüft – Messeauftritt, unauffällig“. */
    public ObjectNode kontrolleDokumentieren(JsonNode e, Benutzer b) {
        if (!rolle(b, Benutzer.COMPLIANCE)) throw keinRecht("Kontrollen dokumentiert die Compliance.");
        String text = t(e, "text");
        if (text.length() < 10) throw feld("text", "Bitte beschreiben Sie Prüfung und Ergebnis (mindestens 10 Zeichen).");
        String pid = t(e, "partnerId");
        if (!pid.isEmpty() && partner.partner(pid).isEmpty()) throw feld("partnerId", "Partner nicht gefunden.");
        return protokoll(pid.isEmpty() ? null : pid, "KONTROLLE", t(e, "art").isEmpty() ? null : t(e, "art"), "KONTROLLE", b, text);
    }

    /** Mitgliederzahl für das Werbebudget (Compliance). */
    public ObjectNode mitgliederSetzen(JsonNode e, Benutzer b) {
        if (!rolle(b, Benutzer.COMPLIANCE)) throw keinRecht("Die Mitgliederzahl für das Werbebudget pflegt die Compliance.");
        String s = t(e, "mitglieder");
        if (!s.matches("^\\d{1,9}$") || Long.parseLong(s) < 1) throw feld("mitglieder", "Bitte geben Sie die Zahl der Mitglieder an.");
        ObjectNode d = json.createObjectNode().put("anzahl", Long.parseLong(s));
        wer(d, "geaendert", b);
        repo.einstellungSpeichern("mitglieder", d);
        protokoll(null, "KONTROLLE", "WERBEBUDGET", "MITGLIEDER", b, "Mitgliederzahl für das Werbebudget: " + s);
        return d;
    }
}
