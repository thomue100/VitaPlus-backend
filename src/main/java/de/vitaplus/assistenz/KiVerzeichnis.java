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
