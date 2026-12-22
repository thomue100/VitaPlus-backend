package de.vitaplus.assistenz;

import java.util.List;

/**
 * Verzeichnis der eingesetzten KI-Komponenten (Dokumentationspflicht, Modul 8): Zweck, Verfahren, verwendete und ausgeschlossene
 * Daten, menschliche Aufsicht und die Einordnung nach der EU-KI-Verordnung. Die Einordnung ist die fachliche Einschätzung des
 * Herstellers; die rechtliche Bewertung bestätigen Datenschutz und Rechtsabteilung vor der Produktivsetzung.
 */
public final class KiVerzeichnis {

    private KiVerzeichnis() {
    }

    public static final String POSTEINGANG_ANLIEGEN = "POSTEINGANG_ANLIEGEN";
    public static final String SPRACHE = "SPRACHE";
    public static final String DRINGLICHKEIT = "DRINGLICHKEIT";
    public static final String WEITERLEITUNG = "WEITERLEITUNG";
    public static final String DOPPELANFRAGE = "DOPPELANFRAGE";
    public static final String CHATBOT = "CHATBOT";
    public static final String DOKUMENTTYP = "DOKUMENTTYP";
    public static final String DOKUMENTANGABEN = "DOKUMENTANGABEN";
    public static final String VERLAUFSZUSAMMENFASSUNG = "VERLAUFSZUSAMMENFASSUNG";
    public static final String ANTWORTVORSCHLAG = "ANTWORTVORSCHLAG";
    public static final String WISSENSASSISTENT = "WISSENSASSISTENT";
    public static final String UEBERSETZUNG = "UEBERSETZUNG";
    public static final String PROGNOSE = "PROGNOSE";

    /**
     * @param lernend    true, wenn die Komponente aus Beispielen lernt (Textmodell mit Versionen)
     * @param vorschlaege true, wenn die Komponente Vorschläge ins Protokoll schreibt
     */
    public record Komponente(String code, String name, String zweck, String verfahren, String eingaben, String nichtVerwendet, String aufsicht,
                             String einstufung, String begruendungEinstufung, String verantwortlich, boolean lernend, boolean vorschlaege, String ort) {
    }

    private static final String KEIN_HOCHRISIKO = "Kein Hochrisiko-KI-System";
    private static final String KEINE_LEISTUNG = "Die Komponente bewertet keine Ansprüche auf Leistungen und trifft keine Entscheidungen über Versicherte (vgl. Anhang III Nr. 5 KI-VO); "
            + "sie macht gekennzeichnete Vorschläge, die Mitarbeitende prüfen, ändern oder ablehnen.";

    public static final List<Komponente> KOMPONENTEN = List.of(
            new Komponente(POSTEINGANG_ANLIEGEN, "Einordnung eingehender Nachrichten",
                    "Ordnet schriftliche Eingänge (E-Mail, Kontaktformular, App, Brief, Scan, Chat-Übergaben) einem Anliegen zu, damit sie schneller bei der richtigen Stelle landen.",
                    "Lernendes Textmodell (Naive Bayes auf Wortstatistik), lokal im Backend; Begründung über die ausschlaggebenden Wörter. Vor dem Modell greift eine "
                            + "Schutzregel: Erkennt sie einen Leistungsbezug (Leistungen, Krankengeld, Pflege), wird das Modell nicht angewendet.",
                    "Betreff und Text des Eingangs. Training: freigegebene Beispieltexte und pseudonymisierte, von der CRM-Administration freigegebene Korrekturen.",
                    "Texte mit Leistungs- oder Gesundheitsbezug werden nie zum Training verwendet; keine Daten an externe Dienste; keine Profile über Personen.",
                    "Jeder Vorschlag ist als KI-Vorschlag gekennzeichnet und wird übernommen, geändert oder abgelehnt; Korrekturen fließen erst nach Freigabe in eine neue Modellversion.",
                    KEIN_HOCHRISIKO, KEINE_LEISTUNG, "CRM-Administration (Modellpflege), Teamleitung Kundenservice (Anwendung)", true, true, "Kontaktcenter"),
            new Komponente(SPRACHE, "Spracherkennung",
                    "Erkennt die Sprache eines Eingangs, damit passende freigegebene Textbausteine angeboten werden können.",
                    "Regeln: Schrift (arabisch, kyrillisch), typische kurze Wörter und Sonderzeichen; kein lernendes Verfahren.",
                    "Betreff und Text des Eingangs.", "Keine Übersetzung freier Texte, keine externen Dienste.",
                    "Anzeige als Hinweis am Kontakt; Mitarbeitende entscheiden, ob und in welcher Sprache geantwortet wird.",
                    KEIN_HOCHRISIKO, "Hilfsfunktion ohne Entscheidung über Personen.", "CRM-Administration", false, false, "Kontaktcenter"),
            new Komponente(DRINGLICHKEIT, "Dringlichkeit",
                    "Weist auf Eingänge hin, die wegen genannter Fristen, Mahnungen oder ausdrücklicher Eile zuerst bearbeitet werden sollten.",
                    "Regeln: Merkwörter (z. B. Frist, Mahnung, dringend) und genannte Termine; kein lernendes Verfahren.",
                    "Betreff und Text des Eingangs.", "Keine Bewertung der Person.",
                    "Hinweis in Liste und Detail; die Reihenfolge der Bearbeitung legen Mitarbeitende und Teamleitung fest.",
                    KEIN_HOCHRISIKO, "Hilfsfunktion zur Priorisierung von Arbeit, ohne Entscheidung über Leistungen.", "Teamleitung Kundenservice", false, false, "Kontaktcenter"),
            new Komponente(WEITERLEITUNG, "Weiterleitungsvorschlag",
                    "Schlägt die zuständige Abteilung vor. Anliegen mit Leistungsbezug gehen immer an die Sachbearbeitung der Fachabteilung.",
                    "Zuständigkeitstabelle je Anliegen auf Grundlage der Einordnung; kein eigenes lernendes Verfahren.",
                    "Das (vorgeschlagene oder bestätigte) Anliegen.", "Keine Inhalte des Eingangs darüber hinaus.",
                    "Die Abteilung ist im Formular nur vorbelegt; weitergeleitet wird erst auf Knopfdruck.",
                    KEIN_HOCHRISIKO, KEINE_LEISTUNG, "Teamleitung Kundenservice", false, false, "Kontaktcenter"),
            new Komponente(DOPPELANFRAGE, "Erkennung möglicher Doppelanfragen",
                    "Findet offene Kontakte derselben Person mit inhaltlich ähnlichem Text, auch über verschiedene Kanäle.",
                    "Textähnlichkeit (Kosinus der Wortvektoren) ab " + Math.round(Aehnlichkeit.DOPPEL_AB * 100) + " %; Begründung über gemeinsame Wörter.",
                    "Texte offener Kontakte derselben Person aus den letzten 30 Tagen.", "Kontakte anderer Personen.",
                    "Hinweis am Kontakt; verknüpft oder als Doppel abgeschlossen wird nur auf Knopfdruck.",
                    KEIN_HOCHRISIKO, "Hilfsfunktion ohne Entscheidung über Personen.", "Teamleitung Kundenservice", false, true, "Kontaktcenter"),
            new Komponente(DOKUMENTTYP, "Erkennung von Dokumenttypen",
                    "Erkennt, welches Dokument im Digitalen Posteingang oder als Anhang eingegangen ist (z. B. Studienbescheinigung, Kündigungsbestätigung, "
                            + "SEPA-Mandat, Meldebescheinigung), und schlägt Anliegen, Weiterleitung und Vorgangsart vor.",
                    "Lernendes Textmodell (Naive Bayes) auf der Textebene des Dokuments. Davor greifen Schutzregeln für Dokumente mit Leistungs- oder "
                            + "Gesundheitsbezug (z. B. Arbeitsunfähigkeitsbescheinigung, Heil- und Kostenplan, Verordnung, Befund): Sie werden nur als solche "
                            + "erkannt und an die Sachbearbeitung geleitet. Keine eigene Texterkennung: Bilder ohne Textebene prüfen Mitarbeitende.",
                    "Textebene hochgeladener PDF-Dateien und der vom Scan-Dienstleister erkannte Text. Training: freigegebene Beispieldokumente und "
                            + "pseudonymisierte, freigegebene Korrekturen.",
                    "Dokumente mit Leistungs- oder Gesundheitsbezug werden weder ausgewertet noch zum Training verwendet; keine externen Dienste.",
                    "Der Typ ist ein gekennzeichneter Vorschlag und wird übernommen, geändert oder abgelehnt; das Servicecenter öffnet Dokumente mit Leistungsbezug nicht.",
                    KEIN_HOCHRISIKO, KEINE_LEISTUNG, "CRM-Administration (Modellpflege), Teamleitung Kundenservice (Anwendung)", true, true, "Kontaktcenter"),
            new Komponente(DOKUMENTANGABEN, "Extraktion von Dokumentangaben",
                    "Liest Angaben mit Fundstelle aus, z. B. Versichertennummer, Name, Anschrift, IBAN, Semester oder Ende der bisherigen Mitgliedschaft, "
                            + "damit sie nicht abgetippt werden müssen und ein Vorgang vorbelegt werden kann.",
                    "Muster (reguläre Ausdrücke) mit Prüfungen, z. B. Prüfziffer der IBAN; kein lernendes Verfahren.",
                    "Textebene des Dokuments.",
                    "Bei Dokumenten mit Leistungsbezug nur Angaben zur Zuordnung (Versichertennummer, Name, Geburtsdatum, Ausstellungsdatum, Vorgangsnummer) "
                            + "ohne umgebenden Text; keine Diagnosen, Zeiträume, Beträge oder Befunde.",
                    "Jede Angabe wird einzeln übernommen, korrigiert oder abgelehnt; zugeordnet oder verknüpft wird erst mit der Übernahme.",
                    KEIN_HOCHRISIKO, KEINE_LEISTUNG, "Teamleitung Kundenservice", false, true, "Kontaktcenter"),
            new Komponente(VERLAUFSZUSAMMENFASSUNG, "Zusammenfassung der Kontakthistorie",
                    "Fasst in der Kundensicht (360°) auf Knopfdruck zusammen, was mit einer Person zuletzt los war: Kontakte, offene Vorgänge und "
                            + "Beschwerden, wiederkehrende Anliegen und die Kernsätze der letzten Nachrichten.",
                    "Extraktiv und regelbasiert: Zählungen aus dem Verlauf und je Nachricht der Satz mit dem meisten Inhalt (Inhaltswörter, Fragen, "
                            + "Bitten, Fristen); es wird kein neuer Text formuliert. Jede Aussage verweist auf ihre Quelle.",
                    "Kontaktverlauf, Vorgänge und Beschwerden der Person in der Sicht der angemeldeten Rolle.",
                    "Inhalte mit Leistungs- oder Gesundheitsbezug nur für die Kundenberatung; für andere Rollen erscheint nur „Anliegen mit "
                            + "Leistungsbezug“ mit Datum. Kein Training, keine Profile, im Protokoll keine Inhalte.",
                    "Als KI-Zusammenfassung gekennzeichnet; Mitarbeitende prüfen sie an den Quellen, bewerten sie als zutreffend oder nicht "
                            + "und übernehmen sie bei Bedarf geändert in eine Notiz.",
                    KEIN_HOCHRISIKO, KEINE_LEISTUNG, "Teamleitung Kundenservice", false, true, "Kundensicht 360°, Kontaktcenter"),
            new Komponente(ANTWORTVORSCHLAG, "Antwortvorschläge",
                    "Schlägt zu einem schriftlichen Eingang eine Antwort vor: Versandvorlage mit dem passenden freigegebenen Antwortbaustein "
                            + "aus dem Wissensmanagement.",
                    "Auswahl unter den freigegebenen Antwortbausteinen nach Anliegen und Textähnlichkeit (Kosinus der Wortvektoren); der Baustein "
                            + "wird unverändert eingesetzt, nur Anrede und Bezug werden ausgefüllt. Keine Texterzeugung.",
                    "Betreff, Text und Anliegen des Eingangs; die gültigen Antwortbausteine.",
                    "Bei Leistungs- oder Gesundheitsbezug keine inhaltliche Antwort, nur die Vorlage „Weiterleitung an die Fachabteilung“. "
                            + "Im Protokoll weder Anschreiben noch Name.",
                    "Der Vorschlag steht nur im Formular; Mitarbeitende prüfen und ändern ihn und versenden ihn selbst. Das Protokoll hält fest, "
                            + "ob er unverändert, geändert oder gar nicht verwendet wurde.",
                    KEIN_HOCHRISIKO, KEINE_LEISTUNG, "Wissensredaktion (Bausteine), Teamleitung Kundenservice (Anwendung)", false, true, "Kundensicht 360°"),
            new Komponente(UEBERSETZUNG, "Mehrsprachige Antwortbausteine",
                    "Bietet zu Eingängen in Englisch, Türkisch, Arabisch, Russisch, Ukrainisch oder Polnisch die vom Übersetzungsdienst geprüfte "
                            + "Fassung des passenden Antwortbausteins an – mit Anrede, Dank und Gruß in dieser Sprache und darunter der maßgeblichen deutschen Fassung.",
                    "Spracherkennung (Regeln), Auswahl unter den geprüften Fassungen über gemeinsame Wortstämme (Kosinus der Stammvektoren, ab "
                            + Math.round(Aehnlichkeit.STAEMME_AB * 100) + " %). Es wird nichts maschinell übersetzt: Fassungen und Rahmentexte "
                            + "sind von Menschen übersetzt und geprüft; die Fassungen pflegt die Wissensredaktion mit Vier-Augen-Freigabe.",
                    "Betreff, Text und Anliegen des Eingangs; die geprüften Fassungen der gültigen Antwortbausteine.",
                    "Freie Texte (Eingänge, eigene Ergänzungen) werden nicht übersetzt; ohne passende geprüfte Fassung wird auf Deutsch geantwortet "
                            + "und auf den Dolmetscherdienst hingewiesen. Eine Fassung, deren deutscher Baustein sich geändert hat, wird nicht angeboten. "
                            + "Die Demo-Fassungen und Rahmentexte sind Demo-Übersetzungen und vor der Produktivsetzung vom Übersetzungsdienst zu prüfen.",
                    "Wie beim Antwortvorschlag: nur im Formular, Mitarbeitende wählen die Antwortsprache, prüfen und senden selbst; das Protokoll "
                            + "hält die Sprache und die Verwendung fest.",
                    KEIN_HOCHRISIKO, "Hilfsfunktion mit freigegebenen Texten, ohne Entscheidung über Personen.",
                    "Wissensredaktion (Fassungen), Übersetzungsdienst (Prüfung), Teamleitung Kundenservice (Anwendung)", false, false, "Kundensicht 360°"),
            new Komponente(WISSENSASSISTENT, "Wissensassistent",
                    "Findet zu einer Frage in eigenen Worten die passenden Wissensartikel und zeigt den Abschnitt, in dem die Antwort steht.",
                    "Textähnlichkeit zwischen Frage und den Abschnitten der gültigen Artikel; Begründung über die gemeinsamen Wörter. Keine frei "
                            + "formulierten Antworten, nur Fundstellen aus freigegebenen Artikeln.",
                    "Die Frage (nur für die Suche, nicht gespeichert); die gültigen Artikel, die die Rolle lesen darf.",
                    "Der Fragetext wird nicht protokolliert (er kann Versichertendaten enthalten); im Protokoll stehen nur Zeitpunkt, Person und "
                            + "gezeigte Artikel.",
                    "Mitarbeitende lesen den Artikel selbst und melden, ob er geholfen hat; fehlt Wissen, melden sie der Redaktion eine Lücke.",
                    KEIN_HOCHRISIKO, "Hilfsfunktion zum Auffinden freigegebener Inhalte, ohne Entscheidung über Personen.", "Wissensredaktion", false, true, "Wissen"),
            new Komponente(PROGNOSE, "Prognose des Serviceaufkommens",
                    "Sagt das Aufkommen im Kundenservice für die nächsten vier Wochen voraus (Kontakte je Arbeitstag und Kanal, mit Spanne) und "
                            + "leitet daraus den Personalbedarf je Tag ab.",
                    "Zerlegung des Verlaufs in Grundniveau, Entwicklung zum Vorjahr, Wochentags- und Monatsfaktor; Spanne und Güte aus einem Rückblick "
                            + "(Vorhersage von drei früheren Stichtagen, verglichen mit dem Ist). Personalbedarf: Telefon nach Erlang C für die Spitzenstunde "
                            + "und das Service-Level-Ziel, schriftliche Kanäle nach Bearbeitungszeit; Planungsannahmen pflegt die Teamleitung.",
                    "Tageswerte des Servicecenters je Kanal (Gesamtwerte, bis zu 24 Monate), Service-Level-Ziel, Planungsannahmen, Zahl der Mitarbeitenden.",
                    "Keine Werte je Person, keine Inhalte von Kontakten; die Prognose betrifft nur den Kundenservice als Ganzes.",
                    "Die Teamleitung übernimmt die Prognose als Personalplanung, ändert den Bedarf einzelner Tage mit Begründung oder lehnt sie ab; "
                            + "jede Entscheidung steht im KI-Protokoll. Dienstpläne einzelner Personen erstellt weiterhin die Teamleitung.",
                    KEIN_HOCHRISIKO, "Planungshilfe für den Kundenservice als Ganzes; keine Bewertung oder Steuerung einzelner Beschäftigter (vgl. Anhang III Nr. 4 KI-VO).",
                    "Teamleitung Kundenservice", false, true, "Servicecenter"),
            new Komponente(CHATBOT, "Digitaler Assistent der Online-Geschäftsstelle",
                    "Beantwortet allgemeine Serviceanfragen der Versicherten rund um die Uhr und übergibt an das Kontaktcenter, wenn er nicht weiterhilft.",
                    "Regelbasiert (Erkennung von Anliegen und geführte Dialoge); kein lernendes Verfahren, keine Texterzeugung.",
                    "Eingaben im Chat während der Sitzung.", "Keine Speicherung der Chatverläufe zum Training; keine Leistungsentscheidungen.",
                    "Übergaben erscheinen im Kontaktcenter (Kanal „Chatbot“) und werden von Mitarbeitenden bearbeitet.",
                    KEIN_HOCHRISIKO, "Regelbasierter Dialog ohne lernendes Verfahren; Versicherte sehen, dass sie mit einem digitalen Assistenten sprechen.",
                    "Online-Geschäftsstelle", false, false, "Online-Geschäftsstelle"));

    public static Komponente komponente(String code) {
        return KOMPONENTEN.stream().filter(k -> k.code().equals(code)).findFirst().orElse(null);
    }

    public static String name(String code) {
        Komponente k = komponente(code);
        return k == null ? code : k.name();
    }
}
