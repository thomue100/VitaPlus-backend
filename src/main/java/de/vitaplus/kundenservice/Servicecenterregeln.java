package de.vitaplus.kundenservice;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Regeln des Servicecenters (VitaSale Modul 4): Standorte, Anwesenheit, Lösungsarten der Gesprächskategorisierung, Skills,
 * Service-Level-Ziele, Kennzahlen und Grenzen der mitarbeiterbezogenen Auswertung sowie der Kriterienkatalog der
 * Gesprächsbewertung.
 *
 * Mitarbeiterbezogene Auswertungen (Entscheidung 2026-12-17): Einzelwerte sieht nur die Person selbst und ihre eigene Teamleitung,
 * ohne Rangliste, erst ab {@value #MINDEST_KONTAKTE} Kontakten im Zeitraum und höchstens für {@value #AUSWERTUNG_MAX_TAGE} Tage;
 * Tageswerte werden danach gelöscht. Teamwerte erst ab {@value #MINDEST_TEAMGROESSE} Mitgliedern. Jeder Abruf durch die Teamleitung
 * wird protokolliert.
 * Gesprächsbewertungen sind Stichproben zum Coaching, für die bewertete Person sichtbar und werden nach
 * {@value #BEWERTUNG_AUFBEWAHRUNG_MONATE} Monaten gelöscht; Gespräche werden nicht aufgezeichnet.
 */
public final class Servicecenterregeln {

    private Servicecenterregeln() {
    }

    /** Servicecenter-Standorte (Servicecenter-Zuordnung). */
    public static final Map<String, String> STANDORTE = geordnet("BERLIN", "Servicecenter Berlin", "LEIPZIG", "Servicecenter Leipzig",
            "MUENCHEN", "Servicecenter München");

    /** Anwesenheit; Anrufe annehmen nur „Verfügbar“ (und „Nacharbeit“ nach dem eigenen Gespräch). */
    public static final Map<String, String> ANWESENHEIT = geordnet("VERFUEGBAR", "Verfügbar", "NACHARBEIT", "Nacharbeit", "PAUSE", "Pause",
            "BESPRECHUNG", "Besprechung/Schulung", "ABWESEND", "Abwesend");
    public static final Set<String> NIMMT_ANRUFE = Set.of("VERFUEGBAR", "NACHARBEIT");

    /** Lösungsart eines Gesprächs (Gesprächskategorisierung; Grundlage der Erstlösungsquote). */
    public static final Map<String, String> LOESUNGEN = geordnet("ERSTLOESUNG", "Im Gespräch gelöst", "VORGANG", "Vorgang angelegt oder fortgeführt",
            "RUECKRUF", "Rückruf vereinbart", "WEITERGELEITET", "An Fachabteilung weitergeleitet", "OHNE", "Ohne Lösung (abgebrochen, falsch verbunden)");

    public static final Map<String, String> SPRACHEN = geordnet("de", "Deutsch", "en", "Englisch", "tr", "Türkisch", "ru", "Russisch", "ar", "Arabisch",
            "pl", "Polnisch", "uk", "Ukrainisch");

    /** Kriterienkatalog der Gesprächsbewertung; Skala 1 (nicht erfüllt) bis 4 (vorbildlich), leer = nicht beurteilbar. */
    public static final Map<String, String> KRITERIEN = geordnet(
            "GESPRAECHSFUEHRUNG", "Begrüßung und Gesprächsführung",
            "IDENTIFIKATION", "Identifikation und Datenschutz",
            "ANLIEGEN", "Anliegen erfasst und verstanden",
            "AUSKUNFT", "Auskunft richtig und vollständig",
            "LOESUNG", "Lösung und nächste Schritte",
            "DOKUMENTATION", "Dokumentation");
    public static final Map<Integer, String> SKALA = Map.of(1, "nicht erfüllt", 2, "teilweise erfüllt", 3, "erfüllt", 4, "vorbildlich");

    public static final int MINDEST_KONTAKTE = 20;
    public static final int MINDEST_TEAMGROESSE = 3;
    public static final int AUSWERTUNG_MAX_TAGE = 90;
    public static final int BEWERTUNG_AUFBEWAHRUNG_MONATE = 12;
    public static final int STICHPROBE_TAGE = 30;
    public static final int MAX_TEAMNAME = 60;
    public static final int MAX_TEXT = 2000;
    public static final int MAX_DURCHWAHL = 20;

    /** Standardwerte der Service-Level-Ziele (einstellbar durch die CRM-Administration). */
    public static final int STANDARD_SL_PROZENT = 80;
    public static final int STANDARD_SL_SEKUNDEN = Kontaktregeln.SERVICELEVEL_SEKUNDEN;
    public static final int STANDARD_ERSTLOESUNG_ZIEL = 70;
    public static final int STANDARD_WIEDERKONTAKT_TAGE = 7;

    public record Ziele(int slProzent, int slSekunden, int erstloesungZiel, int wiederkontaktTage) {
    }

    public static Ziele ziele(JsonNode einstellung) {
        JsonNode e = einstellung == null ? null : einstellung;
        return new Ziele(wert(e, "slProzent", STANDARD_SL_PROZENT), wert(e, "slSekunden", STANDARD_SL_SEKUNDEN),
                wert(e, "erstloesungZiel", STANDARD_ERSTLOESUNG_ZIEL), wert(e, "wiederkontaktTage", STANDARD_WIEDERKONTAKT_TAGE));
    }

    private static int wert(JsonNode e, String feld, int standard) {
        return e != null && e.path(feld).isIntegralNumber() ? e.path(feld).asInt() : standard;
    }

    /** Prüft neue Ziele: Service-Level 50–100 % in 5–120 s, Erstlösungsziel 30–100 %, Wiederkontakt 1–30 Tage. */
    public static Ziele zielePruefen(JsonNode d) {
        int sl = zahl(d, "slProzent", 50, 100, "Das Service-Level-Ziel liegt zwischen 50 und 100 %.");
        int sek = zahl(d, "slSekunden", 5, 120, "Die Annahmezeit liegt zwischen 5 und 120 Sekunden.");
        int el = zahl(d, "erstloesungZiel", 30, 100, "Das Erstlösungsziel liegt zwischen 30 und 100 %.");
        int wk = zahl(d, "wiederkontaktTage", 1, 30, "Der Zeitraum für Wiederkontakte liegt zwischen 1 und 30 Tagen.");
        return new Ziele(sl, sek, el, wk);
    }

    private static int zahl(JsonNode d, String feld, int min, int max, String fehler) {
        JsonNode x = d == null ? null : d.path(feld);
        if (x == null || !x.isIntegralNumber() || x.asInt() < min || x.asInt() > max) throw new ApiFehler(400, fehler, feld);
        return x.asInt();
    }

    /** Rollen mit Mitarbeiterprofil im Servicecenter. */
    public static final Set<String> PROFILROLLEN = Set.of(Benutzer.KUNDENBERATER, Benutzer.SERVICECENTER, Benutzer.TEAMLEITER);

    /** Skills, die ohne Leistungsbezug (Servicecenter) nicht zulässig sind. */
    public static boolean skillErlaubt(String rolle, String anliegenOderWarteschlange) {
        if (!Benutzer.SERVICECENTER.equals(rolle)) return true;
        return !Kontaktregeln.ANLIEGEN_MIT_LEISTUNGSBEZUG.contains(anliegenOderWarteschlange) && !"LEISTUNGEN".equals(anliegenOderWarteschlange);
    }

    // ------------------------------------------------------------------ Kennzahlen

    /**
     * Zählfelder eines Tageswerts; Summen lassen sich über Tage und Personen addieren. GESAMT: alle Eingänge des Tages;
     * je Person: die von ihr bearbeiteten Kontakte (ohne Eingangs-, Warte- und Wiederkontaktwerte).
     */
    public static final List<String> ZAEHLER = List.of("eingegangen", "anrufe", "angeboten", "angenommen", "wartezeitSek", "imServicelevel",
            "gespraechszeitSek", "gespraeche", "kontakte", "bearbeitet", "kategorisiert", "erstloesung", "mitPerson", "wiederkontakt");

    public static void addieren(ObjectNode summe, JsonNode tageswert) {
        for (String f : ZAEHLER) summe.put(f, summe.path(f).asLong(0) + tageswert.path(f).asLong(0));
        summe.put("wartezeitMaxSek", Math.max(summe.path("wartezeitMaxSek").asLong(0), tageswert.path("wartezeitMaxSek").asLong(0)));
        ObjectNode k = summe.withObject("kanaele");
        tageswert.path("kanaele").properties().forEach(e -> k.put(e.getKey(), k.path(e.getKey()).asLong(0) + e.getValue().asLong(0)));
    }

    /** Quote in ganzen Prozent oder null ohne Grundgesamtheit. */
    public static Long quote(long teil, long ganzes) {
        return ganzes <= 0 ? null : Math.round(100.0 * teil / ganzes);
    }

    private static Long schnitt(long summe, long anzahl) {
        return anzahl <= 0 ? null : Math.round((double) summe / anzahl);
    }

    /** Kennzahlen für die Ausgabe: Summen, Durchschnitte und Quoten; dazu, ob die Ziele erreicht sind. */
    public static void auswerten(ObjectNode o, JsonNode s, Ziele z) {
        for (String f : List.of("eingegangen", "anrufe", "angenommen", "kontakte", "bearbeitet", "kategorisiert")) o.put(f, s.path(f).asLong(0));
        setze(o, "bearbeitungszeitSek", schnitt(s.path("gespraechszeitSek").asLong(0), s.path("gespraeche").asLong(0)));
        setze(o, "wartezeitSek", schnitt(s.path("wartezeitSek").asLong(0), s.path("angenommen").asLong(0)));
        o.put("wartezeitMaxSek", s.path("wartezeitMaxSek").asLong(0));
        setze(o, "servicelevel", quote(s.path("imServicelevel").asLong(0), s.path("angeboten").asLong(0)));
        setze(o, "annahmequote", quote(s.path("angenommen").asLong(0), s.path("angeboten").asLong(0)));
        setze(o, "erstloesungsquote", quote(s.path("erstloesung").asLong(0), s.path("kategorisiert").asLong(0)));
        setze(o, "wiederkontaktquote", quote(s.path("wiederkontakt").asLong(0), s.path("mitPerson").asLong(0)));
        o.put("servicelevelErfuellt", o.path("servicelevel").isNumber() && o.path("servicelevel").asLong() >= z.slProzent());
        o.put("erstloesungErfuellt", o.path("erstloesungsquote").isNumber() && o.path("erstloesungsquote").asLong() >= z.erstloesungZiel());
        if (s.path("kanaele").isObject()) o.set("kanaele", s.path("kanaele").deepCopy());
    }

    private static void setze(ObjectNode o, String feld, Long wert) {
        if (wert == null) o.putNull(feld);
        else o.put(feld, wert);
    }

    /** Bewertung: Anteil der erreichten Punkte an den beurteilten Kriterien in Prozent (null, wenn nichts beurteilt). */
    public static Long bewertungProzent(JsonNode kriterien) {
        int punkte = 0, max = 0;
        for (String k : KRITERIEN.keySet()) {
            JsonNode x = kriterien.path(k);
            if (x.isIntegralNumber()) {
                punkte += x.asInt();
                max += 4;
            }
        }
        return max == 0 ? null : Math.round(100.0 * punkte / max);
    }

    /** Gesamtwerte je Tag (ohne Personenbezug) bleiben fürs Reporting so viele Monate erhalten. */
    public static final int GESAMT_AUFBEWAHRUNG_MONATE = 24;

    /** Ältester Tag mit Gesamtwerten (Reporting). */
    public static LocalDate gesamtAufbewahrungAb(LocalDate heute) {
        return heute.withDayOfMonth(1).minusMonths(GESAMT_AUFBEWAHRUNG_MONATE);
    }

    /** Ältester Tag, der je Person noch ausgewertet und gespeichert wird (Zeitraum von {@value #AUSWERTUNG_MAX_TAGE} Tagen einschließlich heute). */
    public static LocalDate aufbewahrungAb(LocalDate heute) {
        return heute.minusDays(AUSWERTUNG_MAX_TAGE - 1L);
    }

    private static Map<String, String> geordnet(String... paare) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < paare.length; i += 2) m.put(paare[i], paare[i + 1]);
        return java.util.Collections.unmodifiableMap(m);
    }
}
