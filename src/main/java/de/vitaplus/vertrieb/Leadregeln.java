package de.vitaplus.vertrieb;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.formulare.Formularpruefung.FeldFehler;
import de.vitaplus.gemeinsam.Pruefregeln;
import tools.jackson.databind.JsonNode;

/**
 * Fachregeln des Vertriebstrichters: Angaben eines Leads, erlaubte Statuswechsel, Zulässigkeit einer Kontaktaufnahme,
 * Dubletten und Sichtbarkeit. Ohne Datenbankzugriff, damit sie sich einzeln prüfen lassen.
 */
public final class Leadregeln {

    public static final Map<String, String> QUELLEN = geordnet("WEB", "Website (Mitglied werden)", "EMPFEHLUNG", "Empfehlung", "VERMITTLER", "Vermittler",
            "KAMPAGNE", "Kampagne", "EVENT", "Veranstaltung", "DIREKT", "Direktkontakt");

    public static final Map<String, String> KANAELE = geordnet("ONLINE", "Online", "TELEFON", "Telefon", "EMAIL", "E-Mail", "GESCHAEFTSSTELLE",
            "Geschäftsstelle", "AUSSENDIENST", "Außendienst vor Ort", "POST", "Post");

    public static final Map<String, String> STATUS = geordnet("NEU", "Neu", "KONTAKTIERT", "Kontaktiert", "QUALIFIZIERT", "Qualifiziert", "ANTRAG_LAEUFT",
            "Antrag läuft", "GEWONNEN", "Gewonnen", "VERLOREN", "Verloren");

    public static final Map<String, String> VERLUSTGRUENDE = geordnet("KEIN_INTERESSE", "Kein Interesse", "BLEIBT_BEI_KASSE", "Bleibt bei der bisherigen Kasse",
            "NICHT_ERREICHBAR", "Nicht erreichbar", "KEIN_WAHLRECHT", "Kein Wahlrecht (z. B. privat versichert oder Bindungsfrist)", "EINWILLIGUNG_WIDERRUFEN",
            "Einwilligung widerrufen", "DUBLETTE", "Doppelt erfasst", "ANTRAG_ABGELEHNT", "Antrag abgelehnt", "ANTRAG_ZURUECKGEZOGEN", "Antrag zurückgezogen",
            "SONSTIGES", "Sonstiges");

    /** Verlustgründe, die nur das System setzt (aus dem Verlauf des Antrags). */
    public static final List<String> AUTOMATISCHE_VERLUSTGRUENDE = List.of("ANTRAG_ABGELEHNT", "ANTRAG_ZURUECKGEZOGEN");

    public static final Map<String, String> EINWILLIGUNG = geordnet("JA", "Werbeeinwilligung liegt vor", "NEIN", "Keine Werbeeinwilligung", "RECHTSGRUNDLAGE",
            "Andere Rechtsgrundlage dokumentiert");

    public static final Map<String, String> RECHTSGRUNDLAGEN = geordnet("ANFRAGE",
            "Eigene Anfrage der Person (Beratungs- oder Rückrufwunsch), Art. 6 Abs. 1 lit. b DSGVO", "ANTRAG",
            "Eigener Mitgliedsantrag, Art. 6 Abs. 1 lit. b DSGVO");

    public static final Map<String, String> KONTAKTARTEN = geordnet("TELEFON", "Anruf", "EMAIL", "E-Mail", "BESUCH", "Besuch", "BRIEF", "Brief");

    public static final List<String> OFFEN = List.of("NEU", "KONTAKTIERT", "QUALIFIZIERT", "ANTRAG_LAEUFT");

    private static final String TELEFON = "^\\+?[0-9 ()/-]{6,20}$";

    private Leadregeln() {
    }

    private static Map<String, String> geordnet(String... paare) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < paare.length; i += 2) m.put(paare[i], paare[i + 1]);
        return java.util.Collections.unmodifiableMap(m);
    }

    private static String t(JsonNode d, String feld) {
        JsonNode n = d.path(feld);
        return n.isValueNode() && !n.isNull() ? n.asString("").strip() : "";
    }

    // ------------------------------------------------------------------ Angaben

    /**
     * Angaben eines Leads beim Anlegen oder Bearbeiten. Die Quelle „Website“ entsteht nur automatisch aus einem Mitgliedsantrag.
     *
     * @param automatisch Lead aus der Online-Geschäftsstelle (Quelle WEB erlaubt)
     */
    public static List<FeldFehler> angabenPruefen(JsonNode d, LocalDate heute, boolean automatisch) {
        List<FeldFehler> f = new ArrayList<>();
        if (t(d, "vorname").isEmpty()) f.add(new FeldFehler("vorname", "Bitte geben Sie den Vornamen an."));
        if (t(d, "nachname").isEmpty()) f.add(new FeldFehler("nachname", "Bitte geben Sie den Nachnamen an."));
        String email = t(d, "email"), telefon = t(d, "telefon");
        if (email.isEmpty() && telefon.isEmpty()) f.add(new FeldFehler("email", "Bitte geben Sie eine E-Mail-Adresse oder eine Telefonnummer an."));
        if (!email.isEmpty() && !Pruefregeln.istEmailGueltig(email)) f.add(new FeldFehler("email", "Bitte geben Sie eine gültige E-Mail-Adresse an."));
        if (!telefon.isEmpty() && !telefon.matches(TELEFON)) f.add(new FeldFehler("telefon", "Bitte geben Sie eine gültige Telefonnummer an."));
        String plz = t(d, "plz");
        if (!plz.isEmpty() && !plz.matches("\\d{5}")) f.add(new FeldFehler("plz", "Die Postleitzahl hat fünf Ziffern."));
        String geb = t(d, "geburtsdatum");
        if (!geb.isEmpty()) {
            Optional<LocalDate> g = Pruefregeln.datum(geb);
            if (g.isEmpty() || g.get().isAfter(heute)) f.add(new FeldFehler("geburtsdatum", "Bitte geben Sie ein gültiges Geburtsdatum an."));
        }
        String quelle = t(d, "quelle");
        if (!QUELLEN.containsKey(quelle)) f.add(new FeldFehler("quelle", "Bitte wählen Sie die Quelle."));
        else if ("WEB".equals(quelle) && !automatisch) {
            f.add(new FeldFehler("quelle", "Die Quelle „Website“ entsteht nur automatisch aus einem Mitgliedsantrag der Online-Geschäftsstelle."));
        }
        if (!KANAELE.containsKey(t(d, "kanal"))) f.add(new FeldFehler("kanal", "Bitte wählen Sie den Kanal."));
        // Vermittlungen gehen über die Vermittler-ID aus dem Partnermanagement; Empfehlungen optional über einen registrierten Werber
        if ("VERMITTLER".equals(quelle) && t(d, "vermittlerId").isEmpty()) f.add(new FeldFehler("vermittlerId", "Bitte geben Sie die Vermittler-ID an (z. B. VM-1003)."));
        if ("EMPFEHLUNG".equals(quelle) && t(d, "empfohlenVon").isEmpty() && t(d, "vermittlerId").isEmpty()) {
            f.add(new FeldFehler("empfohlenVon", "Bitte geben Sie an, wer die Person empfohlen hat (oder die Vermittler-ID eines registrierten Werbers)."));
        }
        if (!t(d, "vermittlerId").isEmpty() && !List.of("VERMITTLER", "EMPFEHLUNG").contains(quelle)) {
            f.add(new FeldFehler("vermittlerId", "Eine Vermittler-ID gehört nur zu den Quellen „Vermittler“ und „Empfehlung“."));
        }
        // Herkunft der Daten muss auskunftsfähig sein (Art. 14, 15 DSGVO)
        if (t(d, "herkunft").isEmpty()) f.add(new FeldFehler("herkunft", "Bitte dokumentieren Sie, woher die Kontaktdaten stammen."));
        f.addAll(einwilligungPruefen(d, heute));
        return f;
    }

    /** Werbeeinwilligung bzw. Rechtsgrundlage: Eine Einwilligung braucht Datum und Nachweis (§ 7a UWG). */
    public static List<FeldFehler> einwilligungPruefen(JsonNode d, LocalDate heute) {
        List<FeldFehler> f = new ArrayList<>();
        String e = t(d, "einwilligung");
        if (!EINWILLIGUNG.containsKey(e)) {
            f.add(new FeldFehler("einwilligung", "Bitte geben Sie an, ob eine Werbeeinwilligung vorliegt."));
            return f;
        }
        if ("JA".equals(e)) {
            Optional<LocalDate> am = Pruefregeln.datum(t(d, "einwilligungAm"));
            if (am.isEmpty() || am.get().isAfter(heute)) f.add(new FeldFehler("einwilligungAm", "Bitte geben Sie an, wann die Einwilligung erteilt wurde."));
            if (t(d, "einwilligungNachweis").isEmpty()) {
                f.add(new FeldFehler("einwilligungNachweis", "Bitte dokumentieren Sie, wie die Einwilligung erteilt wurde (z. B. unterschriebene Kontaktkarte)."));
            }
        }
        if ("RECHTSGRUNDLAGE".equals(e) && !RECHTSGRUNDLAGEN.containsKey(t(d, "rechtsgrundlage"))) {
            f.add(new FeldFehler("rechtsgrundlage", "Bitte wählen Sie die Rechtsgrundlage für die Kontaktaufnahme."));
        }
        return f;
    }

    /** Darf der Vertrieb die Person ansprechen? Nur mit Werbeeinwilligung oder dokumentierter Rechtsgrundlage. */
    public static Optional<String> kontaktVerboten(JsonNode lead) {
        String e = t(lead, "einwilligung");
        if ("JA".equals(e)) return Optional.empty();
        if ("RECHTSGRUNDLAGE".equals(e) && RECHTSGRUNDLAGEN.containsKey(t(lead, "rechtsgrundlage"))) return Optional.empty();
        return Optional.of("Kontaktaufnahme nicht zulässig: Für diese Person liegt weder eine Werbeeinwilligung noch eine andere dokumentierte "
                + "Rechtsgrundlage vor. Bitte erst die Einwilligung einholen und dokumentieren.");
    }

    // ------------------------------------------------------------------ Pipeline

    /**
     * Statuswechsel von Hand. Es gibt keine Sprünge und keine Rückschritte; „Verloren“ geht aus jedem offenen Status (mit Grund),
     * „Antrag läuft“ nur über die Verknüpfung mit einem Antrag und „Gewonnen“ nur automatisch, wenn die Mitgliedschaft wirksam ist.
     */
    public static Optional<FeldFehler> statuswechselPruefen(String von, String nach, String verlustgrund, String verlustText) {
        if (!STATUS.containsKey(nach)) return Optional.of(new FeldFehler("status", "Unbekannter Status."));
        if (!OFFEN.contains(von)) {
            return Optional.of(new FeldFehler("status", "Der Lead ist abgeschlossen („" + STATUS.get(von) + "“) und kann nicht mehr geändert werden."));
        }
        if (von.equals(nach)) return Optional.of(new FeldFehler("status", "Der Lead hat bereits den Status „" + STATUS.get(nach) + "“."));
        switch (nach) {
            case "GEWONNEN" -> {
                return Optional.of(new FeldFehler("status", "„Gewonnen“ wird automatisch gesetzt, sobald die Mitgliedschaft aus dem verknüpften Antrag wirksam ist."));
            }
            case "ANTRAG_LAEUFT" -> {
                return Optional.of(new FeldFehler("status", "„Antrag läuft“ entsteht, wenn Sie einen Mitgliedsantrag verknüpfen oder die Person über eine Einladung beantragt."));
            }
            case "VERLOREN" -> {
                if (!VERLUSTGRUENDE.containsKey(verlustgrund)) return Optional.of(new FeldFehler("verlustgrund", "Bitte wählen Sie einen Verlustgrund."));
                if (AUTOMATISCHE_VERLUSTGRUENDE.contains(verlustgrund)) {
                    return Optional.of(new FeldFehler("verlustgrund", "Dieser Grund wird automatisch aus dem Verlauf des Antrags gesetzt."));
                }
                if ("SONSTIGES".equals(verlustgrund) && (verlustText == null || verlustText.isBlank())) {
                    return Optional.of(new FeldFehler("verlustText", "Bitte beschreiben Sie den Grund."));
                }
                return Optional.empty();
            }
            default -> {
                int a = OFFEN.indexOf(von), b = OFFEN.indexOf(nach);
                if (b < a) return Optional.of(new FeldFehler("status", "Ein Lead geht nicht zurück: von „" + STATUS.get(von) + "“ nicht nach „" + STATUS.get(nach) + "“."));
                if (b > a + 1) {
                    return Optional.of(new FeldFehler("status", "Bitte keine Stufe überspringen: Nach „" + STATUS.get(von) + "“ folgt „" + STATUS.get(OFFEN.get(a + 1)) + "“."));
                }
                return Optional.empty();
            }
        }
    }

    // ------------------------------------------------------------------ Dubletten

    public static String normEmail(String e) {
        return e == null ? "" : e.strip().toLowerCase(Locale.ROOT);
    }

    /** Nur Ziffern, Ländervorwahl +49/0049 als führende 0. */
    public static String normTelefon(String t) {
        if (t == null) return "";
        String s = t.strip();
        boolean plus = s.startsWith("+");
        String z = s.replaceAll("\\D", "");
        if (plus && z.startsWith("49")) z = "0" + z.substring(2);
        else if (z.startsWith("0049")) z = "0" + z.substring(4);
        return z;
    }

    private static String normName(String n) {
        return n == null ? "" : java.text.Normalizer.normalize(n.strip().toLowerCase(Locale.ROOT), java.text.Normalizer.Form.NFC).replaceAll("\\s+", " ");
    }

    /**
     * Gleiche Person? Sicher bei gleicher E-Mail-Adresse, Telefonnummer oder gleichem Namen mit gleichem Geburtsdatum;
     * möglich bei gleichem Namen und gleicher Postleitzahl.
     *
     * @return Feld und Art der Übereinstimmung, z. B. {@code ["email", "SICHER", "gleiche E-Mail-Adresse"]}
     */
    public static Optional<String[]> dublette(JsonNode neu, JsonNode vorhanden) {
        String e = normEmail(t(neu, "email"));
        if (!e.isEmpty() && e.equals(normEmail(t(vorhanden, "email")))) return Optional.of(new String[] {"email", "SICHER", "gleiche E-Mail-Adresse"});
        String tel = normTelefon(t(neu, "telefon"));
        if (tel.length() >= 6 && tel.equals(normTelefon(t(vorhanden, "telefon")))) return Optional.of(new String[] {"telefon", "SICHER", "gleiche Telefonnummer"});
        boolean name = !normName(t(neu, "nachname")).isEmpty() && normName(t(neu, "nachname")).equals(normName(t(vorhanden, "nachname")))
                && normName(t(neu, "vorname")).equals(normName(t(vorhanden, "vorname")));
        if (!name) return Optional.empty();
        String g = t(neu, "geburtsdatum");
        if (!g.isEmpty() && g.equals(t(vorhanden, "geburtsdatum"))) return Optional.of(new String[] {"nachname", "SICHER", "gleicher Name und gleiches Geburtsdatum"});
        String plz = t(neu, "plz");
        if (!plz.isEmpty() && plz.equals(t(vorhanden, "plz"))) return Optional.of(new String[] {"nachname", "MOEGLICH", "gleicher Name und gleiche Postleitzahl"});
        return Optional.empty();
    }

    // ------------------------------------------------------------------ Sichtbarkeit

    /**
     * Wer sieht einen Lead? Die Vertriebsleitung alle; der Innendienst die ihm zugeordneten; der Außendienst die ihm zugeordneten
     * und alle aus seinen Gebieten.
     */
    public static boolean sichtbar(JsonNode lead, Benutzer b) {
        if (b == null || !b.istVertrieb()) return false;
        if (Benutzer.VERTRIEBSLEITUNG.equals(b.rolle)) return true;
        if (b.id.equals(t(lead, "zustaendigId"))) return true;
        if (Benutzer.AUSSENDIENST.equals(b.rolle)) {
            String gebiet = t(lead, "gebiet");
            for (JsonNode g : b.profil.path("gebiete")) if (g.asString("").equals(gebiet)) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ Wiedervorlage

    /** Ampel der Wiedervorlage: rot = überfällig, gelb = heute oder in den nächsten drei Arbeitstagen fällig, grün sonst. */
    public static Optional<String> ampel(LocalDate wiedervorlage, LocalDate heute) {
        if (wiedervorlage == null) return Optional.empty();
        if (wiedervorlage.isBefore(heute)) return Optional.of("ROT");
        int arbeitstage = 0;
        for (LocalDate d = heute.plusDays(1); !d.isAfter(wiedervorlage) && arbeitstage <= 3; d = d.plusDays(1)) {
            if (de.vitaplus.gemeinsam.Kalender.istArbeitstag(d, de.vitaplus.gemeinsam.Kalender.STANDARD)) arbeitstage++;
        }
        return Optional.of(arbeitstage <= 3 ? "GELB" : "GRUEN");
    }
}
