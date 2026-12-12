package de.vitaplus.bearbeitung;

import static de.vitaplus.gemeinsam.JsWerte.euro;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import de.vitaplus.bearbeitung.internal.SachbearbeitungController;
import de.vitaplus.bearbeitung.internal.Entscheidungen;
import de.vitaplus.regelwerk.Fachwerte;
import de.vitaplus.bearbeitung.internal.Entscheidungen.Akteur;
import de.vitaplus.bearbeitung.internal.Entscheidungen.Entscheidung;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.formulare.Formularkatalog;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.NachrichtRepository;
import de.vitaplus.kommunikation.Postfach;
import de.vitaplus.vorgaenge.VorgangRepository;
import de.vitaplus.vorgaenge.Vorgaenge;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Maschinelle Weiterverarbeitung online eingegangener Anliegen und zeitgesteuerte Übergänge. Es gibt keinen Dauer-Timer: Fälliges wird bei eingehenden Anfragen
 * nachgeholt, damit Server und Datenbank schlafen können.
 *
 * <p>Spur DUNKEL: regelbasierte Entscheidung ohne menschliche Prüfung. Spur SACHBEARBEITUNG: das zuständige Team übernimmt,
 * stellt ggf. eine Rückfrage und entscheidet. Manuell übernommene Vorgänge bleiben unberührt.
 */
@Service
public class Verarbeitung {

    private static final Logger LOG = LoggerFactory.getLogger(Verarbeitung.class);

    // Sekunden nach Eingang bzw. letzter Statusänderung
    static final long DUNKEL_ENTSCHEIDUNG = 45;
    static final long ZUWEISUNG = 40;
    static final long SACHBEARBEITUNG_ENTSCHEIDUNG = 150;
    static final long NACH_NACHREICHUNG = 60;
    static final long AUSZAHLUNG = 90;
    static final long NACHRICHT_ANTWORT = 120;
    /** Höchstens so oft (Millisekunden) wird bei eingehenden Anfragen nachgeholt. */
    private static final long NACHHOLEN_ABSTAND = 2000;
    private static final long SPERRE = 0x5650_4245L;

    private static final List<String> AUSZAHLUNGS_TYPEN = List.of("KOSTENERSTATTUNG", "BONUS_AUSZAHLUNG", "FAHRKOSTEN", "VERHINDERUNGSPFLEGE",
            "ENTLASTUNGSBETRAG", "ZUZAHLUNGSBEFREIUNG", "KUENSTLICHE_BEFRUCHTUNG", "KINDERKRANKENGELD");

    /** Team → Sachbearbeiter-Kennung, an die das Team neue Vorgänge verteilt. */
    static final Map<String, String> TEAM_ZUWEISUNG = Map.of("Leistungen", "s1", "Mitgliedschaft & Beiträge", "s3", "Pflegekasse", "s4",
            "Beschwerdemanagement", "s2", "Widerspruchsstelle", "s2", "Datenschutz", "s2", "Kundenservice", "s1");

    private static final Map<String, String> ANTWORT_TEAM = Map.of("ALLGEMEIN", "Kundenservice", "LEISTUNG", "Leistungen", "BEITRAG",
            "Mitgliedschaft & Beiträge", "MITGLIEDSCHAFT", "Mitgliedschaft & Beiträge", "BONUS", "Bonusprogramm", "BESCHWERDE", "Beschwerdemanagement");

    private static final Map<String, String> ANTWORT_TEXT = Map.of(
            "ALLGEMEIN", "vielen Dank für Ihre Nachricht. Gern helfen wir Ihnen weiter. Viele Anliegen können Sie direkt in der Online-Geschäftsstelle erledigen – zum Beispiel Bescheinigungen herunterladen, Daten ändern oder Anträge stellen. Sollte Ihre Frage damit nicht beantwortet sein, rufen wir Sie gern zurück.",
            "LEISTUNG", "vielen Dank für Ihre Anfrage zu unseren Leistungen. Den aktuellen Umfang je Tarif finden Sie unter „Leistungen A–Z“. Für eine Kostenübernahme reichen Sie bitte den Antrag bzw. die Rechnung online ein – wir prüfen dann den konkreten Anspruch.",
            "BEITRAG", "vielen Dank für Ihre Anfrage zu Ihren Beiträgen. Der allgemeine Beitragssatz beträgt 14,6 %, unser Zusatzbeitrag 2,49 %. Ihren persönlichen Beitrag, Zahlungen und Bescheinigungen finden Sie jederzeit unter „Beiträge“.",
            "MITGLIEDSCHAFT", "vielen Dank für Ihre Nachricht zu Ihrer Mitgliedschaft. Änderungen Ihrer Lebenssituation (neuer Arbeitgeber, Studium, Rente) melden Sie am schnellsten über das Antragscenter. Ihre Versicherungszeiten sehen Sie unter „Meine Versicherung“.",
            "BONUS", "vielen Dank für Ihre Nachricht zum Bonusprogramm. Eingereichte Maßnahmen prüfen wir innerhalb weniger Tage. Ab 500 bestätigten Punkten können Sie Ihre Prämie anfordern.",
            "BESCHWERDE", "vielen Dank, dass Sie uns Ihre Kritik mitteilen. Es tut uns leid, dass Sie unzufrieden sind. Wir haben den Sachverhalt geprüft und mit den beteiligten Kolleginnen und Kollegen besprochen. Ihr Hinweis hilft uns, besser zu werden.");

    private static final Map<String, String> STATUS_TEXT = Map.of("ENTWURF", "Entwurf", "EINGEREICHT", "Eingereicht", "IN_BEARBEITUNG", "In Bearbeitung",
            "RUECKFRAGE", "Rückfrage", "GENEHMIGT", "Genehmigt", "TEILWEISE_GENEHMIGT", "Teilweise genehmigt", "ABGELEHNT", "Abgelehnt",
            "AUSGEZAHLT", "Ausgezahlt", "VERSENDET", "Versendet", "STORNIERT", "Storniert");

    private static final Pattern FREIWILLIGE_UNTERLAGEN = Pattern.compile("^(Weitere )?Unterlagen$|sofern vorhanden");

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;
    private final VorgangRepository repo;
    private final Vorgaenge vorgaenge;
    private final Entscheidungen entscheidungen;
    private final BenutzerRepository benutzer;
    private final NachrichtRepository nachrichten;
    private final Postfach postfach;
    private final Formularkatalog katalog;
    private final TransactionTemplate eigeneTransaktion;
    private final de.vitaplus.versicherung.Bestaende bestaende;
    private final de.vitaplus.versicherung.Gesundheitskarten karten;
    private final de.vitaplus.gesundheit.Gesundheitsangebote angebote;
    private final de.vitaplus.kommunikation.Benachrichtigungen benachrichtigungen;
    private final de.vitaplus.kommunikation.Versand versand;
    /** Letzter Durchlauf je Mandant (Schema). */
    private final java.util.Map<String, AtomicLong> zuletzt = new java.util.concurrent.ConcurrentHashMap<>();

    public Verarbeitung(JdbcClient jdbc, JsonMapper json, Zeit zeit, VorgangRepository repo, Vorgaenge vorgaenge, Entscheidungen entscheidungen,
                        BenutzerRepository benutzer, NachrichtRepository nachrichten, Postfach postfach, Formularkatalog katalog,
                        PlatformTransactionManager transaktionen, de.vitaplus.versicherung.Bestaende bestaende,
                        de.vitaplus.versicherung.Gesundheitskarten karten, de.vitaplus.gesundheit.Gesundheitsangebote angebote,
                        de.vitaplus.kommunikation.Benachrichtigungen benachrichtigungen, de.vitaplus.kommunikation.Versand versand) {
        this.versand = versand;
        this.bestaende = bestaende;
        this.karten = karten;
        this.angebote = angebote;
        this.benachrichtigungen = benachrichtigungen;
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
        this.repo = repo;
        this.vorgaenge = vorgaenge;
        this.entscheidungen = entscheidungen;
        this.benutzer = benutzer;
        this.nachrichten = nachrichten;
        this.postfach = postfach;
        this.katalog = katalog;
        this.eigeneTransaktion = new TransactionTemplate(transaktionen);
        this.eigeneTransaktion.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Nach der Zugangsprüfung jeder Anfrage (Modul zugang): Fälliges nachholen */
    @org.springframework.context.event.EventListener
    public void anfrageZugelassen(de.vitaplus.zugang.AnfrageZugelassen ereignis) {
        nachholen();
    }

    /** Bei eingehenden Anfragen: Fälliges nachholen (höchstens alle zwei Sekunden, nie gleichzeitig). Fehler brechen die Anfrage nicht ab. */
    public void nachholen() {
        long jetzt = System.currentTimeMillis();
        AtomicLong letzter = zuletzt.computeIfAbsent(de.vitaplus.gemeinsam.Mandant.aktuellesSchema(), s -> new AtomicLong());
        long vorher = letzter.get();
        if (jetzt - vorher < NACHHOLEN_ABSTAND || !letzter.compareAndSet(vorher, jetzt)) return;
        try {
            eigeneTransaktion.executeWithoutResult(s -> {
                if (Boolean.TRUE.equals(jdbc.sql("select pg_try_advisory_xact_lock(?, hashtext(current_schema()))").param((int) SPERRE).query(Boolean.class).single())) durchlauf();
            });
        } catch (RuntimeException e) {
            LOG.warn("Hintergrundverarbeitung fehlgeschlagen", e);
        }
    }

    /** Nach einem Sprung der Demo-Zeit: Fälliges sofort nachholen (ohne den Mindestabstand von {@link #nachholen()}). */
    public void sofortNachholen() {
        eigeneTransaktion.executeWithoutResult(s -> {
            jdbc.sql("select 1 from (select pg_advisory_xact_lock(?, hashtext(current_schema()))) s").param((int) SPERRE).query(Integer.class).single();
            durchlauf();
        });
    }

    /** Ein Durchlauf: zeitgesteuerte Übergänge, dann die Weiterverarbeitung. */
    void durchlauf() {
        zeitgesteuerteUebergaenge();
        hintergrundverarbeitung();
    }

    /** Zeitraffer der Demo: lässt die Verarbeitung so laufen, als wäre viermal eine Stunde vergangen. Liefert die Zahl der Schritte mit Statuswechsel. */
    public int zeitraffer() {
        zeitrafferLaeuft.set(true);
        try {
            return zeitrafferAusfuehren();
        } finally {
            zeitrafferLaeuft.remove();
        }
    }

    private int zeitrafferAusfuehren() {
        Integer schritte = eigeneTransaktion.execute(s -> {
            jdbc.sql("select 1 from (select pg_advisory_xact_lock(?, hashtext(current_schema()))) s").param((int) SPERRE).query(Integer.class).single();
            long stunde = 3600 * 1000L;
            int n = 0;
            for (int i = 0; i < 4; i++) {
                for (ObjectNode v : inVerarbeitung()) {
                    ObjectNode p = (ObjectNode) v.path("verarbeitung");
                    if (p.path("manuell").asBoolean(false)) continue;
                    p.put("eingang", p.path("eingang").asLong() - stunde);
                    v.put("geaendertAm", zeit.lokal(zeit.millis(v.path("geaendertAm").asString()) - stunde));
                    repo.speichern(v);
                }
                // Noch unbeantwortete Nachrichten altern mit, damit das Service-Team antwortet
                for (ObjectNode m : nachrichten.unbeantwortet()) {
                    m.put("datum", zeit.lokal(zeit.millis(m.path("datum").asString()) - stunde));
                    nachrichten.speichern(m);
                }
                String vorher = statusStand();
                durchlauf();
                if (!vorher.equals(statusStand())) n++;
            }
            return n;
        });
        return schritte == null ? 0 : schritte;
    }

    private String statusStand() {
        return repo.statusStand();
    }

    private List<ObjectNode> inVerarbeitung() {
        return repo.inVerarbeitung();
    }

    private double alterSek(String lokal) {
        return (zeit.jetzt().toEpochMilli() - zeit.millis(lokal)) / 1000.0;
    }

    // ------------------------------------------------------------------ Zeitgesteuerte Übergänge

    void zeitgesteuerteUebergaenge() {
        List<ObjectNode> genehmigt = repo.genehmigtMitErstattung();
        for (ObjectNode v : genehmigt) {
            if (!AUSZAHLUNGS_TYPEN.contains(v.path("typ").asString())) continue;
            if (zahllauf(v)) continue;
            if (v.has("verarbeitung")) continue;
            if (alterSek(v.path("geaendertAm").asString()) >= 2 * 86400) {
                vorgaenge.statusSetzen(v, "AUSGEZAHLT", euro(v.path("betragErstattet").asDouble()) + " überwiesen", "System");
                repo.speichern(v);
            }
        }
        // Bonusmaßnahmen mit Nachweis werden nach zwei Tagen bestätigt, vergangene Termine gelten als durchgeführt
        angebote.zeitgesteuert(zeit.lokal(zeit.jetzt().toEpochMilli() - 2L * 86400 * 1000), zeit.heute());
        // Abgelaufene Gesundheitskarten
        karten.abgelaufeneMarkieren(zeit.heute());
        // Löschkonzept: Nachrichten im Papierkorb werden nach 30 Tagen endgültig entfernt
        nachrichten.papierkorbAufraeumen(zeit.lokal(zeit.jetzt().toEpochMilli() - 30L * 86400 * 1000));
        // Rückfragen mit abgelaufener Frist werden erinnert (einmalig)
        List<ObjectNode> rueckfragen = repo.mitStatus("RUECKFRAGE");
        for (ObjectNode v : rueckfragen) {
            String frist = v.path("rueckfrageFrist").asString("");
            if (frist.isEmpty() || !Datum.parse(frist).isBefore(zeit.heute()) || JsWerte.wahr(v.path("daten").path("erinnert"))) continue;
            ((ObjectNode) v.path("daten")).put("erinnert", true);
            repo.speichern(v);
            benachrichtigungen.einmalig("bn" + v.path("id").asString() + "e", v.path("benutzerId").asString(), "FRIST", "Frist abgelaufen",
                    "Die Frist für Ihre Unterlagen zu " + v.path("vorgangsnummer").asString() + " ist abgelaufen. Bitte reichen Sie diese umgehend nach.",
                    "/vorgaenge/" + v.path("id").asString());
        }
        kuendigungenOhneNachweis();
    }

    /**
     * Kündigung ohne neue gesetzliche Mitgliedschaft (§ 175 Abs. 4 SGB V): wirksam nur, wenn die anderweitige Absicherung bis zum
     * Ende der Kündigungsfrist nachgewiesen ist. Ohne Nachweis bis {@code nachweisBis} ist sie unwirksam, die Mitgliedschaft besteht fort.
     */
    private void kuendigungenOhneNachweis() {
        for (ObjectNode v : repo.vomTyp("KUENDIGUNG")) {
            JsonNode d = v.path("daten");
            String bis = d.path("nachweisBis").asString("");
            if (bis.isEmpty() || JsWerte.wahr(d.path("meldungId")) || JsWerte.wahr(d.path("unwirksam"))) continue;
            if (List.of("ABGELEHNT", "STORNIERT", "ENTWURF").contains(v.path("status").asString())) continue;
            if (v.path("anhaenge").isArray() && !v.path("anhaenge").isEmpty()) continue;
            if (!Datum.parse(bis).isBefore(zeit.heute())) continue;
            ((ObjectNode) d).put("unwirksam", true);
            ((ObjectNode) d).remove("nachweisOffen");
            vorgaenge.statusSetzen(v, "ABGELEHNT", "Kündigung unwirksam: keine anderweitige Absicherung bis " + Datum.format(bis) + " nachgewiesen", "System");
            repo.speichern(v);
            benutzer.nachId(v.path("benutzerId").asString()).ifPresent(b -> {
                String ende = d.path("endeZum").asString("");
                if (ende.equals(b.profilText("mitgliedBis"))) {
                    b.profil.remove("mitgliedBis");
                    benutzer.speichern(b);
                }
                String betreff = "Ihre Mitgliedschaft bei der VitaPlus besteht fort";
                String text = Postfach.anrede(b) + ",\n\nSie haben Ihre Mitgliedschaft " + (ende.isEmpty() ? "" : "zum " + Datum.format(ende) + " ")
                        + "gekündigt, ohne in eine andere gesetzliche Krankenkasse zu wechseln. Wirksam wird eine solche Kündigung nur, wenn Sie uns bis zum "
                        + Datum.format(bis) + " nachweisen, dass Sie anderweitig abgesichert sind (z. B. private Krankenversicherung). "
                        + "Dieser Nachweis liegt uns nicht vor. Ihre Kündigung ist daher unwirksam und Ihre Mitgliedschaft bei der VitaPlus besteht unverändert fort.\n\n"
                        + "Gegen diese Entscheidung können Sie innerhalb eines Monats nach Bekanntgabe Widerspruch einlegen – direkt online in Ihrem Vorgang.\n\n"
                        + "Mit freundlichen Grüßen\nIhre VitaPlus";
                postfach.nachricht(b, betreff, text, Postfach.Optionen.von("MITGLIEDSCHAFT", "VitaPlus Mitgliedschaft").zumVorgang(v.path("id").asString()));
                JsonNode a = b.profil.path("adresse");
                String anschrift = (b.vorname + " " + b.nachname + ", " + a.path("strasse").asString("") + " " + a.path("hausnummer").asString("") + ", "
                        + a.path("plz").asString("") + " " + a.path("ort").asString("")).replaceAll("\\s+,", ",");
                versand.versenden(de.vitaplus.kommunikation.Versand.Kanal.BRIEF, anschrift, betreff, text, null, b.id, false);
            });
        }
    }

    /** Zahllauf: genehmigte Erstattungen aus dem Online-Kanal werden zeitnah überwiesen (Zahlungsavis im Postfach). */
    boolean zahllauf(ObjectNode v) {
        if (!v.has("verarbeitung")) return false;
        if (alterSek(v.path("geaendertAm").asString()) < AUSZAHLUNG) return false;
        Optional<Benutzer> vers = benutzer.nachId(v.path("benutzerId").asString());
        String iban = vers.map(b -> b.profil.path("bank").path("iban").asString(null)).orElse(null);
        String konto = iban != null && iban.length() >= 4 ? iban.substring(0, 4) + " •••• " + iban.substring(iban.length() - 4) : "Ihr hinterlegtes Konto";
        double erstattet = v.path("betragErstattet").asDouble(0), ausgezahlt = v.path("betragAusgezahlt").asDouble(0);
        double betrag = Math.max(0, erstattet - ausgezahlt);
        boolean nachzahlung = ausgezahlt > 0;
        v.put("betragAusgezahlt", erstattet);
        vorgaenge.statusSetzen(v, "AUSGEZAHLT", euro(betrag) + " " + (nachzahlung ? "nachgezahlt" : "überwiesen"), "Zahllauf");
        repo.speichern(v);
        vers.ifPresent(b -> postfach.nachricht(b, "Zahlungsavis zu " + v.path("vorgangsnummer").asString(),
                Postfach.anrede(b) + ",\n\nwir haben heute " + euro(betrag) + (nachzahlung ? " (Nachzahlung nach Ihrem Widerspruch)" : "") + " auf " + konto
                        + " überwiesen.\nVerwendungszweck: " + v.path("vorgangsnummer").asString() + " " + v.path("titel").asString()
                        + "\n\nDie Gutschrift erfolgt je nach Bank innerhalb von 1–2 Werktagen.\n\nIhre VitaPlus",
                Postfach.Optionen.von("LEISTUNG", "VitaPlus Zahlungsverkehr").zumVorgang(v.path("id").asString())));
        return true;
    }

    // ------------------------------------------------------------------ Hintergrundverarbeitung

    void hintergrundverarbeitung() {
        nachrichtenBeantworten();
        long jetzt = zeit.jetzt().toEpochMilli();
        for (ObjectNode v : inVerarbeitung()) {
            ObjectNode p = (ObjectNode) v.path("verarbeitung");
            if (p.path("manuell").asBoolean(false)) continue;
            double seitAenderung = alterSek(v.path("geaendertAm").asString());
            double seitEingang = (jetzt - p.path("eingang").asLong()) / 1000.0;
            String status = v.path("status").asString();
            String spur = p.path("spur").asString();
            try {
                // Die Sachbearbeitung arbeitet nur in der Servicezeit (Arbeitstage 8–20 Uhr im Bundesland der versicherten Person);
                // die maschinelle Dunkelverarbeitung läuft immer
                boolean personell = !"DUNKEL".equals(spur);
                if (personell && !servicezeit(v)) continue;
                if ("EINGEREICHT".equals(status)) {
                    if ("DUNKEL".equals(spur) && seitEingang >= DUNKEL_ENTSCHEIDUNG) automatischEntscheiden(v, "DUNKEL");
                    else if ("SACHBEARBEITUNG".equals(spur) && seitEingang >= ZUWEISUNG) zuweisen(v);
                } else if ("IN_BEARBEITUNG".equals(status)) {
                    JsonNode h = v.path("historie");
                    boolean nachgereicht = !h.isEmpty() && h.get(h.size() - 1).path("text").asString("").startsWith("Unterlagen nachgereicht");
                    long wartezeit = nachgereicht ? NACH_NACHREICHUNG : SACHBEARBEITUNG_ENTSCHEIDUNG - ZUWEISUNG;
                    if (seitAenderung >= wartezeit) automatischEntscheiden(v, spur);
                }
            } catch (RuntimeException e) {
                // Fachliche Hürde (z. B. Freigabelimit): Vorgang bleibt für die manuelle Bearbeitung liegen
                ObjectNode frisch = repo.eigener(v.path("id").asString(), v.path("benutzerId").asString()).orElse(v);
                ObjectNode fp = frisch.path("verarbeitung").isObject() ? (ObjectNode) frisch.path("verarbeitung") : frisch.putObject("verarbeitung");
                fp.put("manuell", true);
                ((ArrayNode) frisch.path("historie")).addObject().put("zeitpunkt", zeit.jetztIso()).put("status", frisch.path("status").asString())
                        .put("text", "Zur manuellen Prüfung vorgelegt").put("von", "Automatische Prüfung");
                repo.speichern(frisch);
            }
        }
    }

    private Optional<Benutzer> bearbeiterFuer(ObjectNode v) {
        String team = v.path("zustaendig").asString("");
        String id = TEAM_ZUWEISUNG.getOrDefault(team.isEmpty() ? "Leistungen" : team, "s1");
        Optional<Benutzer> sb = benutzer.nachId(id).filter(b -> "SACHBEARBEITER".equals(b.rolle) && !b.gesperrt);
        // Abwesend: an die eingetragene Vertretung
        if (sb.isPresent() && SachbearbeitungController.abwesend(sb.get(), zeit.heute())) {
            Optional<Benutzer> vertretung = benutzer.nachId(sb.get().profil.path("abwesenheit").path("vertretungId").asString(""))
                    .filter(b -> "SACHBEARBEITER".equals(b.rolle) && !b.gesperrt);
            if (vertretung.isPresent()) return vertretung;
        }
        return sb;
    }

    private static String team(ObjectNode v) {
        String z = v.path("zustaendig").asString("");
        return z.isEmpty() ? "Leistungen" : z;
    }

    private void zuweisen(ObjectNode v) {
        Optional<Benutzer> sb = bearbeiterFuer(v);
        if (sb.isPresent()) v.put("bearbeiterId", sb.get().id);
        else v.remove("bearbeiterId");
        vorgaenge.statusSetzen(v, "IN_BEARBEITUNG", "Vorgang dem Team " + team(v) + " zugewiesen", sb.map(Benutzer::vollerName).orElse("Teamverteilung"));
        if ("WIDERSPRUCH".equals(v.path("typ").asString()) && JsWerte.wahr(v.path("daten").path("begruendungFolgt"))
                && !v.path("verarbeitung").path("rueckfrageGestellt").asBoolean(false)) {
            rueckfrageStellen(v, sb.map(Benutzer::vollerName).orElse("Widerspruchsstelle"),
                    "Sie haben angekündigt, Ihren Widerspruch ausführlich zu begründen. Bitte reichen Sie die Begründung und ggf. Nachweise (z. B. ärztliche Stellungnahme) über Ihren Vorgang nach, damit wir den Widerspruch prüfen können.");
        } else if (fehlendeUnterlagen(v)) {
            rueckfrageStellen(v, sb.map(Benutzer::vollerName).orElse("Team " + v.path("zustaendig").asString("undefined")), null);
        }
        repo.speichern(v);
    }

    /** Nachweisfeld eines Formulars, das für die Prüfung benötigt wird (keine „weiteren“ oder freiwilligen Unterlagen). */
    private Optional<JsonNode> nachweisfeld(String typ) {
        return katalog.formular(typ).flatMap(def -> Formularkatalog.alleFelder(def).stream()
                .filter(f -> "datei".equals(f.path("typ").asString()) && !FREIWILLIGE_UNTERLAGEN.matcher(f.path("label").asString()).find()).findFirst());
    }

    /** Fehlen benötigte Nachweise, werden sie einmalig nachgefordert. */
    private boolean fehlendeUnterlagen(ObjectNode v) {
        if (v.path("verarbeitung").path("rueckfrageGestellt").asBoolean(false) || !v.path("anhaenge").isEmpty() || "extern".equals(v.path("benutzerId").asString())) {
            return false;
        }
        return nachweisfeld(v.path("typ").asString()).isPresent();
    }

    void rueckfrageStellen(ObjectNode v, String von, String eigenerText) {
        String text = eigenerText != null ? eigenerText : "Für die Prüfung Ihres Antrags benötigen wir noch folgende Unterlagen: "
                + nachweisfeld(v.path("typ").asString()).map(f -> f.path("label").asString()).orElse("Nachweise") + ". Bitte reichen Sie diese über Ihren Vorgang ein.";
        String frist = vorgaenge.rueckfrageFrist(v);
        v.put("rueckfrage", text);
        v.put("rueckfrageFrist", frist);
        ((ObjectNode) v.path("verarbeitung")).put("rueckfrageGestellt", true);
        vorgaenge.statusSetzen(v, "RUECKFRAGE", "Rückfrage an Versicherten gestellt", von);
        repo.speichern(v);
        benutzer.nachId(v.path("benutzerId").asString()).ifPresent(b -> postfach.nachricht(b, "Rückfrage zu Ihrem Antrag " + v.path("vorgangsnummer").asString(),
                Postfach.anrede(b) + ",\n\n" + text + "\n\nBitte antworten Sie bis zum " + Datum.format(frist) + ".\n\nMit freundlichen Grüßen\n" + von,
                Postfach.Optionen.von("LEISTUNG", "VitaPlus " + (v.path("zustaendig").asString("").isEmpty() ? "Leistungsabteilung" : v.path("zustaendig").asString()))
                        .zumVorgang(v.path("id").asString()).alsWichtig()));
    }

    private void automatischEntscheiden(ObjectNode v, String spur) {
        if ("DUNKEL".equals(spur) && fehlendeUnterlagen(v)) {
            rueckfrageStellen(v, "Automatische Prüfung", null);
            return;
        }
        Optional<Benutzer> sb = "SACHBEARBEITUNG".equals(spur) && v.hasNonNull("bearbeiterId") ? benutzer.nachId(v.path("bearbeiterId").asString()) : Optional.empty();
        Akteur akteur = sb.map(b -> new Akteur(b.vollerName(), b.vollerName() + "\nTeam " + team(v), null))
                .orElse(new Akteur("Automatische Prüfung", "Ihre VitaPlus\n(Dieser Bescheid wurde maschinell erstellt und ist ohne Unterschrift gültig.)", null));
        Entscheidung e = regelentscheidung(v);
        if ("SACHBEARBEITUNG".equals(spur) && entscheidungen.vierAugenNoetig(v, e)) {
            JsonNode va = v.path("vierAugen");
            if (!va.isObject()) {
                // Erste Person legt die Genehmigung zur Freigabe vor
                entscheidungen.vorschlagen(v, e, sb.map(b -> b.id).orElse("s1"), sb.map(Benutzer::vollerName).orElse("Sachbearbeitung"));
                return;
            }
            // Eine andere Person des Hauses gibt frei
            Optional<Benutzer> zweite = benutzer.mitRolle("SACHBEARBEITER").stream()
                    .filter(b -> !b.gesperrt && !b.id.equals(va.path("vonId").asString()) && !b.id.equals(v.path("benutzerId").asString())).findFirst();
            if (zweite.isPresent()) {
                entscheidungen.freigabe(v, zweite.get(), true, null);
                return;
            }
        }
        entscheidungen.treffen(v, e, akteur);
    }

    /** Entscheidungsregeln der maschinellen Prüfung je Vorgangstyp. */
    private Entscheidung regelentscheidung(ObjectNode v) {
        JsonNode d = v.path("daten");
        String typ = v.path("typ").asString();
        double beantragt = v.path("betragBeantragt").asDouble(0);
        if (Entscheidungen.istBetragsTyp(typ)) {
            double feld = JsWerte.zahl(d.path(Entscheidungen.BETRAGS_TYPEN.get(typ)));
            double anspruch = Math.floor(((Double.isNaN(feld) || feld == 0) ? beantragt : feld) * 100 + 0.5) / 100;
            if (!(anspruch > 0)) {
                return new Entscheidung("ABGELEHNT", null, "Nach den Leistungsvoraussetzungen Ihres Tarifs besteht für "
                        + Fachwerte.VORGANG_TYP_TEXT.getOrDefault(typ, v.path("titel").asString()) + " derzeit kein (weiterer) Erstattungsanspruch.", null);
            }
            double betrag = Math.min(anspruch, beantragt > 0 ? beantragt : anspruch);
            return betrag < beantragt - 0.005
                    ? new Entscheidung("GENEHMIGT", betrag, "Nach den Satzungsregelungen Ihres Tarifs übernehmen wir für diese Leistung " + euro(betrag)
                    + " der beantragten " + euro(beantragt) + " (Erstattungssatz bzw. Jahreshöchstbetrag).", null)
                    : new Entscheidung("GENEHMIGT", betrag, null, null);
        }
        switch (typ) {
            case "PFLEGEGRAD" -> {
                int grad = bestaende.pflegeakte(v.path("benutzerId").asString()).filter(a -> a.hasNonNull("pflegegrad"))
                        .map(a -> a.path("pflegegrad").asInt() + 1).orElse(2);
                return new Entscheidung("GENEHMIGT", null, null, json.createObjectNode().put("pflegegrad", Math.min(5, grad)));
            }
            case "WIDERSPRUCH" -> {
                // Abhilfe, wenn der Widerspruch substanziiert begründet oder belegt ist – sonst Zurückweisung
                Optional<ObjectNode> bezug = v.hasNonNull("bezugVorgangId")
                        ? repo.eigener(v.path("bezugVorgangId").asString(), v.path("benutzerId").asString()) : Optional.empty();
                boolean nachgereicht = false;
                for (JsonNode h : v.path("historie")) if (h.path("text").asString("").startsWith("Unterlagen nachgereicht")) nachgereicht = true;
                boolean begruendet = JsWerte.text(d.path("begruendung").isMissingNode() ? json.getNodeFactory().stringNode("") : d.path("begruendung")).strip().length() >= 120
                        || !v.path("anhaenge").isEmpty() || nachgereicht;
                if (begruendet) {
                    ObjectNode zusatz = json.createObjectNode();
                    bezug.filter(b -> b.has("betragBeantragt")).ifPresent(b -> zusatz.set("betrag", b.get("betragBeantragt")));
                    return new Entscheidung("GENEHMIGT", null, null, zusatz);
                }
                return new Entscheidung("ABGELEHNT", null, "Wir haben die angefochtene Entscheidung zu " + bezug.map(b -> b.path("vorgangsnummer").asString()).orElse("Ihrem Antrag")
                        + " vollständig überprüft. Ihr Widerspruch enthält keine neuen Gesichtspunkte, die eine andere Entscheidung rechtfertigen. Die Entscheidung entspricht den gesetzlichen Vorgaben und unserer Satzung.", null);
            }
            default -> {
                return Entscheidung.genehmigt();
            }
        }
    }

    // ------------------------------------------------------------------ Antworten des Service-Teams

    /** Der Kundenservice beantwortet Nachrichten aus dem Postfach – mit Bezug zum Vorgang, falls angegeben. */
    private final ThreadLocal<Boolean> zeitrafferLaeuft = ThreadLocal.withInitial(() -> false);

    /** Servicezeit für die Bearbeitung eines Vorgangs; im Zeitraffer gilt sie als erreicht (Sprung zum nächsten Arbeitsbeginn). */
    private boolean servicezeit(ObjectNode v) {
        return zeitrafferLaeuft.get() || de.vitaplus.gemeinsam.Kalender.istServicezeit(zeit.jetztLokal(), vorgaenge.land(v));
    }

    /** Nächster Arbeitsbeginn der Sachbearbeitung, wenn gerade keine Servicezeit ist */
    public java.util.Optional<String> ausserhalbServicezeit() {
        java.time.LocalDateTime jetzt = zeit.jetztLokal();
        if (de.vitaplus.gemeinsam.Kalender.istServicezeit(jetzt, de.vitaplus.gemeinsam.Kalender.STANDARD)) return java.util.Optional.empty();
        return java.util.Optional.of(de.vitaplus.gemeinsam.Kalender.text(de.vitaplus.gemeinsam.Kalender.naechsteServicezeit(jetzt, de.vitaplus.gemeinsam.Kalender.STANDARD)));
    }

    private void nachrichtenBeantworten() {
        if (!zeitrafferLaeuft.get() && !de.vitaplus.gemeinsam.Kalender.istServicezeit(zeit.jetztLokal(), de.vitaplus.gemeinsam.Kalender.STANDARD)) return;
        for (ObjectNode n : nachrichten.unbeantwortet()) {
            if (alterSek(n.path("datum").asString()) < NACHRICHT_ANTWORT) continue;
            n.put("beantwortetAm", zeit.jetztIso());
            nachrichten.speichern(n);
            Optional<Benutzer> vers = benutzer.nachId(n.path("benutzerId").asString());
            if (vers.isEmpty()) continue;
            Benutzer b = vers.get();
            Optional<ObjectNode> v = n.hasNonNull("vorgangId") ? repo.eigener(n.path("vorgangId").asString(), b.id) : Optional.empty();
            String kategorie = n.path("kategorie").asString();
            String team = ANTWORT_TEAM.getOrDefault(kategorie, "Kundenservice");
            String teamFuerSb = v.map(x -> x.path("zustaendig").asString("")).filter(z -> !z.isEmpty()).orElse(team);
            Optional<Benutzer> sb = benutzer.nachId(TEAM_ZUWEISUNG.getOrDefault(teamFuerSb, "s1"));
            String text = v.map(x -> {
                String status = x.path("status").asString();
                String frist = x.path("fristBis").asString("");
                return "vielen Dank für Ihre Nachricht zu Ihrem Vorgang " + x.path("vorgangsnummer").asString() + " („" + x.path("titel").asString()
                        + "“). Der Vorgang hat derzeit den Status „" + STATUS_TEXT.getOrDefault(status, status) + "“. "
                        + ("RUECKFRAGE".equals(status) ? "Wir benötigen noch Unterlagen von Ihnen – bitte reichen Sie diese direkt im Vorgang nach."
                        : List.of("EINGEREICHT", "IN_BEARBEITUNG").contains(status)
                        ? "Wir haben Ihre Hinweise zum Vorgang genommen und melden uns" + (frist.isEmpty() ? "" : " voraussichtlich bis zum " + Datum.format(frist)) + " mit einer Entscheidung."
                        : "Die Entscheidung haben wir Ihnen bereits mitgeteilt. Wenn Sie damit nicht einverstanden sind, können Sie innerhalb eines Monats Widerspruch einlegen.");
            }).orElse(ANTWORT_TEXT.getOrDefault(kategorie, ANTWORT_TEXT.get("ALLGEMEIN")));
            String betreff = n.path("betreff").asString();
            String aw = betreff.startsWith("AW:") ? betreff : ("AW: " + betreff).substring(0, Math.min(100, ("AW: " + betreff).length()));
            Postfach.Optionen o = Postfach.Optionen.von(kategorie, "VitaPlus " + team).alsAntwortAuf(n.path("id").asString());
            postfach.nachricht(b, aw, Postfach.anrede(b) + ",\n\n" + text + "\n\nMit freundlichen Grüßen\n"
                            + sb.map(Benutzer::vollerName).orElse("Ihr Kundenservice") + "\nTeam " + team,
                    v.map(x -> o.zumVorgang(x.path("id").asString())).orElse(o));
        }
    }

    // ------------------------------------------------------------------ Kennzahlen für die Demo

    public long inVerarbeitungAnzahl() {
        return inVerarbeitung().stream().filter(v -> !v.path("verarbeitung").path("manuell").asBoolean(false)
                && List.of("EINGEREICHT", "IN_BEARBEITUNG").contains(v.path("status").asString())).count();
    }

    public long auszahlungOffenAnzahl() {
        return inVerarbeitung().stream().filter(v -> List.of("GENEHMIGT", "TEILWEISE_GENEHMIGT").contains(v.path("status").asString())
                && v.path("betragErstattet").asDouble(0) > 0).count();
    }
}
