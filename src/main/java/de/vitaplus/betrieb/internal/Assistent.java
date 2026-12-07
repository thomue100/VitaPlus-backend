package de.vitaplus.betrieb.internal;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import de.vitaplus.versicherung.Bestaende;
import de.vitaplus.regelwerk.Fachwerte;
import de.vitaplus.regelwerk.Fachwerte.Erstattungsregel;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.formulare.Formularkatalog;
import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.Zeit;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Digitaler Assistent der Online-Geschäftsstelle – wie {@code backend/assistent.ts}. Regelbasiert in drei Stufen:
 * (1) Antwort auf eine offene Rückfrage, (2) Erkennung eines Anliegens mit ggf. geführtem Dialog, (3) Gesprächsführung nach dem
 * ELIZA-Prinzip. Der Gesprächskontext kommt vom Client und geht mit jeder Antwort zurück.
 */
@Component
public class Assistent {

    record Link(String text, String ziel) {
    }

    record Option(String wert, String text, List<String> worte) {
    }

    record Erwartet(String frage, List<Option> optionen) {
    }

    /** Teilantwort eines Themas, bevor Kontext und Vorschläge ergänzt werden. */
    static final class Teil {
        String text = "";
        List<Link> links;
        List<String> vorschlaege;
        boolean uebergabe;
        Erwartet erwartet;
        Map<String, String> merke;

        static Teil text(String t) {
            Teil x = new Teil();
            x.text = t;
            return x;
        }

        Teil links(Link... l) {
            links = List.of(l);
            return this;
        }

        Teil vorschlaege(String... v) {
            vorschlaege = List.of(v);
            return this;
        }

        Teil erwartet(String frage, Option... o) {
            erwartet = new Erwartet(frage, List.of(o));
            return this;
        }
    }

    /** Zustand einer Eingabe: normalisierter und roher Text, Person, Kontext, gewählte Option. */
    record Z(String text, String roh, Benutzer b, ObjectNode k, String option) {
        Z mitOption(String o) {
            return new Z(text, roh, b, k, o);
        }

        Z mitText(String t) {
            return new Z(t, roh, b, k, option);
        }

        boolean hat(String regex) {
            return Pattern.compile(regex).matcher(text).find();
        }
    }

    record Thema(String id, List<Object> worte, Link ziel, String anleitung, Function<Z, Teil> antwort) {
    }

    private static final Link ANMELDEN = new Link("Zur Anmeldung", "/anmelden");
    private static final List<String> EINSTIEG = List.of("Karte verloren", "Bescheinigung herunterladen", "Rechnung einreichen", "Wo steht mein Antrag?", "Mitglied werden");
    private static final Map<String, String> STATUS_TEXT = Map.of("EINGEREICHT", "Eingereicht", "IN_BEARBEITUNG", "In Bearbeitung", "RUECKFRAGE", "Rückfrage");

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;
    private final Bestaende bestaende;
    private final Formularkatalog formulare;
    private final List<Thema> themen;

    public Assistent(JdbcClient jdbc, JsonMapper json, Zeit zeit, Bestaende bestaende, Formularkatalog formulare) {
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
        this.bestaende = bestaende;
        this.formulare = formulare;
        this.themen = themen();
    }

    // ------------------------------------------------------------------ Hilfen

    static String normal(String t) {
        return t.toLowerCase(Locale.ROOT).replace("ä", "ae").replace("ö", "oe").replace("ü", "ue").replace("ß", "ss")
                .replaceAll("[^a-z0-9 ?!.,-]", " ").replaceAll("\\s+", " ").strip();
    }

    private static boolean enthaelt(String t, Object w) {
        if (w instanceof Pattern p) return p.matcher(t).find();
        return Pattern.compile("(^|\\W)" + Pattern.quote(normal((String) w))).matcher(t).find();
    }

    private static Option option(String wert, String text, String... worte) {
        List<String> l = new ArrayList<>();
        l.add(normal(text));
        for (String w : worte) l.add(normal(w));
        return new Option(wert, text, l);
    }

    private static String anrede(Benutzer b) {
        if (b == null) return "";
        String a = b.profilText("anrede");
        return "FRAU".equals(a) ? "Frau " + b.nachname : "HERR".equals(a) ? "Herr " + b.nachname : b.vorname + " " + b.nachname;
    }

    private static Pattern re(String r) {
        return Pattern.compile(r);
    }

    private static String ziel(Z z, String wennAngemeldet) {
        return z.b() != null ? wennAngemeldet : "/anmelden";
    }

    // ------------------------------------------------------------------ Themen

    private List<Thema> themen() {
        List<Thema> l = new ArrayList<>();
        l.add(new Thema("KARTE", List.of("karte", "ersatzbescheinigung", "gesundheitskarte", "egk", "versichertenkarte", "foto", "lichtbild", re("karte.*(verloren|gestohlen|weg|kaputt|defekt)")),
                new Link("Gesundheitskarte verwalten", "/gesundheitskarte"),
                "Unter „Gesundheitskarte“ wählen Sie die Karte aus, klicken auf „Sperren“ und bestätigen den Grund. Danach können Sie direkt eine Ersatzkarte bestellen – bei Bedarf mit neuem Foto.",
                z -> {
                    if ("ICH".equals(z.option()) || "ANGEHOERIGE".equals(z.option())) {
                        String fuer = "ICH".equals(z.option()) ? "Ihre Karte" : "die Karte Ihres Angehörigen";
                        return Teil.text("Verstanden. Sperren Sie " + fuer + " bitte sofort, damit sie nicht missbraucht werden kann. Eine Ersatzkarte kommt in etwa 10 Tagen. Bis dahin stellen wir Ihrer Praxis auf Wunsch eine elektronische Ersatzbescheinigung aus. Wurde die Karte gestohlen?")
                                .links(new Link("Karte sperren", "/gesundheitskarte"))
                                .erwartet("gestohlen", option("JA_GESTOHLEN", "Ja, gestohlen", "ja", "gestohlen", "geklaut"), option("NEIN", "Nein, verloren", "nein", "verloren", "verlegt"));
                    }
                    if ("JA_GESTOHLEN".equals(z.option())) {
                        return Teil.text("Dann empfehlen wir zusätzlich eine Anzeige bei der Polizei. Ab dem zweiten Verlust im Jahr berechnen wir für die Ersatzkarte 5 €. Kann ich sonst noch etwas für Sie tun?")
                                .vorschlaege("Ersatzbescheinigung für die Praxis", "Nein, danke");
                    }
                    if ("NEIN".equals(z.option())) {
                        return Teil.text("Dann reicht die Sperre in der Online-Geschäftsstelle. Taucht die Karte wieder auf, verwenden Sie sie bitte nicht mehr. Kann ich sonst noch helfen?")
                                .vorschlaege("Nein, danke");
                    }
                    if (z.hat("ersatzbescheinigung|praxis|arzt")) {
                        return Teil.text("Solange Sie keine Karte haben, senden wir Ihrer Arztpraxis auf Ihren Wunsch eine elektronische Ersatzbescheinigung – für das laufende Quartal. Das geht unter „Gesundheitskarte“ mit „Ersatzbescheinigung an Praxis senden“.")
                                .links(new Link("Ersatzbescheinigung anfordern", ziel(z, "/gesundheitskarte")));
                    }
                    if (z.hat("(wann|versand|kommt|unterwegs|sendung)")) {
                        return Teil.text(z.b() != null ? "Den Versandstatus Ihrer Karte sehen Sie unter „Gesundheitskarte“ – inklusive Sendungsverfolgung. Die Produktion dauert in der Regel 7 bis 10 Tage."
                                        : "Die Produktion einer Karte dauert in der Regel 7 bis 10 Tage. Den Versandstatus sehen Sie nach der Anmeldung.")
                                .links(z.b() != null ? new Link("Versandstatus", "/gesundheitskarte") : ANMELDEN);
                    }
                    if (z.hat("foto|bild")) {
                        return Teil.text("Ein neues Foto laden Sie unter „Gesundheitskarte“ hoch (JPG oder PNG). Sie können dabei direkt eine neue Karte anfordern.")
                                .links(new Link("Foto aktualisieren", "/gesundheitskarte"));
                    }
                    if (z.hat("(verloren|gestohlen|weg|geklaut|kaputt|defekt)")) {
                        return Teil.text("Das tut mir leid! Geht es um Ihre eigene Karte oder um die Karte eines mitversicherten Angehörigen?")
                                .erwartet("fuer", option("ICH", "Meine eigene", "meine", "ich", "eigene", "mir"), option("ANGEHOERIGE", "Angehörige", "kind", "tochter", "sohn", "frau", "mann", "partner"));
                    }
                    return Teil.text("Rund um die Gesundheitskarte kann ich Ihnen bei Verlust, Sperre, neuem Foto oder dem Versandstatus helfen. Worum geht es?")
                            .vorschlaege("Karte verloren", "Neues Foto", "Wann kommt meine Karte?");
                }));
        l.add(new Thema("BESCHEINIGUNG", List.of("bescheinigung", "nachweis", "mitgliedsbescheinigung", "versicherungsnachweis", "bestaetigung", "ehic", "auslandskrankenschein"),
                new Link("Bescheinigungen", "/dokumente"),
                "Unter „Dokumente“ wählen Sie die gewünschte Bescheinigung aus und klicken auf „PDF erstellen und herunterladen“. Das PDF ist sofort gültig.",
                z -> {
                    Map<String, String> arten = Map.of(
                            "MITGLIED", "Die Mitgliedsbescheinigung erstellen Sie sofort als PDF – zum Beispiel für Behörden oder den Vermieter.",
                            "ARBEITGEBER", "Die Versicherungsbestätigung für Ihren neuen Arbeitgeber erhalten Sie sofort als PDF. Ihr Arbeitgeber kann die Mitgliedschaft außerdem elektronisch bei uns abfragen.",
                            "HOCHSCHULE", "Für die Hochschule melden wir Ihren Versicherungsstatus elektronisch. Den Nachweis können Sie zusätzlich als PDF herunterladen.",
                            "FINANZAMT", "Die Beitragsbescheinigung für das Finanzamt steht Selbstzahlenden für die letzten vier Jahre zur Verfügung.",
                            "EHIC", "Für Reisen in der EU nutzen Sie die Rückseite Ihrer Gesundheitskarte. Ist sie nicht dabei, erstellen wir eine provisorische Ersatzbescheinigung (bis 90 Tage).");
                    String art = z.option() != null ? z.option() : z.hat("(arbeitgeber|job|beschaeftigung)") ? "ARBEITGEBER" : z.hat("(uni|hochschule|studium)") ? "HOCHSCHULE"
                            : z.hat("(finanzamt|steuer)") ? "FINANZAMT" : z.hat("(ehic|ausland|urlaub|reise)") ? "EHIC" : z.hat("mitglied") ? "MITGLIED" : null;
                    if (art != null && arten.containsKey(art)) {
                        return Teil.text(arten.get(art) + (z.b() != null ? "" : " Melden Sie sich dazu bitte an."))
                                .links(z.b() != null ? new Link("Bescheinigung erstellen", "/dokumente") : ANMELDEN);
                    }
                    return Teil.text("Gern. Welche Bescheinigung benötigen Sie?").erwartet("art", option("MITGLIED", "Mitgliedsbescheinigung", "mitglied"),
                            option("ARBEITGEBER", "Für den Arbeitgeber", "arbeitgeber", "job"), option("HOCHSCHULE", "Für die Hochschule", "uni", "hochschule"),
                            option("FINANZAMT", "Für das Finanzamt", "steuer", "finanzamt"), option("EHIC", "Für eine Auslandsreise", "ausland", "urlaub", "reise", "ehic"));
                }));
        l.add(new Thema("ERSTATTUNG", List.of("rechnung", "erstattung", "erstatten", "zahnreinigung", "osteopath", "impfung", "brille", "homoeopath", "heilpraktiker",
                "kostenuebernahme", "zuschuss", "geld zurueck"), new Link("Rechnung einreichen", "/erstattung"),
                "Unter „Kostenerstattung“ wählen Sie die Leistung, tragen Rechnungsdatum, -nummer und Betrag ein und laden ein Foto oder PDF der Rechnung hoch. Den voraussichtlichen Erstattungsbetrag sehen Sie schon während der Eingabe.",
                this::erstattung));
        l.add(new Thema("STATUS", List.of("status", "wo steht", "bearbeitungsstand", "stand meines", "wie lange dauert", "noch nichts gehoert", "antwort", "entscheidung",
                re("mein(en)? (antrag|vorgang)")), new Link("Meine Vorgänge", "/vorgaenge"), null, this::status));
        l.add(new Thema("KRANK", List.of("krankmeldung", "krankgeschrieben", "krank geschrieben", "arbeitsunfaehig", " au ", "krankschreibung", "krankengeld", "gelber schein"),
                new Link("Krankmeldung", "/krankmeldung"),
                "Ihre Arztpraxis übermittelt die Arbeitsunfähigkeit elektronisch an uns – Ihr Arbeitgeber ruft sie dort ab. Selbst erfassen müssen Sie nur Bescheinigungen aus dem Ausland oder von Privatärzten.",
                z -> z.hat("krankengeld")
                        ? Teil.text("Krankengeld zahlen wir, wenn Sie länger als sechs Wochen arbeitsunfähig sind – 70 % des Bruttos, höchstens 90 % des Nettos. Zahlungen und Bescheinigungen finden Sie im Bereich Krankengeld.")
                        .links(new Link("Krankengeld", ziel(z, "/krankengeld")))
                        : Teil.text("Gute Besserung! In den meisten Fällen müssen Sie nichts tun: Die Praxis sendet die Krankmeldung elektronisch an uns. Möchten Sie trotzdem eine Bescheinigung selbst einreichen?")
                        .erwartet("selbst", option("JA", "Ja, selbst einreichen", "ja", "einreichen"), option("NEIN", "Nein, danke", "nein"))));
        l.add(new Thema("MITGLIEDSCHAFT", List.of("mitglied werden", "wechseln", "wechsel", "beitreten", "kuendigen", "kuendigung", "mitgliedschaft", "versichern lassen"),
                new Link("Mitglied werden", "/mitglied-werden"), null, z -> {
            if ("WECHSEL".equals(z.option()) || (z.option() == null && z.hat("(wechsel|mitglied werden|beitreten|versichern lassen)"))) {
                return Teil.text("Schön, dass Sie zu uns möchten! Der Wechsel dauert online nur wenige Minuten. Ihre bisherige Kasse und Ihren Arbeitgeber informieren wir. Beachten Sie die Bindungsfrist von 12 Monaten bei Ihrer bisherigen Kasse.")
                        .links(new Link("Jetzt Mitglied werden", "/mitglied-werden"));
            }
            if ("KUENDIGUNG".equals(z.option()) || z.hat("(kuendig|beenden)")) {
                return Teil.text("Schade! Wechseln Sie zu einer anderen gesetzlichen Kasse, müssen Sie nicht kündigen – das übernimmt die neue Kasse. Eine Kündigung brauchen Sie nur beim Wechsel in die private Versicherung oder bei Wegzug ins Ausland.")
                        .links(new Link("Kündigung", ziel(z, "/antraege/neu/KUENDIGUNG")));
            }
            return Teil.text("Möchten Sie Mitglied der VitaPlus werden oder Ihre Mitgliedschaft beenden?").erwartet("richtung",
                    option("WECHSEL", "Mitglied werden", "werden", "beitreten", "wechseln"), option("KUENDIGUNG", "Mitgliedschaft beenden", "beenden", "kuendigen", "austreten"));
        }));
        l.add(new Thema("FAMILIE", List.of("familienversicherung", "familienversichert", "mitversichern", "mitversichert", "kind anmelden", "ehepartner", "ehefrau", "ehemann"),
                new Link("Familie", "/familie"),
                "Unter „Familie“ klicken Sie auf „Angehörige anmelden“, geben die Daten ein und bestätigen, dass Ihr Angehöriger nicht anderweitig versichert ist und die Einkommensgrenze einhält.",
                z -> Teil.text("Ehe- und Lebenspartner sowie Kinder sind beitragsfrei mitversichert, wenn sie höchstens " + JsWerte.zahlText(de.vitaplus.regelwerk.Grenzwerte.fuer(zeit.heute()).gesamteinkommen())
                        + " € im Monat verdienen (Minijob " + JsWerte.zahlText(de.vitaplus.regelwerk.Grenzwerte.fuer(zeit.heute()).minijob())
                        + " €) und nicht selbst versichert sind. Kinder bis 18, nicht erwerbstätig bis 23, in Ausbildung bis 25 Jahre.")
                        .links(new Link("Angehörige anmelden", ziel(z, "/familie")))));
        l.add(new Thema("GEBURT", List.of("baby", "geburt", "schwanger", "entbindung", "mutterschaftsgeld", "neugeboren"), new Link("Geburt melden", "/antraege/neu/GEBURT"), null,
                z -> z.hat("schwanger|mutterschaft")
                        ? Teil.text("Herzlichen Glückwunsch! Während der Schwangerschaft übernehmen wir alle Vorsorgeuntersuchungen und Hebammenhilfe. Mutterschaftsgeld beantragen Sie online mit dem Zeugnis über den Entbindungstermin.")
                        .links(new Link("Mutterschaftsgeld beantragen", ziel(z, "/antraege/neu/MUTTERSCHAFTSGELD")))
                        : Teil.text("Herzlichen Glückwunsch zum Nachwuchs! Melden Sie die Geburt online – Ihr Kind ist dann ab Geburt familienversichert und erhält eine eigene Gesundheitskarte.")
                        .links(new Link("Geburt melden", ziel(z, "/antraege/neu/GEBURT")))));
        l.add(new Thema("BEITRAG", List.of("beitrag", "beitraege", "zusatzbeitrag", "beitragssatz", "was kostet", "kosten mich", "zahlen", "lastschrift", "mahnung", "rueckstand"),
                new Link("Beiträge", "/beitraege"), null, z -> {
            if (z.b() != null && List.of("SELBSTSTAENDIG", "STUDENT", "RENTNER").contains(String.valueOf(z.b().profilText("beschaeftigung")))) {
                double offen = bestaende.offenerBeitrag(z.b().id);
                return Teil.text("Unser Zusatzbeitrag beträgt 2,49 %. " + (offen > 0 ? "Auf Ihrem Beitragskonto ist derzeit " + JsWerte.euro(offen) + " offen."
                        : "Ihr Beitragskonto ist ausgeglichen.") + " Details und Zahlungen sehen Sie unter „Beiträge“.").links(new Link("Beitragskonto", "/beitraege"));
            }
            return Teil.text("Der allgemeine Beitragssatz beträgt 14,6 %, dazu kommt unser Zusatzbeitrag von 2,49 %. Als Beschäftigte/r tragen Sie die Hälfte, den Rest Ihr Arbeitgeber – er führt den Beitrag auch ab.")
                    .links(new Link("Beitrag berechnen", "/rechner/beitrag"));
        }));
        l.add(new Thema("BONUS", List.of("bonus", "punkte", "praemie", "bonusprogramm", "vorsorge", "check-up", "checkup"), new Link("Bonusprogramm", "/bonus"), null, z -> {
            int jahr = zeit.heute().getYear();
            if (z.b() != null) {
                int punkte = jdbc.sql("select daten from bonusmassnahme where benutzer_id = ?").param(z.b().id).query((rs, n) -> json.readTree(rs.getString(1))).list().stream()
                        .filter(e -> e.path("datum").asString().startsWith(String.valueOf(jahr)) && !"ABGELEHNT".equals(e.path("status").asString()))
                        .mapToInt(e -> e.path("punkte").asInt()).sum();
                return Teil.text("Sie haben " + jahr + " bisher " + punkte + " Bonuspunkte gesammelt" + (punkte >= 500 ? " – genug für eine Prämie" : " – noch " + (500 - punkte) + " bis zur ersten Prämie")
                        + ". Jeder Punkt ist 10 Cent wert.").links(new Link("Zum Bonusprogramm", "/bonus"));
            }
            return Teil.text("In unserem Bonusprogramm sammeln Sie Punkte für Vorsorge, Sport und Impfungen. Ab 500 Punkten zahlen wir aus – 10 Cent pro Punkt, als Gesundheitsbudget sogar 20 % mehr.")
                    .links(ANMELDEN);
        }));
        l.add(new Thema("PFLEGE", List.of("pflege", "pflegegrad", "pflegegeld", "pflegedienst", "verhinderungspflege", "kurzzeitpflege", "entlastungsbetrag", "pflegebeduerftig"),
                new Link("Pflege", "/pflege"),
                "Den Pflegegrad beantragen Sie online – für sich oder einen Angehörigen. Danach vereinbart der Medizinische Dienst einen Begutachtungstermin. Die Leistungen gelten ab dem Monat der Antragstellung.",
                z -> Teil.text("Bei Pflegebedürftigkeit stellen Sie zuerst einen Antrag auf einen Pflegegrad. Je nach Grad gibt es Pflegegeld, Sachleistungen und den Entlastungsbetrag von 131 € im Monat. Gern berät Sie auch unsere Pflegeberatung.")
                        .links(new Link("Pflegegrad beantragen", ziel(z, "/antraege/neu/PFLEGEGRAD")), new Link("Pflegeberatung", z.b() != null ? "/termine" : "/kontakt"))));
        l.add(new Thema("ADRESSE", List.of("adresse", "persoenliche daten", "umzug", "umgezogen", "anschrift", "neue wohnung", "telefonnummer", "e-mail aendern", "bankverbindung",
                "iban", "konto aendern", "name geaendert", "geheiratet"), new Link("Persönliche Daten", "/profil"),
                "Unter „Persönliche Daten“ wählen Sie den passenden Reiter (Adresse, Telefon & E-Mail, Bankverbindung) und speichern die Änderung. Eine Bestätigung erhalten Sie in Ihr Postfach.",
                z -> z.hat("(geheiratet|name)")
                        ? Teil.text("Herzlichen Glückwunsch! Ihren neuen Namen ändern Sie unter „Persönliche Daten“ mit einem Nachweis (z. B. Heiratsurkunde). Sie erhalten danach automatisch eine neue Gesundheitskarte.")
                        .links(new Link("Namensänderung", ziel(z, "/profil")))
                        : Teil.text("Ihre Daten ändern Sie direkt unter „Persönliche Daten“ – die Änderung gilt sofort.").links(new Link("Daten ändern", ziel(z, "/profil")))));
        l.add(new Thema("LOGIN", List.of("passwort", "kennwort", "anmelden", "einloggen", "login", "gesperrt", "registrieren", "zugang", "sms code", "sicherheitscode"),
                new Link("Passwort vergessen", "/passwort-vergessen"), null,
                z -> z.hat("(registr|zugang einricht|kein zugang)")
                        ? Teil.text("Für die Registrierung brauchen Sie Ihre Versichertennummer (auf der Gesundheitskarte) und Ihr Geburtsdatum. Ihre Identität bestätigen Sie mit Online-Ausweis, GesundheitsID oder per Brief.")
                        .links(new Link("Registrieren", "/registrieren"))
                        : Teil.text("Über „Passwort vergessen“ setzen Sie Ihr Passwort mit E-Mail-Adresse und Geburtsdatum zurück – damit wird ein gesperrter Zugang auch wieder entsperrt.")
                        .links(new Link("Passwort vergessen", "/passwort-vergessen"))));
        l.add(new Thema("ANTRAG", List.of("antrag", "antraege", "beantragen", "formular", "reha", "kur", "zahnersatz", "haushaltshilfe", "hilfsmittel", "fahrkosten", "zuzahlung",
                "befreiung", "widerspruch", "kieferorthop", "kuenstliche befruchtung", "diga", "app auf rezept"), new Link("Antragscenter", "/antraege"), null, this::antrag));
        l.add(new Thema("AUSLAND", List.of("ausland", "urlaub", "reise", "reisen", "auslandsreise"), new Link("Leistungen im Ausland", "/leistungen"), null,
                z -> Teil.text("In der EU, im EWR und in der Schweiz gilt Ihre Gesundheitskarte (Rückseite). Außerhalb dieser Länder empfehlen wir eine private Auslandsreise-Krankenversicherung. Reiseschutzimpfungen erstatten wir je nach Tarif.")
                        .vorschlaege("Reiseschutzimpfung erstatten", "Auslandskrankenschein (EHIC)")));
        l.add(new Thema("BESCHWERDE", List.of("beschwerde", "beschweren", "unzufrieden", "frechheit", "unverschaemt", "schlechter service", "aergern", "aergerlich"),
                new Link("Beschwerde einreichen", "/antraege/neu/BESCHWERDE"), null,
                z -> Teil.text("Das tut mir leid – Ihr Ärger ist verständlich. Schildern Sie uns den Fall gern über unser Beschwerdeformular, unser Beschwerdemanagement meldet sich innerhalb von zwei Werktagen. Oder möchten Sie direkt mit jemandem sprechen?")
                        .links(new Link("Beschwerde einreichen", z.b() != null ? "/antraege/neu/BESCHWERDE" : "/kontakt")).vorschlaege("Mit Mitarbeiter sprechen")));
        l.add(new Thema("KONTAKT", List.of("mitarbeiter", "kontakt", "mensch", "berater", "persoenlich", "anrufen", "telefon", "rueckruf", "filiale", "geschaeftsstelle vor ort",
                "termin", "sprechen"), null, null, z -> {
            Teil t = Teil.text("");
            t.uebergabe = true;
            return t;
        }));
        return l;
    }

    private Teil erstattung(Z z) {
        Optional<Erstattungsregel> regel = Fachwerte.ERSTATTUNGEN.stream().filter(r -> Arrays.stream(normal(r.bezeichnung()).split("[ /]+"))
                        .anyMatch(w -> w.length() > 4 && z.text().contains(w.substring(0, Math.min(6, w.length())))) || (z.option() != null && r.code().equals(z.option())))
                .findFirst();
        if (regel.isEmpty()) {
            String gemerkt = z.k().path("merke").path("leistung").asString(null);
            regel = Fachwerte.ERSTATTUNGEN.stream().filter(r -> r.code().equals(gemerkt)).findFirst();
        }
        if (regel.isPresent()) {
            Erstattungsregel r = regel.get();
            String tarif = z.b() == null ? null : z.b().profilText("tarif");
            String info = tarif != null
                    ? "In Ihrem Tarif " + tarif.charAt(0) + tarif.substring(1).toLowerCase(Locale.ROOT) + " erstatten wir " + r.quote().getOrDefault(tarif, 0) + " % bis zu "
                    + JsWerte.euro(r.jahresMax().getOrDefault(tarif, 0)) + " im Jahr."
                    : "Je nach Tarif erstatten wir " + r.quote().get("BASIS") + "–" + r.quote().get("PREMIUM") + " % (Basis bis Premium).";
            Teil t = Teil.text(r.bezeichnung() + ": " + info + (r.quote().getOrDefault(tarif == null ? "BASIS" : tarif, 0) == 0 ? " Ein Wechsel in einen höheren Tarif lohnt sich hier."
                    : " Reichen Sie die Rechnung einfach online ein – die Auszahlung erfolgt meist innerhalb weniger Tage."))
                    .links(new Link("Rechnung einreichen", ziel(z, "/erstattung")));
            t.merke = Map.of("leistung", r.code());
            return t;
        }
        List<Option> optionen = new ArrayList<>();
        for (Erstattungsregel r : Fachwerte.ERSTATTUNGEN.subList(0, 6)) {
            String[] worte = Arrays.stream(normal(r.bezeichnung()).split("[ /]+")).filter(w -> w.length() > 4).toArray(String[]::new);
            optionen.add(option(r.code(), r.bezeichnung(), worte));
        }
        Teil t = Teil.text("Für welche Leistung möchten Sie eine Rechnung einreichen?");
        t.erwartet = new Erwartet("leistung", optionen);
        return t;
    }

    private Teil status(Z z) {
        if (z.b() == null) return Teil.text("Den Stand Ihrer Anträge kann ich Ihnen nach der Anmeldung zeigen.").links(ANMELDEN);
        List<JsonNode> offen = jdbc.sql("select daten from vorgang where benutzer_id = ? and status in ('EINGEREICHT', 'IN_BEARBEITUNG', 'RUECKFRAGE') order by erstellt_am desc")
                .param(z.b().id).query((rs, n) -> json.readTree(rs.getString(1))).list();
        if (offen.isEmpty()) {
            return Teil.text("Sie haben derzeit keine offenen Vorgänge. Ihre abgeschlossenen Anträge finden Sie unter „Meine Vorgänge“.").links(new Link("Meine Vorgänge", "/vorgaenge"));
        }
        List<String> zeilen = offen.stream().limit(3).map(v -> "• " + v.path("titel").asString() + " (" + v.path("vorgangsnummer").asString() + "): "
                + STATUS_TEXT.getOrDefault(v.path("status").asString(), v.path("status").asString())
                + ("RUECKFRAGE".equals(v.path("status").asString()) ? " – wir warten auf Unterlagen von Ihnen" : "")).toList();
        Optional<JsonNode> rueckfrage = offen.stream().filter(v -> "RUECKFRAGE".equals(v.path("status").asString())).findFirst();
        return Teil.text("Sie haben " + offen.size() + " offene" + (offen.size() == 1 ? "n Vorgang" : " Vorgänge") + ":\n" + String.join("\n", zeilen))
                .links(rueckfrage.map(v -> new Link("Unterlagen nachreichen", "/vorgaenge/" + v.path("id").asString())).orElse(new Link("Alle Vorgänge", "/vorgaenge")));
    }

    private Teil antrag(Z z) {
        List<JsonNode> treffer = formulare.alle().stream().filter(f -> !f.path("oeffentlich").asBoolean(false)).filter(f -> {
            for (JsonNode s : f.path("suchbegriffe")) if (z.text().contains(normal(s.asString()))) return true;
            return z.text().contains(normal(f.path("kurz").asString()));
        }).toList();
        if (treffer.size() == 1) {
            JsonNode f = treffer.getFirst();
            String hinweis = f.hasNonNull("hinweis") ? " " + f.path("hinweis").asString() : "";
            return Teil.text("Den Antrag „" + f.path("titel").asString() + "“ stellen Sie online in wenigen Schritten. Die Bearbeitung dauert in der Regel bis zu "
                    + f.path("bearbeitungTage").asInt() + " Tage." + hinweis).links(new Link(f.path("titel").asString(), ziel(z, "/antraege/neu/" + f.path("code").asString())));
        }
        if (treffer.size() > 1) {
            List<Option> optionen = new ArrayList<>();
            for (JsonNode f : treffer.subList(0, Math.min(4, treffer.size()))) {
                List<String> worte = new ArrayList<>();
                f.path("suchbegriffe").forEach(s -> worte.add(s.asString()));
                optionen.add(option(f.path("code").asString(), f.path("kurz").asString(), worte.toArray(String[]::new)));
            }
            Teil t = Teil.text("Dazu gibt es mehrere Anträge. Welchen meinen Sie?");
            t.erwartet = new Erwartet("antrag", optionen);
            return t;
        }
        if (z.option() != null) {
            Optional<JsonNode> f = formulare.formular(z.option());
            if (f.isPresent()) {
                return Teil.text("„" + f.get().path("titel").asString() + "“ – hier geht es direkt zum Antrag.")
                        .links(new Link(f.get().path("titel").asString(), ziel(z, "/antraege/neu/" + f.get().path("code").asString())));
            }
        }
        return Teil.text("Wir haben über 40 Anträge online – von Haushaltshilfe bis Zahnersatz. Worum geht es denn?")
                .vorschlaege("Reha", "Zahnersatz", "Fahrkosten", "Zuzahlungsbefreiung").links(new Link("Alle Anträge", ziel(z, "/antraege")));
    }

    // ------------------------------------------------------------------ Gesprächsführung

    /** ELIZA-Spiegelung: Ich-Aussagen werden in Sie-Form zurückgegeben. */
    private static final String[][] SPIEGEL = {{"\\bich bin\\b", "Sie sind"}, {"\\bich habe\\b", "Sie haben"}, {"\\bich\\b", "Sie"}, {"\\bmich\\b", "sich"},
            {"\\bmir\\b", "Ihnen"}, {"\\bmein\\b", "Ihr"}, {"\\bmeine\\b", "Ihre"}, {"\\bmeinen\\b", "Ihren"}, {"\\bmeinem\\b", "Ihrem"}, {"\\bmeiner\\b", "Ihrer"},
            {"\\bbin\\b", "sind"}, {"\\bhabe\\b", "haben"}, {"\\bdu\\b", "ich"}, {"\\bdir\\b", "mir"}, {"\\bdich\\b", "mich"}, {"\\bdein\\b", "mein"}};

    static String spiegeln(String t) {
        String r = " " + t.replaceAll("[.!?]+$", "") + " ";
        for (String[] s : SPIEGEL) r = r.replaceAll(s[0], "\u0000" + Matcher.quoteReplacement(s[1]) + "\u0000");
        return r.replace("\u0000", "").strip();
    }

    private record Eliza(Pattern muster, Function<Matcher, String> antwort) {
    }

    private static final List<Eliza> ELIZA = List.of(
            new Eliza(Pattern.compile("(suizid|umbringen|nicht mehr leben|selbstmord|das leben beenden)", Pattern.CASE_INSENSITIVE),
                    m -> "Es tut mir sehr leid, dass es Ihnen so schlecht geht. Bitte sprechen Sie sofort mit jemandem: Die Telefonseelsorge ist rund um die Uhr kostenfrei erreichbar unter 0800 111 0 111 oder 0800 111 0 222. Im Notfall wählen Sie 112."),
            new Eliza(Pattern.compile("\\b(schmerzen|fieber|notfall|unfall|blutet|atemnot)\\b", Pattern.CASE_INSENSITIVE),
                    m -> "Das klingt ernst. Bei akuten Beschwerden wenden Sie sich bitte an Ihre Arztpraxis oder an den ärztlichen Bereitschaftsdienst unter 116 117 – im Notfall wählen Sie 112. Kann ich Ihnen danach bei etwas Organisatorischem helfen?"),
            new Eliza(Pattern.compile("\\bich bin (so |sehr |total |ganz )?(traurig|einsam|verzweifelt|ueberfordert|gestresst|erschoepft|frustriert|wuetend|verunsichert)\\b",
                    Pattern.CASE_INSENSITIVE), m -> {
                String g = m.group(2);
                String w = switch (g) {
                    case "wuetend" -> "wütend";
                    case "ueberfordert" -> "überfordert";
                    case "erschoepft" -> "erschöpft";
                    default -> g;
                };
                return "Das tut mir leid. Was macht Sie " + w + "?";
            }),
            new Eliza(Pattern.compile("\\bich fuehle mich (.+)", Pattern.CASE_INSENSITIVE), m -> ""),
            new Eliza(Pattern.compile("\\bich bin (.+)", Pattern.CASE_INSENSITIVE), m -> ""),
            new Eliza(Pattern.compile("\\bich habe angst\\b(.*)", Pattern.CASE_INSENSITIVE),
                    m -> "Angst ist ein belastendes Gefühl. Wovor genau haben Sie Angst – geht es um Ihre Gesundheit, um Kosten oder um einen Antrag?"),
            new Eliza(Pattern.compile("\\bich (weiss nicht|verstehe nicht|bin unsicher|komme nicht weiter)\\b", Pattern.CASE_INSENSITIVE),
                    m -> "Kein Problem, wir finden das gemeinsam heraus. Wobei kommen Sie gerade nicht weiter?"),
            new Eliza(Pattern.compile("\\b(mein|meine) (mutter|vater|mann|frau|kind|tochter|sohn|oma|opa|partner|partnerin)\\b", Pattern.CASE_INSENSITIVE), m -> {
                String wer = m.group(2);
                boolean maennlich = wer.matches("^(mann|vater|sohn|opa|partner)$");
                String artikel = "kind".equals(wer) ? "Ihr" : maennlich ? "Ihren" : "Ihre";
                String name = Character.toUpperCase(wer.charAt(0)) + wer.substring(1);
                return "Erzählen Sie mir mehr über " + artikel + " " + name + ". Geht es um eine Versicherung, Pflege oder einen Antrag für "
                        + ("kind".equals(wer) ? "Ihr Kind" : maennlich ? "ihn" : "sie") + "?";
            }),
            new Eliza(Pattern.compile("\\bweil\\b", Pattern.CASE_INSENSITIVE), m -> "Ist das der einzige Grund? Erzählen Sie gern mehr – vielleicht kann ich Ihnen weiterhelfen."),
            new Eliza(Pattern.compile("^(nein|ne|nee|noe)\\b", Pattern.CASE_INSENSITIVE), m -> "In Ordnung. Wobei kann ich Ihnen stattdessen helfen?"),
            new Eliza(Pattern.compile("\\b(immer|nie|niemals|jedes mal)\\b", Pattern.CASE_INSENSITIVE), m -> "Können Sie mir ein konkretes Beispiel nennen?"));

    private static final String[][] SMALLTALK = {
            {"^(hallo|hi|hey|guten (morgen|tag|abend)|moin|servus|gruess gott)\\b", "Hallo! Wie kann ich Ihnen helfen?"},
            {"\\b(danke|vielen dank|dankeschoen|super|prima|perfekt|klasse)\\b", "Gern geschehen! Kann ich sonst noch etwas für Sie tun?"},
            {"\\b(tschuess|auf wiedersehen|bis bald|ciao|nein,? danke)\\b", "Gern geschehen – ich wünsche Ihnen alles Gute und bleiben Sie gesund!"},
            {"\\b(wer bist du|bist du ein (mensch|bot|roboter)|was kannst du)\\b",
                    "Ich bin der digitale Assistent der VitaPlus – ein Computerprogramm. Ich beantworte Fragen zu Mitgliedschaft, Bescheinigungen, Erstattungen und Anträgen und zeige Ihnen den richtigen Weg im Portal. Für alles andere verbinde ich Sie mit unserem Kundenservice."},
            {"\\b(idiot|bloed|dumm|scheiss|mist)\\b",
                    "Ich merke, dass Sie verärgert sind. Das tut mir leid. Sagen Sie mir, worum es geht – oder ich verbinde Sie mit einer Kollegin oder einem Kollegen."}};

    private static final Map<String, String> THEMEN_NAMEN = Map.ofEntries(Map.entry("KARTE", "Gesundheitskarte"), Map.entry("BESCHEINIGUNG", "Bescheinigungen"),
            Map.entry("ERSTATTUNG", "Rechnung/Erstattung"), Map.entry("STATUS", "Stand meines Antrags"), Map.entry("KRANK", "Krankmeldung"),
            Map.entry("MITGLIEDSCHAFT", "Mitgliedschaft"), Map.entry("FAMILIE", "Familienversicherung"), Map.entry("GEBURT", "Schwangerschaft & Geburt"),
            Map.entry("BEITRAG", "Beiträge"), Map.entry("BONUS", "Bonusprogramm"), Map.entry("PFLEGE", "Pflege"), Map.entry("ADRESSE", "Persönliche Daten"),
            Map.entry("LOGIN", "Anmeldung & Passwort"), Map.entry("ANTRAG", "Anträge"), Map.entry("AUSLAND", "Ausland"), Map.entry("BESCHWERDE", "Beschwerde"),
            Map.entry("KONTAKT", "Kontakt"));

    // ------------------------------------------------------------------ Antworten bauen

    private ObjectNode antwort(String von, String text, ObjectNode kontext) {
        ObjectNode a = json.createObjectNode();
        a.put("von", von);
        a.put("text", text);
        a.set("kontext", kontext);
        return a;
    }

    private void links(ObjectNode a, List<Link> links) {
        if (links == null) return;
        ArrayNode l = a.putArray("links");
        links.forEach(x -> l.addObject().put("text", x.text()).put("ziel", x.ziel()));
    }

    private void vorschlaege(ObjectNode a, List<String> v) {
        if (v == null) return;
        ArrayNode l = a.putArray("vorschlaege");
        v.forEach(l::add);
    }

    private ObjectNode ohneErwartung(ObjectNode k) {
        ObjectNode c = k.deepCopy();
        c.remove("erwartet");
        return c;
    }

    private ObjectNode uebergabe(ObjectNode k, Benutzer b) {
        String land = de.vitaplus.gemeinsam.Kalender.bundesland(b);
        boolean offen = Servicezeiten.chatOffen(zeit.jetztLokal(), land);
        ObjectNode a = offen
                ? antwort("BOT", "Gern verbinde ich Sie mit einer Kollegin oder einem Kollegen aus dem Kundenservice. Die Wartezeit beträgt derzeit etwa 2 Minuten.", ohneErwartung(k))
                : antwort("BOT", Servicezeiten.geschlossenHinweis(zeit.jetztLokal(), land) + " Sie können auch einen Termin vereinbaren – telefonisch, per Video oder in der Geschäftsstelle.",
                ohneErwartung(k));
        if (offen) a.put("uebergabe", true);
        else links(a, List.of(new Link("Rückruf vereinbaren", "/antraege/neu/RUECKRUF"), new Link("Termin buchen", "/termine"), new Link("Kontakt", "/kontakt")));
        return a;
    }

    public ObjectNode begruessung(Benutzer b) {
        int h = zeit.jetztLokal().getHour();
        String tageszeit = h < 11 ? "Guten Morgen" : h < 18 ? "Guten Tag" : "Guten Abend";
        ObjectNode a = antwort("BOT", tageszeit + (b != null ? ", " + anrede(b) : "") + "! Ich bin der digitale Assistent der VitaPlus. Stellen Sie mir Ihre Frage in eigenen Worten – oder wählen Sie ein Thema:",
                json.createObjectNode());
        vorschlaege(a, EINSTIEG);
        return a;
    }

    private List<Thema> themaErkennen(String t) {
        // Gewichtung nach Länge der Treffer: spezifische Begriffe („Zahnreinigung“) schlagen allgemeine („was kostet“)
        record Punkte(Thema th, int p) {
        }
        List<Punkte> punkte = themen.stream().map(th -> new Punkte(th, th.worte().stream().filter(w -> enthaelt(" " + t + " ", w))
                        .mapToInt(w -> w instanceof String s ? normal(s).length() : 12).sum()))
                .filter(x -> x.p() > 0).sorted(Comparator.comparingInt(Punkte::p).reversed()).toList();
        if (punkte.isEmpty()) return List.of();
        int max = punkte.getFirst().p();
        return punkte.stream().filter(x -> x.p() == max).map(Punkte::th).toList();
    }

    private ObjectNode ausThema(Thema th, Z z) {
        if ("KONTAKT".equals(th.id())) {
            ObjectNode k = z.k().deepCopy();
            k.remove("thema");
            return uebergabe(k, z.b());
        }
        Teil r = th.antwort().apply(z);
        String thema = th.id();
        ObjectNode k = z.k().deepCopy();
        k.put("thema", thema);
        if (r.erwartet != null) {
            ObjectNode e = k.putObject("erwartet");
            e.put("frage", r.erwartet.frage());
            ArrayNode o = e.putArray("optionen");
            for (Option x : r.erwartet.optionen()) {
                ObjectNode on = o.addObject().put("wert", x.wert()).put("text", x.text());
                ArrayNode w = on.putArray("worte");
                x.worte().forEach(w::add);
            }
        } else {
            k.remove("erwartet");
        }
        k.put("unverstanden", 0);
        // Gemerkte Angaben gelten nur im selben Thema weiter
        if (thema.equals(z.k().path("thema").asString(null))) {
            ObjectNode merke = z.k().path("merke").isObject() ? (ObjectNode) z.k().path("merke").deepCopy() : json.createObjectNode();
            if (r.merke != null) r.merke.forEach(merke::put);
            k.set("merke", merke);
        } else if (r.merke != null) {
            ObjectNode merke = k.putObject("merke");
            r.merke.forEach(merke::put);
        } else {
            k.remove("merke");
        }
        ObjectNode a = antwort("BOT", r.text, k);
        links(a, r.links);
        vorschlaege(a, r.erwartet != null ? r.erwartet.optionen().stream().map(Option::text).toList() : r.vorschlaege);
        if (r.uebergabe) a.put("uebergabe", true);
        return a;
    }

    /** Antwort auf eine Eingabe im Chat; {@code kontextEin} ist der Gesprächskontext der letzten Antwort. */
    public ObjectNode antworten(String roh, JsonNode kontextEin, Benutzer b) {
        ObjectNode k = kontextEin != null && kontextEin.isObject() ? (ObjectNode) kontextEin.deepCopy() : json.createObjectNode();
        List<String> verlauf = new ArrayList<>();
        k.path("verlauf").forEach(v -> verlauf.add(v.asString()));
        verlauf.add(roh);
        ArrayNode v = k.putArray("verlauf");
        verlauf.subList(Math.max(0, verlauf.size() - 6), verlauf.size()).forEach(v::add);
        String t = normal(roh);
        Z z = new Z(t, roh, b, k, null);

        // 1) Antwort auf eine offene Rückfrage des Assistenten
        if (k.path("erwartet").isObject() && JsWerte.wahr(k.path("thema"))) {
            int nummer = t.matches("^\\d$") ? Integer.parseInt(t) : -1;
            JsonNode optionen = k.path("erwartet").path("optionen");
            JsonNode treffer = null;
            for (int i = 0; i < optionen.size() && treffer == null; i++) {
                JsonNode o = optionen.get(i);
                if (nummer == i + 1) treffer = o;
                for (JsonNode w : o.path("worte")) {
                    String ws = w.asString("");
                    if (!ws.isEmpty() && (t.equals(ws) || t.contains(ws))) treffer = o;
                }
            }
            if (treffer != null) {
                String themaId = k.path("thema").asString();
                if ("KRANK".equals(themaId) && "selbst".equals(k.path("erwartet").path("frage").asString())) {
                    ObjectNode kn = ohneErwartung(k);
                    kn.put("unverstanden", 0);
                    if ("JA".equals(treffer.path("wert").asString())) {
                        ObjectNode a = antwort("BOT", "Dann erfassen Sie die Bescheinigung unter „Krankmeldung“ und laden ein Foto davon hoch. Bitte reichen Sie sie innerhalb einer Woche ein.", kn);
                        links(a, List.of(new Link("Krankmeldung erfassen", b != null ? "/krankmeldung" : "/anmelden")));
                        return a;
                    }
                    return antwort("BOT", "Alles klar. Werden Sie schnell wieder gesund! Kann ich sonst noch helfen?", kn);
                }
                Optional<Thema> thema = themen.stream().filter(x -> x.id().equals(themaId)).findFirst();
                if (thema.isPresent()) return ausThema(thema.get(), z.mitOption(treffer.path("wert").asString()));
            }
        }

        // 2) Krisen- und Gesundheitshinweise haben Vorrang
        for (Eliza e : ELIZA.subList(0, 2)) {
            Matcher m = e.muster().matcher(t);
            if (m.find()) return antwort("BOT", e.antwort().apply(m), ohneErwartung(k));
        }

        // 3) Anschlussfragen im laufenden Thema
        Optional<Thema> aktuell = themen.stream().filter(x -> x.id().equals(k.path("thema").asString(null))).findFirst();
        boolean neuesThema = !themaErkennen(t).isEmpty();
        if (aktuell.isPresent() && !neuesThema && t.matches("^(wie geht das|wie mache ich das|wie funktioniert das|und wie|wie denn|wo finde ich das|wo genau|und wo)\\??$")) {
            Thema a = aktuell.get();
            ObjectNode r = antwort("BOT", a.anleitung() != null ? a.anleitung() : "Am einfachsten über den folgenden Link – dort führen wir Sie Schritt für Schritt durch.", ohneErwartung(k));
            if (a.ziel() != null) links(r, List.of(a.ziel()));
            return r;
        }
        if (aktuell.isPresent() && !neuesThema
                && Pattern.compile("^(und )?(fuer|bei) (meine|meinen|mein|meinem|meiner) (tochter|sohn|kind|kinder|frau|mann|partner|partnerin|mutter|vater)\\b").matcher(t).find()) {
            String erstesWort = aktuell.get().worte().stream().filter(w -> w instanceof String).map(w -> (String) w).findFirst().orElse("undefined");
            ObjectNode r = ausThema(aktuell.get(), z.mitText(t + " " + erstesWort));
            r.put("text", "Für Angehörige gilt dasselbe: " + r.path("text").asString());
            return r;
        }
        if (aktuell.isPresent() && !neuesThema && Pattern.compile("^(und |auch )?(fuer|bei|zum|zur|fuers) ").matcher(t).find()) return ausThema(aktuell.get(), z);

        // 4) Smalltalk
        for (String[] s : SMALLTALK) {
            if (Pattern.compile(s[0]).matcher(t).find() && themaErkennen(t).isEmpty()) {
                boolean ende = Pattern.compile("tschuess|auf wiedersehen|bis bald|ciao|nein,? danke").matcher(t).find();
                ObjectNode r = antwort("BOT", s[1], ende ? json.createObjectNode() : ohneErwartung(k));
                if (!ende && Pattern.compile("^(hallo|hi|hey|guten|moin|servus)").matcher(t).find()) vorschlaege(r, EINSTIEG);
                return r;
            }
        }

        // 5) Anliegen erkennen
        List<Thema> erkannt = themaErkennen(t);
        if (erkannt.size() == 1) return ausThema(erkannt.getFirst(), z);
        if (erkannt.size() > 1) {
            List<String> namen = erkannt.stream().limit(3).map(x -> THEMEN_NAMEN.get(x.id())).toList();
            ObjectNode r = antwort("BOT", "Ich bin nicht ganz sicher, was Sie meinen. Geht es um " + String.join(" oder ", namen.stream().map(n -> "„" + n + "“").toList()) + "?",
                    ohneErwartung(k));
            vorschlaege(r, namen);
            return r;
        }

        // 6) Gesprächsführung (ELIZA)
        for (Eliza e : ELIZA.subList(2, ELIZA.size())) {
            Matcher m = e.muster().matcher(t);
            if (!m.find()) continue;
            String text = e.antwort().apply(m);
            if (text.isEmpty()) {
                String rest = spiegeln(roh.replaceFirst("(?i)^.*?\\b(ich fühle mich|ich fuehle mich|ich bin)\\b", "").strip());
                text = Pattern.compile("(?i)fuehle|fühle").matcher(roh).find() ? "Warum fühlen Sie sich " + rest + "?"
                        : "Seit wann sind Sie " + rest + "? Und wie kann ich Ihnen dabei helfen?";
            }
            ObjectNode kn = ohneErwartung(k);
            kn.put("unverstanden", 0);
            return antwort("BOT", text, kn);
        }

        // 7) FAQ-Suche
        List<String> worte = Arrays.stream(t.split("\\W+")).filter(w -> w.length() > 3).toList();
        record FaqTreffer(JsonNode f, long p) {
        }
        // Bei gleicher Trefferzahl gewinnt der zuerst angelegte Eintrag (stabile Sortierung wie in der Simulation)
        Optional<FaqTreffer> faq = Optional.empty();
        for (JsonNode f : jdbc.sql("select daten from faq order by cast(daten ->> 'reihenfolge' as numeric), id").query((rs, n) -> json.readTree(rs.getString(1))).list()) {
            if (!f.path("sichtbar").asBoolean(false)) continue;
            String inhalt = normal(f.path("frage").asString() + " " + f.path("antwort").asString());
            long p = worte.stream().filter(inhalt::contains).count();
            if (faq.isEmpty() || p > faq.get().p()) faq = Optional.of(new FaqTreffer(f, p));
        }
        if (faq.isPresent() && faq.get().p() >= 2) {
            ObjectNode kn = ohneErwartung(k);
            kn.put("unverstanden", 0);
            ObjectNode r = antwort("BOT", faq.get().f().path("antwort").asString(), kn);
            links(r, List.of(new Link("Mehr in der Hilfe", "/hilfe?faq=" + faq.get().f().path("id").asString())));
            return r;
        }

        // 8) Nicht verstanden: zuerst nachfragen, dann Übergabe anbieten
        int n = k.path("unverstanden").asInt(0) + 1;
        if (n >= 3) {
            ObjectNode u = uebergabe(k, b);
            u.put("text", "Ich komme hier leider nicht weiter. " + u.path("text").asString());
            ObjectNode kn = ohneErwartung(k);
            kn.put("unverstanden", 0);
            u.set("kontext", kn);
            return u;
        }
        String gespiegelt = Pattern.compile("(?i)\\b(ich|mein|meine|mir|mich)\\b").matcher(roh).find() ? "Sie sagen „" + spiegeln(roh) + "“ – " : "";
        ObjectNode kn = ohneErwartung(k);
        kn.put("unverstanden", n);
        ObjectNode r = antwort("BOT", gespiegelt + (n == 1
                ? "das habe ich noch nicht ganz verstanden. Können Sie es mit anderen Worten beschreiben? Oft hilft ein Stichwort wie „Rechnung“, „Karte“ oder „Bescheinigung“."
                : "ich bin mir leider immer noch unsicher. Geht es um eines dieser Themen?"), kn);
        if (n == 2) vorschlaege(r, List.of(EINSTIEG.get(0), EINSTIEG.get(1), EINSTIEG.get(2), "Mit Mitarbeiter sprechen"));
        return r;
    }

    /** Antwort im Live-Chat (simulierte Mitarbeiterin). */
    public ObjectNode liveAntwort(String roh, Benutzer b) {
        String t = normal(roh);
        String name = "Jana (Kundenservice)";
        String text;
        if (t.equals("live-chat starten")) {
            text = "Hallo" + (b != null ? " " + anrede(b) : "") + ", hier ist Jana vom VitaPlus-Kundenservice. Wie kann ich Ihnen helfen?";
        } else if (Pattern.compile("(danke|tschuess|auf wiedersehen)").matcher(t).find()) {
            text = "Sehr gern! Ich wünsche Ihnen einen schönen Tag. Den Chat können Sie jetzt schließen.";
        } else {
            text = "Danke für die Information. Ich habe Ihr Anliegen notiert" + (b != null ? " und in Ihrer Kundenakte vermerkt" : "")
                    + ". Eine Kollegin aus dem Fachbereich meldet sich innerhalb von zwei Werktagen" + (b != null ? " über Ihr Postfach" : " bei Ihnen") + ". Kann ich sonst noch etwas tun?";
        }
        ObjectNode a = antwort("MITARBEITER", text, json.createObjectNode());
        a.put("name", name);
        return a;
    }

    /** Hinweis außerhalb der Live-Chat-Zeiten. */
    public ObjectNode liveGeschlossen(Benutzer b) {
        ObjectNode a = antwort("SYSTEM", Servicezeiten.geschlossenHinweis(zeit.jetztLokal(), de.vitaplus.gemeinsam.Kalender.bundesland(b)) + " Möchten Sie einen Rückruf vereinbaren?",
                json.createObjectNode());
        links(a, List.of(new Link("Rückruf vereinbaren", "/antraege/neu/RUECKRUF")));
        return a;
    }

    public boolean liveOffen(Benutzer b) {
        return Servicezeiten.chatOffen(zeit.jetztLokal(), de.vitaplus.gemeinsam.Kalender.bundesland(b));
    }
}
