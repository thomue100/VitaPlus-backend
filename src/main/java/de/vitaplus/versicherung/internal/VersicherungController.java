package de.vitaplus.versicherung.internal;

import static de.vitaplus.gemeinsam.JsWerte.r2;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.versicherung.FreiwilligeVersicherung;
import de.vitaplus.versicherung.Bestaende;
import de.vitaplus.regelwerk.Berechnungen;
import de.vitaplus.regelwerk.Fachwerte;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.familie.FamilieRepository;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.vorgaenge.VorgangRepository;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.NurRolle;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Meine Versicherung, Beiträge, Zuzahlungen, Leistungsdaten, Krankengeld, Pflege und digitale Angebote – wie {@code handler-versicherung.ts}. */
@RestController
@RequestMapping("/api")
public class VersicherungController {

    static final Map<String, String[]> TARIFE = Map.of(
            "BASIS", new String[]{"VitaPlus Basis", "Gesetzliche Leistungen und digitale Services"},
            "KOMFORT", new String[]{"VitaPlus Komfort", "Zusätzlich Osteopathie, Zahnreinigung und Naturheilverfahren"},
            "PREMIUM", new String[]{"VitaPlus Premium", "Maximale Zusatzleistungen inkl. Sehhilfen und erweiterter Vorsorge"});

    private static final Map<String, String> VERSICHERUNGSARTEN = Map.of("PFLICHT", "Pflichtversicherung", "FREIWILLIG", "Freiwillige Versicherung",
            "KVDR", "Krankenversicherung der Rentner", "STUDENT", "Versicherung der Studierenden");

    private static final List<String> PFLEGE_TYPEN = List.of("PFLEGEGRAD", "VERHINDERUNGSPFLEGE", "KURZZEITPFLEGE", "PFLEGEHILFSMITTEL", "WOHNUMFELD",
            "ENTLASTUNGSBETRAG", "PFLEGEPERSON");

    private final BenutzerRepository benutzer;
    private final FamilieRepository familie;
    private final VorgangRepository vorgaenge;
    private final de.vitaplus.krankengeld.Krankengeldfaelle krankengeld;
    private final FreiwilligeVersicherung freiwillig;
    private final Bestaende bestaende;
    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;

    private final de.vitaplus.kommunikation.NachrichtRepository nachrichten;

    public VersicherungController(BenutzerRepository benutzer, FamilieRepository familie, VorgangRepository vorgaenge, Bestaende bestaende, JdbcClient jdbc,
                                  JsonMapper json, Zeit zeit, de.vitaplus.krankengeld.Krankengeldfaelle krankengeld,
                                  FreiwilligeVersicherung freiwillig, de.vitaplus.kommunikation.NachrichtRepository nachrichten) {
        this.nachrichten = nachrichten;
        this.krankengeld = krankengeld;
        this.freiwillig = freiwillig;
        this.benutzer = benutzer;
        this.familie = familie;
        this.vorgaenge = vorgaenge;
        this.bestaende = bestaende;
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
    }

    private List<JsonNode> dokumente(String tabelle, String benutzerId) {
        return jdbc.sql("select daten from " + tabelle + " where benutzer_id = ? order by nr").param(benutzerId).query((rs, n) -> json.readTree(rs.getString(1))).list();
    }

    private static String tarif(Benutzer b) {
        String t = b.profilText("tarif");
        return TARIFE.containsKey(t) ? t : "BASIS";
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/versicherung")
    public ObjectNode versicherung(Anfragekontext k) {
        Benutzer b = k.angemeldet();
        String mitgliedBis = b.profilText("mitgliedBis");
        List<ObjectNode> zeiten = new ArrayList<>();
        ObjectNode haupt = json.createObjectNode();
        haupt.put("von", b.profilText("mitgliedSeit"));
        if (mitgliedBis != null) haupt.put("bis", mitgliedBis);
        else haupt.putNull("bis");
        String art = b.profilText("versicherungsart");
        haupt.put("art", VERSICHERUNGSARTEN.get(art == null ? "PFLICHT" : art));
        haupt.put("kasse", "VitaPlus");
        zeiten.add(haupt);
        // Vorversicherungszeiten der Testpersonen wie in der Simulation
        if ("u1".equals(b.id)) zeiten.add(json.createObjectNode().put("von", "2004-09-01").put("bis", "2008-12-31").put("art", "Familienversicherung / Studierende").put("kasse", "VitaPlus"));
        if ("u3".equals(b.id)) zeiten.add(json.createObjectNode().put("von", "1955-11-30").put("bis", "1978-03-31").put("art", "Familienversicherung").put("kasse", "AOK Bayern"));
        zeiten.sort(Comparator.comparing((ObjectNode z) -> z.path("von").asString("")).reversed());
        Optional<ObjectNode> kuendigung = vorgaenge.vonBenutzerUndTyp(b.id, "KUENDIGUNG").stream()
                .filter(v -> !List.of("ABGELEHNT", "STORNIERT").contains(v.path("status").asString()) && !de.vitaplus.gemeinsam.JsWerte.wahr(v.path("daten").path("meldungId"))).findFirst();
        ObjectNode o = json.createObjectNode();
        o.put("status", mitgliedBis != null && Datum.parse(mitgliedBis).isBefore(zeit.heute()) ? "BEENDET" : kuendigung.isPresent() || (mitgliedBis != null && !mitgliedBis.isEmpty()) ? "GEKUENDIGT" : "AKTIV");
        if (art != null) o.put("versicherungsart", art);
        o.set("beschaeftigung", b.profil.path("beschaeftigung"));
        if (b.profil.hasNonNull("arbeitgeber")) o.set("arbeitgeber", b.profil.path("arbeitgeber"));
        o.put("tarif", tarif(b));
        o.put("tarifName", TARIFE.get(tarif(b))[0]);
        o.put("tarifBeschreibung", TARIFE.get(tarif(b))[1]);
        o.put("mitgliedSeit", b.profilText("mitgliedSeit"));
        String bis = mitgliedBis != null ? mitgliedBis : kuendigung.map(v -> v.path("daten").path("endeZum").asString(null)).orElse(null);
        if (bis != null) o.put("mitgliedBis", bis);
        else o.putNull("mitgliedBis");
        if (kuendigung.isPresent()) o.put("kuendigungVorgang", kuendigung.get().path("vorgangsnummer").asString());
        else o.putNull("kuendigungVorgang");
        o.set("zeiten", json.valueToTree(zeiten));
        o.put("pflegeversichert", true);
        o.put("krankengeldanspruch", List.of("ANGESTELLT", "SELBSTSTAENDIG").contains(String.valueOf(b.profilText("beschaeftigung"))));
        String beraterId = b.profilText("kundenberaterId");
        Optional<Benutzer> berater = beraterId == null ? Optional.empty() : benutzer.nachId(beraterId);
        if (berater.isPresent()) {
            Benutzer kb = berater.get();
            String nummer = kb.id.substring(1);
            int n = nummer.matches("\\d+") ? Integer.parseInt(nummer) : 0;
            o.putObject("kundenberater").put("name", kb.vollerName()).put("team", kb.profilText("team")).put("telefon", "030 99887-" + (100 + n));
        } else {
            o.putNull("kundenberater");
        }
        return o;
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/beitraege")
    @org.springframework.transaction.annotation.Transactional
    public Map<String, Object> beitraege(Anfragekontext k) {
        Benutzer b = k.angemeldet();
        // Freiwillig Versicherte: Sollstellung, Lastschrift, Mahnstufen, Einkommensanfrage nachholen
        freiwillig.nachholen(b);
        String beschaeftigung = String.valueOf(b.profilText("beschaeftigung"));
        Berechnungen.Beitrag aktuell = Berechnungen.beitrag(beschaeftigung, b.profil.path("bruttoMonat").asDouble(0), b.profil.path("kinderAnzahl").asInt(0),
                Datum.alterAm(b.geburtsdatum.toString(), zeit.heute()), true, zeit.heute());
        List<Map<String, Object>> entwicklung = new ArrayList<>();
        for (int j = 2022; j <= 2026; j++) {
            double faktor = (Fachwerte.ALLGEMEINER_SATZ + de.vitaplus.regelwerk.Kassenwahlfristen.zusatzbeitrag(j)) / (Fachwerte.ALLGEMEINER_SATZ + Fachwerte.ZUSATZBEITRAG);
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("jahr", j);
            e.put("zusatzbeitrag", de.vitaplus.regelwerk.Kassenwahlfristen.zusatzbeitrag(j));
            e.put("monatsbeitrag", Math.floor(aktuell.summeVersicherter() * faktor * (0.92 + (j - 2022) * 0.02) * 100 + 0.5) / 100);
            entwicklung.add(e);
        }
        boolean selbstzahler = List.of("SELBSTSTAENDIG", "STUDENT").contains(beschaeftigung) || "FREIWILLIG".equals(b.profilText("versicherungsart"));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("aktuell", aktuell);
        m.put("zusatzbeitrag", Fachwerte.ZUSATZBEITRAG);
        m.put("allgemeinerSatz", Fachwerte.ALLGEMEINER_SATZ);
        m.put("selbstzahler", selbstzahler);
        m.put("zahlungsweg", "ANGESTELLT".equals(beschaeftigung) ? "ARBEITGEBER" : "RENTNER".equals(beschaeftigung) ? "RENTENVERSICHERUNG"
                : b.profil.path("bank").path("sepaMandat").asBoolean(false) ? "LASTSCHRIFT" : "UEBERWEISUNG");
        m.put("entwicklung", entwicklung);
        m.put("konto", selbstzahler ? bestaende.buchungen(b.id).stream().sorted(Comparator.comparing((JsonNode x) -> x.path("datum").asString()).reversed()).toList()
                : List.of());
        m.put("kontostand", selbstzahler ? bestaende.kontostand(b.id, zeit.heute()) : null);
        m.put("arbeitgebermeldungen", dokumente("arbeitgebermeldung", b.id).stream()
                .sorted(Comparator.comparing((JsonNode x) -> x.path("zeitraumVon").asString()).reversed()).toList());
        m.put("freiwillig", FreiwilligeVersicherung.betroffen(b) ? freiwillig.uebersicht(b) : null);
        m.put("ratenplan", vorgaenge.vonBenutzerUndTyp(b.id, "RATENZAHLUNG").stream().filter(v -> "GENEHMIGT".equals(v.path("status").asString()))
                .map(v -> v.path("daten").path("raten")).filter(r -> !r.isMissingNode()).findFirst().orElse(null));
        return m;
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/zuzahlungen")
    public Map<String, Object> zuzahlungen(@RequestParam(required = false) String jahr, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        String j = jahr == null || jahr.isEmpty() ? String.valueOf(zeit.heute().getYear()) : jahr;
        List<JsonNode> liste = bestaende.zuzahlungen(b.id).stream().filter(z -> z.path("datum").asString().startsWith(j))
                .sorted(Comparator.comparing((JsonNode z) -> z.path("datum").asString()).reversed()).toList();
        List<ObjectNode> fam = familie.aktive(b.id);
        long angehoerige = fam.stream().filter(f -> List.of("EHEPARTNER", "LEBENSPARTNER").contains(f.path("beziehung").asString())).count();
        long kinder = fam.size() - angehoerige;
        boolean chroniker = vorgaenge.vonBenutzerUndTyp(b.id, "DMP").stream().anyMatch(v -> "GENEHMIGT".equals(v.path("status").asString())) || "u3".equals(b.id);
        Berechnungen.Belastungsgrenze g = Berechnungen.belastungsgrenze(b.profil.path("bruttoMonat").asDouble(0) * 12, angehoerige, kinder, chroniker);
        Optional<ObjectNode> befreiung = vorgaenge.vonBenutzerUndTyp(b.id, "ZUZAHLUNGSBEFREIUNG").stream()
                .filter(v -> j.equals(v.path("daten").path("jahr").asString(null)) && "GENEHMIGT".equals(v.path("status").asString())).findFirst();
        double summe = bestaende.zuzahlungenSumme(b.id, j);
        Map<String, Double> nachArt = new LinkedHashMap<>();
        for (JsonNode z : liste) nachArt.merge(z.path("art").asString(), z.path("betrag").asDouble(), (x, y) -> r2(x + y));
        Map<String, Object> schaetzung = new LinkedHashMap<>();
        schaetzung.put("grundlage", g.grundlage());
        schaetzung.put("prozent", g.prozent());
        schaetzung.put("grenze", g.grenze());
        schaetzung.put("freibetraege", g.freibetraege());
        schaetzung.put("chroniker", chroniker);
        schaetzung.put("angehoerige", angehoerige);
        schaetzung.put("kinder", kinder);
        schaetzung.put("erreicht", summe >= g.grenze());
        schaetzung.put("prozentErreicht", Math.min(100, Math.round(summe / Math.max(g.grenze(), 1) * 100)));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("jahr", j);
        m.put("liste", liste);
        m.put("summe", summe);
        m.put("nachArt", nachArt);
        m.put("schaetzung", schaetzung);
        m.put("befreit", befreiung.isPresent());
        m.put("befreiungsnummer", befreiung.map(v -> v.path("vorgangsnummer").asString()).orElse(null));
        return m;
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/leistungsdaten")
    public Map<String, Object> leistungsdaten(@RequestParam(required = false) String von, @RequestParam(required = false) String bis,
                                              @RequestParam(required = false) String bereich, @RequestParam(required = false) String person, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        String v = von == null || von.isEmpty() ? "0000" : von, bi = bis == null || bis.isEmpty() ? "9999" : bis;
        List<JsonNode> alle = dokumente("leistungsdatum", b.id);
        List<JsonNode> l = alle.stream().filter(x -> x.path("datum").asString().compareTo(v) >= 0 && x.path("datum").asString().compareTo(bi) <= 0)
                .filter(x -> bereich == null || bereich.isEmpty() || bereich.equals(x.path("bereich").asString()))
                .filter(x -> person == null || person.isEmpty() || person.equals(x.path("person").asString()))
                .sorted(Comparator.comparing((JsonNode x) -> x.path("datum").asString()).reversed()).toList();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("eintraege", l);
        m.put("summe", r2(l.stream().mapToDouble(x -> x.path("betrag").asDouble()).sum()));
        LinkedHashSet<String> personen = new LinkedHashSet<>();
        alle.forEach(x -> personen.add(x.path("person").asString()));
        m.put("personen", personen);
        return m;
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/krankengeld")
    @org.springframework.transaction.annotation.Transactional
    public Map<String, Object> krankengeld(Anfragekontext k) {
        Benutzer b = k.angemeldet();
        // Fällige Zahlungen und das Ende bei Arbeitsfähigkeit nachholen
        krankengeld.nachholen(b);
        double brutto = b.profil.path("bruttoMonat").asDouble(0);
        double tagBrutto = Math.min(brutto / 30 * 70 / 100, 135.63);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("anspruch", List.of("ANGESTELLT", "SELBSTSTAENDIG").contains(String.valueOf(b.profilText("beschaeftigung"))));
        m.put("zahlungen", dokumente("krankengeldzahlung", b.id).stream()
                .sorted(Comparator.comparing((JsonNode x) -> x.path("zeitraumVon").asString()).reversed()).toList());
        List<ObjectNode> faelle = krankengeld.faelle(b.id);
        java.util.Set<String> ketten = new java.util.HashSet<>();
        faelle.forEach(f -> ketten.add(f.path("daten").path("ketteId").asString()));
        List<Object> liste = new java.util.ArrayList<>(faelle.stream().map(v -> {
            ObjectNode f = json.createObjectNode().put("id", v.path("id").asString()).put("vorgangsnummer", v.path("vorgangsnummer").asString())
                    .put("titel", v.path("titel").asString()).put("status", v.path("status").asString());
            for (String feld : List.of("beginn", "bezahltBis", "endeAm", "arbeitsunfaehigSeit")) if (v.path("daten").hasNonNull(feld)) f.set(feld, v.path("daten").path(feld));
            if (v.path("daten").has("berechnung")) f.set("berechnung", v.path("daten").path("berechnung"));
            return (Object) f;
        }).toList());
        // Ältere Fälle ohne eigenen Krankengeld-Vorgang
        liste.addAll(vorgaenge.vonBenutzerUndTyp(b.id, "ARBEITSUNFAEHIGKEIT").stream().filter(v -> JsWerte.wahr(v.path("daten").path("krankengeld")))
                .filter(v -> faelle.isEmpty())
                .map(v -> {
                    ObjectNode f = json.createObjectNode().put("id", v.path("id").asString()).put("vorgangsnummer", v.path("vorgangsnummer").asString())
                            .put("titel", v.path("titel").asString());
                    f.set("kettenTage", v.path("daten").path("kettenTage"));
                    return f;
                }).toList());
        m.put("faelle", liste);
        m.put("schaetzungTag", Math.floor(tagBrutto * 100 + 0.5) / 100);
        Map<String, Object> regeln = new LinkedHashMap<>();
        regeln.put("prozentBrutto", 70);
        regeln.put("maxProzentNetto", 90);
        regeln.put("hoechstbetragTag", 135.63);
        regeln.put("beginnNachTagen", 42);
        regeln.put("maxWochen", 78);
        m.put("regeln", regeln);
        return m;
    }

    private static Map<String, Object> pflegeWerte() {
        Map<String, Object> w = new LinkedHashMap<>();
        w.put("pflegegeld", List.of(0, 0, 347, 599, 800, 990));
        w.put("sachleistung", List.of(0, 0, 796, 1497, 1859, 2299));
        w.put("entlastungsbetragMonat", 131);
        w.put("entlastungsuebertragBis", "06-30");
        w.put("gemeinsamerJahresbetrag", 3539);
        w.put("kurzzeitpflegeMaxTage", 56);
        w.put("verhinderungspflegeMaxTage", 56);
        w.put("pflegehilfsmittelMonat", 42);
        w.put("wohnumfeldMax", 4180);
        w.put("pflegepersonMindestStunden", 10);
        return w;
    }

    private static final int[] SACHLEISTUNG = {0, 0, 796, 1497, 1859, 2299};

    @NurRolle("VERSICHERTER")
    @GetMapping("/pflege")
    public Map<String, Object> pflege(Anfragekontext k) {
        Benutzer b = k.angemeldet();
        Optional<JsonNode> akte = bestaende.pflegeakte(b.id);
        List<ObjectNode> antraege = vorgaenge.vonBenutzer(b.id).stream().filter(v -> PFLEGE_TYPEN.contains(v.path("typ").asString()))
                .sorted(Comparator.comparing((ObjectNode v) -> v.path("erstelltAm").asString())).toList();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("akte", akte.orElse(null));
        m.put("antraege", antraege);
        m.put("werte", pflegeWerte());
        if (akte.isEmpty()) return m;
        int grad = akte.get().path("pflegegrad").asInt();
        m.put("pflegegeld", (int) Fachwerte.PFLEGEGELD[grad]);
        m.put("sachleistung", SACHLEISTUNG[grad]);
        m.put("entlastung", Bestaende.entlastung(akte.get(), zeit.heute()));
        m.put("budget", Bestaende.gemeinsamesBudget(akte.get(), String.valueOf(zeit.heute().getYear())));
        m.put("bescheide", nachrichten.mitBetreff(b.id, "Pflegegrad").stream().map(x ->
                json.createObjectNode().put("id", x.path("id").asString()).put("betreff", x.path("betreff").asString()).put("datum", x.path("datum").asString()))
                .toList());
        return m;
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/pflege/begutachtung")
    @Transactional
    public ObjectNode begutachtung(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        ObjectNode offen = vorgaenge.vonBenutzerUndTyp(b.id, "PFLEGEGRAD").stream()
                .filter(v -> List.of("EINGEREICHT", "IN_BEARBEITUNG").contains(v.path("status").asString())).findFirst()
                .orElseThrow(() -> new ApiFehler(404, "Es ist keine Begutachtung geplant."));
        JsonNode d = body == null ? json.createObjectNode() : body;
        String datum = d.path("datum").asString("");
        if (!datum.matches("\\d{4}-\\d{2}-\\d{2}.*")) throw new ApiFehler(400, "Bitte wählen Sie einen Werktag frühestens in 3 Tagen.", "datum");
        LocalDate t = Datum.parse(datum);
        if (Datum.istWochenende(t) || !t.isAfter(zeit.heute().plusDays(2))) throw new ApiFehler(400, "Bitte wählen Sie einen Werktag frühestens in 3 Tagen.", "datum");
        String uhrzeit = d.path("uhrzeit").asString("");
        if (!List.of("09:00", "11:00", "14:00").contains(uhrzeit)) throw new ApiFehler(400, "Bitte wählen Sie ein angebotenes Zeitfenster.", "uhrzeit");
        ObjectNode daten = (ObjectNode) offen.path("daten");
        JsonNode bisher = daten.path("begutachtung");
        ObjectNode termin = json.createObjectNode().put("datum", datum).put("uhrzeit", uhrzeit);
        if (JsWerte.wahr(bisher)) termin.set("art", bisher);
        else termin.put("art", "HAUSBESUCH");
        termin.put("gutachter", "Medizinischer Dienst Bayern");
        daten.set("begutachtung", termin);
        bestaende.pflegeakte(b.id).ifPresent(a -> {
            ((ObjectNode) a).set("begutachtung", termin);
            jdbc.sql("update pflegeakte set daten = cast(? as jsonb) where id = ?").params(json.writeValueAsString(a), a.path("id").asString()).update();
        });
        ((ArrayNode) offen.path("historie")).addObject().put("zeitpunkt", zeit.jetztIso()).put("status", offen.path("status").asString())
                .put("text", "Begutachtungstermin " + Datum.format(datum) + " " + uhrzeit + " Uhr bestätigt").put("von", b.vollerName());
        vorgaenge.speichern(offen);
        return offen;
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/digital")
    public Map<String, Object> digital(Anfragekontext k) {
        Benutzer b = k.angemeldet();
        List<Map<String, Object>> digas = new ArrayList<>();
        String[][] bereiche = {{"DIGA01", "Schlafstörungen"}, {"DIGA02", "Rückenschmerzen"}, {"DIGA03", "Adipositas"}, {"DIGA04", "Tinnitus"},
                {"DIGA05", "Psychische Gesundheit"}, {"DIGA06", "Krebserkrankungen"}, {"DIGA07", "Endometriose"}, {"DIGA08", "Erektile Dysfunktion"}};
        for (int i = 0; i < Fachwerte.DIGA_LISTE.size(); i++) {
            Fachwerte.Diga d = Fachwerte.DIGA_LISTE.get(i);
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("id", d.id());
            x.put("name", d.name());
            x.put("bereich", bereiche[i][1]);
            x.put("dauerTage", d.dauerTage());
            x.put("preis", d.preis());
            digas.add(x);
        }
        List<Map<String, Object>> dmps = new ArrayList<>();
        for (String[] p : new String[][]{{"DIABETES2", "Diabetes mellitus Typ 2"}, {"DIABETES1", "Diabetes mellitus Typ 1"}, {"KHK", "Koronare Herzkrankheit"},
                {"ASTHMA", "Asthma bronchiale"}, {"COPD", "COPD"}, {"BRUSTKREBS", "Brustkrebs"}, {"RUECKEN", "Chronischer Rückenschmerz"},
                {"DEPRESSION", "Depression"}, {"OSTEOPOROSE", "Osteoporose"}, {"RHEUMA", "Rheumatoide Arthritis"}}) {
            dmps.add(Map.of("code", p[0], "name", p[1]));
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("digas", digas);
        m.put("dmps", dmps);
        m.put("eigene", vorgaenge.vonBenutzer(b.id).stream().filter(v -> List.of("DIGA", "DMP").contains(v.path("typ").asString()))
                .sorted(Comparator.comparing((ObjectNode v) -> v.path("erstelltAm").asString())).toList());
        return m;
    }
}
