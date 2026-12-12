package de.vitaplus.bearbeitung.internal;

import static de.vitaplus.gemeinsam.JsWerte.euro;

import java.text.Normalizer;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.familie.FamilieRepository;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.regelwerk.Fachwerte;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.Postfach;
import de.vitaplus.kommunikation.Versand;
import de.vitaplus.vorgaenge.VorgangRepository;
import de.vitaplus.vorgaenge.Vorgaenge;
import de.vitaplus.zugang.SitzungRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Fachliche Entscheidung über einen Vorgang – durch Sachbearbeitung oder die automatisierte Prüfung (Dunkelverarbeitung) –
 * samt Bescheid im Postfach und den Folgen für Konto, Familie, Karten und Pflegeakte.
 */
@Service
public class Entscheidungen {

    /** Vorgangstypen mit Geldleistung: Feld in {@code daten}, das den maximalen Anspruch enthält. */
    public static final Map<String, String> BETRAGS_TYPEN = Map.ofEntries(Map.entry("KOSTENERSTATTUNG", "voraussichtlich"), Map.entry("ZAHNERSATZ", "festzuschuss"),
            Map.entry("FAHRKOSTEN", "erstattung"), Map.entry("KIEFERORTHOPAEDIE", "kassenanteil"), Map.entry("KUENSTLICHE_BEFRUCHTUNG", "zuschuss"),
            Map.entry("VERHINDERUNGSPFLEGE", "erstattbar"), Map.entry("KURZZEITPFLEGE", "erstattbar"), Map.entry("WOHNUMFELD", "zuschuss"),
            Map.entry("ENTLASTUNGSBETRAG", "erstattbar"), Map.entry("ZUZAHLUNGSBEFREIUNG", "erstattung"), Map.entry("KINDERKRANKENGELD", "kinderkrankengeld"));

    public record Entscheidung(String entscheidung, Double betrag, String begruendung, JsonNode zusatz) {
        public static Entscheidung genehmigt() {
            return new Entscheidung("GENEHMIGT", null, null, null);
        }
    }

    /** Wer entscheidet: Name für den Verlauf, Absenderzeile im Bescheid und – bei Sachbearbeitung – das Konto. */
    public record Akteur(String name, String absender, Benutzer sb) {
    }

    private record Folge(String status, String text, String nachricht) {
        static final Folge KEINE = new Folge(null, null, null);
    }

    private final Vorgaenge vorgaenge;
    private final VorgangRepository repo;
    private final BenutzerRepository benutzer;
    private final FamilieRepository familie;
    private final Postfach postfach;
    private final Versand versand;
    private final SitzungRepository sitzungen;
    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;
    private final de.vitaplus.krankengeld.Krankengeldfaelle krankengeld;
    private final de.vitaplus.konto.Datenkopie datenkopie;
    private final org.springframework.context.ApplicationEventPublisher ereignisse;
    private final de.vitaplus.versicherung.Gesundheitskarten karten;
    private final de.vitaplus.versicherung.Bestaende bestaende;
    private final de.vitaplus.benutzer.Stammdaten stammdaten;

    public Entscheidungen(Vorgaenge vorgaenge, VorgangRepository repo, BenutzerRepository benutzer, FamilieRepository familie, Postfach postfach,
                          Versand versand, SitzungRepository sitzungen, JdbcClient jdbc, JsonMapper json, Zeit zeit,
                          de.vitaplus.krankengeld.Krankengeldfaelle krankengeld, de.vitaplus.konto.Datenkopie datenkopie,
                          org.springframework.context.ApplicationEventPublisher ereignisse, de.vitaplus.versicherung.Gesundheitskarten karten,
                          de.vitaplus.versicherung.Bestaende bestaende, de.vitaplus.benutzer.Stammdaten stammdaten) {
        this.ereignisse = ereignisse;
        this.karten = karten;
        this.bestaende = bestaende;
        this.stammdaten = stammdaten;
        this.krankengeld = krankengeld;
        this.datenkopie = datenkopie;
        this.vorgaenge = vorgaenge;
        this.repo = repo;
        this.benutzer = benutzer;
        this.familie = familie;
        this.postfach = postfach;
        this.versand = versand;
        this.sitzungen = sitzungen;
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
    }

    public static boolean istBetragsTyp(String typ) {
        return BETRAGS_TYPEN.containsKey(typ);
    }

    private ArrayNode bescheid(ObjectNode v, long groesse) {
        ArrayNode a = json.createArrayNode();
        a.addObject().put("id", "bs" + v.path("id").asString()).put("name", "Bescheid_" + v.path("vorgangsnummer").asString() + ".pdf")
                .put("groesseBytes", groesse).put("mimeType", "application/pdf").put("hochgeladenAm", zeit.jetztUtc());
        return a;
    }

    // ------------------------------------------------------------------ Vier-Augen-Prinzip

    static final String RECHTSBEHELFSBELEHRUNG = "Rechtsbehelfsbelehrung: Gegen diesen Bescheid können Sie innerhalb eines Monats nach Bekanntgabe Widerspruch einlegen – "
            + "schriftlich, zur Niederschrift bei der VitaPlus oder direkt online in Ihrem Vorgang.";

    /** Genehmigungen von Erstattungsbeträgen ab dieser Höhe gibt eine zweite Person frei */
    public static final double VIER_AUGEN_AB = 500;

    /** Braucht diese Entscheidung eine Freigabe durch eine zweite Person (und liegt sie noch nicht vor)? */
    public boolean vierAugenNoetig(ObjectNode v, Entscheidung e) {
        return "GENEHMIGT".equals(e.entscheidung()) && istBetragsTyp(v.path("typ").asString()) && e.betrag() != null && e.betrag() > VIER_AUGEN_AB
                && !v.path("vierAugen").path("freigegeben").asBoolean(false);
    }

    /** Entscheidungsvorschlag ablegen; der Vorgang bleibt in Bearbeitung, bis eine zweite Person freigibt. */
    public void vorschlagen(ObjectNode v, Entscheidung e, String vonId, String vonName) {
        ObjectNode va = v.putObject("vierAugen");
        va.put("vonId", vonId).put("vonName", vonName).put("am", zeit.jetztIso()).put("entscheidung", e.entscheidung());
        if (e.betrag() != null) va.put("betrag", e.betrag());
        if (e.begruendung() != null) va.put("begruendung", e.begruendung());
        if (e.zusatz() != null) va.set("zusatz", e.zusatz());
        v.put("geaendertAm", zeit.jetztIso());
        ((tools.jackson.databind.node.ArrayNode) v.path("historie")).addObject().put("zeitpunkt", zeit.jetztIso()).put("status", v.path("status").asString())
                .put("text", "Genehmigung über " + euro(e.betrag()) + " zur Freigabe vorgelegt (Vier-Augen-Prinzip)").put("von", vonName);
        repo.speichern(v);
    }

    /** Zweite Person gibt den Vorschlag frei (Entscheidung wird getroffen) oder weist ihn zurück. */
    public void freigabe(ObjectNode v, Benutzer zweite, boolean freigeben, String begruendung) {
        JsonNode va = v.path("vierAugen");
        if (!va.isObject() || va.path("freigegeben").asBoolean(false)) throw new ApiFehler(409, "Für diesen Vorgang liegt keine Entscheidung zur Freigabe vor.");
        if (zweite.id.equals(va.path("vonId").asString())) {
            throw new ApiFehler(403, "Eigene Entscheidungen können Sie nicht selbst freigeben (Vier-Augen-Prinzip).", null, "EIGENE_ENTSCHEIDUNG");
        }
        if (zweite.id.equals(v.path("benutzerId").asString())) throw new ApiFehler(403, "Eigene Vorgänge dürfen nicht selbst freigegeben werden.");
        if (!freigeben) {
            if (begruendung == null || begruendung.strip().length() < 10) throw new ApiFehler(400, "Bitte begründen Sie die Zurückweisung (mindestens 10 Zeichen).", "begruendung");
            v.remove("vierAugen");
            v.put("geaendertAm", zeit.jetztIso());
            ((tools.jackson.databind.node.ArrayNode) v.path("historie")).addObject().put("zeitpunkt", zeit.jetztIso()).put("status", v.path("status").asString())
                    .put("text", "Freigabe verweigert: " + begruendung.strip()).put("von", zweite.vollerName());
            repo.speichern(v);
            return;
        }
        ((ObjectNode) va).put("freigegeben", true).put("freigegebenVon", zweite.vollerName()).put("freigegebenAm", zeit.jetztIso());
        ((tools.jackson.databind.node.ArrayNode) v.path("historie")).addObject().put("zeitpunkt", zeit.jetztIso()).put("status", v.path("status").asString())
                .put("text", "Freigegeben (Vier-Augen-Prinzip)").put("von", zweite.vollerName());
        Entscheidung e = new Entscheidung(va.path("entscheidung").asString(), va.hasNonNull("betrag") ? va.path("betrag").asDouble() : null,
                va.hasNonNull("begruendung") ? va.path("begruendung").asString() : null, va.has("zusatz") ? va.path("zusatz") : null);
        treffen(v, e, new Akteur(va.path("vonName").asString(), va.path("vonName").asString() + " und " + zweite.vollerName(), zweite));
    }

    /** Trifft die Entscheidung und speichert den Vorgang. */
    public void treffen(ObjectNode v, Entscheidung e, Akteur akteur) {
        Optional<Benutzer> vers = benutzer.nachId(v.path("benutzerId").asString());
        JsonNode kontakt = v.path("externKontakt");
        boolean extern = vers.isEmpty() && JsWerte.wahr(kontakt.path("email"));
        String zustaendig = v.hasNonNull("zustaendig") && !v.path("zustaendig").asString().isEmpty() ? v.path("zustaendig").asString() : "Leistungsabteilung";
        String typ = v.path("typ").asString();
        String absender = akteur.absender() != null ? akteur.absender() : akteur.name();

        if ("ABGELEHNT".equals(e.entscheidung())) {
            if (e.begruendung() == null || e.begruendung().strip().length() < 20) {
                throw new ApiFehler(400, "Bitte begründen Sie die Ablehnung (mindestens 20 Zeichen).", "begruendung");
            }
            v.put("ablehnungsgrund", e.begruendung().strip());
            v.put("bescheidAm", zeit.heute().toString());
            vorgaenge.statusSetzen(v, "ABGELEHNT", "WIDERSPRUCH".equals(typ) ? "Widerspruch zurückgewiesen" : "Antrag abgelehnt", akteur.name());
            folgenAblehnung(v);
            repo.speichern(v);
            if (extern) {
                versand.versenden(Versand.Kanal.EMAIL, kontakt.path("email").asString(), "Ihr Anliegen " + v.path("vorgangsnummer").asString(),
                        "Guten Tag " + kontakt.path("name").asString() + ",\n\nleider können wir Ihrem Anliegen „" + v.path("titel").asString()
                                + "“ nicht entsprechen.\n\nBegründung: " + v.path("ablehnungsgrund").asString()
                                + "\n\nGegen diese Entscheidung können Sie innerhalb eines Monats schriftlich Widerspruch einlegen.\n\nIhre VitaPlus",
                        null, null, false);
            }
            vers.ifPresent(b -> {
                String rechtsbehelf = "WIDERSPRUCH".equals(typ)
                        ? "Gegen diesen Widerspruchsbescheid können Sie innerhalb eines Monats Klage beim zuständigen Sozialgericht erheben."
                        : "Gegen diese Entscheidung können Sie innerhalb eines Monats nach Bekanntgabe Widerspruch einlegen – direkt online in Ihrem Vorgang.";
                postfach.nachricht(b, ("WIDERSPRUCH".equals(typ) ? "Widerspruchsbescheid" : "Bescheid") + " zu " + v.path("vorgangsnummer").asString(),
                        Postfach.anrede(b) + ",\n\nleider können wir Ihrem Antrag „" + v.path("titel").asString() + "“ nicht entsprechen.\n\nBegründung: "
                                + v.path("ablehnungsgrund").asString() + "\n\n" + rechtsbehelf + "\n\nMit freundlichen Grüßen\n" + absender,
                        Postfach.Optionen.von("LEISTUNG", "VitaPlus " + zustaendig).zumVorgang(v.path("id").asString()).alsWichtig().mitAnhaengen(bescheid(v, 52000)));
            });
            return;
        }
        if (!"GENEHMIGT".equals(e.entscheidung())) throw new ApiFehler(400, "Ungültige Entscheidung", "entscheidung");

        String text = "Antrag genehmigt";
        String status = "GENEHMIGT";
        Benutzer sb = akteur.sb();
        if (istBetragsTyp(typ)) {
            double b = e.betrag() == null ? Double.NaN : e.betrag();
            double beantragt = v.path("betragBeantragt").asDouble(0);
            if (!(b > 0)) throw new ApiFehler(400, "Bitte geben Sie den Erstattungsbetrag an.", "betrag");
            if (b > beantragt) throw new ApiFehler(400, "Der Betrag darf den beantragten Betrag nicht übersteigen.", "betrag");
            double limit = sb == null ? 0 : sb.profil.path("freigabeLimit").asDouble(0);
            if (sb != null && b > limit) {
                throw new ApiFehler(403, "Beträge über " + euro(limit) + " müssen von der Teamleitung freigegeben werden.", "betrag", "FREIGABELIMIT");
            }
            double anspruch = JsWerte.zahl(v.path("daten").path(BETRAGS_TYPEN.get(typ)));
            double erwartet = Double.isNaN(anspruch) || anspruch == 0 ? b : anspruch;
            if (b > erwartet + 0.005 && sb != null && !sb.profil.path("teamleitung").asBoolean(false)) {
                throw new ApiFehler(400, "Der Betrag übersteigt den berechneten Leistungsanspruch von " + euro(erwartet) + ". Kulanzentscheidungen trifft die Teamleitung.",
                        "betrag", "KULANZ");
            }
            if (b < erwartet - 0.005) {
                if (e.begruendung() == null || e.begruendung().strip().length() < 20) {
                    throw new ApiFehler(400, "Bei einer Teilgenehmigung ist eine Begründung (mindestens 20 Zeichen) erforderlich.", "begruendung");
                }
                status = "TEILWEISE_GENEHMIGT";
            }
            // Weniger als beantragt bewilligt: Teilbewilligung (widerspruchsfähig), auch wenn der berechnete Anspruch voll ausgeschöpft ist
            if ("GENEHMIGT".equals(status) && beantragt > 0 && b < beantragt - 0.005) status = "TEILWEISE_GENEHMIGT";
            v.put("betragErstattet", b);
            text = ("TEILWEISE_GENEHMIGT".equals(status) ? "Teilweise genehmigt" : "Genehmigt") + ": " + euro(b);
        }
        Folge r = nachGenehmigung(v, vers.orElse(null), e.zusatz() == null ? json.createObjectNode() : e.zusatz(), e.betrag());
        if (r.status() != null) status = r.status();
        if (r.text() != null) text = r.text();
        v.put("bescheidAm", zeit.heute().toString());
        vorgaenge.statusSetzen(v, status, text, akteur.name());
        if (e.begruendung() != null && !e.begruendung().isEmpty()) {
            ObjectNode letzter = (ObjectNode) v.path("historie").get(v.path("historie").size() - 1);
            letzter.put("text", letzter.path("text").asString() + " – " + e.begruendung().strip());
        }
        repo.speichern(v);
        if (extern) externeBestaetigung(v, kontakt, r.nachricht());
        if (vers.isPresent()) {
            Benutzer b = vers.get();
            String inhalt;
            if (v.has("betragErstattet") && istBetragsTyp(typ)) {
                inhalt = (r.nachricht() != null ? r.nachricht() : "Wir übernehmen " + euro(v.path("betragErstattet").asDouble()) + ".")
                        + ("TEILWEISE_GENEHMIGT".equals(status) ? "\n\nBegründung: " + (e.begruendung() != null && !e.begruendung().isEmpty() ? e.begruendung()
                        : "Die Erstattung richtet sich nach den Satzungsregelungen Ihres Tarifs.") + "\n\nGegen diese Entscheidung können Sie innerhalb eines Monats Widerspruch einlegen." : "");
            } else {
                inhalt = r.nachricht() != null ? r.nachricht() : "Wir freuen uns, Ihnen mitteilen zu können, dass wir Ihren Antrag genehmigt haben.";
            }
            // Jeder Bescheid trägt eine Rechtsbehelfsbelehrung, auch eine volle Genehmigung (z. B. gegen Nebenbestimmungen oder den Leistungsbeginn)
            if (!inhalt.contains("Widerspruch einlegen")) inhalt += "\n\n" + RECHTSBEHELFSBELEHRUNG;
            postfach.nachricht(b, "Entscheidung zu Ihrem Antrag " + v.path("vorgangsnummer").asString(),
                    Postfach.anrede(b) + ",\n\nwir haben Ihren Antrag „" + v.path("titel").asString() + "“ geprüft. " + inhalt
                            + "\n\nMit freundlichen Grüßen\n" + absender,
                    Postfach.Optionen.von("LEISTUNG", "VitaPlus " + zustaendig).zumVorgang(v.path("id").asString()).mitAnhaengen(bescheid(v, 48000)));
        }
    }

    /** Bestätigung an Antragstellende ohne Online-Zugang (E-Mail). */
    private void externeBestaetigung(ObjectNode v, JsonNode an, String nachricht) {
        String email = an.path("email").asString(), name = an.path("name").asString();
        JsonNode d = v.path("daten");
        if ("MITGLIEDSANTRAG".equals(v.path("typ").asString())) {
            String nr = d.path("versichertennummer").asString();
            JsonNode st = stammdaten.daten(nr).orElse(json.createObjectNode());
            StringBuilder familieText = new StringBuilder();
            if (st.path("familie").isArray() && !st.path("familie").isEmpty()) {
                familieText.append("\n\nMitversichert sind ab demselben Tag:");
                for (JsonNode f : st.path("familie")) {
                    familieText.append("\n- ").append(JsWerte.text(f.path("vorname"))).append(' ').append(JsWerte.text(f.path("nachname")))
                            .append(" (Versichertennummer ").append(f.path("versichertennummer").asString()).append(')');
                }
            }
            versand.versenden(Versand.Kanal.EMAIL, email, "Willkommen bei der VitaPlus – Ihre Mitgliedsbestätigung",
                    "Guten Tag " + name + ",\n\nherzlich willkommen! Ihre Mitgliedschaft bei der VitaPlus beginnt am " + Datum.format(d.path("beginn").asString("")) + ".\n\n"
                            + "Ihre Versichertennummer: " + nr + familieText + "\n\n"
                            + "Ihre Gesundheitskarte erhalten Sie in den nächsten Tagen per Post. "
                            + (JsWerte.wahr(d.path("arbeitgeber")) ? "Ihren Arbeitgeber (" + JsWerte.text(d.path("arbeitgeber")) + ") haben wir über den Wechsel informiert. " : "")
                            + "Mit Ihrer Versichertennummer und Ihrem Geburtsdatum können Sie sich jetzt in der Online-Geschäftsstelle registrieren.\n\nIhre VitaPlus",
                    new Versand.Link("Jetzt registrieren", "/registrieren?versichertennummer=" + nr + "&geburtsdatum=" + JsWerte.text(d.path("geburtsdatum"))),
                    null, false);
            return;
        }
        versand.versenden(Versand.Kanal.EMAIL, email, "Ihr Anliegen " + v.path("vorgangsnummer").asString(),
                "Guten Tag " + name + ",\n\n" + (nachricht != null ? nachricht : "wir haben Ihr Anliegen „" + v.path("titel").asString() + "“ bearbeitet.")
                        + "\n\nIhre VitaPlus", null, null, false);
    }

    private Optional<ObjectNode> karte(String id) {
        return karten.finden(id);
    }

    private void karteSpeichern(ObjectNode k) {
        karten.speichern(k);
    }

    private Optional<ObjectNode> pflegeakte(String benutzerId) {
        return bestaende.pflegeakte(benutzerId).map(a -> (ObjectNode) a);
    }

    private void pflegeakteSpeichern(ObjectNode a) {
        bestaende.pflegeakteSpeichern(a);
    }

    /** Angemeldete Personen eines Vorgangs: alle Personen eines Antrags bzw. die eine Person einer Geburtsmeldung */
    private List<ObjectNode> angemeldete(ObjectNode v) {
        JsonNode d = v.path("daten");
        List<String> ids = new java.util.ArrayList<>();
        if (d.path("personen").isArray()) for (JsonNode p : d.path("personen")) ids.add(p.path("familienmitgliedId").asString(""));
        else ids.add(d.path("familienmitgliedId").asString(""));
        return ids.stream().map(familie::finden).flatMap(Optional::stream).toList();
    }

    private void familienmitgliedAktivieren(ObjectNode v, Benutzer vers) {
        for (ObjectNode f : angemeldete(v)) if (!"AKTIV".equals(f.path("status").asString())) personAktivieren(f, vers);
    }

    private void personAktivieren(ObjectNode f, Benutzer vers) {
        f.put("status", "AKTIV");
        String basis = vers.versichertennummer != null ? vers.versichertennummer : "X000000000";
        long anzahl = familie.alle(vers.id).stream().filter(x -> JsWerte.wahr(x.path("versichertennummer"))).count();
        String nr = basis.charAt(0) + String.format("%09d", Long.parseLong(basis.substring(1)) + anzahl + 1);
        f.put("versichertennummer", nr);
        familie.speichern(f);
        if (!List.of("EHEPARTNER", "LEBENSPARTNER").contains(f.path("beziehung").asString()) && Datum.alterAm(f.path("geburtsdatum").asString(), zeit.heute()) < 25) {
            long kinder = familie.alle(vers.id).stream().filter(x -> !List.of("EHEPARTNER", "LEBENSPARTNER").contains(x.path("beziehung").asString())
                    && "AKTIV".equals(x.path("status").asString())).count();
            vers.profil.put("kinderAnzahl", Math.max(vers.profil.path("kinderAnzahl").asInt(0), kinder));
            benutzer.speichern(vers);
        }
        ObjectNode k = json.createObjectNode();
        k.put("id", "k" + f.path("id").asString());
        k.put("benutzerId", vers.id);
        k.put("familienmitgliedId", f.path("id").asString());
        k.put("inhaber", f.path("vorname").asString() + " " + f.path("nachname").asString());
        k.put("kartennummer", "80276 " + nr.substring(1, 6) + " " + nr.substring(6) + "0 " + anzahl);
        k.put("gueltigBis", (zeit.heute().getYear() + 5) + "-12-31");
        k.put("status", "VERSENDET");
        k.put("fotoVorhanden", false);
        // Ein Lichtbild ist erst ab 15 Jahren erforderlich
        k.put("lichtbildErforderlich", Datum.alterAm(f.path("geburtsdatum").asString(), zeit.heute()) >= 15);
        karten.anlegen(k, vers.id, f.path("id").asString());
    }

    private Folge nachGenehmigung(ObjectNode v, Benutzer vers, JsonNode zusatz, Double betrag) {
        ObjectNode d = (ObjectNode) v.path("daten");
        switch (v.path("typ").asString()) {
            case "DATENSCHUTZANFRAGE" -> {
                if (vers == null || !java.util.List.of("AUSKUNFT", "UEBERTRAGBARKEIT").contains(d.path("recht").asString(""))) return Folge.KEINE;
                datenkopie.bereitstellen(vers, v);
                return new Folge(null, "Datenauskunft bereitgestellt (PDF und JSON im Postfach)",
                        "Ihre Datenauskunft haben wir Ihnen als PDF und JSON-Datei in einer eigenen Nachricht ins Postfach gestellt.");
            }
            case "KRANKENGELD" -> {
                // Entgeltbescheinigung von den Versicherten hochgeladen: Werte daraus erfassen
                double brutto = JsWerte.zahl(zusatz.path("brutto")), netto = JsWerte.zahl(zusatz.path("netto"));
                if (vers == null) return Folge.KEINE;
                String bescheid = krankengeld.berechnungSetzen(vers, v, brutto, netto, "Entgeltbescheinigung (eingereicht)");
                return new Folge(null, "Krankengeld bewilligt: " + euro(d.path("berechnung").path("auszahlungTag").asDouble()) + " je Kalendertag (nach Abzügen)", bescheid);
            }
            case "KINDERKRANKENGELD" -> {
                JsonNode r = d.path("berechnung");
                double gezahlt = v.path("betragErstattet").asDouble(0);
                String grundlage = r.path("gedeckelt").asBoolean(false)
                        ? "dem Höchstbetrag von " + euro(r.path("hoechstbetragTag").asDouble()) + " je Tag (" + Fachwerte.KINDERKRANKENGELD_HOECHST_PROZENT_BBG + " % der Beitragsbemessungsgrenze)"
                        : r.path("prozent").asInt(Fachwerte.KINDERKRANKENGELD_PROZENT) + " % Ihres ausgefallenen Nettoarbeitsentgelts von " + euro(r.path("nettoJeTag").asDouble()) + " je Tag";
                return new Folge(null, null, "Wir zahlen Ihnen Kinderkrankengeld für " + d.path("tage").asInt() + (d.path("tage").asInt() == 1 ? " Arbeitstag (" : " Arbeitstage (")
                        + Datum.format(d.path("von").asString()) + " bis " + Datum.format(d.path("bis").asString()) + "): " + euro(gezahlt) + ". Der Tagessatz von "
                        + euro(r.path("tagessatz").asDouble()) + " entspricht " + grundlage + " (§ 45 Abs. 2 SGB V). Den Betrag überweisen wir in den nächsten Tagen; "
                        + "dazu erhalten Sie ein Zahlungsavis.");
            }
            case "ERSATZKARTE" -> {
                karte(d.path("neueKarteId").asString("")).ifPresent(k -> {
                    k.put("status", "VERSENDET");
                    karteSpeichern(k);
                });
                return new Folge("VERSENDET", "Karte produziert und versendet",
                        "Ihre neue Gesundheitskarte ist unterwegs. Bitte aktivieren Sie sie nach Erhalt in der Online-Geschäftsstelle.");
            }
            case "FAMILIENVERSICHERUNG", "GEBURT" -> {
                if (vers == null) return Folge.KEINE;
                // Einzelne Personen eines Antrags kann die Sachbearbeitung mit Begründung ablehnen
                java.util.Map<String, String> abgelehnt = new java.util.LinkedHashMap<>();
                for (JsonNode x : zusatz.path("abgelehnt")) {
                    String grund = x.path("grund").asString("").strip();
                    if (grund.length() < 10) throw new ApiFehler(400, "Bitte begründen Sie jede Ablehnung (mindestens 10 Zeichen).", "zusatz");
                    abgelehnt.put(x.path("familienmitgliedId").asString(""), grund);
                }
                List<ObjectNode> personen = angemeldete(v);
                if (!personen.isEmpty() && personen.stream().allMatch(p -> abgelehnt.containsKey(p.path("id").asString()))) {
                    throw new ApiFehler(400, "Werden alle Personen abgelehnt, lehnen Sie bitte den ganzen Antrag ab.", "zusatz");
                }
                StringBuilder ja = new StringBuilder(), nein = new StringBuilder();
                boolean lichtbild = false;
                for (ObjectNode p : personen) {
                    String name = p.path("vorname").asString() + " " + p.path("nachname").asString();
                    if (abgelehnt.containsKey(p.path("id").asString())) {
                        p.put("status", "ABGELEHNT");
                        p.put("ablehnungsgrund", abgelehnt.get(p.path("id").asString()));
                        familie.speichern(p);
                        nein.append("\n- ").append(name).append(": ").append(abgelehnt.get(p.path("id").asString()));
                        continue;
                    }
                    if (!"AKTIV".equals(p.path("status").asString())) personAktivieren(p, vers);
                    String beginn = p.path("beginn").asString(p.path("geburtsdatum").asString());
                    ja.append("\n- ").append(name).append(" ab ").append(Datum.format(beginn.length() >= 10 ? beginn : zeit.heute().toString()))
                            .append(", Versichertennummer ").append(p.path("versichertennummer").asString());
                    if (Datum.alterAm(p.path("geburtsdatum").asString(), zeit.heute()) >= 15) lichtbild = true;
                }
                String text = "Familienversichert sind:" + ja + "\n\nAuch in der Pflegeversicherung sind sie beitragsfrei mitversichert (§ 25 SGB XI). "
                        + "Die Gesundheitskarte senden wir Ihnen in den nächsten Tagen zu."
                        + (lichtbild ? " Für Personen ab 15 Jahren benötigen wir dafür ein Lichtbild – bitte laden Sie es unter „Gesundheitskarte“ hoch." : "")
                        + (nein.isEmpty() ? "" : "\n\nNicht familienversichert werden kann:" + nein + "\n\nGegen diese Entscheidung können Sie innerhalb eines Monats "
                        + "nach Bekanntgabe Widerspruch einlegen – direkt online in Ihrem Vorgang. Eine eigene Versicherung ist möglich, etwa als freiwilliges Mitglied.");
                return new Folge(nein.isEmpty() ? null : "TEILWEISE_GENEHMIGT", nein.isEmpty() ? null : "Teilweise bewilligt: " + (personen.size() - abgelehnt.size())
                        + " von " + personen.size() + " Personen", text);
            }
            case "NAMENSAENDERUNG" -> {
                if (vers == null) return Folge.KEINE;
                vers.nachname = JsWerte.text(d.path("neuerName"));
                benutzer.speichern(vers);
                // Neue Karte auf den neuen Namen; die bisherige bleibt gültig, bis die neue aktiviert ist
                karten.eigeneKarten(vers.id).stream()
                        .filter(k -> "AKTIV".equals(k.path("status").asString())).findFirst().ifPresent(alt -> {
                            ObjectNode neu = alt.deepCopy();
                            String nummer = alt.path("kartennummer").asString();
                            neu.put("id", Ids.neu("k"));
                            neu.put("inhaber", vers.vollerName());
                            neu.put("kartennummer", nummer.substring(0, Math.min(18, nummer.length())) + Ids.zahl(0, 10));
                            neu.put("gueltigBis", (zeit.heute().getYear() + 5) + "-12-31");
                            neu.put("status", "VERSENDET");
                            neu.put("ersetzt", alt.path("id").asString());
                            neu.remove("sperrgrund");
                            karten.anlegen(neu, vers.id, null);
                        });
                String inhaber = vers.profil.path("bank").path("kontoinhaber").asString(null);
                return new Folge(null, "Name geändert, neue Karte wird automatisch produziert"
                        + (inhaber != null && !inhaber.contains(vers.nachname) ? "; Hinweis: Kontoinhaber weicht ab" : ""), null);
            }
            case "PFLEGEGRAD" -> {
                double grad = JsWerte.zahl(zusatz.path("pflegegrad"));
                if (!(grad >= 1 && grad <= 5)) throw new ApiFehler(400, "Bitte geben Sie den festgestellten Pflegegrad (1–5) laut Gutachten an.", "pflegegrad");
                if (vers == null) return Folge.KEINE;
                Optional<ObjectNode> akte = pflegeakte(vers.id);
                if (akte.isPresent() && grad <= akte.get().path("pflegegrad").asInt()) {
                    throw new ApiFehler(400, "Bei einer Höherstufung muss der neue Pflegegrad über dem bisherigen liegen. Andernfalls lehnen Sie den Antrag ab.", "pflegegrad");
                }
                ObjectNode a = akte.orElseGet(() -> {
                    ObjectNode n = json.createObjectNode();
                    n.put("id", "p" + vers.id);
                    n.put("benutzerId", vers.id);
                    n.put("person", vers.vollerName());
                    // § 33 Abs. 1 SGB XI: Leistungen ab Beginn des Monats der Antragstellung, nicht erst ab der Entscheidung
                    long eingang = v.path("verarbeitung").path("eingang").asLong(0);
                    String antrag = eingang > 0 ? zeit.lokal(eingang) : v.path("erstelltAm").asString(zeit.heute().toString());
                    n.put("seit", antrag.substring(0, 7) + "-01");
                    n.put("leistungsart", JsWerte.wahr(d.path("leistung")) ? JsWerte.text(d.path("leistung")) : "PFLEGEGELD");
                    ArrayNode personen = n.putArray("pflegepersonen");
                    if (JsWerte.wahr(d.path("pflegeperson"))) {
                        personen.addObject().put("name", JsWerte.text(d.path("pflegeperson"))).put("stundenProWoche", 10).put("rentenversichert", false);
                    }
                    n.putObject("entlastungGenutzt");
                    n.putObject("verhinderungKurzzeitGenutzt");
                    return n;
                });
                a.put("pflegegrad", (int) grad);
                pflegeakteSpeichern(a);
                int g = (int) grad;
                return new Folge(null, "Pflegegrad " + g + " festgestellt",
                        "nach dem Gutachten des Medizinischen Dienstes haben wir Pflegegrad " + g + " festgestellt. Die Leistungen erhalten Sie ab dem Monat der Antragstellung.");
            }
            case "ARBEITGEBERWECHSEL" -> {
                if (vers != null) {
                    double brutto = JsWerte.zahl(d.path("brutto"));
                    vers.profil.set("arbeitgeber", d.path("arbeitgeber"));
                    vers.profil.put("bruttoMonat", brutto);
                    vers.profil.put("beschaeftigung", "ANGESTELLT");
                    vers.profil.put("versicherungsart", brutto * 12 > de.vitaplus.regelwerk.Grenzwerte.fuer(zeit.heute()).jahresarbeitsentgeltgrenze() ? "FREIWILLIG" : "PFLICHT");
                    benutzer.speichern(vers);
                }
                return Folge.KEINE;
            }
            case "BESCHAEFTIGUNGSENDE" -> {
                if (vers != null) {
                    vers.profil.remove("arbeitgeber");
                    if ("KEINE".equals(d.path("anschluss").asString())) vers.profil.put("versicherungsart", "FREIWILLIG");
                    benutzer.speichern(vers);
                }
                return Folge.KEINE;
            }
            case "SELBSTSTAENDIGKEIT" -> {
                if (vers != null) {
                    if ("BEGINN".equals(d.path("ereignis").asString()) && "JA".equals(d.path("hauptberuflich").asString())) {
                        vers.profil.put("beschaeftigung", "SELBSTSTAENDIG");
                        vers.profil.put("versicherungsart", "FREIWILLIG");
                        vers.profil.put("bruttoMonat", JsWerte.zahl(d.path("einkommen")));
                    }
                    if ("ENDE".equals(d.path("ereignis").asString())) {
                        vers.profil.put("beschaeftigung", "ANGESTELLT");
                        vers.profil.put("versicherungsart", "PFLICHT");
                    }
                    benutzer.speichern(vers);
                }
                return Folge.KEINE;
            }
            case "STUDIUM" -> {
                if (vers != null && !"ANGESTELLT".equals(vers.profilText("beschaeftigung"))) {
                    vers.profil.put("beschaeftigung", "STUDENT");
                    vers.profil.put("versicherungsart", "STUDENT");
                    benutzer.speichern(vers);
                }
                return Folge.KEINE;
            }
            case "RENTE" -> {
                if (vers != null) {
                    vers.profil.put("beschaeftigung", "RENTNER");
                    vers.profil.put("versicherungsart", JsWerte.wahr(d.path("kvdrVoraussichtlich")) ? "KVDR" : "FREIWILLIG");
                    benutzer.speichern(vers);
                }
                return Folge.KEINE;
            }
            case "KUENDIGUNG" -> {
                String ende = JsWerte.text(d.path("endeZum"));
                if (JsWerte.wahr(d.path("meldungId"))) {
                    // Wechsel im Meldeverfahren: Das Ende bestätigt die VitaPlus, sobald die neue Kasse die Aufnahme meldet
                    String kasse = JsWerte.text(d.path("neueKasse"));
                    return new Folge(null, "Wechsel zur " + kasse + " im Meldeverfahren",
                            "Ihr Wechsel zur " + kasse + " (Demo) läuft im elektronischen Meldeverfahren. Sobald die neue Kasse Ihre Aufnahme meldet, bestätigen wir "
                                    + "das Ende Ihrer Mitgliedschaft zum " + Datum.format(ende) + ". Den Stand sehen Sie unter „Meine Versicherung“.");
                }
                // Ohne neue gesetzliche Mitgliedschaft wirksam nur mit Nachweis der anderweitigen Absicherung (§ 175 Abs. 4 SGB V):
                // ohne Nachweis endet die Mitgliedschaft (noch) nicht – läuft die Frist ab, wird die Kündigung unwirksam (Verarbeitung)
                boolean nachweisNoetig = JsWerte.wahr(d.path("nachweisBis"));
                boolean nachweisDa = v.path("anhaenge").isArray() && !v.path("anhaenge").isEmpty();
                if (vers != null && (!nachweisNoetig || nachweisDa)) {
                    vers.profil.set("mitgliedBis", d.path("endeZum"));
                    benutzer.speichern(vers);
                }
                if (nachweisNoetig && !nachweisDa) d.put("nachweisOffen", true);
                else d.remove("nachweisOffen");
                return new Folge(null, "Kündigung bestätigt zum " + ende + (nachweisNoetig && !nachweisDa ? " (wirksam nur mit Nachweis)" : ""),
                        "wir bestätigen das Ende Ihrer Mitgliedschaft zum " + Datum.format(ende) + "."
                                + (nachweisNoetig && !nachweisDa ? " Wirksam wird die Kündigung nur, wenn Sie uns bis " + Datum.format(JsWerte.text(d.path("nachweisBis")))
                                + " Ihre Anschlussversicherung nachweisen – laden Sie den Nachweis einfach in diesem Vorgang hoch. Ohne Nachweis besteht Ihre Mitgliedschaft fort."
                                : nachweisNoetig ? " Ihren Nachweis der Anschlussversicherung haben wir erhalten." : "") + " Schade, dass Sie gehen!");
            }
            case "EINKOMMEN" -> {
                if (vers != null) {
                    vers.profil.put("bruttoMonat", JsWerte.zahl(d.path("einkommen")));
                    benutzer.speichern(vers);
                }
                return new Folge(null, "Beitrag neu festgesetzt", null);
            }
            case "STEUERBESCHEID" -> {
                if (vers != null) {
                    vers.profil.put("bruttoMonat", Math.floor(JsWerte.zahl(d.path("einkuenfte")) / 12 * 100 + 0.5) / 100);
                    benutzer.speichern(vers);
                }
                return new Folge(null, "Beitrag auf Grundlage des Steuerbescheids festgesetzt", null);
            }
            case "STAMMDATEN_KORREKTUR" -> {
                if (vers != null) {
                    String feld = d.path("feld").asString(), richtig = JsWerte.text(d.path("richtig"));
                    if ("GEBURTSORT".equals(feld)) vers.profil.put("geburtsort", richtig);
                    if ("GEBURTSNAME".equals(feld)) vers.profil.put("geburtsname", richtig);
                    if ("GEBURTSDATUM".equals(feld)) {
                        String[] t = richtig.split("\\.");
                        vers.geburtsdatum = LocalDate.parse(t[2] + "-" + t[1] + "-" + t[0]);
                    }
                    benutzer.speichern(vers);
                }
                return new Folge(null, "Stammdaten korrigiert", null);
            }
            case "STAATSANGEHOERIGKEIT" -> {
                if (vers != null) {
                    vers.profil.set("staatsangehoerigkeit", d.path("staatsangehoerigkeit"));
                    benutzer.speichern(vers);
                }
                return Folge.KEINE;
            }
            case "WIDERSPRUCH" -> {
                Optional<ObjectNode> bezug = v.hasNonNull("bezugVorgangId") ? repo.eigener(v.path("bezugVorgangId").asString(), v.path("benutzerId").asString())
                        : Optional.empty();
                bezug.ifPresent(bz -> {
                    if ("AUSGEZAHLT".equals(bz.path("status").asString()) && !bz.hasNonNull("betragAusgezahlt")) {
                        bz.put("betragAusgezahlt", bz.path("betragErstattet").asDouble(0));
                    }
                    if (istBetragsTyp(bz.path("typ").asString()) && bz.path("betragBeantragt").asDouble(0) > 0) {
                        double z = JsWerte.zahl(zusatz.path("betrag"));
                        bz.put("betragErstattet", Double.isNaN(z) || z == 0 ? bz.path("betragBeantragt").asDouble() : z);
                    }
                    // Nachzahlung über den regulären Zahllauf
                    if (bz.path("betragErstattet").asDouble(0) > bz.path("betragAusgezahlt").asDouble(0)) {
                        ObjectNode p = bz.putObject("verarbeitung");
                        p.put("eingang", zeit.jetzt().toEpochMilli());
                        p.put("spur", "DUNKEL");
                    }
                    bz.remove("ablehnungsgrund");
                    vorgaenge.statusSetzen(bz, "GENEHMIGT", "Abhilfe im Widerspruchsverfahren", "Widerspruchsstelle");
                    repo.speichern(bz);
                });
                return new Folge(null, "Dem Widerspruch wurde abgeholfen", "Ihrem Widerspruch geben wir statt. Der ursprüngliche Vorgang "
                        + bezug.map(bz -> bz.path("vorgangsnummer").asString()).orElse("") + " wurde entsprechend geändert.");
            }
            case "ENTLASTUNGSBETRAG" -> {
                if (vers != null) pflegeakte(vers.id).ifPresent(a -> {
                    String monat = d.path("monat").asString();
                    ObjectNode genutzt = a.path("entlastungGenutzt").isObject() ? (ObjectNode) a.path("entlastungGenutzt") : a.putObject("entlastungGenutzt");
                    genutzt.put(monat, genutzt.path(monat).asDouble(0) + (betrag == null ? 0 : betrag));
                    pflegeakteSpeichern(a);
                });
                return Folge.KEINE;
            }
            case "VERHINDERUNGSPFLEGE", "KURZZEITPFLEGE" -> {
                if (vers != null) pflegeakte(vers.id).ifPresent(a -> {
                    String jahr = JsWerte.text(d.path("von")).substring(0, 4);
                    ObjectNode genutzt = a.path("verhinderungKurzzeitGenutzt").isObject() ? (ObjectNode) a.path("verhinderungKurzzeitGenutzt")
                            : a.putObject("verhinderungKurzzeitGenutzt");
                    genutzt.put(jahr, genutzt.path(jahr).asDouble(0) + (betrag == null ? 0 : betrag));
                    pflegeakteSpeichern(a);
                });
                return Folge.KEINE;
            }
            case "ZUZAHLUNGSBEFREIUNG" -> {
                return new Folge(null, null, "wir befreien Sie für " + JsWerte.text(d.path("jahr")) + " von weiteren Zuzahlungen. Ihren Befreiungsausweis finden Sie als Anhang.");
            }
            case "FAMILIE_FRAGEBOGEN" -> {
                if (JsWerte.wahr(d.path("voraussetzungEntfallen"))) {
                    familie.finden(d.path("familienmitgliedId").asString("")).ifPresent(f -> {
                        f.put("status", "BEENDET");
                        f.put("abgemeldetAm", zeit.heute().withDayOfMonth(1).plusMonths(1).minusDays(1).toString());
                        familie.speichern(f);
                        ereignisse.publishEvent(new de.vitaplus.familie.FamilienversicherungBeendet(f.path("id").asString(), f.path("abgemeldetAm").asString()));
                    });
                    return new Folge(null, "Familienversicherung beendet (Voraussetzungen entfallen)",
                            "nach Prüfung Ihrer Angaben endet die Familienversicherung zum Monatsende. Wir beraten Sie gern zu einer eigenen Versicherung.");
                }
                return new Folge(null, "Familienversicherung besteht fort", null);
            }
            case "BESTANDSPRUEFUNG_FAMILIE" -> {
                // Fragebogen mit Brief-PIN: Familienversicherung der Personen beenden, deren Voraussetzungen entfallen sind
                java.util.List<String> beendet = new java.util.ArrayList<>();
                String ende = zeit.heute().withDayOfMonth(1).plusMonths(1).minusDays(1).toString();
                for (JsonNode p : d.path("auswertung").path("personen")) {
                    if (!"NICHT_MOEGLICH".equals(p.path("einstufung").asString())) continue;
                    familie.finden(p.path("id").asString("")).filter(f -> "AKTIV".equals(f.path("status").asString())).ifPresent(f -> {
                        f.put("status", "BEENDET");
                        f.put("abgemeldetAm", ende);
                        f.put("endeGrund", "Ende nach Bestandsprüfung (Voraussetzungen entfallen)");
                        familie.speichern(f);
                        ereignisse.publishEvent(new de.vitaplus.familie.FamilienversicherungBeendet(f.path("id").asString(), ende));
                        beendet.add(f.path("vorname").asString() + " " + f.path("nachname").asString());
                    });
                }
                if (beendet.isEmpty()) return new Folge(null, "Familienversicherung besteht fort", null);
                return new Folge(null, "Familienversicherung beendet: " + String.join(", ", beendet),
                        "nach Prüfung Ihrer Angaben endet die Familienversicherung von " + String.join(", ", beendet) + " zum Monatsende (§ 10 SGB V). "
                                + "Wir bieten eine eigene Versicherung an und beraten Sie gern.");
            }
            case "MITGLIEDSANTRAG" -> {
                return mitgliedAnlegen(d);
            }
            case "TODESFALL" -> {
                if (JsWerte.wahr(d.path("verstorbenerBenutzerId"))) {
                    benutzer.nachId(d.path("verstorbenerBenutzerId").asString()).ifPresent(t -> {
                        t.profil.set("mitgliedBis", d.path("sterbedatum"));
                        t.konto = "GELOESCHT";
                        benutzer.speichern(t);
                        sitzungen.alleEntfernenFuer(t.id);
                    });
                }
                return new Folge(null, "Todesfall erfasst, Mitgliedschaft beendet",
                        "unser herzliches Beileid. Wir haben die Mitgliedschaft beendet. Zu Sterbegeld-Ansprüchen und offenen Erstattungen melden wir uns gesondert bei Ihnen.");
            }
            case "DIGA" -> {
                String code = "VP" + Ids.zufall(8).toUpperCase(Locale.ROOT);
                d.put("freischaltcode", code);
                return new Folge(null, null, "Ihr Freischaltcode für " + JsWerte.text(d.path("digaName")) + " lautet: " + code);
            }
            case "RATENZAHLUNG" -> {
                return new Folge(null, null, "wir sind mit der Zahlung in " + d.path("raten").size() + " Raten zu je " + euro(d.path("rate").asDouble())
                        + " einverstanden. Bitte halten Sie die Termine ein, sonst wird der Gesamtbetrag sofort fällig.");
            }
            default -> {
                return Folge.KEINE;
            }
        }
    }

    private static final Pattern HAUSNUMMER = Pattern.compile("^(.*?)\\s+(\\d+\\s*[a-zA-Z]?)$");

    /** Neues Mitglied: Stammdatensatz mit Versichertennummer anlegen, damit die Registrierung möglich wird. */
    private Folge mitgliedAnlegen(ObjectNode d) {
        String nachname = JsWerte.wahr(d.path("nachname")) ? JsWerte.text(d.path("nachname")) : "X";
        String nr = neueVersichertennummer(nachname);
        String strasseRoh = JsWerte.wahr(d.path("strasse")) ? JsWerte.text(d.path("strasse")) : "";
        Matcher m = HAUSNUMMER.matcher(strasseRoh);
        String strasse = m.matches() ? m.group(1) : strasseRoh;
        String hausnummer = m.matches() ? m.group(2) : "";
        ObjectNode st = json.createObjectNode();
        st.put("versichertennummer", nr);
        st.set("vorname", d.path("vorname"));
        st.set("nachname", d.path("nachname"));
        st.set("geburtsdatum", d.path("geburtsdatum"));
        st.put("tarif", JsWerte.wahr(d.path("tarif")) ? JsWerte.text(d.path("tarif")) : "BASIS");
        String status = d.path("status").asString("");
        st.put("beschaeftigung", List.of("ANGESTELLT", "STUDENT", "SELBSTSTAENDIG", "RENTNER").contains(status) ? status : "ANGESTELLT");
        st.putObject("adresse").put("strasse", strasse).put("hausnummer", hausnummer).put("plz", JsWerte.text(d.path("plz"))).put("ort", JsWerte.text(d.path("ort")))
                .put("land", "Deutschland");
        st.put("registriert", false);
        for (String f : List.of("anrede", "email", "telefon", "arbeitgeber")) if (d.has(f)) st.set(f, d.get(f));
        st.set("mitgliedSeit", d.path("beginn"));
        double brutto = JsWerte.zahl(d.path("brutto"));
        if (!Double.isNaN(brutto) && brutto != 0) st.put("bruttoMonat", brutto);
        ArrayNode fam = st.putArray("familie");
        if (JsWerte.wahr(d.path("familieMitversichern")) && d.path("familie").isArray()) {
            int i = 0;
            for (JsonNode f : d.path("familie")) {
                ObjectNode n = fam.addObject();
                for (String feld : List.of("vorname", "nachname", "geburtsdatum", "beziehung")) if (f.has(feld)) n.set(feld, f.get(feld));
                n.put("versichertennummer", nr.charAt(0) + String.format("%09d", Long.parseLong(nr.substring(1)) + ++i));
            }
        }
        stammdaten.anlegen(nr, LocalDate.parse(JsWerte.text(d.path("geburtsdatum"))), st);
        d.put("versichertennummer", nr);
        return new Folge(null, "Mitgliedschaft zum " + Datum.format(JsWerte.text(d.path("beginn"))) + " angelegt, Versichertennummer " + nr, null);
    }

    private String neueVersichertennummer(String nachname) {
        String buchstaben = Normalizer.normalize(nachname, Normalizer.Form.NFD).replaceAll("[^A-Za-z]", "");
        String b = buchstaben.isEmpty() ? "X" : buchstaben.substring(0, 1).toUpperCase(Locale.ROOT);
        String nr;
        do {
            nr = b + (100000000 + Ids.zahl(0, 899999990));
        } while (stammdaten.vorhanden(nr) || benutzer.versichertennummerVergeben(nr));
        return nr;
    }

    private void folgenAblehnung(ObjectNode v) {
        String typ = v.path("typ").asString();
        if ("FAMILIENVERSICHERUNG".equals(typ) || "GEBURT".equals(typ)) {
            angemeldete(v).forEach(f -> {
                f.put("status", "ABGELEHNT");
                familie.speichern(f);
            });
        }
        if ("ERSATZKARTE".equals(typ)) {
            karten.loeschen(v.path("daten").path("neueKarteId").asString(""));
        }
    }
}
