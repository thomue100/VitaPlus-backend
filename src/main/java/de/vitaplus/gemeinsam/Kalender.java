package de.vitaplus.gemeinsam;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import de.vitaplus.benutzer.Benutzer;

/**
 * Arbeits- und Werktage mit den gesetzlichen Feiertagen je Bundesland – ohne externe Dienste. Bundesland aus den
 * Stammdaten, sonst aus der Postleitzahl (Leitregion; an Landesgrenzen vereinfacht).
 *
 * <ul>
 * <li>Arbeitstag: Montag bis Freitag ohne Feiertag (Bearbeitung, Zahlläufe, Rückrufe, Fristende nach § 26 Abs. 3 SGB X)</li>
 * <li>Werktag: Montag bis Samstag ohne Feiertag (Postlaufzeit)</li>
 * </ul>
 */
public final class Kalender {

    /** Ohne bekanntes Bundesland: nur die bundesweiten Feiertage */
    public static final String STANDARD = "DE";
    public static final LocalTime SERVICE_BEGINN = LocalTime.of(8, 0);
    public static final LocalTime SERVICE_ENDE = LocalTime.of(20, 0);
    public static final int POSTLAUFZEIT_WERKTAGE = 2;

    public static final Map<String, String> LAENDER = Map.ofEntries(Map.entry("BW", "Baden-Württemberg"), Map.entry("BY", "Bayern"),
            Map.entry("BE", "Berlin"), Map.entry("BB", "Brandenburg"), Map.entry("HB", "Bremen"), Map.entry("HH", "Hamburg"), Map.entry("HE", "Hessen"),
            Map.entry("MV", "Mecklenburg-Vorpommern"), Map.entry("NI", "Niedersachsen"), Map.entry("NW", "Nordrhein-Westfalen"),
            Map.entry("RP", "Rheinland-Pfalz"), Map.entry("SL", "Saarland"), Map.entry("SN", "Sachsen"), Map.entry("ST", "Sachsen-Anhalt"),
            Map.entry("SH", "Schleswig-Holstein"), Map.entry("TH", "Thüringen"));

    private Kalender() {
    }

    // ------------------------------------------------------------------ Bundesland

    /** Leitregion (erste zwei Ziffern der PLZ) → überwiegendes Bundesland */
    private static final String[] LEITREGION = new String[100];

    static {
        String[][] z = {{"SN", "01", "02", "04", "08", "09"}, {"BB", "03", "14", "15", "16"}, {"ST", "06", "38", "39"}, {"TH", "07", "98", "99"},
                {"BE", "10", "12", "13"}, {"MV", "17", "18", "19"}, {"HH", "20", "22"}, {"SH", "23", "24", "25"},
                {"NI", "21", "26", "27", "29", "30", "31", "37", "49"}, {"HB", "28"}, {"NW", "32", "33", "40", "41", "42", "44", "45", "46", "47", "48", "50", "51",
                "52", "53", "57", "58", "59"}, {"HE", "34", "35", "36", "60", "61", "63", "64", "65"}, {"RP", "54", "55", "56", "67"}, {"SL", "66"},
                {"BW", "68", "69", "70", "71", "72", "73", "74", "75", "76", "77", "78", "79", "88", "89"},
                {"BY", "80", "81", "82", "83", "84", "85", "86", "87", "90", "91", "92", "93", "94", "95", "96", "97"}};
        for (String[] l : z) for (int i = 1; i < l.length; i++) LEITREGION[Integer.parseInt(l[i])] = l[0];
    }

    /** Bundesland zur Postleitzahl; genauere Bereiche für Stadtstaaten und die größten Grenzfälle */
    public static Optional<String> ausPlz(String plz) {
        if (plz == null || !plz.matches("\\d{5}")) return Optional.empty();
        int n = Integer.parseInt(plz);
        if (n >= 10115 && n <= 14199) return Optional.of("BE");
        if ((n >= 20095 && n <= 21149) || (n >= 22041 && n <= 22769)) return Optional.of("HH");
        if ((n >= 27568 && n <= 27580) || (n >= 28195 && n <= 28779)) return Optional.of("HB");
        if (n >= 28780 && n <= 28879) return Optional.of("NI");
        if (n >= 63739 && n <= 63939) return Optional.of("BY");
        if (n >= 89231 && n <= 89299) return Optional.of("BY");
        return Optional.ofNullable(LEITREGION[n / 1000]);
    }

    /** Bundesland der versicherten Person: Stammdaten (adresse.bundesland bzw. bundesland), sonst aus der Postleitzahl */
    public static String bundesland(Benutzer b) {
        if (b == null || b.profil == null) return STANDARD;
        for (String feld : List.of("bundesland")) {
            String w = b.profil.path("adresse").path(feld).asString(b.profil.path(feld).asString(""));
            Optional<String> k = kuerzel(w);
            if (k.isPresent()) return k.get();
        }
        return ausPlz(b.profil.path("adresse").path("plz").asString("")).orElse(STANDARD);
    }

    /** „BY“ oder „Bayern“ → „BY“ */
    public static Optional<String> kuerzel(String land) {
        if (land == null || land.isBlank()) return Optional.empty();
        String l = land.strip();
        if (LAENDER.containsKey(l.toUpperCase())) return Optional.of(l.toUpperCase());
        return LAENDER.entrySet().stream().filter(e -> e.getValue().equalsIgnoreCase(l)).map(Map.Entry::getKey).findFirst();
    }

    // ------------------------------------------------------------------ Feiertage

    /** Brandenburg nennt Oster- und Pfingstsonntag als gesetzliche Feiertage (FTG BB § 2); beide fallen immer auf einen Sonntag. */
    private static final Set<String> OSTER_UND_PFINGSTSONNTAG = Set.of("BB");
    private static final Set<String> HEILIGE_DREI_KOENIGE = Set.of("BW", "BY", "ST");
    private static final Set<String> FRAUENTAG = Set.of("BE", "MV");
    private static final Set<String> FRONLEICHNAM = Set.of("BW", "BY", "HE", "NW", "RP", "SL");
    private static final Set<String> MARIAE_HIMMELFAHRT = Set.of("SL", "BY");
    private static final Set<String> WELTKINDERTAG = Set.of("TH");
    private static final Set<String> REFORMATIONSTAG = Set.of("BB", "HB", "HH", "MV", "NI", "SN", "ST", "SH", "TH");
    private static final Set<String> ALLERHEILIGEN = Set.of("BW", "BY", "NW", "RP", "SL");
    private static final Set<String> BUSS_UND_BETTAG = Set.of("SN");

    /** Name des gesetzlichen Feiertags im Bundesland, sonst leer */
    public static Optional<String> feiertag(LocalDate d, String land) {
        String l = land == null ? STANDARD : land;
        LocalDate ostern = Datum.osterSonntag(d.getYear());
        long o = java.time.temporal.ChronoUnit.DAYS.between(ostern, d);
        int m = d.getMonthValue(), t = d.getDayOfMonth();
        String name = null;
        if (m == 1 && t == 1) name = "Neujahr";
        else if (m == 1 && t == 6 && HEILIGE_DREI_KOENIGE.contains(l)) name = "Heilige Drei Könige";
        else if (m == 3 && t == 8 && FRAUENTAG.contains(l)) name = "Internationaler Frauentag";
        else if (o == -2) name = "Karfreitag";
        else if (o == 0 && OSTER_UND_PFINGSTSONNTAG.contains(l)) name = "Ostersonntag";
        else if (o == 1) name = "Ostermontag";
        else if (m == 5 && t == 1) name = "Tag der Arbeit";
        else if (o == 39) name = "Christi Himmelfahrt";
        else if (o == 49 && OSTER_UND_PFINGSTSONNTAG.contains(l)) name = "Pfingstsonntag";
        else if (o == 50) name = "Pfingstmontag";
        else if (o == 60 && FRONLEICHNAM.contains(l)) name = "Fronleichnam";
        else if (m == 8 && t == 15 && MARIAE_HIMMELFAHRT.contains(l)) name = "Mariä Himmelfahrt";
        else if (m == 9 && t == 20 && WELTKINDERTAG.contains(l)) name = "Weltkindertag";
        else if (m == 10 && t == 3) name = "Tag der Deutschen Einheit";
        else if (m == 10 && t == 31 && REFORMATIONSTAG.contains(l)) name = "Reformationstag";
        else if (m == 11 && t == 1 && ALLERHEILIGEN.contains(l)) name = "Allerheiligen";
        else if (BUSS_UND_BETTAG.contains(l) && d.equals(LocalDate.of(d.getYear(), 11, 23).with(TemporalAdjusters.previous(DayOfWeek.WEDNESDAY)))) name = "Buß- und Bettag";
        else if (m == 12 && t == 25) name = "1. Weihnachtstag";
        else if (m == 12 && t == 26) name = "2. Weihnachtstag";
        return Optional.ofNullable(name);
    }

    public static boolean istArbeitstag(LocalDate d, String land) {
        return d.getDayOfWeek().getValue() <= 5 && feiertag(d, land).isEmpty();
    }

    public static boolean istWerktag(LocalDate d, String land) {
        return d.getDayOfWeek() != DayOfWeek.SUNDAY && feiertag(d, land).isEmpty();
    }

    /** Der Tag selbst, wenn Arbeitstag, sonst der nächste */
    public static LocalDate naechsterArbeitstag(LocalDate d, String land) {
        LocalDate x = d;
        while (!istArbeitstag(x, land)) x = x.plusDays(1);
        return x;
    }

    /** n Arbeitstage nach d (d selbst zählt nicht mit) */
    public static LocalDate plusArbeitstage(LocalDate d, int n, String land) {
        LocalDate x = d;
        for (int i = 0; i < n; ) {
            x = x.plusDays(1);
            if (istArbeitstag(x, land)) i++;
        }
        return x;
    }

    /** n Werktage nach d (Montag bis Samstag ohne Feiertag) – Postlaufzeit */
    public static LocalDate plusWerktage(LocalDate d, int n, String land) {
        LocalDate x = d;
        for (int i = 0; i < n; ) {
            x = x.plusDays(1);
            if (istWerktag(x, land)) i++;
        }
        return x;
    }

    /** Fristende nach § 26 Abs. 3 SGB X: fällt es auf Samstag, Sonntag oder Feiertag, endet die Frist am nächsten Arbeitstag */
    public static LocalDate fristende(LocalDate d, String land) {
        return naechsterArbeitstag(d, land);
    }

    /** Frist von Kalendertagen ab heute mit Verschiebung nach § 26 SGB X */
    public static LocalDate frist(LocalDate heute, int tage, String land) {
        return fristende(heute.plusDays(tage), land);
    }

    // ------------------------------------------------------------------ Servicezeiten

    /** Servicezeit: Montag bis Freitag 8 bis 20 Uhr, nicht an Feiertagen */
    public static boolean istServicezeit(LocalDateTime t, String land) {
        LocalTime u = t.toLocalTime();
        return istArbeitstag(t.toLocalDate(), land) && !u.isBefore(SERVICE_BEGINN) && u.isBefore(SERVICE_ENDE);
    }

    /** Beginn der nächsten Servicezeit (jetzt, wenn gerade Servicezeit ist) */
    public static LocalDateTime naechsteServicezeit(LocalDateTime t, String land) {
        if (istServicezeit(t, land)) return t;
        LocalDate d = t.toLocalDate();
        if (!istArbeitstag(d, land) || !t.toLocalTime().isBefore(SERVICE_BEGINN)) {
            d = naechsterArbeitstag(t.toLocalTime().isBefore(SERVICE_BEGINN) && istArbeitstag(d, land) ? d : d.plusDays(1), land);
        }
        return d.atTime(SERVICE_BEGINN);
    }

    private static final String[] WOCHENTAG = {"Montag", "Dienstag", "Mittwoch", "Donnerstag", "Freitag", "Samstag", "Sonntag"};

    /** „Montag, 07.12.2026, 8:00 Uhr“ */
    public static String text(LocalDateTime t) {
        return WOCHENTAG[t.getDayOfWeek().getValue() - 1] + ", " + Datum.format(t.toLocalDate()) + ", " + t.getHour() + ":" + "%02d".formatted(t.getMinute()) + " Uhr";
    }

    /** „Montag, 07.12.2026“ */
    public static String text(LocalDate d) {
        return WOCHENTAG[d.getDayOfWeek().getValue() - 1] + ", " + Datum.format(d);
    }
}
