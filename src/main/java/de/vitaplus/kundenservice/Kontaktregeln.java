package de.vitaplus.kundenservice;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import de.vitaplus.benutzer.Benutzer;
import tools.jackson.databind.JsonNode;

/**
 * Regeln des Kontaktcenters (Omnichannel): Kanäle, Anliegen, Abteilungen, Warteschlangen, Fristen und Vorlagen.
 * <p>
 * Anliegen mit Leistungs- bzw. Gesundheitsbezug (Leistungen, Krankengeld, Pflege) sieht – wie in der Versichertenübersicht – nur
 * die Kundenberatung im Wortlaut; das Servicecenter sieht Kanal, Zeitpunkt, Status und Zuordnung.
 */
public final class Kontaktregeln {

    private Kontaktregeln() {
    }

    /** Kanäle (Pflichtenheft 4.2). */
    public static final Map<String, String> KANAELE = geordnet(
            "TELEFON", "Telefon",
            "EMAIL", "E-Mail",
            "WEBSITE", "Website (Kontaktformular)",
            "LIVECHAT", "Live-Chat",
            "CHATBOT", "Chatbot (Übergabe)",
            "APP", "Krankenkassen-App",
            "BRIEF", "Briefpost",
            "DIGITALER_POSTEINGANG", "Digitaler Posteingang (Scan)",
            "VIDEO", "Videoberatung",
            "GESCHAEFTSSTELLE", "Geschäftsstelle");

    /** Mündliche Kanäle: keine Eingangsbestätigung, Gesprächsnotiz statt Inhalt. */
    public static final Set<String> MUENDLICH = Set.of("TELEFON", "VIDEO", "GESCHAEFTSSTELLE");

    public static final Map<String, String> ANLIEGEN = geordnet(
            "MITGLIEDSCHAFT", "Mitgliedschaft & Versicherungsschutz",
            "BEITRAG", "Beiträge & Zahlungen",
            "FAMILIE", "Familienversicherung",
            "BESCHEINIGUNG", "Bescheinigungen & Gesundheitskarte",
            "KONTAKTDATEN", "Adresse & Kontaktdaten",
            "LEISTUNG", "Leistungen",
            "KRANKENGELD", "Krankengeld",
            "PFLEGE", "Pflege",
            "BESCHWERDE", "Beschwerde",
            "SONSTIGES", "Sonstiges");

    public static final Set<String> ANLIEGEN_MIT_LEISTUNGSBEZUG = Set.of("LEISTUNG", "KRANKENGELD", "PFLEGE");

    /** Ersatz für Betreff und Inhalt, wo das Servicecenter den Wortlaut nicht sieht. */
    public static final String GESCHUETZT = "Anliegen mit Leistungsbezug";

    /**
     * Regelbasierte Erkennung des Anliegens aus Betreff und Text (in dieser Reihenfolge; das erste passende gilt). Anliegen mit
     * Leistungsbezug stehen vorn, damit z. B. eine Beschwerde über eine Leistung geschützt bleibt.
     */
    private static final List<Map.Entry<String, List<String>>> SCHLAGWOERTER = List.of(
            Map.entry("KRANKENGELD", List.of("krankengeld", "arbeitsunfähig", "arbeitsunfaehig", "au-bescheinigung", "krankschreibung")),
            Map.entry("PFLEGE", List.of("pflege")),
            Map.entry("LEISTUNG", List.of("zahnersatz", "zuzahlung", "heil- und kostenplan", "hilfsmittel", "reha", "kur ", "physiotherapie", "krankenhaus", "arzt", "ärzt",
                    "therapie", "medikament", "brille", "fahrtkosten", "behandlung", "operation", "kostenübernahme", "kostenerstattung")),
            Map.entry("BESCHWERDE", List.of("beschwerde", "unzufrieden", "verärgert", "frechheit", "unmöglich")),
            Map.entry("BEITRAG", List.of("beitrag", "beiträge", "zahlung", "lastschrift", "mahnung", "zusatzbeitrag", "rechnung", "rückstand")),
            Map.entry("BESCHEINIGUNG", List.of("bescheinigung", "gesundheitskarte", "versichertenkarte", "ersatzkarte", "karte")),
            Map.entry("FAMILIE", List.of("familienversicherung", "familienversichert", "ehepartner", "mitversicher")),
            Map.entry("MITGLIEDSCHAFT", List.of("mitgliedschaft", "kündigung", "kassenwechsel", "wechsel", "arbeitgeber", "mitglied")),
            Map.entry("KONTAKTDATEN", List.of("adresse", "umzug", "anschrift", "telefonnummer", "bankverbindung", "umgezogen")));

    public static final Map<String, String> ABTEILUNGEN = geordnet(
            "LEISTUNGEN", "Leistungen",
            "KRANKENGELD", "Krankengeld",
            "PFLEGEKASSE", "Pflegekasse",
            "MITGLIEDSCHAFT", "Mitgliedschaft & Beiträge",
            "BESCHWERDEMANAGEMENT", "Beschwerdemanagement",
            "DATENSCHUTZ", "Datenschutz",
            "VERTRIEB", "Vertrieb",
            "KUNDENBERATUNG", "Kundenberatung");

    /** Vorschlag der zuständigen Abteilung je Anliegen. */
    public static final Map<String, String> ZUSTAENDIGKEIT = Map.of("LEISTUNG", "LEISTUNGEN", "KRANKENGELD", "KRANKENGELD", "PFLEGE", "PFLEGEKASSE",
            "MITGLIEDSCHAFT", "MITGLIEDSCHAFT", "BEITRAG", "MITGLIEDSCHAFT", "FAMILIE", "MITGLIEDSCHAFT", "BESCHEINIGUNG", "MITGLIEDSCHAFT",
            "BESCHWERDE", "BESCHWERDEMANAGEMENT");

    /** Telefonie: Warteschlangen. Die Warteschlange „Leistungen“ bedient nur die Kundenberatung. */
    public static final Map<String, String> WARTESCHLANGEN = geordnet(
            "ALLGEMEIN", "Allgemeine Auskunft",
            "MITGLIEDSCHAFT", "Mitgliedschaft & Beiträge",
            "LEISTUNGEN", "Leistungen");

    // Status eines Kontakts (Kommunikationsstatus)
    public static final String WARTEND = "WARTEND";
    public static final String IM_GESPRAECH = "IM_GESPRAECH";
    public static final String NEU = "NEU";
    public static final String ZUGEORDNET = "ZUGEORDNET";
    public static final String IN_BEARBEITUNG = "IN_BEARBEITUNG";
    public static final String WEITERGELEITET = "WEITERGELEITET";
    public static final String ERLEDIGT = "ERLEDIGT";

    public static final Map<String, String> STATUS = geordnet(
            WARTEND, "Anruf wartet",
            IM_GESPRAECH, "Im Gespräch",
            NEU, "Neu – nicht zugeordnet",
            ZUGEORDNET, "Zugeordnet",
            IN_BEARBEITUNG, "In Bearbeitung",
            WEITERGELEITET, "Weitergeleitet",
            ERLEDIGT, "Erledigt");

    /** Mögliches doppeltes Anliegen: gleiche Person, gleiches Anliegen, noch nicht erledigt, höchstens so viele Tage auseinander. */
    public static final int DOPPEL_TAGE = 14;

    /** Telefonie: Servicelevel = Anteil der Anrufe, die nach höchstens so vielen Sekunden angenommen wurden. */
    public static final int SERVICELEVEL_SEKUNDEN = 20;

    /** Identifikation am Telefon: Geburtsdatum und ein weiteres Merkmal; nach so vielen Fehlversuchen keine Auskunft mehr. */
    public static final int MAX_IDENTIFIKATIONSVERSUCHE = 3;

    // Rückrufe
    public static final String RUECKRUF_OFFEN = "OFFEN";
    public static final String RUECKRUF_ERLEDIGT = "ERLEDIGT";
    public static final String RUECKRUF_NICHT_ERREICHT = "NICHT_ERREICHT";
    public static final int MAX_RUECKRUFVERSUCHE = 3;
    /** Rückrufzeiten (Servicezeiten des Telefons) */
    public static final String RUECKRUF_AB = "08:00";
    public static final String RUECKRUF_BIS = "18:00";

    public static final int MAX_TEXT = 5000;
    public static final int MAX_BETREFF = 150;
    public static final int MAX_NOTIZ = 2000;
    public static final int MAX_SMS = 480;

    /** Versandkanäle für Nachrichten aus dem Kontaktcenter. */
    public static final Map<String, String> VERSANDKANAELE = geordnet("POSTFACH", "Postfach (App)", "EMAIL", "E-Mail", "BRIEF", "Brief", "SMS", "SMS");

    public static final String SERVICETELEFON = "0800 123 456 0";

    /** Hinweis bei Eingängen in anderen Sprachen ohne geprüfte Fassung: kein maschinelles Übersetzen freier Texte. */
    public static final String DOLMETSCHER_HINWEIS = "Freie Texte werden nicht maschinell übersetzt. Für eine Antwort in der Sprache des Eingangs oder für Rückfragen "
            + "fordern Sie bitte über die Teamleitung den Dolmetscherdienst an (Telefon- oder Videodolmetschen).";

    /** Kommunikationsvorlagen; Platzhalter in geschweiften Klammern ersetzt das Kontaktcenter beim Ausfüllen. */
    public record Vorlage(String code, String titel, String betreff, String text) {
    }

    private static final String GRUSS = "\n\nFreundliche Grüße\n{mitarbeiter}\nIhre VitaPlus";

    public static final List<Vorlage> VORLAGEN = List.of(
            new Vorlage("EINGANGSBESTAETIGUNG", "Eingangsbestätigung", "Eingangsbestätigung: Ihre Nachricht vom {eingang}",
                    "{anrede},\n\nvielen Dank für Ihre Nachricht vom {eingang}{vorgang}. Sie ist bei uns eingegangen und wird bearbeitet. "
                            + "Sollten wir weitere Angaben benötigen, melden wir uns bei Ihnen." + GRUSS),
            new Vorlage("AUSKUNFT", "Allgemeine Auskunft", "Ihre Anfrage{vorgangKurz}",
                    "{anrede},\n\nvielen Dank für Ihre Anfrage{vorgang}.\n\n[Antwort ergänzen]" + GRUSS),
            new Vorlage("UNTERLAGEN", "Unterlagen anfordern", "Bitte reichen Sie Unterlagen nach{vorgangKurz}",
                    "{anrede},\n\nfür die weitere Bearbeitung{vorgang} benötigen wir noch folgende Unterlagen:\n\n- [bitte ergänzen]\n\n"
                            + "Sie können die Unterlagen über das Postfach der VitaPlus-App hochladen oder per Post schicken." + GRUSS),
            new Vorlage("WEITERGELEITET", "Weiterleitung an die Fachabteilung", "Ihr Anliegen wurde weitergeleitet{vorgangKurz}",
                    "{anrede},\n\nIhr Anliegen{vorgang} haben wir an unsere Fachabteilung {abteilung} weitergeleitet. Von dort erhalten Sie eine Antwort." + GRUSS),
            new Vorlage("RUECKRUF_NICHT_ERREICHT", "Rückruf – nicht erreicht", "Wir haben versucht, Sie zu erreichen",
                    "{anrede},\n\nwir haben wie vereinbart versucht, Sie telefonisch zu erreichen – leider ohne Erfolg. Bitte rufen Sie uns an "
                            + "(Servicetelefon " + SERVICETELEFON + ", kostenfrei) oder schreiben Sie uns über das Postfach der VitaPlus-App." + GRUSS));

    public static Vorlage vorlage(String code) {
        return VORLAGEN.stream().filter(v -> v.code().equals(code)).findFirst().orElse(null);
    }

    public static boolean leistungsbezogenesAnliegen(String anliegen) {
        return ANLIEGEN_MIT_LEISTUNGSBEZUG.contains(anliegen);
    }

    /** Kontakt oder Rückruf mit Leistungsbezug? */
    public static boolean leistungsbezogen(JsonNode kontakt) {
        return leistungsbezogenesAnliegen(kontakt.path("anliegen").asString("")) || kontakt.path("dokumentLeistungsbezug").asBoolean(false);
    }

    /** Darf die Person Anrufe dieser Warteschlange annehmen? */
    public static boolean darfWarteschlange(String warteschlange, Benutzer b) {
        return !"LEISTUNGEN".equals(warteschlange) || Kundenregeln.leistungsbezug(b);
    }

    /** Anliegen aus Betreff und Text erkennen; {@code SONSTIGES}, wenn kein Schlagwort passt. */
    public static String anliegenErkennen(String betreff, String text) {
        String s = " " + ((betreff == null ? "" : betreff) + " " + (text == null ? "" : text)).toLowerCase(Locale.GERMAN) + " ";
        for (Map.Entry<String, List<String>> e : SCHLAGWOERTER) {
            for (String w : e.getValue()) if (s.contains(w)) return e.getKey();
        }
        return "SONSTIGES";
    }

    /** Das Schlagwort, an dem die Regel das Anliegen erkannt hat (für die Begründung), sonst leer. */
    public static String schlagwort(String anliegen, String betreff, String text) {
        String s = " " + ((betreff == null ? "" : betreff) + " " + (text == null ? "" : text)).toLowerCase(Locale.GERMAN) + " ";
        for (Map.Entry<String, List<String>> e : SCHLAGWOERTER) {
            if (!e.getKey().equals(anliegen)) continue;
            for (String w : e.getValue()) if (s.contains(w)) return w.strip();
        }
        return "";
    }

    private static final Pattern VERSICHERTENNUMMER = Pattern.compile("\\b([A-Z]\\d{9})\\b");
    private static final Pattern VORGANGSNUMMER = Pattern.compile("\\b(V[GP]-\\d{4}-\\d{6})\\b");

    public static List<String> versichertennummernIn(String... texte) {
        return treffer(VERSICHERTENNUMMER, texte);
    }

    public static List<String> vorgangsnummernIn(String... texte) {
        return treffer(VORGANGSNUMMER, texte);
    }

    private static List<String> treffer(Pattern p, String... texte) {
        List<String> l = new ArrayList<>();
        for (String t : texte) {
            if (t == null) continue;
            Matcher m = p.matcher(t);
            while (m.find()) if (!l.contains(m.group(1))) l.add(m.group(1));
        }
        return l;
    }

    private static Map<String, String> geordnet(String... paare) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < paare.length; i += 2) m.put(paare[i], paare[i + 1]);
        return java.util.Collections.unmodifiableMap(m);
    }
}
