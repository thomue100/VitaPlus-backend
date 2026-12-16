package de.vitaplus.vertrieb;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Partnermanagement (VitaSale): Partner und Vermittler über ihren Lebenszyklus, Nachweise, Verträge mit Versionen und Freigabe,
 * Betreuung, Bewertung und das revisionsfähige Protokoll. Gesundheits- und Leistungsdaten kommen hier nicht vor; zu Vermittlungen
 * sind nur Lead-Nummer, Status und Datum sichtbar. Fälliges (Vertragsbeginn und -ende, Erinnerungen, Berechtigungszeiträume)
 * wird ohne Dauer-Timer mit dem Vertriebstrichter nachgeholt.
 */
@Service
public class Partnerverwaltung {

    /** Bearbeitbare einfache Angaben eines Partners. */
    private static final List<String> PARTNERFELDER = List.of("name", "rechtsform", "typ", "kategorie", "email", "telefon", "website", "betreuerId", "bemerkung");
    private static final List<String> ANSCHRIFT = List.of("strasse", "hausnummer", "plz", "ort");
    /** Freigabestand der Bankverbindung (Zahlungen nur an freigegebene Bankverbindungen). */
    static final List<String> BANK_FREIGABE = List.of("freigabeOffen", "geaendertVonId", "geaendertVon", "geaendertAm", "freigegebenVon", "freigegebenAm");
    private static final List<String> VERMITTLERFELDER = List.of("vorname", "nachname", "email", "telefon", "typ", "berechtigungVon", "berechtigungBis");

    private final PartnerRepository repo;
    private final LeadRepository leads;
    private final BenutzerRepository benutzer;
    private final Dateiablage dateien;
    private final Zeit zeit;
    private final JsonMapper json;

    public Partnerverwaltung(PartnerRepository repo, LeadRepository leads, BenutzerRepository benutzer, Dateiablage dateien, Zeit zeit, JsonMapper json) {
        this.repo = repo;
        this.leads = leads;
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

    private static ApiFehler konflikt(FeldFehler f, String code) {
        return new ApiFehler(409, f.meldung(), f.feld(), code, List.of(f));
    }

    private static ApiFehler keinRecht() {
        return new ApiFehler(403, "Keine Berechtigung für diese Funktion.");
    }

    // ------------------------------------------------------------------ Partnertypen

    public List<ObjectNode> typen() {
        return repo.typen();
    }

    ObjectNode typ(String schluessel) {
        return repo.typ(schluessel).orElseThrow(() -> new ApiFehler(400, "Unbekannter Partnertyp.", "typ"));
    }

    /** Partnertyp anlegen oder ändern (Compliance, Vertriebsleitung). */
    public ObjectNode typSpeichern(String schluessel, JsonNode e, Benutzer b, boolean neu) {
        if (!Partnerregeln.darfFreigeben(b)) throw keinRecht();
        Optional<ObjectNode> vorhanden = repo.typ(schluessel);
        if (neu && vorhanden.isPresent()) throw new ApiFehler(409, "Diesen Partnertyp gibt es bereits.", "schluessel", "VORHANDEN");
        if (!neu && vorhanden.isEmpty()) throw new ApiFehler(404, "Partnertyp nicht gefunden.", null, "NICHT_GEFUNDEN");
        if (neu && !schluessel.matches("^[A-Z][A-Z_]{2,29}$")) {
            throw new ApiFehler(400, "Der Schlüssel besteht aus 3 bis 30 Großbuchstaben oder Unterstrichen.", "schluessel");
        }
        ObjectNode t = vorhanden.map(ObjectNode::deepCopy).orElseGet(() -> json.createObjectNode().put("schluessel", schluessel));
        List<FeldFehler> f = new ArrayList<>();
        if (e.has("name")) t.put("name", e.path("name").asString("").strip());
        if (t(t, "name").isEmpty()) f.add(new FeldFehler("name", "Bitte geben Sie eine Bezeichnung an."));
        if (e.has("beschreibung")) t.put("beschreibung", e.path("beschreibung").asString("").strip());
        for (String liste : List.of("nachweisePartner", "nachweiseVermittler")) {
            if (!e.has(liste)) {
                if (!t.has(liste)) t.putArray(liste);
                continue;
            }
            ArrayNode a = t.putArray(liste);
            for (JsonNode n : e.path(liste)) {
                if (!Partnerregeln.NACHWEISE.containsKey(n.asString(""))) f.add(new FeldFehler(liste, "Unbekannter Nachweis „" + n.asString("") + "“."));
                else if (!a.toString().contains("\"" + n.asString() + "\"")) a.add(n.asString());
            }
        }
        for (String schalter : List.of("verguetung", "vertragPflicht", "rechtsformPflicht", "aktiv")) {
            if (e.has(schalter)) t.put(schalter, e.path(schalter).asBoolean(false));
            else if (!t.has(schalter)) t.put(schalter, "aktiv".equals(schalter));
        }
        if (e.has("maxVermittler")) {
            JsonNode m = e.path("maxVermittler");
            if (m.isNull() || (m.isString() && m.asString().isBlank())) t.remove("maxVermittler");
            else if (!m.isNumber() || m.asInt() < 1 || m.asInt() > 1000) f.add(new FeldFehler("maxVermittler", "Höchstzahl der Vermittler: 1 bis 1000 oder leer."));
            else t.put("maxVermittler", m.asInt());
        }
        if (!f.isEmpty()) throw validierung(f);
        repo.typSpeichern(t);
        ObjectNode p = protokoll(null, "PARTNERTYP", schluessel, neu ? "ANGELEGT" : "GEAENDERT", b,
                (neu ? "Partnertyp angelegt: " : "Partnertyp geändert: ") + t(t, "name"));
        aenderungen(p, vorhanden.orElse(json.createObjectNode()), t, List.of("name", "beschreibung", "nachweisePartner", "nachweiseVermittler", "verguetung",
                "vertragPflicht", "rechtsformPflicht", "maxVermittler", "aktiv"));
        repo.protokollieren(p);
        return t;
    }

    // ------------------------------------------------------------------ Lesen

    /** Partner, den die Person sehen darf – sonst 404, ohne zu verraten, dass es ihn gibt. */
    public ObjectNode sichtbarerPartner(String id, Benutzer b) {
        return repo.partner(id).filter(p -> Partnerregeln.sichtbar(p, b)).orElseThrow(() -> new ApiFehler(404, "Partner nicht gefunden.", null, "NICHT_GEFUNDEN"));
    }

    public List<ObjectNode> sichtbarePartner(Benutzer b) {
        return repo.partner().stream().filter(p -> Partnerregeln.sichtbar(p, b)).toList();
    }

    ObjectNode sichtbarerVermittler(String id, Benutzer b) {
        ObjectNode v = repo.vermittler(id).orElseThrow(() -> new ApiFehler(404, "Vermittler nicht gefunden.", null, "NICHT_GEFUNDEN"));
        sichtbarerPartner(t(v, "partnerId"), b);
        return v;
    }

    /** Partner für Liste und Detail: IBAN nur maskiert, Namen statt Kennungen, Vertragsstatus und Nachweismängel. */
    public ObjectNode anzeige(ObjectNode p) {
        LocalDate heute = zeit.heute();
        ObjectNode o = p.deepCopy();
        ObjectNode typ = repo.typ(t(p, "typ")).orElse(json.createObjectNode());
        if (p.path("bank").isObject()) {
            ObjectNode bank = o.putObject("bank");
            bank.put("kontoinhaber", t(p.path("bank"), "kontoinhaber"));
            bank.put("ibanMaskiert", Partnerregeln.ibanMaskiert(t(p.path("bank"), "iban")));
            for (String f : BANK_FREIGABE) if (p.path("bank").has(f) && !"geaendertVonId".equals(f)) bank.set(f, p.path("bank").get(f));
        }
        o.put("typName", typ.path("name").asString(t(p, "typ")));
        o.put("statusText", Partnerregeln.STATUS.getOrDefault(t(p, "status"), t(p, "status")));
        o.put("regionName", Vertriebsgebiete.NAMEN.getOrDefault(t(p, "region"), ""));
        String bid = t(p, "betreuerId");
        if (!bid.isEmpty()) benutzer.nachId(bid).ifPresent(x -> o.put("betreuerName", x.vorname + " " + x.nachname));
        String vs = Partnerregeln.vertragsstatus(p, heute);
        o.put("vertragsstatus", vs);
        o.put("vertragsstatusText", Partnerregeln.VERTRAGSSTATUS_PARTNER.get(vs));
        Partnerregeln.gueltigerVertrag(p).flatMap(Partnerregeln::wirksamesEnde).ifPresent(e -> {
            o.put("vertragsende", e.toString());
            o.put("vertragsendeInTagen", Datum.tageZwischen(heute, e));
        });
        Partnerregeln.gueltigerVertrag(p).ifPresent(v -> o.put("verguetungsvereinbarung", t(v, "verguetungsvereinbarung")));
        List<String> maengel = Partnerregeln.nachweisMaengel(p.path("nachweise"), typ.path("nachweisePartner"), heute);
        maengel.forEach(o.putArray("nachweisMaengel")::add);
        o.put("vermittlungMoeglich", Partnerregeln.VERMITTLUNG_ERLAUBT.contains(t(p, "status")));
        return o;
    }

    ObjectNode vermittlerAnzeige(ObjectNode v, JsonNode partner, JsonNode typ) {
        LocalDate heute = zeit.heute();
        ObjectNode o = v.deepCopy();
        o.put("name", t(v, "vorname") + " " + t(v, "nachname"));
        o.put("partnerName", t(partner, "name"));
        o.put("partnerStatus", t(partner, "status"));
        o.put("statusText", Partnerregeln.STATUS.getOrDefault(t(v, "status"), t(v, "status")));
        o.put("typText", Partnerregeln.VERMITTLERTYPEN.getOrDefault(t(v, "typ"), ""));
        Partnerregeln.nachweisMaengel(v.path("nachweise"), typ.path("nachweiseVermittler"), heute).forEach(o.putArray("nachweisMaengel")::add);
        Optional<String> abgelehnt = Partnerregeln.vermittlungAbgelehnt(partner, v, typ, heute);
        o.put("vermittlungMoeglich", abgelehnt.isEmpty());
        abgelehnt.ifPresent(g -> o.put("vermittlungGesperrtGrund", g));
        return o;
    }

    /** Partner-Detail: Stammdaten, Vermittler, Verträge, Nachweise, Betreuung, Bewertung, Vermittlungen und Historie. */
    public ObjectNode detail(String id, Benutzer b) {
        ObjectNode p = sichtbarerPartner(id, b);
        ObjectNode typ = typ(t(p, "typ"));
        ObjectNode o = anzeige(p);
        o.set("partnertyp", typ);
        List<ObjectNode> vermittler = repo.vermittlerVon(id);
        ArrayNode va = o.putArray("vermittler");
        boolean nachweiseOk = o.path("nachweisMaengel").isEmpty();
        for (ObjectNode v : vermittler) {
            ObjectNode a = vermittlerAnzeige(v, p, typ);
            va.add(a);
            if (!"INAKTIV".equals(t(v, "status")) && !a.path("nachweisMaengel").isEmpty()) nachweiseOk = false;
        }
        repo.betreuung(id).forEach(o.putArray("betreuung")::add);
        List<ObjectNode> vermittlungen = leads.fuerPartner(id);
        o.set("vermittlungen", vermittlungsliste(vermittlungen));
        o.set("bewertung", json.valueToTree(bewertung(vermittlungen, repo.beschwerden(id), nachweiseOk)));
        repo.protokoll(id, null, null, null, null, 300).forEach(o.putArray("historie")::add);
        aktionen(t(p, "status"), b).forEach(o.putArray("aktionen")::add);
        o.put("darfPflegen", Partnerregeln.darfPflegen(b) && !"INAKTIV".equals(t(p, "status")));
        o.put("darfFreigeben", Partnerregeln.darfFreigeben(b));
        return o;
    }

    public ObjectNode vermittlerDetail(String id, Benutzer b) {
        ObjectNode v = sichtbarerVermittler(id, b);
        ObjectNode p = repo.partner(t(v, "partnerId")).orElseThrow();
        ObjectNode typ = typ(t(p, "typ"));
        ObjectNode o = vermittlerAnzeige(v, p, typ);
        o.set("partnertyp", typ);
        o.set("vermittlungen", vermittlungsliste(leads.fuerVermittler(id)));
        repo.protokoll(t(p, "id"), "VERMITTLER", null, null, null, 300).stream().filter(e -> id.equals(t(e, "objektId"))).forEach(o.putArray("historie")::add);
        aktionen(t(v, "status"), b).forEach(o.putArray("aktionen")::add);
        o.put("darfPflegen", Partnerregeln.darfPflegen(b) && !"INAKTIV".equals(t(v, "status")));
        o.put("darfFreigeben", Partnerregeln.darfFreigeben(b));
        return o;
    }

    /** Vermittlungen ohne Personendaten: nur Lead-Nummer, Status, Datum und Vermittler-ID. */
    private ArrayNode vermittlungsliste(List<ObjectNode> l) {
        ArrayNode a = json.createArrayNode();
        for (ObjectNode x : l) {
            a.addObject().put("nummer", t(x, "nummer")).put("status", t(x, "status")).put("statusText", Leadregeln.STATUS.getOrDefault(t(x, "status"), ""))
                    .put("datum", t(x, "erstelltAm").length() >= 10 ? t(x, "erstelltAm").substring(0, 10) : "").put("vermittlerId", t(x, "vermittlerId"));
        }
        return a;
    }

    private Map<String, Object> bewertung(List<ObjectNode> vermittlungen, long beschwerden, boolean nachweiseOk) {
        long gewonnen = vermittlungen.stream().filter(l -> "GEWONNEN".equals(t(l, "status"))).count();
        long verloren = vermittlungen.stream().filter(l -> "VERLOREN".equals(t(l, "status"))).count();
        long storniert = vermittlungen.stream().filter(l -> Leadregeln.AUTOMATISCHE_VERLUSTGRUENDE.contains(t(l, "verlustgrund"))).count();
        Map<String, Object> m = Partnerregeln.bewertung(gewonnen, verloren, storniert, beschwerden, nachweiseOk);
        m.put("vermittlungen", vermittlungen.size());
        m.put("vermittlungen12Monate", vermittlungen.stream().filter(l -> t(l, "erstelltAm").compareTo(zeit.heute().minusMonths(12).toString()) >= 0).count());
        m.put("gewonnen", gewonnen);
        return m;
    }

    /** Aktionen, die die Person im aktuellen Status ausführen kann (für die Oberfläche). */
    private List<String> aktionen(String status, Benutzer b) {
        List<String> l = new ArrayList<>();
        for (String a : Partnerregeln.AKTIONEN.keySet()) {
            boolean recht = Partnerregeln.nurCompliance(a) ? Partnerregeln.darfFreigeben(b)
                    : List.of("BEENDEN", "INAKTIV_SETZEN").contains(a) ? Partnerregeln.darfPflegen(b) || Partnerregeln.darfFreigeben(b) : Partnerregeln.darfPflegen(b);
            if (recht && Partnerregeln.uebergang(status, a, "-", "REGISTRIERUNG_BEGONNEN").fehler() == null) l.add(a);
        }
        return l;
    }

    // ------------------------------------------------------------------ Partnerportal: Online-Registrierung

    /** Partnertypen, bei denen die registrierende Person zugleich der einzige Vermittler ist (Art des Vermittlers). */
    static final Map<String, String> EINZELPERSON = Map.of("SELBSTSTAENDIG", "SELBSTSTAENDIG", "EINZELWERBER", "LAIE", "LAIENWERBER", "LAIE");

    public record Registrierung(ObjectNode partner, String vermittlerId) {
    }

    /**
     * Online-Registrierung über das Partnerportal: Partner im Status „Registrierung begonnen“ mit der registrierenden Person als
     * Ansprechpartner, Betreuung nach Region. Bei Einzelpersonen entsteht zugleich der Vermittler. Prüfung, Nachweise und Freigabe
     * laufen wie bei intern angelegten Partnern; vermitteln lässt sich erst nach der Freigabe.
     *
     * @param weitere Feldfehler der Kontoangaben (Person, Passwort), die zusammen mit denen des Partners gemeldet werden
     * @param nurPruefen nur prüfen, nichts anlegen (liefert dann {@code null})
     */
    Registrierung portalRegistrierung(JsonNode e, Benutzer b, List<FeldFehler> weitere, boolean nurPruefen) {
        JsonNode person = e.path("person");
        ObjectNode eingabe = json.createObjectNode();
        for (String f : List.of("typ", "name", "rechtsform", "telefon", "website")) if (e.has(f)) eingabe.set(f, e.get(f));
        eingabe.put("email", t(person, "email"));
        eingabe.set("anschrift", e.path("anschrift").isObject() ? e.get("anschrift") : json.createObjectNode());
        eingabe.putArray("ansprechpartner").addObject().put("name", (t(person, "vorname") + " " + t(person, "nachname")).strip())
                .put("funktion", t(person, "funktion")).put("email", t(person, "email")).put("telefon", t(person, "telefon"));
        ObjectNode p = json.createObjectNode();
        partnerUebernehmen(p, eingabe);
        List<FeldFehler> f = new ArrayList<>(weitere);
        ObjectNode typ = t(p, "typ").isEmpty() ? null : repo.typ(t(p, "typ")).filter(x -> x.path("aktiv").asBoolean(true)).orElse(null);
        if (typ == null) f.add(new FeldFehler("typ", "Bitte wählen Sie, in welcher Form Sie vermitteln möchten."));
        // Die E-Mail-Adresse gehört hier zur Person (Feld der Kontoangaben)
        Partnerregeln.partnerFormal(p, typ == null ? json.createObjectNode() : typ).stream().filter(x -> !"email".equals(x.feld())).forEach(f::add);
        if (t(p.path("anschrift"), "strasse").isEmpty()) f.add(new FeldFehler("strasse", "Bitte geben Sie die Straße an."));
        if (t(p.path("anschrift"), "ort").isEmpty()) f.add(new FeldFehler("ort", "Bitte geben Sie den Ort an."));
        if (typ != null && typ.path("rechtsformPflicht").asBoolean(false) && t(p, "rechtsform").isEmpty()) {
            f.add(new FeldFehler("rechtsform", "Bitte geben Sie die Rechtsform an."));
        }
        if (!f.isEmpty()) throw validierung(f);
        if (nurPruefen) return null;
        String region = Vertriebsgebiete.ausPlz(t(p.path("anschrift"), "plz")).orElse(null);
        p.put("id", repo.neuePartnernummer());
        p.put("status", "REGISTRIERUNG_BEGONNEN");
        p.put("region", region);
        p.put("herkunft", "PORTAL");
        benutzer.mitRolle(Benutzer.PARTNERBETREUER).stream().filter(x -> !x.gesperrt && region != null)
                .filter(x -> { for (JsonNode g : x.profil.path("gebiete")) if (region.equals(g.asString())) return true; return false; })
                .findFirst().ifPresent(x -> p.put("betreuerId", x.id));
        p.putObject("nachweise");
        p.putArray("vertraege");
        p.put("erstelltAm", zeit.jetztIso());
        p.put("erstelltVon", b.vollerName() + " (Partnerportal)");
        repo.partnerAnlegen(p);
        ObjectNode pr = protokoll(t(p, "id"), "PARTNER", t(p, "id"), "ANGELEGT", b, "Online-Registrierung über das Partnerportal: " + t(p, "name") + " ("
                + typ.path("name").asString() + ")" + (p.has("betreuerId") ? "" : " – keine Partnerbetreuung für die Region, bitte zuordnen"));
        pr.put("nachStatus", "REGISTRIERUNG_BEGONNEN");
        repo.protokollieren(pr);
        String vermittlerId = null;
        String art = EINZELPERSON.get(t(p, "typ"));
        if (art != null) {
            ObjectNode ve = json.createObjectNode().put("vorname", t(person, "vorname")).put("nachname", t(person, "nachname")).put("email", t(person, "email"))
                    .put("telefon", t(person, "telefon")).put("typ", art).put("berechtigungVon", zeit.heute().toString());
            ve.set("anschrift", p.path("anschrift").deepCopy());
            vermittlerId = t(vermittlerAnlegenIntern(p, ve, b), "id");
        }
        return new Registrierung(p, vermittlerId);
    }

    // ------------------------------------------------------------------ Partner anlegen und ändern

    public ObjectNode partnerAnlegen(JsonNode e, Benutzer b) {
        if (!Partnerregeln.darfPflegen(b)) throw keinRecht();
        ObjectNode p = json.createObjectNode();
        partnerUebernehmen(p, e);
        if (Benutzer.PARTNERBETREUER.equals(b.rolle) && t(p, "betreuerId").isEmpty()) p.put("betreuerId", b.id);
        List<FeldFehler> f = new ArrayList<>();
        ObjectNode typ;
        if (t(p, "typ").isEmpty()) {
            f.add(new FeldFehler("typ", "Bitte wählen Sie den Partnertyp."));
            typ = json.createObjectNode();
        } else {
            typ = typ(t(p, "typ"));
            if (!typ.path("aktiv").asBoolean(true)) throw new ApiFehler(400, "Dieser Partnertyp wird derzeit nicht vergeben.", "typ");
        }
        f.addAll(Partnerregeln.partnerFormal(p, typ));
        betreuerPruefen(p, f);
        if (!f.isEmpty()) throw validierung(f);
        p.put("id", repo.neuePartnernummer());
        p.put("status", "INTERESSENT");
        p.put("region", Vertriebsgebiete.ausPlz(t(p.path("anschrift"), "plz")).orElse(null));
        p.putObject("nachweise");
        p.putArray("vertraege");
        p.put("erstelltAm", zeit.jetztIso());
        p.put("erstelltVon", b.vollerName());
        bankAenderungMerken(null, p, b);
        repo.partnerAnlegen(p);
        ObjectNode pr = protokoll(t(p, "id"), "PARTNER", t(p, "id"), "ANGELEGT", b, "Partner angelegt: " + t(p, "name") + " (" + typ.path("name").asString() + ")");
        pr.put("nachStatus", "INTERESSENT");
        repo.protokollieren(pr);
        return p;
    }

    public ObjectNode partnerAendern(String id, JsonNode e, Benutzer b) {
        if (!Partnerregeln.darfPflegen(b)) throw keinRecht();
        return partnerAendernIntern(sichtbarerPartner(id, b), e, b);
    }

    /** Änderung ohne Rollenprüfung – die Aufrufer prüfen Recht und Sichtbarkeit (VitaSale bzw. Partnerportal). */
    ObjectNode partnerAendernIntern(ObjectNode p, JsonNode e, Benutzer b) {
        String id = t(p, "id");
        String status = t(p, "status");
        if ("INAKTIV".equals(status)) throw new ApiFehler(409, "Ein inaktiver Partner kann nicht mehr geändert werden.", null, "INAKTIV");
        ObjectNode vorher = p.deepCopy();
        partnerUebernehmen(p, e);
        if (!t(vorher, "typ").equals(t(p, "typ")) && !List.of("INTERESSENT", "REGISTRIERUNG_BEGONNEN").contains(status)) {
            throw new ApiFehler(409, "Der Partnertyp lässt sich nur bis zum Abschluss der Registrierung ändern, weil er die Nachweise bestimmt.", "typ", "TYP_FEST");
        }
        if (Benutzer.PARTNERBETREUER.equals(b.rolle) && !t(vorher, "betreuerId").equals(t(p, "betreuerId")) && !t(p, "betreuerId").equals(b.id)) {
            throw new ApiFehler(403, "Die Betreuung an andere übergeben kann nur die Vertriebsleitung.", "betreuerId");
        }
        ObjectNode typ = typ(t(p, "typ"));
        List<FeldFehler> f = Partnerregeln.partnerFormal(p, typ);
        betreuerPruefen(p, f);
        if (List.of("REGISTRIERUNG_VOLLSTAENDIG", "PRUEFUNG_AUSSTEHEND", "FREIGEGEBEN", "AKTIV").contains(status)) {
            f.addAll(Partnerregeln.partnerVollstaendig(p, typ, aktiveVermittler(id)));
        }
        if (!f.isEmpty()) throw validierung(f);
        p.put("region", Vertriebsgebiete.ausPlz(t(p.path("anschrift"), "plz")).orElse(null));
        ObjectNode pr = protokoll(id, "PARTNER", id, "GEAENDERT", b, null);
        List<String> geaendert = aenderungen(pr, maskiert(vorher), maskiert(p), List.of("name", "rechtsform", "typ", "kategorie", "email", "telefon", "website",
                "betreuerId", "bemerkung", "anschrift", "ansprechpartner", "bank", "rechnung", "region"));
        if (geaendert.isEmpty()) return p;
        pr.put("text", "Stammdaten geändert: " + String.join(", ", geaendert));
        if (bankAenderungMerken(vorher, p, b)) pr.put("text", pr.path("text").asString() + " – neue Bankverbindung wartet auf Freigabe durch die Abrechnung");
        // Nach einer Änderung gilt eine bereits abgeschlossene Prüfung nicht mehr (die Freigabe soll das Geprüfte betreffen)
        if ("PRUEFUNG_AUSSTEHEND".equals(status) && p.path("pruefung").isObject()) {
            p.remove("pruefung");
            pr.put("text", pr.path("text").asString() + " – Prüfung ist neu durchzuführen");
        }
        repo.partnerSpeichern(p);
        repo.protokollieren(pr);
        return p;
    }

    private void partnerUebernehmen(ObjectNode p, JsonNode e) {
        for (String f : PARTNERFELDER) {
            if (!e.has(f)) continue;
            JsonNode w = e.get(f);
            if (w == null || w.isNull() || w.asString("").isBlank()) p.remove(f);
            else p.put(f, w.asString("").strip());
        }
        if (e.path("anschrift").isObject()) {
            ObjectNode a = p.path("anschrift").isObject() ? (ObjectNode) p.path("anschrift") : p.putObject("anschrift");
            for (String f : ANSCHRIFT) if (e.path("anschrift").has(f)) a.put(f, e.path("anschrift").path(f).asString("").strip());
        }
        if (e.path("ansprechpartner").isArray()) {
            ArrayNode l = p.putArray("ansprechpartner");
            for (JsonNode a : e.path("ansprechpartner")) {
                ObjectNode n = l.addObject();
                for (String f : List.of("name", "funktion", "email", "telefon")) n.put(f, a.path(f).asString("").strip());
            }
        }
        if (e.has("bank")) {
            JsonNode bank = e.path("bank");
            if (!bank.isObject()) p.remove("bank");
            else {
                ObjectNode alt = p.path("bank").isObject() ? (ObjectNode) p.path("bank") : json.createObjectNode();
                ObjectNode n = json.createObjectNode();
                n.put("kontoinhaber", bank.path("kontoinhaber").asString("").strip());
                // Die IBAN kommt nie zurück zur Oberfläche: leer gelassen = bisherige behalten
                String iban = bank.path("iban").asString("").replace(" ", "").toUpperCase(Locale.ROOT);
                n.put("iban", iban.isEmpty() ? t(alt, "iban") : iban);
                // Freigabestand bleibt bei unveränderter Bankverbindung erhalten (siehe bankAenderungMerken)
                for (String f : BANK_FREIGABE) if (alt.has(f)) n.set(f, alt.get(f));
                if (t(n, "kontoinhaber").isEmpty() && t(n, "iban").isEmpty()) p.remove("bank");
                else p.set("bank", n);
            }
        }
        if (e.path("rechnung").isObject()) {
            ObjectNode r = p.putObject("rechnung");
            for (String f : List.of("empfaenger", "ustId", "email")) r.put(f, e.path("rechnung").path(f).asString("").strip());
        }
    }

    /**
     * Neue oder geänderte Bankverbindung: wartet auf die Freigabe durch die Abrechnung (Vier-Augen-Prinzip vor Zahlungen).
     * Bankverbindungen aus den Startdaten gelten als freigegeben.
     *
     * @return {@code true}, wenn die Bankverbindung neu ist oder sich geändert hat
     */
    private boolean bankAenderungMerken(JsonNode vorher, ObjectNode p, Benutzer b) {
        if (!p.path("bank").isObject()) return false;
        JsonNode alt = vorher == null ? json.createObjectNode() : vorher.path("bank");
        ObjectNode bank = (ObjectNode) p.path("bank");
        if (t(alt, "iban").equals(t(bank, "iban")) && t(alt, "kontoinhaber").equals(t(bank, "kontoinhaber"))) return false;
        for (String f : BANK_FREIGABE) bank.remove(f);
        bank.put("freigabeOffen", true).put("geaendertVonId", b.id).put("geaendertVon", b.vollerName()).put("geaendertAm", zeit.jetztIso());
        return true;
    }

    private void betreuerPruefen(JsonNode p, List<FeldFehler> f) {
        String bid = t(p, "betreuerId");
        if (bid.isEmpty()) return;
        Optional<Benutzer> x = benutzer.nachId(bid).filter(y -> Benutzer.PARTNERBETREUER.equals(y.rolle) && !y.gesperrt);
        if (x.isEmpty()) f.add(new FeldFehler("betreuerId", "Betreuen kann nur eine Person aus der Partnerbetreuung."));
    }

    private static ObjectNode maskiert(ObjectNode p) {
        ObjectNode o = p.deepCopy();
        if (p.path("bank").isObject()) ((ObjectNode) o.path("bank")).put("iban", Partnerregeln.ibanMaskiert(t(p.path("bank"), "iban")));
        return o;
    }

    private int aktiveVermittler(String partnerId) {
        return (int) repo.vermittlerVon(partnerId).stream().filter(v -> !"INAKTIV".equals(t(v, "status"))).count();
    }

    public List<Benutzer> partnerbetreuung() {
        List<Benutzer> l = new ArrayList<>(benutzer.mitRolle(Benutzer.PARTNERBETREUER));
        l.removeIf(x -> x.gesperrt);
        l.sort(Comparator.comparing(x -> x.nachname));
        return l;
    }

    // ------------------------------------------------------------------ Lebenszyklus

    /** Aktion im Lebenszyklus eines Partners (Registrierung, Prüfung, Freigabe, Sperre, Beendigung). */
    public ObjectNode partnerAktion(String id, JsonNode e, Benutzer b) {
        ObjectNode p = sichtbarerPartner(id, b);
        String aktion = t(e, "aktion"), grund = t(e, "grund");
        rechtPruefen(aktion, b);
        ObjectNode typ = typ(t(p, "typ"));
        String vorher = t(p, "status");
        Partnerregeln.Uebergang u = Partnerregeln.uebergang(vorher, aktion, "PRUEFEN".equals(aktion) ? "-" : grund, t(p, "statusVorSperre"));
        if (u.fehler() != null) throw "aktion".equals(u.fehler().feld()) ? konflikt(u.fehler(), "STATUS") : validierung(List.of(u.fehler()));
        String ziel = u.ziel();
        String text = Partnerregeln.AKTIONEN.get(aktion);
        switch (aktion) {
            case "REGISTRIERUNG_ABSCHLIESSEN" -> {
                List<FeldFehler> f = Partnerregeln.partnerVollstaendig(p, typ, aktiveVermittler(id));
                if (!f.isEmpty()) throw validierung(f);
            }
            case "PRUEFEN" -> {
                ziel = pruefungErfassen(p, e, b);
                text = "OK".equals(t(p.path("pruefung"), "ergebnis")) ? "Prüfung ohne Mängel abgeschlossen" : "Prüfung mit Mängeln – zurück in die Registrierung";
                grund = t(e, "bemerkung");
            }
            case "FREIGEBEN" -> {
                Optional<FeldFehler> f = Partnerregeln.freigabePruefen(p.path("pruefung"), b.id,
                        Partnerregeln.nachweisMaengel(p.path("nachweise"), typ.path("nachweisePartner"), zeit.heute()));
                if (f.isPresent()) throw konflikt(f.get(), "FREIGABE_NICHT_MOEGLICH");
                if (typ.path("vertragPflicht").asBoolean(false) && Partnerregeln.gueltigerVertrag(p).isEmpty()) {
                    throw konflikt(new FeldFehler("vertraege", "Freigabe nicht möglich – es gibt noch keinen freigegebenen Vertrag."), "FREIGABE_NICHT_MOEGLICH");
                }
                p.putObject("freigabe").put("vonId", b.id).put("von", b.vollerName()).put("am", zeit.jetztIso());
            }
            case "SPERREN" -> p.put("statusVorSperre", vorher);
            case "ENTSPERREN" -> p.remove("statusVorSperre");
            default -> {
            }
        }
        p.put("status", ziel);
        repo.partnerSpeichern(p);
        ObjectNode pr = protokoll(id, "PARTNER", id, "PRUEFEN".equals(aktion) ? "PRUEFUNG" : "STATUS", b, text);
        pr.put("vonStatus", vorher).put("nachStatus", ziel);
        if (!grund.isEmpty()) pr.put("grund", grund);
        repo.protokollieren(pr);
        folgenPruefen(p);
        return p;
    }

    private void rechtPruefen(String aktion, Benutzer b) {
        if (!Partnerregeln.AKTIONEN.containsKey(aktion)) throw new ApiFehler(400, "Unbekannte Aktion.", "aktion");
        boolean recht = Partnerregeln.nurCompliance(aktion) ? Partnerregeln.darfFreigeben(b)
                : List.of("BEENDEN", "INAKTIV_SETZEN").contains(aktion) ? Partnerregeln.darfPflegen(b) || Partnerregeln.darfFreigeben(b) : Partnerregeln.darfPflegen(b);
        if (!recht) {
            throw new ApiFehler(403, Partnerregeln.nurCompliance(aktion) ? "Prüfen, freigeben und sperren dürfen nur Compliance und Vertriebsleitung."
                    : "Diese Aktion gehört zur Partnerbetreuung.", "aktion");
        }
    }

    /** Ergebnis der Prüfung: ohne Mängel bleibt der Status (Freigabe durch eine zweite Person), mit Mängeln zurück in die Registrierung. */
    private String pruefungErfassen(ObjectNode d, JsonNode e, Benutzer b) {
        String ergebnis = t(e, "ergebnis");
        if (!List.of("OK", "MAENGEL").contains(ergebnis)) throw new ApiFehler(400, "Bitte wählen Sie das Ergebnis der Prüfung.", "ergebnis");
        if ("MAENGEL".equals(ergebnis) && t(e, "bemerkung").isEmpty()) throw new ApiFehler(400, "Bitte beschreiben Sie die Mängel.", "bemerkung");
        d.putObject("pruefung").put("vonId", b.id).put("von", b.vollerName()).put("am", zeit.jetztIso()).put("ergebnis", ergebnis).put("bemerkung", t(e, "bemerkung"));
        return "OK".equals(ergebnis) ? "PRUEFUNG_AUSSTEHEND" : "REGISTRIERUNG_BEGONNEN";
    }

    // ------------------------------------------------------------------ Vermittler

    public ObjectNode vermittlerAnlegen(String partnerId, JsonNode e, Benutzer b) {
        if (!Partnerregeln.darfPflegen(b)) throw keinRecht();
        return vermittlerAnlegenIntern(sichtbarerPartner(partnerId, b), e, b);
    }

    /** Vermittler zuordnen ohne Rollenprüfung (siehe {@link #partnerAendernIntern}). */
    ObjectNode vermittlerAnlegenIntern(ObjectNode p, JsonNode e, Benutzer b) {
        String partnerId = t(p, "id");
        if (List.of("VERTRAGSBEENDIGUNG", "INAKTIV", "GESPERRT").contains(t(p, "status"))) {
            throw new ApiFehler(409, "Einem Partner im Status „" + Partnerregeln.STATUS.get(t(p, "status")) + "“ lassen sich keine Vermittler zuordnen.", null, "STATUS");
        }
        ObjectNode typ = typ(t(p, "typ"));
        int max = typ.path("maxVermittler").asInt(0);
        if (max > 0 && aktiveVermittler(partnerId) >= max) {
            throw new ApiFehler(409, "Für „" + typ.path("name").asString() + "“ ist " + (max == 1 ? "nur ein Vermittler" : "höchstens " + max + " Vermittler") + " vorgesehen.",
                    null, "ZU_VIELE_VERMITTLER");
        }
        ObjectNode v = json.createObjectNode();
        vermittlerUebernehmen(v, e);
        List<FeldFehler> f = Partnerregeln.vermittlerFormal(v, zeit.heute());
        if (!f.isEmpty()) throw validierung(f);
        v.put("id", repo.neueVermittlernummer());
        v.put("partnerId", partnerId);
        v.put("status", "REGISTRIERUNG_BEGONNEN");
        v.putObject("nachweise");
        v.put("erstelltAm", zeit.jetztIso());
        repo.vermittlerAnlegen(v);
        ObjectNode pr = protokoll(partnerId, "VERMITTLER", t(v, "id"), "ANGELEGT", b, "Vermittler zugeordnet: " + t(v, "vorname") + " " + t(v, "nachname") + " (" + t(v, "id") + ")");
        pr.put("nachStatus", "REGISTRIERUNG_BEGONNEN");
        repo.protokollieren(pr);
        return v;
    }

    public ObjectNode vermittlerAendern(String id, JsonNode e, Benutzer b) {
        if (!Partnerregeln.darfPflegen(b)) throw keinRecht();
        return vermittlerAendernIntern(sichtbarerVermittler(id, b), e, b);
    }

    /** Vermittler ändern ohne Rollenprüfung (siehe {@link #partnerAendernIntern}). */
    ObjectNode vermittlerAendernIntern(ObjectNode v, JsonNode e, Benutzer b) {
        String id = t(v, "id");
        String status = t(v, "status");
        if ("INAKTIV".equals(status)) throw new ApiFehler(409, "Ein inaktiver Vermittler kann nicht mehr geändert werden.", null, "INAKTIV");
        ObjectNode vorher = v.deepCopy();
        vermittlerUebernehmen(v, e);
        List<FeldFehler> f = Partnerregeln.vermittlerFormal(v, zeit.heute());
        if (List.of("REGISTRIERUNG_VOLLSTAENDIG", "PRUEFUNG_AUSSTEHEND", "FREIGEGEBEN", "AKTIV").contains(status)) f.addAll(Partnerregeln.vermittlerVollstaendig(v));
        if (!f.isEmpty()) throw validierung(f);
        ObjectNode pr = protokoll(t(v, "partnerId"), "VERMITTLER", id, "GEAENDERT", b, null);
        List<String> geaendert = aenderungen(pr, vorher, v, List.of("vorname", "nachname", "email", "telefon", "typ", "berechtigungVon", "berechtigungBis", "anschrift"));
        if (geaendert.isEmpty()) return v;
        pr.put("text", "Vermittler " + id + " geändert: " + String.join(", ", geaendert));
        if ("PRUEFUNG_AUSSTEHEND".equals(status) && v.path("pruefung").isObject()) {
            v.remove("pruefung");
            pr.put("text", pr.path("text").asString() + " – Prüfung ist neu durchzuführen");
        }
        repo.vermittlerSpeichern(v);
        repo.protokollieren(pr);
        return v;
    }

    private void vermittlerUebernehmen(ObjectNode v, JsonNode e) {
        for (String f : VERMITTLERFELDER) {
            if (!e.has(f)) continue;
            JsonNode w = e.get(f);
            if (w == null || w.isNull() || w.asString("").isBlank()) v.remove(f);
            else v.put(f, w.asString("").strip());
        }
        if (e.path("anschrift").isObject()) {
            ObjectNode a = v.path("anschrift").isObject() ? (ObjectNode) v.path("anschrift") : v.putObject("anschrift");
            for (String f : ANSCHRIFT) if (e.path("anschrift").has(f)) a.put(f, e.path("anschrift").path(f).asString("").strip());
        }
    }

    public ObjectNode vermittlerAktion(String id, JsonNode e, Benutzer b) {
        ObjectNode v = sichtbarerVermittler(id, b);
        ObjectNode p = repo.partner(t(v, "partnerId")).orElseThrow();
        ObjectNode typ = typ(t(p, "typ"));
        String aktion = t(e, "aktion"), grund = t(e, "grund");
        rechtPruefen(aktion, b);
        String vorher = t(v, "status");
        Partnerregeln.Uebergang u = Partnerregeln.uebergang(vorher, aktion, "PRUEFEN".equals(aktion) ? "-" : grund, t(v, "statusVorSperre"));
        if (u.fehler() != null) throw "aktion".equals(u.fehler().feld()) ? konflikt(u.fehler(), "STATUS") : validierung(List.of(u.fehler()));
        String ziel = u.ziel();
        String text = Partnerregeln.AKTIONEN.get(aktion) + " (Vermittler " + id + ")";
        switch (aktion) {
            case "REGISTRIERUNG_ABSCHLIESSEN" -> {
                List<FeldFehler> f = Partnerregeln.vermittlerVollstaendig(v);
                if (!f.isEmpty()) throw validierung(f);
            }
            case "PRUEFEN" -> {
                ziel = pruefungErfassen(v, e, b);
                text = ("OK".equals(t(v.path("pruefung"), "ergebnis")) ? "Prüfung ohne Mängel abgeschlossen" : "Prüfung mit Mängeln") + " (Vermittler " + id + ")";
                grund = t(e, "bemerkung");
            }
            case "FREIGEBEN" -> {
                if (!Partnerregeln.VERMITTLUNG_ERLAUBT.contains(t(p, "status"))) {
                    throw konflikt(new FeldFehler("aktion", "Vermittler werden erst freigegeben, wenn ihr Partner freigegeben ist (aktuell: „"
                            + Partnerregeln.STATUS.get(t(p, "status")) + "“)."), "FREIGABE_NICHT_MOEGLICH");
                }
                Optional<FeldFehler> f = Partnerregeln.freigabePruefen(v.path("pruefung"), b.id,
                        Partnerregeln.nachweisMaengel(v.path("nachweise"), typ.path("nachweiseVermittler"), zeit.heute()));
                if (f.isPresent()) throw konflikt(f.get(), "FREIGABE_NICHT_MOEGLICH");
                v.putObject("freigabe").put("vonId", b.id).put("von", b.vollerName()).put("am", zeit.jetztIso());
            }
            case "SPERREN" -> v.put("statusVorSperre", vorher);
            case "ENTSPERREN" -> v.remove("statusVorSperre");
            default -> {
            }
        }
        v.put("status", ziel);
        repo.vermittlerSpeichern(v);
        ObjectNode pr = protokoll(t(p, "id"), "VERMITTLER", id, "PRUEFEN".equals(aktion) ? "PRUEFUNG" : "STATUS", b, text);
        pr.put("vonStatus", vorher).put("nachStatus", ziel);
        if (!grund.isEmpty()) pr.put("grund", grund);
        repo.protokollieren(pr);
        vermittlerFolgen(v, p);
        return v;
    }

    // ------------------------------------------------------------------ Nachweise

    /** Nachweis zu Partner ({@code objekt = PARTNER}) oder Vermittler erfassen: hochgeladene Datei und ggf. Gültigkeit. */
    public ObjectNode nachweisErfassen(String objekt, String id, JsonNode e, Benutzer b) {
        if (!Partnerregeln.darfPflegen(b)) throw keinRecht();
        return nachweisErfassenIntern(objekt, "PARTNER".equals(objekt) ? sichtbarerPartner(id, b) : sichtbarerVermittler(id, b), e, b);
    }

    /** Nachweis erfassen ohne Rollenprüfung (siehe {@link #partnerAendernIntern}). */
    ObjectNode nachweisErfassenIntern(String objekt, ObjectNode d, JsonNode e, Benutzer b) {
        boolean partner = "PARTNER".equals(objekt);
        String id = t(d, "id");
        if ("INAKTIV".equals(t(d, "status"))) throw new ApiFehler(409, "Für Inaktive werden keine Nachweise mehr erfasst.", null, "INAKTIV");
        String art = t(e, "art");
        List<FeldFehler> f = new ArrayList<>();
        if (!Partnerregeln.NACHWEISE.containsKey(art)) f.add(new FeldFehler("art", "Bitte wählen Sie die Art des Nachweises."));
        Optional<Dateiablage.Datei> datei = t(e, "dateiId").isEmpty() ? Optional.empty() : dateien.finden(t(e, "dateiId"));
        if (datei.isEmpty()) f.add(new FeldFehler("datei", "Bitte laden Sie den Nachweis als PDF, JPG oder PNG hoch."));
        String bis = t(e, "gueltigBis");
        if (!bis.isEmpty()) {
            Optional<LocalDate> g = Pruefregeln.datum(bis);
            if (g.isEmpty()) f.add(new FeldFehler("gueltigBis", "Bitte geben Sie ein gültiges Datum an."));
            else if (g.get().isBefore(zeit.heute())) f.add(new FeldFehler("gueltigBis", "Dieser Nachweis ist bereits abgelaufen."));
        }
        if (!f.isEmpty()) throw validierung(f);
        ObjectNode n = (d.path("nachweise").isObject() ? (ObjectNode) d.path("nachweise") : d.putObject("nachweise")).putObject(art);
        n.put("dateiId", datei.get().id()).put("dateiname", datei.get().name()).put("erfasstAm", zeit.jetztIso()).put("erfasstVon", b.vollerName());
        if (!bis.isEmpty()) n.put("gueltigBis", bis);
        String partnerId = partner ? id : t(d, "partnerId");
        if (partner) repo.partnerSpeichern(d);
        else repo.vermittlerSpeichern(d);
        ObjectNode pr = protokoll(partnerId, objekt, id, "NACHWEIS", b, "Nachweis erfasst: " + Partnerregeln.NACHWEISE.get(art) + " (" + datei.get().name() + ")"
                + (bis.isEmpty() ? "" : ", gültig bis " + Datum.format(bis)) + (partner ? "" : " – Vermittler " + id));
        repo.protokollieren(pr);
        return d;
    }

    // ------------------------------------------------------------------ Verträge

    /** Neue Vertragsversion als Entwurf (Partnerbetreuung, Vertriebsleitung). Es gibt höchstens eine offene Version. */
    public ObjectNode vertragAnlegen(String partnerId, JsonNode e, Benutzer b) {
        if (!Partnerregeln.darfPflegen(b)) throw keinRecht();
        ObjectNode p = sichtbarerPartner(partnerId, b);
        if (List.of("VERTRAGSBEENDIGUNG", "INAKTIV").contains(t(p, "status"))) {
            throw new ApiFehler(409, "Nach der Vertragsbeendigung entsteht keine neue Vertragsversion.", null, "STATUS");
        }
        ArrayNode vertraege = p.path("vertraege").isArray() ? (ArrayNode) p.path("vertraege") : p.putArray("vertraege");
        for (JsonNode x : vertraege) {
            if (List.of("ENTWURF", "IN_FREIGABE").contains(t(x, "status"))) {
                throw new ApiFehler(409, "Es gibt bereits eine offene Vertragsversion (Version " + x.path("version").asInt() + ").", null, "OFFENE_VERSION");
            }
        }
        int version = vertraege.size() + 1;
        ObjectNode v = json.createObjectNode();
        for (String f : List.of("beginn", "ende", "verguetungsvereinbarung", "aenderung")) if (!t(e, f).isEmpty()) v.put(f, t(e, f));
        if (e.has("kuendigungsfristMonate")) v.set("kuendigungsfristMonate", e.path("kuendigungsfristMonate"));
        List<FeldFehler> f = Partnerregeln.vertragPruefen(v, version);
        ArrayNode dok = v.putArray("dokumente");
        for (JsonNode d : e.path("dokumente")) {
            Optional<Dateiablage.Datei> datei = dateien.finden(d.asString(d.path("dateiId").asString("")));
            if (datei.isEmpty()) f.add(new FeldFehler("dokumente", "Ein Vertragsdokument wurde nicht gefunden – bitte erneut hochladen."));
            else dok.addObject().put("dateiId", datei.get().id()).put("dateiname", datei.get().name());
        }
        if (!f.isEmpty()) throw validierung(f);
        v.put("id", "V" + version);
        v.put("version", version);
        v.put("status", "ENTWURF");
        v.put("erstelltVonId", b.id).put("erstelltVon", b.vollerName()).put("erstelltAm", zeit.jetztIso());
        vertraege.add(v);
        repo.partnerSpeichern(p);
        repo.protokollieren(protokoll(partnerId, "VERTRAG", t(v, "id"), "VERTRAG_ENTWURF", b, "Vertragsversion " + version + " angelegt (Beginn " + Datum.format(t(v, "beginn"))
                + (t(v, "ende").isEmpty() ? ", unbefristet" : ", Ende " + Datum.format(t(v, "ende"))) + ", Vergütung: " + t(v, "verguetungsvereinbarung") + ")"));
        return p;
    }

    /** Einreichen, Freigeben (Vier-Augen), Ablehnen oder Kündigen einer Vertragsversion. */
    public ObjectNode vertragAktion(String partnerId, String vertragId, JsonNode e, Benutzer b) {
        ObjectNode p = sichtbarerPartner(partnerId, b);
        ObjectNode v = null;
        for (JsonNode x : p.path("vertraege")) if (vertragId.equals(t(x, "id"))) v = (ObjectNode) x;
        if (v == null) throw new ApiFehler(404, "Vertragsversion nicht gefunden.", null, "NICHT_GEFUNDEN");
        String aktion = t(e, "aktion"), status = t(v, "status"), grund = t(e, "grund");
        String text;
        switch (aktion) {
            case "EINREICHEN" -> {
                if (!Partnerregeln.darfPflegen(b)) throw keinRecht();
                if (!"ENTWURF".equals(status)) throw new ApiFehler(409, "Eingereicht wird nur ein Entwurf.", "aktion", "STATUS");
                if (v.path("dokumente").isEmpty()) throw new ApiFehler(400, "Bitte laden Sie zuerst das Vertragsdokument hoch.", "dokumente");
                v.put("status", "IN_FREIGABE").put("eingereichtVonId", b.id).put("eingereichtAm", zeit.jetztIso());
                text = "Vertragsversion " + v.path("version").asInt() + " zur Freigabe eingereicht";
            }
            case "FREIGEBEN" -> {
                if (!Partnerregeln.darfFreigeben(b)) throw keinRecht();
                if (!"IN_FREIGABE".equals(status)) throw new ApiFehler(409, "Freigegeben wird nur eine eingereichte Version.", "aktion", "STATUS");
                if (b.id.equals(t(v, "erstelltVonId")) || b.id.equals(t(v, "eingereichtVonId"))) {
                    throw konflikt(new FeldFehler("aktion", "Vier-Augen-Prinzip: Wer eine Vertragsversion erstellt oder eingereicht hat, gibt sie nicht selbst frei."),
                            "FREIGABE_NICHT_MOEGLICH");
                }
                for (JsonNode x : p.path("vertraege")) if ("FREIGEGEBEN".equals(t(x, "status"))) ((ObjectNode) x).put("status", "ABGELOEST");
                v.put("status", "FREIGEGEBEN").put("freigegebenVonId", b.id).put("freigegebenVon", b.vollerName()).put("freigegebenAm", zeit.jetztIso());
                p.remove("erinnertFuer");
                text = "Vertragsversion " + v.path("version").asInt() + " freigegeben";
            }
            case "ABLEHNEN" -> {
                if (!Partnerregeln.darfFreigeben(b)) throw keinRecht();
                if (!"IN_FREIGABE".equals(status)) throw new ApiFehler(409, "Abgelehnt wird nur eine eingereichte Version.", "aktion", "STATUS");
                if (grund.isEmpty()) throw new ApiFehler(400, "Bitte begründen Sie die Ablehnung.", "grund");
                v.put("status", "ENTWURF").put("abgelehnt", grund);
                v.remove("eingereichtVonId");
                text = "Vertragsversion " + v.path("version").asInt() + " abgelehnt – zurück in den Entwurf";
            }
            case "KUENDIGEN" -> {
                if (!Partnerregeln.darfPflegen(b) && !Partnerregeln.darfFreigeben(b)) throw keinRecht();
                if (!"FREIGEGEBEN".equals(status)) throw new ApiFehler(409, "Gekündigt wird der gültige Vertrag.", "aktion", "STATUS");
                if (v.path("kuendigung").isObject()) throw new ApiFehler(409, "Der Vertrag ist bereits gekündigt.", "aktion", "STATUS");
                List<FeldFehler> f = new ArrayList<>();
                Optional<LocalDate> eingang = Pruefregeln.datum(t(e, "eingang"));
                if (eingang.isEmpty() || eingang.get().isAfter(zeit.heute())) f.add(new FeldFehler("eingang", "Bitte geben Sie an, wann die Kündigung eingegangen ist."));
                if (!List.of("PARTNER", "KASSE").contains(t(e, "durch"))) f.add(new FeldFehler("durch", "Bitte geben Sie an, wer kündigt."));
                if (grund.isEmpty()) f.add(new FeldFehler("grund", "Bitte geben Sie den Grund der Kündigung an."));
                if (!f.isEmpty()) throw validierung(f);
                LocalDate frueh = Partnerregeln.fruehesterKuendigungstermin(eingang.get(), v.path("kuendigungsfristMonate").asInt());
                LocalDate zum = t(e, "zum").isEmpty() ? frueh : Pruefregeln.datum(t(e, "zum")).orElse(null);
                if (zum == null || zum.isBefore(frueh)) {
                    throw new ApiFehler(400, "Mit " + v.path("kuendigungsfristMonate").asInt() + " Monat(en) Frist endet der Vertrag frühestens am " + Datum.format(frueh) + ".",
                            "zum", "VALIDIERUNG");
                }
                v.putObject("kuendigung").put("eingang", eingang.get().toString()).put("zum", zum.toString()).put("durch", t(e, "durch")).put("grund", grund)
                        .put("erfasstVon", b.vollerName()).put("erfasstAm", zeit.jetztIso());
                p.remove("erinnertFuer");
                text = "Vertrag gekündigt (" + ("PARTNER".equals(t(e, "durch")) ? "durch den Partner" : "durch die Kasse") + ") zum " + Datum.format(zum);
            }
            default -> throw new ApiFehler(400, "Unbekannte Aktion.", "aktion");
        }
        Partnerregeln.gueltigerVertrag(p).flatMap(Partnerregeln::wirksamesEnde).ifPresentOrElse(x -> p.put("vertragsende", x.toString()), () -> p.remove("vertragsende"));
        repo.partnerSpeichern(p);
        ObjectNode pr = protokoll(partnerId, "VERTRAG", vertragId, "VERTRAG_" + aktion, b, text);
        if (!grund.isEmpty()) pr.put("grund", grund);
        repo.protokollieren(pr);
        folgenPruefen(p);
        return p;
    }

    // ------------------------------------------------------------------ Betreuung

    public ObjectNode betreuungErfassen(String partnerId, JsonNode e, Benutzer b) {
        if (!Partnerregeln.darfPflegen(b) && !Partnerregeln.darfFreigeben(b)) throw keinRecht();
        sichtbarerPartner(partnerId, b);
        String art = t(e, "art");
        List<FeldFehler> f = new ArrayList<>();
        if (!Partnerregeln.BETREUUNGSARTEN.containsKey(art)) f.add(new FeldFehler("art", "Bitte wählen Sie die Art des Eintrags."));
        if (t(e, "betreff").isEmpty()) f.add(new FeldFehler("betreff", "Bitte geben Sie einen Betreff an."));
        if (t(e, "betreff").length() > 200) f.add(new FeldFehler("betreff", "Der Betreff ist zu lang (höchstens 200 Zeichen)."));
        if (t(e, "text").length() > 5000) f.add(new FeldFehler("text", "Der Text ist zu lang (höchstens 5000 Zeichen)."));
        String faellig = t(e, "faellig");
        boolean mitDatum = List.of("AUFGABE", "TERMIN").contains(art);
        if (mitDatum) {
            Optional<LocalDate> d = Pruefregeln.datum(faellig);
            if (d.isEmpty()) f.add(new FeldFehler("faellig", "TERMIN".equals(art) ? "Bitte geben Sie das Datum des Termins an." : "Bitte geben Sie an, wann die Aufgabe fällig ist."));
            else if (d.get().isBefore(zeit.heute())) f.add(new FeldFehler("faellig", "Das Datum liegt in der Vergangenheit."));
            else if (d.get().isAfter(zeit.heute().plusYears(2))) f.add(new FeldFehler("faellig", "Höchstens zwei Jahre im Voraus."));
        }
        if (!f.isEmpty()) throw validierung(f);
        ObjectNode n = json.createObjectNode();
        n.put("zeitpunkt", zeit.jetztIso()).put("art", art).put("betreff", t(e, "betreff")).put("text", t(e, "text")).put("von", b.vollerName()).put("vonId", b.id);
        if (!t(e, "kontaktperson").isEmpty()) n.put("kontaktperson", t(e, "kontaktperson"));
        if (mitDatum) n.put("faellig", faellig);
        long nr = repo.betreuungErfassen(partnerId, n);
        n.put("nr", nr);
        // Inhalte bleiben in der Betreuung; das Protokoll vermerkt nur, dass und was erfasst wurde
        repo.protokollieren(protokoll(partnerId, "BETREUUNG", String.valueOf(nr), "BETREUUNG", b, Partnerregeln.BETREUUNGSARTEN.get(art) + ": " + t(e, "betreff")));
        return n;
    }

    public ObjectNode betreuungErledigen(String partnerId, long nr, Benutzer b) {
        if (!Partnerregeln.darfPflegen(b) && !Partnerregeln.darfFreigeben(b)) throw keinRecht();
        sichtbarerPartner(partnerId, b);
        ObjectNode e = repo.betreuungseintrag(partnerId, nr).orElseThrow(() -> new ApiFehler(404, "Eintrag nicht gefunden.", null, "NICHT_GEFUNDEN"));
        if (e.path("erledigt").asBoolean()) throw new ApiFehler(409, "Der Eintrag ist bereits erledigt.", null, "ERLEDIGT");
        if (!List.of("AUFGABE", "TERMIN").contains(t(e, "art"))) throw new ApiFehler(409, "Nur Aufgaben und Termine werden erledigt.", null, "ART");
        e.put("erledigtAm", zeit.jetztIso()).put("erledigtVon", b.vollerName());
        repo.erledigt(nr, e);
        repo.protokollieren(protokoll(partnerId, "BETREUUNG", String.valueOf(nr), "ERLEDIGT", b, "Erledigt: " + t(e, "betreff")));
        e.put("nr", nr).put("erledigt", true);
        return e;
    }

    // ------------------------------------------------------------------ Vermittlung (Leads)

    /** Zuordnung einer Vermittlung, wie sie am Lead gespeichert wird. */
    public record Zuordnung(String partnerId, String partnerName, String vermittlerId, String vermittlerName) {
    }

    /**
     * Prüft, ob über diesen Vermittler eine Vermittlung angenommen wird. Abgelehnte Versuche kommen ins Partnerprotokoll
     * (die aufrufende Transaktion rollt bei {@link ApiFehler} nicht zurück).
     */
    public Zuordnung vermittlungPruefen(String vermittlerId, Benutzer b) {
        String nr = vermittlerId == null ? "" : vermittlerId.strip().toUpperCase(Locale.ROOT);
        if (!nr.matches("^VM-\\d{4,}$")) throw new ApiFehler(400, "Die Vermittler-ID hat die Form VM- und eine Nummer, z. B. VM-1003.", "vermittlerId");
        ObjectNode v = repo.vermittler(nr).orElseThrow(() -> new ApiFehler(400, "Die Vermittler-ID " + nr + " ist nicht bekannt.", "vermittlerId", "UNBEKANNT"));
        ObjectNode p = repo.partner(t(v, "partnerId")).orElseThrow();
        Optional<String> abgelehnt = Partnerregeln.vermittlungAbgelehnt(p, v, typ(t(p, "typ")), zeit.heute());
        if (abgelehnt.isPresent()) {
            ObjectNode pr = protokoll(t(p, "id"), "VERMITTLER", nr, "VERMITTLUNG_ABGELEHNT", b, "Vermittlung abgelehnt: " + abgelehnt.get());
            repo.protokollieren(pr);
            throw new ApiFehler(409, "Vermittlung nicht zulässig: " + abgelehnt.get(), "vermittlerId", "VERMITTLUNG_NICHT_ZULAESSIG");
        }
        return new Zuordnung(t(p, "id"), t(p, "name"), nr, t(v, "vorname") + " " + t(v, "nachname"));
    }

    /** Auswahl für das Lead-Formular: alle Vermittler mit Partner und ob sie gerade vermitteln dürfen. */
    public List<ObjectNode> vermittlerauswahl() {
        Map<String, ObjectNode> partner = new LinkedHashMap<>();
        repo.partner().forEach(p -> partner.put(t(p, "id"), p));
        Map<String, ObjectNode> typen = new LinkedHashMap<>();
        repo.typen().forEach(x -> typen.put(t(x, "schluessel"), x));
        List<ObjectNode> l = new ArrayList<>();
        for (ObjectNode v : repo.vermittler()) {
            ObjectNode p = partner.get(t(v, "partnerId"));
            if (p == null || "INAKTIV".equals(t(v, "status"))) continue;
            Optional<String> grund = Partnerregeln.vermittlungAbgelehnt(p, v, typen.getOrDefault(t(p, "typ"), json.createObjectNode()), zeit.heute());
            ObjectNode o = json.createObjectNode().put("id", t(v, "id")).put("name", t(v, "vorname") + " " + t(v, "nachname")).put("partnerName", t(p, "name"))
                    .put("partnerTyp", typen.getOrDefault(t(p, "typ"), json.createObjectNode()).path("name").asString("")).put("zulaessig", grund.isEmpty());
            grund.ifPresent(g -> o.put("grund", g));
            l.add(o);
        }
        return l;
    }

    // ------------------------------------------------------------------ Dashboard

    public Map<String, Object> dashboard(Benutzer b) {
        LocalDate heute = zeit.heute();
        List<ObjectNode> partner = sichtbarePartner(b);
        java.util.Set<String> ids = new java.util.HashSet<>();
        partner.forEach(p -> ids.add(t(p, "id")));
        List<ObjectNode> vermittler = repo.vermittler().stream().filter(v -> ids.contains(t(v, "partnerId"))).toList();
        Map<String, Object> m = new LinkedHashMap<>();
        Map<String, Long> jeStatus = new LinkedHashMap<>();
        for (String s : Partnerregeln.STATUS.keySet()) jeStatus.put(s, partner.stream().filter(p -> s.equals(t(p, "status"))).count());
        m.put("jeStatus", jeStatus);
        Map<String, Long> jeTyp = new LinkedHashMap<>();
        for (ObjectNode typ : repo.typen()) jeTyp.put(typ.path("name").asString(), partner.stream().filter(p -> t(typ, "schluessel").equals(t(p, "typ"))).count());
        m.put("jeTyp", jeTyp);
        m.put("partnerAktiv", jeStatus.get("AKTIV") + jeStatus.get("FREIGEGEBEN"));
        m.put("vermittlerAktiv", vermittler.stream().filter(v -> Partnerregeln.VERMITTLUNG_ERLAUBT.contains(t(v, "status"))).count());
        String seit = heute.minusDays(30).toString();
        m.put("neueRegistrierungen", partner.stream().filter(p -> t(p, "erstelltAm").compareTo(seit) >= 0).count()
                + vermittler.stream().filter(v -> t(v, "erstelltAm").compareTo(seit) >= 0).count());
        List<Map<String, Object>> offen = new ArrayList<>();
        for (ObjectNode p : partner) {
            if ("PRUEFUNG_AUSSTEHEND".equals(t(p, "status"))) offen.add(freigabeEintrag("PARTNER", t(p, "id"), t(p, "name"), t(p, "id"), p.path("pruefung")));
            for (JsonNode v : p.path("vertraege")) {
                if ("IN_FREIGABE".equals(t(v, "status"))) {
                    Map<String, Object> e = freigabeEintrag("VERTRAG", t(v, "id"), t(p, "name") + " – Vertragsversion " + v.path("version").asInt(), t(p, "id"), json.nullNode());
                    e.put("erstelltVon", t(v, "erstelltVon"));
                    offen.add(e);
                }
            }
        }
        Map<String, String> namen = new LinkedHashMap<>();
        partner.forEach(p -> namen.put(t(p, "id"), t(p, "name")));
        for (ObjectNode v : vermittler) {
            if ("PRUEFUNG_AUSSTEHEND".equals(t(v, "status"))) {
                offen.add(freigabeEintrag("VERMITTLER", t(v, "id"), t(v, "vorname") + " " + t(v, "nachname") + " (" + namen.get(t(v, "partnerId")) + ")", t(v, "partnerId"),
                        v.path("pruefung")));
            }
        }
        m.put("ausstehendeFreigaben", offen);
        List<ObjectNode> vermittlungen = leads.mitPartner().stream().filter(l -> ids.contains(t(l, "partnerId"))).toList();
        m.put("vermittlungen", vermittlungen.size());
        m.put("vermittlungen30Tage", vermittlungen.stream().filter(l -> t(l, "erstelltAm").compareTo(seit) >= 0).count());
        m.put("bestaetigteMitgliedschaften", vermittlungen.stream().filter(l -> "GEWONNEN".equals(t(l, "status"))).count());
        m.put("abgelehnteVermittlungen30Tage", repo.abgelehnteVermittlungenSeit(heute.minusDays(30)));
        List<Map<String, Object>> gesperrt = new ArrayList<>();
        for (ObjectNode p : partner) {
            if (!"GESPERRT".equals(t(p, "status"))) continue;
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("id", t(p, "id"));
            e.put("name", t(p, "name"));
            gesperrt.add(e);
        }
        m.put("gesperrt", gesperrt);
        List<Map<String, Object>> ablaeufe = new ArrayList<>();
        for (ObjectNode p : partner) {
            if (!List.of("FREIGEGEBEN", "AKTIV", "GESPERRT").contains(t(p, "status"))) continue;
            Partnerregeln.gueltigerVertrag(p).flatMap(Partnerregeln::wirksamesEnde).filter(e -> !e.isBefore(heute) && !e.isAfter(heute.plusDays(90))).ifPresent(e -> {
                Map<String, Object> x = new LinkedHashMap<>();
                x.put("id", t(p, "id"));
                x.put("name", t(p, "name"));
                x.put("ende", e.toString());
                x.put("tage", Datum.tageZwischen(heute, e));
                x.put("gekuendigt", Partnerregeln.gueltigerVertrag(p).get().path("kuendigung").isObject());
                ablaeufe.add(x);
            });
        }
        ablaeufe.sort(Comparator.comparing(x -> (String) x.get("ende")));
        m.put("vertragsablaeufe", ablaeufe);
        long maengel = 0;
        for (ObjectNode p : partner) {
            if (!Partnerregeln.VERMITTLUNG_ERLAUBT.contains(t(p, "status"))) continue;
            ObjectNode typ = repo.typ(t(p, "typ")).orElse(json.createObjectNode());
            if (!Partnerregeln.nachweisMaengel(p.path("nachweise"), typ.path("nachweisePartner"), heute).isEmpty()) maengel++;
            for (ObjectNode v : vermittler) {
                if (t(p, "id").equals(t(v, "partnerId")) && Partnerregeln.VERMITTLUNG_ERLAUBT.contains(t(v, "status"))
                        && !Partnerregeln.nachweisMaengel(v.path("nachweise"), typ.path("nachweiseVermittler"), heute).isEmpty()) maengel++;
            }
        }
        m.put("nachweisMaengel", maengel);
        List<Map<String, Object>> aufgaben = new ArrayList<>();
        for (ObjectNode a : repo.offeneBis(heute.plusDays(7))) {
            String pid = t(a, "partnerId");
            if (pid.isEmpty()) continue;
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("partnerId", pid);
            x.put("partnerName", namen.get(pid));
            x.put("betreff", t(a, "betreff"));
            x.put("faellig", t(a, "faellig"));
            x.put("art", t(a, "art"));
            if (namen.containsKey(pid)) aufgaben.add(x);
        }
        m.put("faelligeAufgaben", aufgaben);
        m.put("heute", heute.toString());
        return m;
    }

    private Map<String, Object> freigabeEintrag(String art, String id, String name, String partnerId, JsonNode pruefung) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("art", art);
        e.put("id", id);
        e.put("name", name);
        e.put("partnerId", partnerId);
        e.put("geprueft", "OK".equals(t(pruefung, "ergebnis")));
        if (pruefung.isObject()) e.put("geprueftVon", t(pruefung, "von"));
        return e;
    }

    // ------------------------------------------------------------------ Protokoll

    public List<ObjectNode> protokoll(String partnerId, String objekt, String aktion, String von, String bis) {
        return repo.protokoll(leer(partnerId), leer(objekt), leer(aktion), Pruefregeln.datum(von == null ? "" : von).orElse(null),
                Pruefregeln.datum(bis == null ? "" : bis).orElse(null), 1000);
    }

    private static String leer(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    /** Rechnet die Hash-Kette nach. Eine Lücke oder ein veränderter Eintrag zeigt sich ab dieser Stelle. */
    public Map<String, Object> kettePruefen() {
        String vorher = Partnerregeln.KETTENANFANG;
        long anzahl = 0;
        Map<String, Object> m = new LinkedHashMap<>();
        for (PartnerRepository.Protokollzeile z : repo.kette()) {
            anzahl++;
            if (!z.vorherigerHash().equals(vorher) || !z.hash().equals(Partnerregeln.protokollHash(vorher, z.daten()))) {
                m.put("intakt", false);
                m.put("fehlerAb", z.nr());
                m.put("eintraege", anzahl);
                return m;
            }
            vorher = z.hash();
        }
        m.put("intakt", true);
        m.put("eintraege", anzahl);
        m.put("letzterHash", vorher);
        m.put("geprueftAm", zeit.jetztIso());
        return m;
    }

    /**
     * Eintrag ins revisionssichere Protokoll von VitaSale (Hash-Kette) für andere Module, z. B. Zugriffe auf die Versichertenübersicht.
     *
     * @param zusatz weitere Angaben (etwa geänderte Felder), ohne Gesundheitsdaten
     */
    public void revisionEintragen(String objekt, String objektId, String aktion, Benutzer b, String text, ObjectNode zusatz) {
        ObjectNode e = protokoll(null, objekt, objektId, aktion, b, text);
        if (zusatz != null) zusatz.properties().forEach(x -> { if (!e.has(x.getKey())) e.set(x.getKey(), x.getValue()); });
        repo.protokollieren(e);
    }

    ObjectNode protokoll(String partnerId, String objekt, String objektId, String aktion, Benutzer b, String text) {
        ObjectNode e = json.createObjectNode();
        e.put("zeitpunkt", zeit.jetztIso());
        if (partnerId != null) e.put("partnerId", partnerId);
        e.put("objekt", objekt);
        if (objektId != null) e.put("objektId", objektId);
        e.put("aktion", aktion);
        if (b != null) {
            e.put("werId", b.id).put("wer", b.vollerName()).put("rolle", b.rolle);
        } else {
            e.put("wer", "System");
        }
        if (text != null) e.put("text", text);
        return e;
    }

    /** Geänderte Felder mit altem und neuem Wert ins Protokoll; liefert die Feldnamen. */
    private List<String> aenderungen(ObjectNode protokoll, JsonNode vorher, JsonNode nachher, List<String> felder) {
        List<String> geaendert = new ArrayList<>();
        ArrayNode a = json.createArrayNode();
        for (String f : felder) {
            JsonNode alt = vorher.path(f), neu = nachher.path(f);
            if (Objects.equals(alt.isMissingNode() ? null : alt, neu.isMissingNode() ? null : neu)) continue;
            geaendert.add(f);
            ObjectNode x = a.addObject().put("feld", f);
            x.set("vorher", alt.isMissingNode() ? json.nullNode() : alt);
            x.set("nachher", neu.isMissingNode() ? json.nullNode() : neu);
        }
        if (!a.isEmpty()) protokoll.set("aenderungen", a);
        return geaendert;
    }

    // ------------------------------------------------------------------ Nachholen (ohne Timer)

    /**
     * Statusfolgen aus Zeitablauf: Freigegebene werden aktiv, sobald der Vertrag begonnen hat; abgelaufene oder gekündigte Verträge
     * führen zur Vertragsbeendigung; 30 Tage vor Vertragsende entsteht eine Erinnerung für die Betreuung; Vermittler folgen dem
     * Berechtigungszeitraum und ihrem Partner. Läuft mit dem Vertriebstrichter (bei Anfragen und im Zeitraffer).
     */
    int durchlauf() {
        int n = 0;
        for (ObjectNode p : repo.partner()) if (folgenPruefen(p)) n++;
        Map<String, ObjectNode> partner = new LinkedHashMap<>();
        repo.partner().forEach(p -> partner.put(t(p, "id"), p));
        for (ObjectNode v : repo.vermittler()) {
            ObjectNode p = partner.get(t(v, "partnerId"));
            if (p != null && vermittlerFolgen(v, p)) n++;
        }
        return n;
    }

    /** Folgen für einen Partner; {@code true}, wenn sich etwas geändert hat. */
    private boolean folgenPruefen(ObjectNode p) {
        String status = t(p, "status");
        if ("INAKTIV".equals(status)) return false;
        LocalDate heute = zeit.heute();
        ObjectNode typ = repo.typ(t(p, "typ")).orElse(json.createObjectNode());
        boolean vertragPflicht = typ.path("vertragPflicht").asBoolean(false);
        Optional<JsonNode> vertrag = Partnerregeln.gueltigerVertrag(p);
        Optional<LocalDate> ende = vertrag.flatMap(Partnerregeln::wirksamesEnde);
        boolean geaendert = false;
        if ("FREIGEGEBEN".equals(status)) {
            boolean begonnen = !vertragPflicht || vertrag.flatMap(v -> Pruefregeln.datum(t(v, "beginn"))).map(b -> !heute.isBefore(b)).orElse(false);
            if (begonnen && (ende.isEmpty() || !heute.isAfter(ende.get()))) {
                systemStatus(p, "AKTIV", vertragPflicht ? "Vertrag hat begonnen" : "Freigegeben – kein Vertrag erforderlich");
                geaendert = true;
            }
        }
        status = t(p, "status");
        if (ende.isPresent() && heute.isAfter(ende.get()) && List.of("FREIGEGEBEN", "AKTIV", "GESPERRT").contains(status)) {
            boolean gekuendigt = vertrag.get().path("kuendigung").isObject();
            String grund = (gekuendigt ? "Vertrag gekündigt zum " : "Vertrag abgelaufen am ") + Datum.format(ende.get()) + " – keine neuen Vermittlungen";
            if ("GESPERRT".equals(status)) {
                p.put("statusVorSperre", "VERTRAGSBEENDIGUNG");
                repo.partnerSpeichern(p);
                ObjectNode pr = protokoll(t(p, "id"), "PARTNER", t(p, "id"), "SYSTEM", null, grund + " (bleibt gesperrt)");
                repo.protokollieren(pr);
            } else {
                systemStatus(p, "VERTRAGSBEENDIGUNG", grund);
            }
            return true;
        }
        if (ende.isPresent() && List.of("FREIGEGEBEN", "AKTIV").contains(status) && !heute.isAfter(ende.get())
                && Datum.tageZwischen(heute, ende.get()) <= Partnerregeln.ERINNERUNG_TAGE && !ende.get().toString().equals(t(p, "erinnertFuer"))) {
            p.put("erinnertFuer", ende.get().toString());
            repo.partnerSpeichern(p);
            ObjectNode a = json.createObjectNode();
            LocalDate faellig = ende.get().minusDays(14).isBefore(heute) ? heute : ende.get().minusDays(14);
            boolean gekuendigt = vertrag.get().path("kuendigung").isObject();
            a.put("zeitpunkt", zeit.jetztIso()).put("art", "AUFGABE").put("von", "System").put("faellig", faellig.toString())
                    .put("betreff", "Vertrag endet am " + Datum.format(ende.get()) + (gekuendigt ? " (gekündigt) – Abwicklung vorbereiten" : " – Verlängerung oder Beendigung klären"))
                    .put("text", "Ab dem Vertragsende nimmt VitaSale keine Vermittlungen dieses Partners mehr an.");
            long nr = repo.betreuungErfassen(t(p, "id"), a);
            repo.protokollieren(protokoll(t(p, "id"), "BETREUUNG", String.valueOf(nr), "ERINNERUNG", null, "Erinnerung: " + a.path("betreff").asString()));
            geaendert = true;
        }
        return geaendert;
    }

    private void systemStatus(ObjectNode p, String ziel, String grund) {
        String vorher = t(p, "status");
        p.put("status", ziel);
        repo.partnerSpeichern(p);
        ObjectNode pr = protokoll(t(p, "id"), "PARTNER", t(p, "id"), "STATUS", null, "Status automatisch: " + Partnerregeln.STATUS.get(ziel));
        pr.put("vonStatus", vorher).put("nachStatus", ziel).put("grund", grund);
        repo.protokollieren(pr);
    }

    private boolean vermittlerFolgen(ObjectNode v, JsonNode p) {
        String status = t(v, "status");
        if ("INAKTIV".equals(status)) return false;
        LocalDate heute = zeit.heute();
        String ziel = null, grund = null;
        Optional<LocalDate> bis = Pruefregeln.datum(t(v, "berechtigungBis")), von = Pruefregeln.datum(t(v, "berechtigungVon"));
        if ("INAKTIV".equals(t(p, "status"))) {
            ziel = "INAKTIV";
            grund = "Partner ist inaktiv";
        } else if (List.of("FREIGEGEBEN", "AKTIV").contains(status) && bis.isPresent() && heute.isAfter(bis.get())) {
            ziel = "INAKTIV";
            grund = "Berechtigungszeitraum endete am " + Datum.format(bis.get());
        } else if ("FREIGEGEBEN".equals(status) && "AKTIV".equals(t(p, "status")) && von.map(d -> !heute.isBefore(d)).orElse(true)) {
            ziel = "AKTIV";
            grund = "Partner aktiv, Berechtigungszeitraum hat begonnen";
        }
        if (ziel == null) return false;
        v.put("status", ziel);
        repo.vermittlerSpeichern(v);
        ObjectNode pr = protokoll(t(p, "id"), "VERMITTLER", t(v, "id"), "STATUS", null, "Status automatisch: " + Partnerregeln.STATUS.get(ziel) + " (Vermittler " + t(v, "id") + ")");
        pr.put("vonStatus", status).put("nachStatus", ziel).put("grund", grund);
        repo.protokollieren(pr);
        return true;
    }
}
