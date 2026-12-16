package de.vitaplus.vertrieb;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import de.vitaplus.formulare.Formularpruefung.FeldFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Pruefregeln;
import de.vitaplus.regelwerk.Grenzwerte;
import tools.jackson.databind.JsonNode;

/**
 * Regeln der Vergütung von Vermittlungen (VitaSale): Höchstbeträge nach den Gemeinsamen Wettbewerbsgrundsätzen der
 * Aufsichtsbehörden, Prüfung der Vergütungsmodelle, Voraussetzungen der Vergütungsfähigkeit und Status. Beträge in Cent.
 * <p>
 * Rechtslage: Gewerbliche Vermittler dürfen je aufgenommenes Mitglied höchstens 3 % der monatlichen Bezugsgröße erhalten
 * (Rz. 35a), Laienwerber und Werber in Nebentätigkeit höchstens 0,7 %, aufgerundet auf volle durch 5 teilbare Euro (Rz. 34, 35).
 * Zusatzzahlungen (Betreuungs-, Bestands- oder Mengenprämien) sind unzulässig (Rz. 34a, 35b), ebenso nach Risiko gestaffelte
 * Beträge (§ 4a Abs. 1 Satz 3 SGB V). Gewerbliche Vermittler brauchen eine gewerberechtliche Erlaubnis (Rz. 35c). Die
 * Entschädigungen der Laienwerber zählen zum Werbebudget nach § 4a Abs. 3 SGB V (0,075 % der monatlichen Bezugsgröße je Mitglied).
 */
public final class Verguetungsregeln {

    /** Vergütungsklasse eines Partnertyps: Laienwerber, gewerblicher Vermittler oder keine Vergütung. */
    public static final String LAIE = "LAIE";
    public static final String GEWERBLICH = "GEWERBLICH";

    private static final Map<String, String> KLASSE_JE_TYP = Map.of("EINZELWERBER", LAIE, "LAIENWERBER", LAIE, "GEWERBLICH", GEWERBLICH,
            "SELBSTSTAENDIG", GEWERBLICH, "AFFILIATE", GEWERBLICH);

    public static final Map<String, String> KLASSEN = geordnet(LAIE, "Laienwerber / Werbung in Nebentätigkeit", GEWERBLICH, "Gewerblicher Vermittler");

    /** Höchstsätze in Promille der monatlichen Bezugsgröße. */
    private static final int PROMILLE_LAIE = 7;
    private static final int PROMILLE_GEWERBLICH = 30;
    /** Werbebudget: 0,075 % = 75 Millionstel der monatlichen Bezugsgröße je Mitglied und Haushaltsjahr. */
    private static final int MILLIONSTEL_BUDGET = 750;

    public static final Map<String, String> ABRECHNUNGSWEGE = geordnet("RECHNUNG", "Rechnung des Partners", "GUTSCHRIFT", "Gutschrift durch die Kasse");

    public static final Map<String, String> REGELSTATUS = geordnet("BEANTRAGT", "Wartet auf Compliance-Freigabe", "FREIGEGEBEN", "Freigegeben", "ABGELEHNT",
            "Abgelehnt", "ZURUECKGEZOGEN", "Zurückgezogen");

    public static final Map<String, String> VERMITTLUNGSSTATUS = geordnet("OFFEN", "Lead in Bearbeitung", "KLAERUNG", "Zuordnung in Klärung",
            "NICHT_ZUSTANDE_GEKOMMEN", "Nicht zustande gekommen", "NICHT_VERGUETUNGSFAEHIG", "Nicht vergütungsfähig", "VERGUETUNGSFAEHIG",
            "Vergütungsfähig – Prüfung offen", "GEPRUEFT", "Geprüft – Freigabe offen", "FREIGEGEBEN", "Freigegeben zur Abrechnung", "ABGERECHNET", "Abgerechnet",
            "STORNIERT", "Storniert");

    /** Stand der Vergütung, wie ihn das Partnerportal zeigt (ohne interne Prüfschritte; OFFEN = noch keine Aussage). */
    public static final Map<String, String> PORTALSTATUS = geordnet("KLAERUNG", "Zuordnung wird geprüft", "NICHT_ZUSTANDE_GEKOMMEN", "Keine Vergütung",
            "NICHT_VERGUETUNGSFAEHIG", "Nicht vergütungsfähig", "VERGUETUNGSFAEHIG", "In Prüfung", "GEPRUEFT", "In Prüfung", "FREIGEGEBEN",
            "Freigegeben für die nächste Abrechnung", "ABGERECHNET", "Abgerechnet", "STORNIERT", "Storniert");

    /** Status einer Abrechnung im Partnerportal. */
    public static final Map<String, String> PORTAL_ABRECHNUNGSSTATUS = geordnet("ERSTELLT", "Rechnung erwartet", "RECHNUNG_EINGEGANGEN", "Rechnung in Prüfung",
            "GUTSCHRIFT_ERSTELLT", "Gutschrift erstellt", "GEPRUEFT", "Rechnung geprüft", "ZAHLUNG_FREIGEGEBEN", "Zahlung angewiesen", "BEZAHLT", "Bezahlt",
            "VERRECHNET", "Ohne Zahlung (verrechnet)");

    /** Status, in denen eine Vermittlung eine Vergütung trägt oder tragen kann (für die Sperre der Doppelvergütung). */
    public static final List<String> VERGUETET = List.of("VERGUETUNGSFAEHIG", "GEPRUEFT", "FREIGEGEBEN", "ABGERECHNET");

    /** Status, in denen sich eine Vermittlung noch mit dem Lead ändert. */
    public static final List<String> LAUFEND = List.of("OFFEN", "KLAERUNG");

    public static final Map<String, String> ABRECHNUNGSSTATUS = geordnet("ERSTELLT", "Erstellt – Rechnung oder Gutschrift offen", "RECHNUNG_EINGEGANGEN",
            "Rechnung eingegangen – Prüfung offen", "GUTSCHRIFT_ERSTELLT", "Gutschrift erstellt – Zahlungsfreigabe offen", "GEPRUEFT",
            "Rechnung geprüft – Zahlungsfreigabe offen", "ZAHLUNG_FREIGEGEBEN", "Zahlung freigegeben", "BEZAHLT", "Bezahlt", "VERRECHNET",
            "Ohne Zahlung – Saldo vorgetragen");

    public static final Map<String, String> BUCHUNGSARTEN = geordnet("VERGUETUNG", "Vergütung", "STORNO", "Storno (Rückforderung)", "KORREKTUR", "Korrekturbuchung",
            "VORTRAG", "Vortrag aus Vorperiode");

    public static final Map<String, String> BUCHUNGSSTATUS = geordnet("BEANTRAGT", "Wartet auf Freigabe", "OFFEN", "Offen für die nächste Abrechnung",
            "ABGERECHNET", "Abgerechnet", "ABGELEHNT", "Abgelehnt", "ENTFALLEN", "Entfallen (vor der Abrechnung storniert)");

    public static final int HAFTUNG_MAX_MONATE = 24;

    private Verguetungsregeln() {
    }

    private static Map<String, String> geordnet(String... paare) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < paare.length; i += 2) m.put(paare[i], paare[i + 1]);
        return java.util.Collections.unmodifiableMap(m);
    }

    private static String t(JsonNode d, String feld) {
        return Partnerregeln.t(d, feld);
    }

    // ------------------------------------------------------------------ Höchstbeträge

    /** Vergütungsklasse des Partnertyps; leer, wenn der Typ nicht vergütet wird. */
    public static Optional<String> klasse(String typ, JsonNode typDaten) {
        if (typDaten != null && typDaten.has("verguetung") && !typDaten.path("verguetung").asBoolean(false)) return Optional.empty();
        return Optional.ofNullable(KLASSE_JE_TYP.get(typ));
    }

    /**
     * Klasse für eine Vermittlung: Ein Laienwerber bleibt Laienwerber, auch wenn er bei einem gewerblichen Partner geführt wird
     * (es gilt die strengere Grenze).
     */
    public static Optional<String> klasse(String typ, JsonNode typDaten, String vermittlerTyp) {
        Optional<String> k = klasse(typ, typDaten);
        if (k.isPresent() && "LAIE".equals(vermittlerTyp)) return Optional.of(LAIE);
        return k;
    }

    /** Monatliche Bezugsgröße in Cent für das Jahr des Stichtags. */
    public static long bezugsgroesseCent(LocalDate stichtag) {
        return Math.round(Grenzwerte.fuer(stichtag).bezugsgroesse() * 100);
    }

    /** Höchstbetrag je aufgenommenes Mitglied in Cent. */
    public static long hoechstbetragCent(String klasse, LocalDate stichtag) {
        long bg = bezugsgroesseCent(stichtag);
        if (LAIE.equals(klasse)) {
            long cent = bg * PROMILLE_LAIE;                         // in Tausendstel Cent
            long euro = (cent + 100_000 - 1) / 100_000;             // aufgerundet auf volle Euro
            return ((euro + 4) / 5) * 5 * 100;                      // aufgerundet auf durch 5 teilbare Euro
        }
        if (GEWERBLICH.equals(klasse)) return Math.round(bg * PROMILLE_GEWERBLICH / 1000.0);
        return 0;
    }

    /** Herleitung des Höchstbetrags in Worten (für die Berechnungsgrundlage). */
    public static String hoechstbetragHerleitung(String klasse, LocalDate stichtag) {
        int jahr = stichtag.getYear();
        String bg = euro(bezugsgroesseCent(stichtag));
        if (LAIE.equals(klasse)) {
            return "0,7 % der monatlichen Bezugsgröße " + jahr + " (" + bg + "), aufgerundet auf volle durch 5 teilbare Euro = " + euro(hoechstbetragCent(klasse, stichtag))
                    + " (Gemeinsame Wettbewerbsgrundsätze Rz. 34, 35)";
        }
        if (GEWERBLICH.equals(klasse)) {
            return "3 % der monatlichen Bezugsgröße " + jahr + " (" + bg + ") = " + euro(hoechstbetragCent(klasse, stichtag)) + " (Gemeinsame Wettbewerbsgrundsätze Rz. 35a)";
        }
        return "Keine Vergütung";
    }

    /** Werbebudget nach § 4a Abs. 3 SGB V für ein Haushaltsjahr in Cent. */
    public static long werbebudgetCent(int jahr, long mitglieder) {
        return Math.round(bezugsgroesseCent(LocalDate.of(jahr, 1, 1)) * (double) MILLIONSTEL_BUDGET / 1_000_000 * mitglieder);
    }

    /** Betrag in Euro mit deutschem Format, ohne Locale (sicher im Native Image): 1.234,50 €. */
    public static String euro(long cent) {
        boolean minus = cent < 0;
        long a = Math.abs(cent);
        String e = Long.toString(a / 100);
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < e.length(); i++) {
            if (i > 0 && (e.length() - i) % 3 == 0) s.append('.');
            s.append(e.charAt(i));
        }
        long c = a % 100;
        return (minus ? "−" : "") + s + "," + (c < 10 ? "0" : "") + c + " €";
    }

    /** Betrag aus der Eingabe („118,65“, „118.65“ oder Zahl) in Cent; leer bei ungültiger Angabe. */
    public static Optional<Long> centAus(JsonNode n) {
        if (n == null || n.isMissingNode() || n.isNull()) return Optional.empty();
        if (n.isNumber()) return Optional.of(Math.round(n.asDouble() * 100));
        String s = n.asString("").strip().replace("€", "").replace(" ", "");
        if (s.matches("^-?\\d{1,3}(\\.\\d{3})+(,\\d{1,2})?$")) s = s.replace(".", "");
        s = s.replace(',', '.');
        if (!s.matches("^-?\\d+(\\.\\d{1,2})?$")) return Optional.empty();
        return Optional.of(Math.round(Double.parseDouble(s) * 100));
    }

    // ------------------------------------------------------------------ Vergütungsmodelle

    /**
     * Ein Vergütungsmodell ist ein fester Betrag je bestätigter Mitgliedschaft mit Haftungszeit und Abrechnungsweg. Staffeln,
     * Mengen-, Bestands- oder Betreuungsprämien und nach Risiko gestaffelte Beträge lassen sich bewusst nicht abbilden.
     */
    public static List<FeldFehler> modellPruefen(JsonNode m, JsonNode typDaten, LocalDate heute) {
        List<FeldFehler> f = new ArrayList<>();
        String typ = t(m, "typ");
        Optional<String> klasse = typDaten == null ? Optional.empty() : klasse(typ, typDaten);
        if (typDaten == null) f.add(new FeldFehler("typ", "Bitte wählen Sie den Partnertyp."));
        else if (klasse.isEmpty()) f.add(new FeldFehler("typ", "Partner dieses Typs werden nicht je Vermittlung vergütet."));
        Optional<LocalDate> ab = Pruefregeln.datum(t(m, "gueltigAb"));
        if (ab.isEmpty()) f.add(new FeldFehler("gueltigAb", "Bitte geben Sie an, ab wann das Modell gilt."));
        else if (ab.get().isBefore(heute)) f.add(new FeldFehler("gueltigAb", "Ein Modell gilt frühestens ab heute; rückwirkende Änderungen sind nicht möglich."));
        Optional<Long> betrag = centAus(m.path("betrag"));
        if (betrag.isEmpty()) f.add(new FeldFehler("betrag", "Bitte geben Sie den Betrag je bestätigter Mitgliedschaft in Euro an, z. B. 100,00."));
        else if (betrag.get() <= 0) f.add(new FeldFehler("betrag", "Der Betrag muss größer als 0 € sein."));
        else if (klasse.isPresent() && ab.isPresent() && betrag.get() > hoechstbetragCent(klasse.get(), ab.get())) {
            f.add(new FeldFehler("betrag", "Der Betrag übersteigt den Höchstbetrag " + ab.get().getYear() + " von " + euro(hoechstbetragCent(klasse.get(), ab.get()))
                    + " (" + KLASSEN.get(klasse.get()) + ")."));
        }
        String h = t(m, "haftungMonate");
        if (!h.matches("^\\d{1,2}$") || Integer.parseInt(h) > HAFTUNG_MAX_MONATE) {
            f.add(new FeldFehler("haftungMonate", "Die Haftungszeit beträgt 0 bis " + HAFTUNG_MAX_MONATE + " Monate."));
        }
        if (!ABRECHNUNGSWEGE.containsKey(t(m, "abrechnungsweg"))) f.add(new FeldFehler("abrechnungsweg", "Bitte wählen Sie den Abrechnungsweg."));
        if (t(m, "begruendung").length() < 10) f.add(new FeldFehler("begruendung", "Bitte begründen Sie die Änderung (mindestens 10 Zeichen)."));
        return f;
    }

    /** Das am Stichtag gültige freigegebene Modell (größtes „gültig ab“ bis zum Stichtag). */
    public static Optional<JsonNode> gueltigesModell(List<? extends JsonNode> modelle, String typ, LocalDate stichtag) {
        JsonNode g = null;
        for (JsonNode m : modelle) {
            if (!typ.equals(t(m, "typ")) || !"FREIGEGEBEN".equals(t(m, "status"))) continue;
            LocalDate ab = Datum.parse(t(m, "gueltigAb"));
            if (ab.isAfter(stichtag)) continue;
            if (g == null || !ab.isBefore(Datum.parse(t(g, "gueltigAb")))) g = m;
        }
        return Optional.ofNullable(g);
    }

    // ------------------------------------------------------------------ Vergütungsfähigkeit

    /**
     * Voraussetzungen der Vergütungsfähigkeit (Pflichtenheft 14.6) aus dem Stand zum Zeitpunkt der Übermittlung
     * ({@code stand}) und den Ergebnissen des führenden Systems.
     *
     * @param stand          Partner-, Vermittler-, Vertrags- und Nachweisstand bei der Übermittlung
     * @param mitgliedAb     Beginn der Mitgliedschaft laut führendem System (null = nicht bestätigt)
     * @param modell         am Beginn gültiges Vergütungsmodell (null = keines)
     * @param doppelt        Nummer einer anderen Vermittlung, die für dieselbe Person bereits vergütet wird (null = keine)
     * @param partnerGesperrt Partner derzeit gesperrt
     * @return nicht erfüllte Voraussetzungen in Worten; leer = vergütungsfähig
     */
    public static List<String> maengel(JsonNode stand, String zuordnung, LocalDate mitgliedAb, JsonNode modell, String doppelt, boolean partnerGesperrt) {
        List<String> m = new ArrayList<>();
        if (!Partnerregeln.VERMITTLUNG_ERLAUBT.contains(t(stand, "partnerStatus"))) m.add("Partner war bei der Übermittlung nicht freigegeben");
        if (!Partnerregeln.VERMITTLUNG_ERLAUBT.contains(t(stand, "vermittlerStatus"))) m.add("Vermittler war bei der Übermittlung nicht freigegeben");
        if (t(stand, "klasse").isEmpty()) m.add("Partnertyp wird nicht je Vermittlung vergütet");
        if (stand.path("vertragPflicht").asBoolean(false) && !"LAEUFT".equals(t(stand, "vertragsstatus")) && !"GEKUENDIGT".equals(t(stand, "vertragsstatus"))) {
            m.add("Kein gültiger Vertrag bei der Übermittlung");
        }
        for (JsonNode n : stand.path("nachweisMaengel")) m.add("Nachweis bei der Übermittlung: " + n.asString());
        if (GEWERBLICH.equals(t(stand, "klasse")) && !stand.path("erlaubnis").asBoolean(false)) {
            m.add("Gewerberechtliche Erlaubnis (§ 34d GewO) lag bei der Übermittlung nicht vor");
        }
        if (!"EINDEUTIG".equals(zuordnung)) m.add("Zuordnung nicht eindeutig geklärt");
        if (mitgliedAb == null) m.add("Mitgliedschaft vom führenden System nicht bestätigt");
        if (modell == null) m.add("Kein freigegebenes Vergütungsmodell für den Partnertyp am Beginn der Mitgliedschaft");
        if (doppelt != null) m.add("Für diese Person wird bereits die Vermittlung " + doppelt + " vergütet");
        if (partnerGesperrt) m.add("Partner ist gesperrt");
        return m;
    }

    /** Ende der Haftungszeit: so lange führt das Ende der Mitgliedschaft zum Storno. */
    public static LocalDate haftungBis(LocalDate mitgliedAb, int haftungMonate) {
        return Datum.plusMonate(mitgliedAb, haftungMonate).minusDays(1);
    }

    // ------------------------------------------------------------------ Leadstatus (Pflichtenheft 14.2)

    /**
     * Leadstatus der Vermittlung in den Begriffen des Pflichtenhefts, abgeleitet aus Lead, Antrag und Vermittlung.
     *
     * @param vorgangStatus Status des Mitgliedsantrags (null = keiner)
     */
    public static String leadstatus(String leadStatus, String vorgangStatus, boolean beginnBekannt, String vermittlungStatus) {
        if ("STORNIERT".equals(vermittlungStatus)) return "Storniert";
        if ("ABGERECHNET".equals(vermittlungStatus) || "NICHT_VERGUETUNGSFAEHIG".equals(vermittlungStatus)) return "Abgeschlossen";
        return switch (leadStatus) {
            case "NEU" -> "Übermittelt";
            case "KONTAKTIERT" -> "Kontakt aufgenommen";
            case "QUALIFIZIERT" -> "In Bearbeitung";
            case "ANTRAG_LAEUFT" -> beginnBekannt || "GENEHMIGT".equals(vorgangStatus) ? "Mitgliedschaft bestätigt"
                    : vorgangStatus == null || "EINGEREICHT".equals(vorgangStatus) ? "Mitgliedschaftsantrag eingegangen" : "Mitgliedschaft in Prüfung";
            case "GEWONNEN" -> "Mitgliedschaft bestätigt";
            case "VERLOREN" -> "Nicht zustande gekommen";
            default -> leadStatus;
        };
    }

    /** Abrechnungsperiode (Kalendermonat) eines Datums: JJJJ-MM. */
    public static String periode(LocalDate d) {
        return d.getYear() + "-" + (d.getMonthValue() < 10 ? "0" : "") + d.getMonthValue();
    }

    public static String periodeText(String periode) {
        String[] m = {"Januar", "Februar", "März", "April", "Mai", "Juni", "Juli", "August", "September", "Oktober", "November", "Dezember"};
        return m[Integer.parseInt(periode.substring(5)) - 1] + " " + periode.substring(0, 4);
    }
}
