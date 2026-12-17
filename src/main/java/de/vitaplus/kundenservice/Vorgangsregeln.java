package de.vitaplus.kundenservice;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Kalender;
import tools.jackson.databind.JsonNode;

/**
 * Fachliche Regeln des Vorgangs- und Fallmanagements (VitaSale Modul 3, Pflichtenheft Abschnitt 5). Vorgangsarten, Workflows und
 * Eskalationsregeln pflegt die CRM-Administration selbst (Tabellen vorgangsart, vorgangsworkflow, eskalationsregel); hier stehen nur
 * die festen Bausteine: Prioritäten, Schritttypen, Bedingungen, Fristberechnung und die Prüfung der Konfiguration.
 *
 * Fristen sind interne Servicefristen in Arbeitstagen (bundeseinheitliche Feiertage). Die gesetzlichen Entscheidungsfristen –
 * § 13 Abs. 3a SGB V (drei Wochen, mit Gutachten des Medizinischen Dienstes fünf Wochen) und § 14 SGB IX (Zuständigkeitsklärung
 * bei Reha binnen zwei Wochen) – überwacht das Fachsystem, das auch über die Leistung entscheidet.
 */
public final class Vorgangsregeln {

    private Vorgangsregeln() {
    }

    /** Feiertage bundeseinheitlich (Servicecenter arbeitet bundesweit). */
    public static final String LAND = Kalender.STANDARD;

    public static final Map<String, String> PRIORITAETEN = geordnet("NIEDRIG", "Niedrig", "NORMAL", "Normal", "HOCH", "Hoch", "DRINGEND", "Dringend");

    /** Schritttypen eines Workflows: genau ein START (erster Schritt), genau ein ABSCHLUSS (letzter); WARTET hält die Frist an. */
    public static final Map<String, String> SCHRITTTYPEN = geordnet("START", "Eingang", "BEARBEITUNG", "Bearbeitung", "WARTET", "Wartet (Frist ruht)",
            "ABSCHLUSS", "Abschluss");

    /** Bedingungen der Eskalationsregeln; der Wert hat je Bedingung eine eigene Einheit. */
    public static final Map<String, String> BEDINGUNGEN = geordnet(
            "FRIST_UEBERSCHRITTEN", "Frist überschritten seit mindestens … Arbeitstagen",
            "FRIST_LAEUFT_AB", "Frist läuft in höchstens … Arbeitstagen ab",
            "NICHT_ZUGEWIESEN", "Keiner Person zugewiesen seit … Stunden",
            "OHNE_BEARBEITUNG", "Ohne Bearbeitung seit … Arbeitstagen");
    public static final Map<String, String> EINHEITEN = Map.of("FRIST_UEBERSCHRITTEN", "Arbeitstage", "FRIST_LAEUFT_AB", "Arbeitstage",
            "NICHT_ZUGEWIESEN", "Stunden", "OHNE_BEARBEITUNG", "Arbeitstage");

    /** Stufe 0 = Hinweis an die zuständige Person, 1 = Teamleitung, 2 = Teamleitung dringend. */
    public static final Map<Integer, String> STUFEN = Map.of(0, "Hinweis", 1, "Eskalation an die Teamleitung", 2, "Eskalation Stufe 2");

    public static final int MAX_TITEL = 150;
    public static final int MAX_TEXT = 5000;
    public static final int MAX_KOMMENTAR = 2000;
    public static final int MAX_NAME = 60;
    public static final int MAX_FRIST_ARBEITSTAGE = 60;
    public static final int MAX_REGELWERT = 500;
    public static final int MIN_SCHRITTE = 3;
    public static final int MAX_SCHRITTE = 12;

    public static final Pattern CODE = Pattern.compile("^[A-Z][A-Z0-9_]{1,29}$");

    public static String prioritaetText(String p) {
        return PRIORITAETEN.getOrDefault(p, p);
    }

    public static int rang(String prioritaet) {
        return new ArrayList<>(PRIORITAETEN.keySet()).indexOf(prioritaet);
    }

    /** Nächsthöhere Priorität (höchstens DRINGEND). */
    public static String hoeher(String prioritaet) {
        List<String> l = new ArrayList<>(PRIORITAETEN.keySet());
        int i = l.indexOf(prioritaet);
        return i < 0 || i >= l.size() - 1 ? "DRINGEND" : l.get(i + 1);
    }

    /** Fristtage nach Priorität: niedrig +50 %, hoch die Hälfte, dringend ein Arbeitstag (jeweils mindestens einer). */
    public static int fristTage(int basis, String prioritaet) {
        return switch (prioritaet) {
            case "NIEDRIG" -> (int) Math.ceil(basis * 1.5);
            case "HOCH" -> Math.max(1, (int) Math.ceil(basis / 2.0));
            case "DRINGEND" -> 1;
            default -> Math.max(1, basis);
        };
    }

    public static LocalDate plusArbeitstage(LocalDate d, int n) {
        return Kalender.plusArbeitstage(d, n, LAND);
    }

    /** Arbeitstage im Zeitraum (von, bis] – 0, wenn bis nicht nach von liegt. */
    public static int arbeitstageZwischen(LocalDate von, LocalDate bis) {
        int n = 0;
        for (LocalDate x = von.plusDays(1); !x.isAfter(bis); x = x.plusDays(1)) if (Kalender.istArbeitstag(x, LAND)) n++;
        return n;
    }

    /** Darf die Person Vorgänge bearbeiten (Kundenberatung, Servicecenter, Teamleitung; das Beschwerdemanagement nur Beschwerden)? */
    public static boolean bearbeitet(Benutzer b) {
        return b != null && List.of(Benutzer.KUNDENBERATER, Benutzer.SERVICECENTER, Benutzer.TEAMLEITER, Benutzer.BESCHWERDEMANAGEMENT).contains(b.rolle);
    }

    public static boolean teamleitung(Benutzer b) {
        return b != null && Benutzer.TEAMLEITER.equals(b.rolle);
    }

    /** Wer einen Vorgang zugewiesen bekommen kann; Vorgänge mit Leistungsbezug nicht das Servicecenter. */
    public static boolean zuweisbar(Benutzer x, boolean leistungsbezug) {
        return zuweisbar(x, leistungsbezug, false);
    }

    /** Wie oben; Beschwerden zusätzlich das Beschwerdemanagement (das nur Beschwerden bearbeitet). */
    public static boolean zuweisbar(Benutzer x, boolean leistungsbezug, boolean beschwerde) {
        if (x == null || x.gesperrt) return false;
        if (Benutzer.BESCHWERDEMANAGEMENT.equals(x.rolle)) return beschwerde && !leistungsbezug;
        if (Benutzer.SERVICECENTER.equals(x.rolle)) return !leistungsbezug;
        return Benutzer.KUNDENBERATER.equals(x.rolle) || Benutzer.TEAMLEITER.equals(x.rolle);
    }

    // ------------------------------------------------------------------ Prüfung der Konfiguration

    private static String text(JsonNode n, String feld) {
        JsonNode v = n.path(feld);
        return v.isString() ? v.asString().strip() : "";
    }

    private static void codePruefen(String code, String feld) {
        if (!CODE.matcher(code).matches()) {
            throw new ApiFehler(400, "Der Code besteht aus 2 bis 30 Großbuchstaben, Ziffern oder Unterstrichen und beginnt mit einem Buchstaben.", feld);
        }
    }

    private static void namePruefen(String name, String feld) {
        if (name.isEmpty()) throw new ApiFehler(400, "Bitte geben Sie eine Bezeichnung an.", feld);
        if (name.length() > MAX_NAME) throw new ApiFehler(400, "Die Bezeichnung darf höchstens " + MAX_NAME + " Zeichen lang sein.", feld);
    }

    /** Workflow: 3–12 Schritte, eindeutige Codes, erster Schritt START, letzter ABSCHLUSS, beide nur einmal. */
    public static void workflowPruefen(String code, JsonNode w) {
        codePruefen(code, "code");
        namePruefen(text(w, "name"), "name");
        JsonNode s = w.path("schritte");
        if (!s.isArray() || s.size() < MIN_SCHRITTE || s.size() > MAX_SCHRITTE) {
            throw new ApiFehler(400, "Ein Workflow hat " + MIN_SCHRITTE + " bis " + MAX_SCHRITTE + " Schritte.", "schritte");
        }
        Set<String> codes = new HashSet<>();
        for (int i = 0; i < s.size(); i++) {
            JsonNode x = s.get(i);
            String c = text(x, "code"), typ = text(x, "typ");
            codePruefen(c, "schritte." + i + ".code");
            namePruefen(text(x, "name"), "schritte." + i + ".name");
            if (!codes.add(c)) throw new ApiFehler(400, "Jeder Schritt braucht einen eigenen Code.", "schritte." + i + ".code");
            if (!SCHRITTTYPEN.containsKey(typ)) throw new ApiFehler(400, "Bitte wählen Sie die Art des Schritts.", "schritte." + i + ".typ");
            boolean erster = i == 0, letzter = i == s.size() - 1;
            if (erster != "START".equals(typ)) throw new ApiFehler(400, "Der erste Schritt (und nur er) ist der Eingang.", "schritte." + i + ".typ");
            if (letzter != "ABSCHLUSS".equals(typ)) throw new ApiFehler(400, "Der letzte Schritt (und nur er) ist der Abschluss.", "schritte." + i + ".typ");
            if (x.path("optional").asBoolean(false) && (erster || letzter)) {
                throw new ApiFehler(400, "Eingang und Abschluss lassen sich nicht überspringen.", "schritte." + i + ".optional");
            }
        }
        if (s.size() < 3 || codes.size() != s.size()) throw new ApiFehler(400, "Der Workflow ist unvollständig.", "schritte");
        boolean bearbeitung = false;
        for (JsonNode x : s) if ("BEARBEITUNG".equals(text(x, "typ"))) bearbeitung = true;
        if (!bearbeitung) throw new ApiFehler(400, "Ein Workflow braucht mindestens einen Bearbeitungsschritt.", "schritte");
    }

    /** Vorgangsart: Code, Bezeichnung, Abteilung, Workflow, Frist in Arbeitstagen (1–60). */
    public static void artPruefen(String code, JsonNode a, Set<String> workflows) {
        codePruefen(code, "code");
        namePruefen(text(a, "name"), "name");
        if (!Kontaktregeln.ABTEILUNGEN.containsKey(text(a, "abteilung"))) throw new ApiFehler(400, "Bitte wählen Sie die zuständige Abteilung.", "abteilung");
        if (!workflows.contains(text(a, "workflow"))) throw new ApiFehler(400, "Bitte wählen Sie einen Workflow.", "workflow");
        JsonNode f = a.path("fristArbeitstage");
        if (!f.isIntegralNumber() || f.asInt() < 1 || f.asInt() > MAX_FRIST_ARBEITSTAGE) {
            throw new ApiFehler(400, "Die Frist beträgt 1 bis " + MAX_FRIST_ARBEITSTAGE + " Arbeitstage.", "fristArbeitstage");
        }
        if (text(a, "rechtsgrundlage").length() > 300) throw new ApiFehler(400, "Der Hinweis zur Rechtsgrundlage ist zu lang.", "rechtsgrundlage");
    }

    /** Eskalationsregel: Bedingung, Wert (0–500), Stufe 0–2, optional Arten und Mindestpriorität. */
    public static void regelPruefen(JsonNode r, Set<String> arten) {
        namePruefen(text(r, "name"), "name");
        String bed = text(r, "bedingung");
        if (!BEDINGUNGEN.containsKey(bed)) throw new ApiFehler(400, "Bitte wählen Sie die Bedingung.", "bedingung");
        JsonNode w = r.path("wert");
        if (!w.isIntegralNumber() || w.asInt() < 0 || w.asInt() > MAX_REGELWERT) throw new ApiFehler(400, "Der Wert liegt zwischen 0 und " + MAX_REGELWERT + ".", "wert");
        JsonNode st = r.path("stufe");
        if (!st.isIntegralNumber() || !STUFEN.containsKey(st.asInt())) throw new ApiFehler(400, "Bitte wählen Sie die Stufe.", "stufe");
        if ("FRIST_LAEUFT_AB".equals(bed) && st.asInt() != 0) throw new ApiFehler(400, "Vor Fristablauf gibt es nur einen Hinweis (Stufe 0).", "stufe");
        for (JsonNode a : r.path("arten")) if (!arten.contains(a.asString(""))) throw new ApiFehler(400, "Unbekannte Vorgangsart.", "arten");
        String ab = text(r, "prioritaetAb");
        if (!ab.isEmpty() && !PRIORITAETEN.containsKey(ab)) throw new ApiFehler(400, "Unbekannte Priorität.", "prioritaetAb");
        if (r.path("prioritaetErhoehen").asBoolean(false) && st.asInt() == 0) {
            throw new ApiFehler(400, "Die Priorität erhöht nur eine Eskalation (Stufe 1 oder 2).", "prioritaetErhoehen");
        }
    }

    private static Map<String, String> geordnet(String... paare) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < paare.length; i += 2) m.put(paare[i], paare[i + 1]);
        return java.util.Collections.unmodifiableMap(m);
    }
}
