package de.vitaplus.vertrieb;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import de.vitaplus.antraege.MitgliedsantragEingegangen;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.formulare.Formularpruefung.FeldFehler;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.Mandant;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.Versand;
import de.vitaplus.vertrieb.internal.LeadRepository;
import de.vitaplus.vorgaenge.VorgangRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Vertriebstrichter (VitaSale): Leads anlegen und pflegen, Statuswechsel, Kontaktaufnahmen, Verknüpfung mit dem Mitgliedsantrag.
 * Der Beitritt selbst bleibt die fachliche Antragsstrecke; der Vertrieb folgt ihrem Ergebnis. Fälliges (Ergebnis des Antrags,
 * Beginn der Mitgliedschaft, fällige Wiedervorlagen) wird ohne Dauer-Timer bei Anfragen und im Zeitraffer nachgeholt.
 */
@Service
public class Vertriebstrichter {

    private static final Logger LOG = LoggerFactory.getLogger(Vertriebstrichter.class);
    private static final long NACHHOLEN_ABSTAND = 2000;
    private static final long SPERRE = 0x5650_5653L;
    /** Bearbeitbare Angaben eines Leads. */
    private static final List<String> FELDER = List.of("vorname", "nachname", "email", "telefon", "plz", "ort", "geburtsdatum", "quelle", "kanal", "vermittlerId",
            "empfohlenVon", "kampagne", "herkunft", "einwilligung", "einwilligungAm", "einwilligungNachweis", "rechtsgrundlage");

    private final LeadRepository repo;
    private final BenutzerRepository benutzer;
    private final VorgangRepository vorgaenge;
    private final Versand versand;
    private final Zeit zeit;
    private final JsonMapper json;
    private final JdbcClient jdbc;
    private final TransactionTemplate eigeneTransaktion;
    private final Map<String, AtomicLong> zuletzt = new ConcurrentHashMap<>();
    private final Partnerverwaltung partner;
    private final Verguetung verguetung;

    public Vertriebstrichter(LeadRepository repo, BenutzerRepository benutzer, VorgangRepository vorgaenge, Versand versand, Zeit zeit, JsonMapper json,
                             JdbcClient jdbc, PlatformTransactionManager transaktionen, Partnerverwaltung partner, Verguetung verguetung) {
        this.partner = partner;
        this.verguetung = verguetung;
        this.repo = repo;
        this.benutzer = benutzer;
        this.vorgaenge = vorgaenge;
        this.versand = versand;
        this.zeit = zeit;
        this.json = json;
        this.jdbc = jdbc;
        this.eigeneTransaktion = new TransactionTemplate(transaktionen);
        this.eigeneTransaktion.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // ------------------------------------------------------------------ Lesen

    /** Lead, den die Person sehen darf – sonst 404 (wie bei fremden Vorgängen, ohne zu verraten, dass es ihn gibt). */
    public ObjectNode sichtbarerLead(String id, Benutzer b) {
        return repo.finden(id).filter(l -> Leadregeln.sichtbar(l, b)).orElseThrow(() -> new ApiFehler(404, "Lead nicht gefunden.", null, "NICHT_GEFUNDEN"));
    }

    public List<ObjectNode> sichtbareLeads(Benutzer b) {
        return repo.alle().stream().filter(l -> Leadregeln.sichtbar(l, b)).toList();
    }

    /** Alle Leads unabhängig von der Vertriebszuständigkeit – nur für die Versichertenübersicht des Kundenservice. */
    public List<ObjectNode> alleLeads() {
        return repo.alle();
    }

    public List<ObjectNode> historie(String leadId) {
        return repo.historie(leadId);
    }

    /** Lead für die Anzeige: mit Ampel der Wiedervorlage und Namen der zuständigen Person. */
    public ObjectNode anzeige(ObjectNode l) {
        ObjectNode o = l.deepCopy();
        o.remove("einladung");
        if (l.path("einladung").isObject()) o.putObject("einladung").put("versendetAm", l.path("einladung").path("versendetAm").asString());
        String wv = l.path("wiedervorlage").path("datum").asString("");
        if (!wv.isEmpty() && Leadregeln.OFFEN.contains(l.path("status").asString())) {
            Leadregeln.ampel(Datum.parse(wv), zeit.heute()).ifPresent(a -> o.put("ampel", a));
        }
        String z = l.path("zustaendigId").asString("");
        if (!z.isEmpty()) benutzer.nachId(z).ifPresent(p -> o.put("zustaendigName", p.vorname + " " + p.nachname));
        o.put("kontaktErlaubt", Leadregeln.kontaktVerboten(l).isEmpty());
        verguetung.zumLead(l.path("id").asString()).ifPresent(v -> o.putObject("vermittlung").put("id", v.path("id").asString())
                .put("status", v.path("status").asString()).put("statusText", Verguetungsregeln.VERMITTLUNGSSTATUS.getOrDefault(v.path("status").asString(), ""))
                .put("leadStatus", v.path("leadStatus").asString("")));
        return o;
    }

    public List<Benutzer> vertriebsmitarbeitende() {
        List<Benutzer> l = new ArrayList<>();
        for (String r : Benutzer.VERTRIEBSROLLEN) l.addAll(benutzer.mitRolle(r));
        l.removeIf(x -> x.gesperrt);
        l.sort(Comparator.comparing(x -> x.nachname));
        return l;
    }

    // ------------------------------------------------------------------ Anlegen und Bearbeiten

    /**
     * Neuer Lead von Hand. Innendienst und Außendienst sind selbst zuständig; die Vertriebsleitung kann zuweisen.
     * Eine sichere Dublette blockiert; eine mögliche muss bestätigt werden ({@code dubletteBestaetigt}).
     */
    public ObjectNode anlegen(JsonNode eingabe, Benutzer b) {
        ObjectNode d = uebernehmen(json.createObjectNode(), eingabe);
        List<FeldFehler> fehler = Leadregeln.angabenPruefen(d, zeit.heute(), false);
        if (!fehler.isEmpty()) throw validierung(fehler);
        zuordnen(d, b);
        bereitsMitglied(d);
        dublettenPruefen(d, null, eingabe.path("dubletteBestaetigt").asBoolean(false));
        String zustaendig = zustaendigkeit(eingabe, b, null);
        ObjectNode l = neu(d, "NEU");
        l.put("gebiet", Vertriebsgebiete.ausPlz(d.path("plz").asString("")).orElse(null));
        l.put("zustaendigId", zustaendig);
        repo.anlegen(l);
        ereignis(l, "ANGELEGT", b.vollerName(), null, "NEU", "Lead angelegt (" + Leadregeln.QUELLEN.get(d.path("quelle").asString()) + ")");
        verguetung.erfassen(l, b, false);
        return l;
    }

    public ObjectNode aendern(String id, JsonNode eingabe, Benutzer b) {
        ObjectNode l = sichtbarerLead(id, b);
        if (!Leadregeln.OFFEN.contains(l.path("status").asString())) {
            throw new ApiFehler(409, "Ein abgeschlossener Lead kann nicht mehr geändert werden.", null, "ABGESCHLOSSEN");
        }
        ObjectNode vorher = l.deepCopy();
        uebernehmen(l, eingabe);
        // Die Quelle eines Web-Leads bleibt; andere Leads können nicht nachträglich zur Website werden
        List<FeldFehler> fehler = Leadregeln.angabenPruefen(l, zeit.heute(), "WEB".equals(vorher.path("quelle").asString()));
        if ("WEB".equals(vorher.path("quelle").asString()) && !"WEB".equals(l.path("quelle").asString())) {
            fehler.add(new FeldFehler("quelle", "Die Quelle eines Leads aus der Online-Geschäftsstelle bleibt „Website“."));
        }
        if (!fehler.isEmpty()) throw validierung(fehler);
        // Eine bestehende Zuordnung bleibt (die Vermittlung wurde damals angenommen); eine neue wird geprüft
        boolean neueZuordnung = !vorher.path("vermittlerId").asString("").equals(l.path("vermittlerId").asString(""));
        if (neueZuordnung) {
            // Eine festgeschriebene Vermittlung ändert nur die Compliance (Korrektur mit Grund in der Vergütung)
            verguetung.zumLead(l.path("id").asString()).ifPresent(v -> {
                throw new ApiFehler(409, "Die Zuordnung ist als Vermittlung " + v.path("id").asString() + " festgeschrieben. Korrekturen nimmt die Compliance in der Vergütung vor.",
                        "vermittlerId", "VERMITTLUNG_FEST");
            });
            zuordnen(l, b);
        }
        dublettenPruefen(l, l.path("id").asString(), eingabe.path("dubletteBestaetigt").asBoolean(false));
        if (eingabe.has("zustaendigId") && !eingabe.path("zustaendigId").asString("").equals(vorher.path("zustaendigId").asString(""))) {
            l.put("zustaendigId", zustaendigkeit(eingabe, b, vorher.path("zustaendigId").asString(null)));
        }
        l.put("gebiet", Vertriebsgebiete.ausPlz(l.path("plz").asString("")).orElse(null));
        List<String> geaendert = new ArrayList<>();
        for (String f : FELDER) if (!vorher.path(f).equals(l.path(f))) geaendert.add(f);
        if (!vorher.path("zustaendigId").equals(l.path("zustaendigId"))) geaendert.add("zuständig");
        if (geaendert.isEmpty()) return l;
        repo.speichern(l);
        if (neueZuordnung) verguetung.erfassen(l, b, true);
        String text = "Angaben geändert: " + String.join(", ", geaendert);
        if (!vorher.path("einwilligung").equals(l.path("einwilligung"))) {
            text += " – Einwilligung jetzt: " + Leadregeln.EINWILLIGUNG.get(l.path("einwilligung").asString());
        }
        ereignis(l, "GEAENDERT", b.vollerName(), null, null, text);
        return l;
    }

    /**
     * Zuordnung zu Partner und Vermittler: Eine Vermittlung wird nur angenommen, wenn Partner und Vermittler freigegeben oder aktiv
     * sind (sonst 409 mit Begründung, der Versuch steht im Partnerprotokoll).
     */
    private void zuordnen(ObjectNode l, Benutzer b) {
        String vid = l.path("vermittlerId").asString("").strip();
        if (vid.isEmpty()) {
            for (String f : List.of("partnerId", "partnerName", "vermittlerName")) l.remove(f);
            return;
        }
        Partnerverwaltung.Zuordnung z = partner.vermittlungPruefen(vid, b);
        l.put("vermittlerId", z.vermittlerId()).put("vermittlerName", z.vermittlerName()).put("partnerId", z.partnerId()).put("partnerName", z.partnerName());
    }

    private ObjectNode uebernehmen(ObjectNode l, JsonNode eingabe) {
        for (String f : FELDER) {
            if (!eingabe.has(f)) continue;
            JsonNode w = eingabe.get(f);
            if (w == null || w.isNull() || (w.isString() && w.asString().isBlank())) l.remove(f);
            else l.put(f, w.asString("").strip());
        }
        // Nicht mehr passende Angaben entfernen
        if (!"JA".equals(l.path("einwilligung").asString())) {
            l.remove("einwilligungAm");
            l.remove("einwilligungNachweis");
        }
        if (!"RECHTSGRUNDLAGE".equals(l.path("einwilligung").asString())) l.remove("rechtsgrundlage");
        if (!"VERMITTLER".equals(l.path("quelle").asString())) l.remove("vermittler");
        if (!List.of("VERMITTLER", "EMPFEHLUNG").contains(l.path("quelle").asString())) l.remove("vermittlerId");
        if (!"EMPFEHLUNG".equals(l.path("quelle").asString())) l.remove("empfohlenVon");
        if (!"KAMPAGNE".equals(l.path("quelle").asString())) l.remove("kampagne");
        return l;
    }

    private String zustaendigkeit(JsonNode eingabe, Benutzer b, String bisher) {
        String gewuenscht = eingabe.path("zustaendigId").asString("");
        if (!Benutzer.VERTRIEBSLEITUNG.equals(b.rolle)) {
            if (bisher != null) throw new ApiFehler(403, "Die Zuständigkeit ändert nur die Vertriebsleitung.", "zustaendigId", "NUR_VERTRIEBSLEITUNG");
            if (!gewuenscht.isEmpty() && !gewuenscht.equals(b.id)) {
                throw new ApiFehler(403, "Neue Leads werden Ihnen zugeordnet; zuweisen kann nur die Vertriebsleitung.", "zustaendigId", "NUR_VERTRIEBSLEITUNG");
            }
            return b.id;
        }
        if (gewuenscht.isEmpty()) return bisher == null ? b.id : null;
        Benutzer z = benutzer.nachId(gewuenscht).filter(Benutzer::istVertrieb).filter(x -> !x.gesperrt)
                .orElseThrow(() -> new ApiFehler(400, "Bitte wählen Sie eine Person aus dem Vertrieb.", "zustaendigId"));
        return z.id;
    }

    private ObjectNode neu(ObjectNode d, String status) {
        ObjectNode l = d.deepCopy();
        String jetzt = zeit.jetztIso();
        l.put("id", Ids.neu("ld"));
        l.put("nummer", repo.neueNummer());
        l.put("status", status);
        l.put("erstelltAm", jetzt);
        l.put("geaendertAm", jetzt);
        l.putArray("notizen");
        return l;
    }

    private void bereitsMitglied(JsonNode d) {
        String email = d.path("email").asString("");
        if (email.isEmpty()) return;
        benutzer.nachKennung(email).filter(Benutzer::istVersicherter).ifPresent(x -> {
            throw new ApiFehler(409, "Zu dieser E-Mail-Adresse gibt es bereits eine Mitgliedschaft bei der VitaPlus – kein Lead nötig.", "email", "BEREITS_MITGLIED");
        });
    }

    /** Dublettenprüfung gegen alle Leads des Bestands (auch nicht sichtbare: die Meldung nennt nur Nummer und Zuständigkeit). */
    private void dublettenPruefen(JsonNode d, String eigeneId, boolean moeglicheBestaetigt) {
        for (ObjectNode v : repo.alle()) {
            if (v.path("id").asString().equals(eigeneId)) continue;
            Optional<String[]> treffer = Leadregeln.dublette(d, v);
            if (treffer.isEmpty()) continue;
            String[] t = treffer.get();
            boolean sicher = "SICHER".equals(t[1]);
            if (!sicher && moeglicheBestaetigt) continue;
            String wer = v.path("zustaendigId").asString("");
            String zust = wer.isEmpty() ? "noch niemandem zugeordnet" : "zuständig: " + benutzer.nachId(wer).map(x -> x.vorname + " " + x.nachname).orElse("unbekannt");
            ObjectNode det = json.createObjectNode().put("nummer", v.path("nummer").asString()).put("status", Leadregeln.STATUS.get(v.path("status").asString()))
                    .put("grund", t[2]).put("zustaendig", zust).put("art", t[1]);
            String text = sicher
                    ? "Diese Person ist bereits als Lead " + v.path("nummer").asString() + " erfasst (" + t[2] + ", " + zust + "). Bitte dort weiterarbeiten."
                    : "Möglicherweise doppelt: Lead " + v.path("nummer").asString() + " hat den " + t[2].replace("gleicher Name und gleiche", "gleichen Namen und die gleiche")
                      + " (" + zust + "). Wenn es eine andere Person ist, bestätigen Sie das bitte.";
            throw new ApiFehler(409, text, t[0], sicher ? "DUBLETTE" : "DUBLETTE_MOEGLICH", det);
        }
    }

    // ------------------------------------------------------------------ Partnerportal

    /**
     * Interessent aus dem Partnerportal: Lead mit Quelle „Vermittler“ und Vermittlung über denselben Weg wie in VitaSale. Damit das
     * Portal nichts über den Bestand verrät, gibt es keine Meldung zu Dubletten oder bestehenden Mitgliedschaften: Eine mögliche
     * Dublette geht in die Klärung der Vermittlung, ein bereits versichertes Mitglied wird als verloren abgeschlossen.
     *
     * @param d Angaben des Leads (bereits mit Quelle, Kanal, Herkunft, Einwilligung und Vermittler-ID)
     */
    public ObjectNode ausPortal(ObjectNode d, String hinweis, Benutzer konto) {
        List<FeldFehler> fehler = Leadregeln.angabenPruefen(d, zeit.heute(), false);
        if (!fehler.isEmpty()) throw validierung(fehler);
        zuordnen(d, konto);
        String email = d.path("email").asString("");
        boolean mitglied = !email.isEmpty() && benutzer.nachKennung(email).filter(Benutzer::istVersicherter).isPresent();
        String dublette = repo.alle().stream().filter(v -> Leadregeln.dublette(d, v).isPresent()).map(v -> v.path("nummer").asString()).findFirst().orElse(null);
        ObjectNode l = neu(d, "NEU");
        String gebiet = Vertriebsgebiete.ausPlz(d.path("plz").asString("")).orElse(null);
        l.put("gebiet", gebiet);
        if (gebiet != null) {
            benutzer.mitRolle(Benutzer.VERTRIEB).stream().filter(x -> !x.gesperrt)
                    .filter(x -> java.util.stream.StreamSupport.stream(x.profil.path("gebiete").spliterator(), false).anyMatch(g -> gebiet.equals(g.asString())))
                    .findFirst().ifPresent(x -> l.put("zustaendigId", x.id));
        }
        String von = konto.vollerName() + " (Partnerportal)";
        if (hinweis != null && !hinweis.isBlank()) l.withArray("notizen").addObject().put("zeitpunkt", zeit.jetztIso()).put("von", von).put("text", hinweis.strip());
        repo.anlegen(l);
        ereignis(l, "ANGELEGT", von, null, "NEU", "Lead über das Partnerportal übermittelt (" + l.path("partnerName").asString() + ", " + l.path("vermittlerId").asString() + ")");
        if (dublette != null) ereignis(l, "SYSTEM", "System", null, null, "Mögliche Dublette zu Lead " + dublette + " – bitte prüfen (die Vermittlung geht in die Klärung)");
        verguetung.erfassen(l, konto, false);
        if (mitglied) {
            l.put("status", "VERLOREN").put("verlustgrund", "SONSTIGES").put("verlustText", "Bereits Mitglied der VitaPlus");
            repo.speichern(l);
            ereignis(l, "STATUS", "System", "NEU", "VERLOREN", "Verloren: bereits Mitglied der VitaPlus (dem Partner wird nur „nicht zustande gekommen“ angezeigt)");
        }
        return l;
    }

    /** Angaben, die das Partnerportal korrigieren darf. Die Zuordnung zum Vermittler bleibt fest. */
    public static final List<String> PORTAL_FELDER = List.of("vorname", "nachname", "email", "telefon", "plz", "ort");

    /** Warum sich ein Lead im Portal nicht mehr korrigieren lässt (leer = korrigierbar). */
    public static Optional<String> portalKorrekturGesperrt(JsonNode l) {
        if (!"NEU".equals(l.path("status").asString()) || l.hasNonNull("letzterKontakt")) {
            return Optional.of("Die VitaPlus hat bereits Kontakt aufgenommen; Korrekturen sind nur noch über eine Nachricht an Ihre Partnerbetreuung möglich.");
        }
        return Optional.empty();
    }

    /** Korrektur aus dem Partnerportal, solange noch niemand Kontakt aufgenommen hat. Liefert die geänderten Felder. */
    public List<String> ausPortalKorrigieren(String leadId, JsonNode eingabe, Benutzer konto) {
        ObjectNode l = repo.finden(leadId).orElseThrow(() -> new ApiFehler(404, "Vermittlung nicht gefunden.", null, "NICHT_GEFUNDEN"));
        portalKorrekturGesperrt(l).ifPresent(g -> {
            throw new ApiFehler(409, g, null, "KORREKTUR_NICHT_MOEGLICH");
        });
        ObjectNode vorher = l.deepCopy();
        for (String f : PORTAL_FELDER) {
            if (!eingabe.has(f)) continue;
            String w = eingabe.path(f).asString("").strip();
            if (w.isEmpty()) l.remove(f);
            else l.put(f, w);
        }
        List<FeldFehler> fehler = Leadregeln.angabenPruefen(l, zeit.heute(), false);
        if (!fehler.isEmpty()) throw validierung(fehler);
        List<String> geaendert = new ArrayList<>();
        for (String f : PORTAL_FELDER) if (!vorher.path(f).equals(l.path(f))) geaendert.add(f);
        if (geaendert.isEmpty()) return geaendert;
        l.put("gebiet", Vertriebsgebiete.ausPlz(l.path("plz").asString("")).orElse(null));
        repo.speichern(l);
        ereignis(l, "GEAENDERT", konto.vollerName() + " (Partnerportal)", null, null, "Angaben im Partnerportal korrigiert: " + String.join(", ", geaendert));
        return geaendert;
    }

    /**
     * Widerruf der Werbeeinwilligung durch die Person selbst (z. B. Abmeldelink einer Marketingkampagne): Einwilligung „Nein“, der
     * Widerruf steht in der Lead-Historie. Ohne Wirkung, wenn keine Einwilligung vorlag.
     */
    public void werbeeinwilligungWiderrufen(String leadId, String quelle) {
        Optional<ObjectNode> o = repo.finden(leadId);
        if (o.isEmpty() || !"JA".equals(o.get().path("einwilligung").asString())) return;
        ObjectNode l = o.get();
        l.put("einwilligung", "NEIN");
        l.remove("einwilligungAm");
        l.remove("einwilligungNachweis");
        repo.speichern(l);
        ereignis(l, "GEAENDERT", "Interessent/in selbst", null, null, "Werbeeinwilligung widerrufen (" + quelle + ")");
    }

    public Optional<ObjectNode> lead(String id) {
        return repo.finden(id);
    }

    // ------------------------------------------------------------------ Pipeline

    public ObjectNode statusSetzen(String id, JsonNode eingabe, Benutzer b) {
        ObjectNode l = sichtbarerLead(id, b);
        String von = l.path("status").asString(), nach = eingabe.path("status").asString("");
        String grund = eingabe.path("verlustgrund").asString(""), grundText = eingabe.path("verlustText").asString("").strip();
        Optional<FeldFehler> f = Leadregeln.statuswechselPruefen(von, nach, grund, grundText);
        if (f.isPresent()) throw new ApiFehler(409, f.get().meldung(), f.get().feld(), "STATUSWECHSEL");
        // „Kontaktiert“ heißt: Der Vertrieb hat die Person angesprochen – das braucht eine Rechtsgrundlage
        if ("KONTAKTIERT".equals(nach)) kontaktZulaessig(l, b);
        String text = eingabe.path("text").asString("").strip();
        if ("VERLOREN".equals(nach)) {
            l.put("verlustgrund", grund);
            if (!grundText.isEmpty()) l.put("verlustText", grundText);
            text = "Verloren: " + Leadregeln.VERLUSTGRUENDE.get(grund) + (grundText.isEmpty() ? "" : " – " + grundText);
        }
        l.put("status", nach);
        if (!Leadregeln.OFFEN.contains(nach)) l.remove("wiedervorlage");
        repo.speichern(l);
        ereignis(l, "STATUS", b.vollerName(), von, nach, text.isEmpty() ? null : text);
        return l;
    }

    /** Kontaktaufnahme nur mit Werbeeinwilligung oder dokumentierter Rechtsgrundlage; ein blockierter Versuch wird protokolliert. */
    private void kontaktZulaessig(ObjectNode l, Benutzer b) {
        Optional<String> verboten = Leadregeln.kontaktVerboten(l);
        if (verboten.isPresent()) {
            ereignis(l, "BLOCKIERT", b.vollerName(), null, null, "Kontaktaufnahme blockiert: keine Werbeeinwilligung und keine Rechtsgrundlage");
            throw new ApiFehler(409, verboten.get(), "einwilligung", "KONTAKT_NICHT_ZULAESSIG");
        }
    }

    /** Kontakt erfassen (Anruf, E-Mail, Besuch, Brief). Der erste Kontakt eines neuen Leads setzt ihn auf „Kontaktiert“. */
    public ObjectNode kontaktErfassen(String id, JsonNode eingabe, Benutzer b) {
        ObjectNode l = sichtbarerLead(id, b);
        String status = l.path("status").asString();
        if (!Leadregeln.OFFEN.contains(status)) throw new ApiFehler(409, "Der Lead ist abgeschlossen.", null, "ABGESCHLOSSEN");
        String art = eingabe.path("art").asString("");
        if (!Leadregeln.KONTAKTARTEN.containsKey(art)) throw new ApiFehler(400, "Bitte wählen Sie die Art des Kontakts.", "art");
        String text = eingabe.path("text").asString("").strip();
        if (text.isEmpty()) throw new ApiFehler(400, "Bitte notieren Sie kurz das Ergebnis des Kontakts.", "text");
        if (text.length() > 2000) throw new ApiFehler(400, "Höchstens 2000 Zeichen.", "text");
        if ("EMAIL".equals(art) && l.path("email").asString("").isEmpty()) throw new ApiFehler(409, "Für diese Person ist keine E-Mail-Adresse erfasst.", "art");
        if ("TELEFON".equals(art) && l.path("telefon").asString("").isEmpty()) throw new ApiFehler(409, "Für diese Person ist keine Telefonnummer erfasst.", "art");
        kontaktZulaessig(l, b);
        l.put("letzterKontakt", zeit.jetztIso());
        if ("NEU".equals(status)) l.put("status", "KONTAKTIERT");
        repo.speichern(l);
        ereignis(l, "KONTAKT", b.vollerName(), "NEU".equals(status) ? "NEU" : null, "NEU".equals(status) ? "KONTAKTIERT" : null,
                Leadregeln.KONTAKTARTEN.get(art) + ": " + text);
        return l;
    }

    public ObjectNode notizHinzufuegen(String id, JsonNode eingabe, Benutzer b) {
        ObjectNode l = sichtbarerLead(id, b);
        String text = eingabe.path("text").asString("").strip();
        if (text.isEmpty()) throw new ApiFehler(400, "Bitte geben Sie einen Text ein.", "text");
        if (text.length() > 2000) throw new ApiFehler(400, "Höchstens 2000 Zeichen.", "text");
        l.withArray("notizen").addObject().put("zeitpunkt", zeit.jetztIso()).put("von", b.vollerName()).put("text", text);
        repo.speichern(l);
        ereignis(l, "NOTIZ", b.vollerName(), null, null, text);
        return l;
    }

    /** Nächste Wiedervorlage setzen (heute oder später) oder mit leerem Datum entfernen. */
    public ObjectNode wiedervorlageSetzen(String id, JsonNode eingabe, Benutzer b) {
        ObjectNode l = sichtbarerLead(id, b);
        if (!Leadregeln.OFFEN.contains(l.path("status").asString())) throw new ApiFehler(409, "Der Lead ist abgeschlossen.", null, "ABGESCHLOSSEN");
        String datum = eingabe.path("datum").asString("");
        if (datum.isEmpty()) {
            l.remove("wiedervorlage");
            repo.speichern(l);
            ereignis(l, "WIEDERVORLAGE", b.vollerName(), null, null, "Wiedervorlage entfernt");
            return l;
        }
        LocalDate d = de.vitaplus.gemeinsam.Pruefregeln.datum(datum).orElseThrow(() -> new ApiFehler(400, "Bitte geben Sie ein gültiges Datum an.", "datum"));
        if (d.isBefore(zeit.heute())) throw new ApiFehler(400, "Die Wiedervorlage kann nicht in der Vergangenheit liegen.", "datum");
        if (d.isAfter(zeit.heute().plusYears(1))) throw new ApiFehler(400, "Die Wiedervorlage liegt höchstens ein Jahr in der Zukunft.", "datum");
        String text = eingabe.path("text").asString("").strip();
        l.putObject("wiedervorlage").put("datum", d.toString()).put("text", text);
        repo.speichern(l);
        ereignis(l, "WIEDERVORLAGE", b.vollerName(), null, null, "Wiedervorlage am " + Datum.format(d.toString()) + (text.isEmpty() ? "" : ": " + text));
        return l;
    }

    // ------------------------------------------------------------------ Conversion

    /** Vorhandenen Mitgliedsantrag (Vorgangsnummer) mit einem qualifizierten Lead verknüpfen. */
    public ObjectNode antragVerknuepfen(String id, JsonNode eingabe, Benutzer b) {
        ObjectNode l = sichtbarerLead(id, b);
        nurQualifiziert(l);
        String nummer = eingabe.path("vorgangsnummer").asString("").strip();
        if (nummer.isEmpty()) throw new ApiFehler(400, "Bitte geben Sie die Vorgangsnummer des Mitgliedsantrags an.", "vorgangsnummer");
        ObjectNode v = vorgaenge.vomTyp("MITGLIEDSANTRAG").stream().filter(x -> nummer.equalsIgnoreCase(x.path("vorgangsnummer").asString())).findFirst()
                .orElseThrow(() -> new ApiFehler(404, "Zu dieser Vorgangsnummer gibt es keinen Mitgliedsantrag.", "vorgangsnummer"));
        if (List.of("ABGELEHNT", "STORNIERT").contains(v.path("status").asString())) {
            throw new ApiFehler(409, "Dieser Antrag ist bereits abgeschlossen (" + v.path("status").asString().toLowerCase(java.util.Locale.ROOT) + ").", "vorgangsnummer");
        }
        repo.zumVorgang(v.path("id").asString()).ifPresent(x -> {
            throw new ApiFehler(409, "Dieser Antrag ist bereits mit Lead " + x.path("nummer").asString() + " verknüpft.", "vorgangsnummer", "BEREITS_VERKNUEPFT");
        });
        String antragName = v.path("daten").path("nachname").asString("");
        if (!antragName.isEmpty() && !antragName.strip().equalsIgnoreCase(l.path("nachname").asString("").strip())) {
            throw new ApiFehler(409, "Der Antrag gehört zu einer anderen Person (" + v.path("daten").path("vorname").asString("") + " " + antragName + ").",
                    "vorgangsnummer", "ANDERE_PERSON");
        }
        verknuepfen(l, v, b.vollerName(), "Mitgliedsantrag " + v.path("vorgangsnummer").asString() + " verknüpft");
        return l;
    }

    /** Einladung zum Mitgliedsantrag per E-Mail: Der Link füllt das Formular vor und verknüpft den Antrag beim Absenden. */
    public ObjectNode einladen(String id, Benutzer b) {
        ObjectNode l = sichtbarerLead(id, b);
        nurQualifiziert(l);
        String email = l.path("email").asString("");
        if (email.isEmpty()) throw new ApiFehler(409, "Für eine Einladung braucht der Lead eine E-Mail-Adresse.", "email");
        kontaktZulaessig(l, b);
        String token = Ids.zufall(24);
        l.putObject("einladung").put("token", token).put("versendetAm", zeit.jetztIso()).put("von", b.vollerName());
        repo.speichern(l);
        versand.versenden(Versand.Kanal.EMAIL, email, "Ihr Mitgliedsantrag bei der VitaPlus",
                "Guten Tag " + l.path("vorname").asString() + " " + l.path("nachname").asString() + ",\n\nvielen Dank für das Gespräch. Wie besprochen können Sie "
                        + "Ihren Mitgliedsantrag jetzt online stellen – Ihre Angaben haben wir schon eingetragen. Bitte prüfen und ergänzen Sie sie.\n\n"
                        + "Bei Fragen erreichen Sie " + b.vorname + " " + b.nachname + " aus unserem Vertrieb.\n\nIhre VitaPlus",
                new Versand.Link("Mitgliedsantrag stellen", "/mitglied-werden?einladung=" + token), null, true);
        ereignis(l, "EINLADUNG", b.vollerName(), null, null, "Einladung zum Mitgliedsantrag an " + email + " gesendet");
        return l;
    }

    private static void nurQualifiziert(JsonNode l) {
        String s = l.path("status").asString();
        if (!"QUALIFIZIERT".equals(s)) {
            throw new ApiFehler(409, "ANTRAG_LAEUFT".equals(s) ? "Der Lead ist bereits mit einem Antrag verknüpft."
                    : "Ein Antrag wird erst für einen qualifizierten Lead angestoßen (aktuell: „" + Leadregeln.STATUS.get(s) + "“).", "status", "STATUSWECHSEL");
        }
    }

    private void verknuepfen(ObjectNode l, JsonNode v, String von, String text) {
        String vorher = l.path("status").asString();
        l.put("vorgangId", v.path("id").asString());
        l.put("vorgangsnummer", v.path("vorgangsnummer").asString());
        l.put("status", "ANTRAG_LAEUFT");
        l.remove("einladung");
        repo.speichern(l);
        ereignis(l, "ANTRAG", von, vorher, "ANTRAG_LAEUFT", text);
        ergebnisUebernehmen(l, v);
    }

    /** Öffentliche Einladung: Vorbelegung des Mitgliedsantrags. */
    public ObjectNode einladung(String token) {
        ObjectNode l = repo.zurEinladung(token == null ? "" : token).filter(x -> "QUALIFIZIERT".equals(x.path("status").asString()))
                .orElseThrow(() -> new ApiFehler(404, "Diese Einladung ist nicht mehr gültig. Sie können den Antrag trotzdem stellen.", null, "EINLADUNG_UNGUELTIG"));
        ObjectNode o = json.createObjectNode();
        for (String f : List.of("vorname", "nachname", "email", "telefon", "plz", "ort", "geburtsdatum")) if (l.hasNonNull(f)) o.set(f, l.get(f));
        return o;
    }

    /** Mitgliedsantrag über die Website: Einladung einlösen, vorhandenen Lead verknüpfen oder einen Web-Lead anlegen. */
    @EventListener
    public void mitgliedsantragEingegangen(MitgliedsantragEingegangen e) {
        JsonNode v = vorgaenge.finden(e.vorgangId()).orElse(null);
        if (v == null) return;
        if (e.einladung() != null) {
            Optional<ObjectNode> eingeladen = repo.zurEinladung(e.einladung()).filter(x -> "QUALIFIZIERT".equals(x.path("status").asString()));
            if (eingeladen.isPresent()) {
                verknuepfen(eingeladen.get(), v, "Online-Geschäftsstelle", "Mitgliedsantrag " + e.vorgangsnummer() + " über die Einladung gestellt");
                return;
            }
        }
        ObjectNode d = json.createObjectNode();
        for (String f : List.of("vorname", "nachname", "email", "telefon", "plz", "ort", "geburtsdatum")) {
            String w = e.daten().path(f).isValueNode() ? e.daten().path(f).asString("").strip() : "";
            if (!w.isEmpty()) d.put(f, w);
        }
        // Gleiche Person schon im Trichter (offen, ohne Antrag)? Dann dort verknüpfen statt doppelt erfassen
        for (ObjectNode vorhanden : repo.alle()) {
            if (!List.of("NEU", "KONTAKTIERT", "QUALIFIZIERT").contains(vorhanden.path("status").asString())) continue;
            Optional<String[]> t = Leadregeln.dublette(d, vorhanden);
            if (t.isPresent() && "SICHER".equals(t.get()[1])) {
                verknuepfen(vorhanden, v, "Online-Geschäftsstelle", "Mitgliedsantrag " + e.vorgangsnummer() + " über die Website eingegangen (" + t.get()[2] + ")");
                return;
            }
        }
        d.put("quelle", "WEB");
        d.put("kanal", "ONLINE");
        d.put("herkunft", "Mitgliedsantrag über die Website, Vorgang " + e.vorgangsnummer());
        d.put("einwilligung", "RECHTSGRUNDLAGE");
        d.put("rechtsgrundlage", "ANTRAG");
        ObjectNode l = neu(d, "ANTRAG_LAEUFT");
        String gebiet = Vertriebsgebiete.ausPlz(d.path("plz").asString("")).orElse(null);
        l.put("gebiet", gebiet);
        // Verteilung: Innendienst des Gebiets (sonst bleibt der Lead bei der Vertriebsleitung)
        if (gebiet != null) {
            benutzer.mitRolle(Benutzer.VERTRIEB).stream().filter(x -> !x.gesperrt)
                    .filter(x -> java.util.stream.StreamSupport.stream(x.profil.path("gebiete").spliterator(), false).anyMatch(g -> gebiet.equals(g.asString())))
                    .findFirst().ifPresent(x -> l.put("zustaendigId", x.id));
        }
        l.put("vorgangId", e.vorgangId());
        l.put("vorgangsnummer", e.vorgangsnummer());
        repo.anlegen(l);
        ereignis(l, "ANGELEGT", "Online-Geschäftsstelle", null, "ANTRAG_LAEUFT", "Web-Lead aus Mitgliedsantrag " + e.vorgangsnummer());
    }

    /** Ergebnis des verknüpften Antrags übernehmen: genehmigt und begonnen → gewonnen; abgelehnt oder zurückgezogen → verloren. */
    private boolean ergebnisUebernehmen(ObjectNode l, JsonNode v) {
        String status = v.path("status").asString();
        if ("ABGELEHNT".equals(status) || "STORNIERT".equals(status)) {
            String grund = "ABGELEHNT".equals(status) ? "ANTRAG_ABGELEHNT" : "ANTRAG_ZURUECKGEZOGEN";
            l.put("status", "VERLOREN");
            l.put("verlustgrund", grund);
            l.remove("wiedervorlage");
            repo.speichern(l);
            ereignis(l, "STATUS", "System", "ANTRAG_LAEUFT", "VERLOREN", "Verloren: " + Leadregeln.VERLUSTGRUENDE.get(grund) + " (" + v.path("vorgangsnummer").asString() + ")");
            return true;
        }
        if (!"GENEHMIGT".equals(status)) return false;
        String beginn = v.path("daten").path("beginn").asString("");
        String nr = v.path("daten").path("versichertennummer").asString("");
        boolean neu = !l.has("mitgliedAb");
        if (!beginn.isEmpty()) l.put("mitgliedAb", beginn);
        if (!nr.isEmpty()) l.put("versichertennummer", nr);
        if (beginn.isEmpty() || !Datum.parse(beginn).isAfter(zeit.heute())) {
            l.put("status", "GEWONNEN");
            l.remove("wiedervorlage");
            repo.speichern(l);
            ereignis(l, "STATUS", "System", "ANTRAG_LAEUFT", "GEWONNEN", "Mitgliedschaft wirksam" + (beginn.isEmpty() ? "" : " seit " + Datum.format(beginn))
                    + (nr.isEmpty() ? "" : " – Versichertennummer " + nr));
            return true;
        }
        if (neu) {
            repo.speichern(l);
            ereignis(l, "SYSTEM", "System", null, null, "Antrag genehmigt – Mitgliedschaft beginnt am " + Datum.format(beginn));
            return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ Nachholen

    /** Nach der Zugangsprüfung jeder Anfrage: Fälliges nachholen (höchstens alle zwei Sekunden je Bestand). */
    @EventListener
    public void anfrageZugelassen(de.vitaplus.zugang.AnfrageZugelassen ereignis) {
        long jetzt = System.currentTimeMillis();
        AtomicLong letzter = zuletzt.computeIfAbsent(Mandant.aktuellesSchema(), s -> new AtomicLong());
        long vorher = letzter.get();
        if (jetzt - vorher < NACHHOLEN_ABSTAND || !letzter.compareAndSet(vorher, jetzt)) return;
        try {
            eigeneTransaktion.executeWithoutResult(s -> {
                if (Boolean.TRUE.equals(jdbc.sql("select pg_try_advisory_xact_lock(?, hashtext(current_schema()))").param((int) SPERRE).query(Boolean.class).single())) {
                    durchlauf();
                }
            });
        } catch (RuntimeException e) {
            LOG.warn("Nachholen im Vertrieb fehlgeschlagen", e);
        }
    }

    /** Sofort nachholen (Zeitraffer, Demo-Zeit, Anzeige im Vertrieb). Liefert die Zahl der geänderten Leads. */
    public int nachholen() {
        Integer n = eigeneTransaktion.execute(s -> {
            jdbc.sql("select 1 from (select pg_advisory_xact_lock(?, hashtext(current_schema()))) s").param((int) SPERRE).query(Integer.class).single();
            return durchlauf();
        });
        return n == null ? 0 : n;
    }

    private int durchlauf() {
        int n = partner.durchlauf();
        for (ObjectNode l : repo.mitStatus("ANTRAG_LAEUFT")) {
            String vid = l.path("vorgangId").asString("");
            if (vid.isEmpty()) continue;
            Optional<ObjectNode> v = vorgaenge.finden(vid);
            if (v.isPresent() && ergebnisUebernehmen(l, v.get())) n++;
        }
        // Fällige Wiedervorlagen einmal in der Historie vermerken (die Ampel zeigt sie ohnehin rot bzw. gelb)
        LocalDate heute = zeit.heute();
        for (ObjectNode l : repo.wiedervorlagenBis(heute)) {
            String datum = l.path("wiedervorlage").path("datum").asString();
            if (datum.equals(l.path("wiedervorlage").path("gemeldet").asString(""))) continue;
            ((ObjectNode) l.path("wiedervorlage")).put("gemeldet", datum);
            repo.speichern(l);
            String text = l.path("wiedervorlage").path("text").asString("");
            ereignis(l, "WIEDERVORLAGE", "System", null, null, (Datum.parse(datum).isBefore(heute) ? "Wiedervorlage überfällig seit " : "Wiedervorlage fällig am ")
                    + Datum.format(datum) + (text.isEmpty() ? "" : ": " + text));
            n++;
        }
        return n + verguetung.durchlauf();
    }

    // ------------------------------------------------------------------ Cockpit

    /** Kennzahlen aus den sichtbaren Leads: offene je Status, Zugänge (30 Tage) je Quelle, Conversion, fällige Wiedervorlagen. */
    public Map<String, Object> cockpit(Benutzer b) {
        List<ObjectNode> leads = sichtbareLeads(b);
        Map<String, Object> m = new LinkedHashMap<>();
        Map<String, Long> jeStatus = new LinkedHashMap<>();
        for (String s : Leadregeln.STATUS.keySet()) jeStatus.put(s, leads.stream().filter(l -> s.equals(l.path("status").asString())).count());
        m.put("jeStatus", jeStatus);
        String seit = zeit.heute().minusDays(30).toString();
        Map<String, Long> zugaenge = new LinkedHashMap<>();
        for (String q : Leadregeln.QUELLEN.keySet()) {
            zugaenge.put(q, leads.stream().filter(l -> q.equals(l.path("quelle").asString()) && l.path("erstelltAm").asString("").compareTo(seit) >= 0).count());
        }
        m.put("zugaenge30Tage", zugaenge);
        long gewonnen = jeStatus.get("GEWONNEN"), verloren = jeStatus.get("VERLOREN");
        m.put("gewonnen", gewonnen);
        m.put("verloren", verloren);
        m.put("offen", leads.stream().filter(l -> Leadregeln.OFFEN.contains(l.path("status").asString())).count());
        m.put("abschlussquote", gewonnen + verloren == 0 ? null : Math.round(1000.0 * gewonnen / (gewonnen + verloren)) / 10.0);
        Map<String, Object> quellen = new LinkedHashMap<>();
        for (String q : Leadregeln.QUELLEN.keySet()) {
            long g = leads.stream().filter(l -> q.equals(l.path("quelle").asString()) && "GEWONNEN".equals(l.path("status").asString())).count();
            long a = leads.stream().filter(l -> q.equals(l.path("quelle").asString()) && !Leadregeln.OFFEN.contains(l.path("status").asString())).count();
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("gewonnen", g);
            e.put("abgeschlossen", a);
            quellen.put(q, e);
        }
        m.put("conversionJeQuelle", quellen);
        LocalDate heute = zeit.heute();
        m.put("wiedervorlagenUeberfaellig", leads.stream().filter(l -> Leadregeln.OFFEN.contains(l.path("status").asString()))
                .filter(l -> !l.path("wiedervorlage").path("datum").asString("").isEmpty() && Datum.parse(l.path("wiedervorlage").path("datum").asString()).isBefore(heute))
                .count());
        m.put("ohneEinwilligung", leads.stream().filter(l -> Leadregeln.OFFEN.contains(l.path("status").asString()) && Leadregeln.kontaktVerboten(l).isPresent()).count());
        return m;
    }

    // ------------------------------------------------------------------ Hilfen

    private void ereignis(ObjectNode l, String art, String von, String vonStatus, String nachStatus, String text) {
        ObjectNode e = json.createObjectNode();
        e.put("zeitpunkt", zeit.jetztIso());
        e.put("art", art);
        e.put("von", von);
        if (vonStatus != null) e.put("vonStatus", vonStatus);
        if (nachStatus != null) e.put("nachStatus", nachStatus);
        if (text != null) e.put("text", text);
        repo.ereignis(l.path("id").asString(), e);
    }

    private static ApiFehler validierung(List<FeldFehler> fehler) {
        return new ApiFehler(400, fehler.getFirst().meldung(), fehler.getFirst().feld(), "VALIDIERUNG", fehler);
    }
}
