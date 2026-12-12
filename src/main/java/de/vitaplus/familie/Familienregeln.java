package de.vitaplus.familie;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import de.vitaplus.regelwerk.Grenzwerte;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.JsWerte;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Voraussetzungen der Familienversicherung (§ 10 SGB V) für eine anzumeldende Person. Rein rechnerisch: Alles, was die
 * Datenbank betrifft (vorhandene Angehörige, Einkommen des Mitglieds), kommt über den {@link Kontext}.
 */
public final class Familienregeln {

    private Familienregeln() {
    }

    public static final List<String> PARTNER = List.of("EHEPARTNER", "LEBENSPARTNER");
    public static final List<String> KINDER = List.of("KIND", "STIEFKIND", "ENKELKIND", "PFLEGEKIND", "ADOPTIONSPFLEGE");
    /** Kinder, bei denen der andere Elternteil mit dem Mitglied verheiratet sein kann (Einkommensvergleich) */
    private static final List<String> LEIBLICH_ODER_STIEF = List.of("KIND", "STIEFKIND", "ADOPTIONSPFLEGE");
    public static final List<String> AUSBILDUNG = List.of("SCHULE", "AUSBILDUNG", "STUDIUM", "FREIWILLIGES_JAHR");

    /** Dienste, die die Altersgrenze von 25 Jahren verlängern (Wehrdienst, Freiwilligendienst, Entwicklungsdienst) */
    public static final List<String> DIENSTARTEN = List.of("WEHRDIENST", "FREIWILLIGENDIENST", "ENTWICKLUNGSDIENST");
    /** Höchstens so viele Tage verlängern Dienstzeiten die Altersgrenze von 25 Jahren (zwölf Monate). */
    static final int VERLAENGERUNG_MAX_TAGE = 365;
    /** Kapitalerträge zählen erst oberhalb des Sparer-Pauschbetrags. */
    static final double SPARER_PAUSCHBETRAG = 1000;
    /** Online höchstens so weit rückwirkend bzw. im Voraus */
    static final int RUECKWIRKEND_MONATE = 12;
    static final int VORAUS_MONATE = 6;

    public enum Einstufung { MOEGLICH, PRUEFUNG, NICHT_MOEGLICH }

    /** Ein Grund für die Einstufung; {@code feld} ist relativ zum Personeneintrag (z. B. „einkommen.minijob“). */
    public record Grund(Einstufung art, String text, String feld) {
    }

    /**
     * @param heute                    aktuelles Datum (Zeitraffer)
     * @param mitgliedEinkommenMonat   regelmäßiges monatliches Gesamteinkommen des Mitglieds
     * @param mitgliedFamilienversichert das anmeldende Konto ist selbst nur familienversichert
     * @param partnerVorhanden         es ist bereits ein Ehe- oder Lebenspartner familienversichert oder angemeldet
     */
    public record Kontext(LocalDate heute, double mitgliedEinkommenMonat, boolean mitgliedFamilienversichert, boolean partnerVorhanden) {
    }

    public record Ergebnis(Einstufung einstufung, List<Grund> gruende, List<String> hinweise, LocalDate beginn, int alterBeiBeginn,
                           double gesamteinkommen, double grenze, LocalDate endeVoraussichtlich, List<String> nachweise,
                           Grenzwerte.Jahreswerte grenzwerte) {

        public ObjectNode alsJson(JsonMapper json) {
            ObjectNode o = json.createObjectNode();
            o.put("einstufung", einstufung.name());
            ArrayNode g = o.putArray("gruende");
            for (Grund x : gruende) g.addObject().put("art", x.art().name()).put("text", x.text()).put("feld", x.feld());
            ArrayNode h = o.putArray("hinweise");
            hinweise.forEach(h::add);
            o.put("beginn", beginn == null ? null : beginn.toString());
            o.put("alterBeiBeginn", alterBeiBeginn);
            o.put("gesamteinkommen", gesamteinkommen);
            o.put("grenze", grenze);
            o.put("endeVoraussichtlich", endeVoraussichtlich == null ? null : endeVoraussichtlich.toString());
            ArrayNode n = o.putArray("nachweise");
            nachweise.forEach(n::add);
            o.put("grenzwerteJahr", grenzwerte.jahr());
            o.put("grenzwerteEndgueltig", grenzwerte.endgueltig());
            return o;
        }
    }

    // ---------------------------------------------------------------- Hilfen

    private static boolean ja(JsonNode p, String feld) {
        JsonNode n = p.path(feld);
        return n.isBoolean() ? n.booleanValue() : "JA".equals(n.asString(""));
    }

    private static String text(JsonNode p, String feld) {
        JsonNode n = p.path(feld);
        return n.isMissingNode() || n.isNull() ? "" : n.asString("").strip();
    }

    private static double betrag(JsonNode p, String feld) {
        double d = JsWerte.zahl(p.path(feld));
        return Double.isNaN(d) || d < 0 ? 0 : d;
    }

    private static LocalDate datum(JsonNode p, String feld) {
        String s = text(p, feld);
        if (!s.matches("\\d{4}-\\d{2}-\\d{2}.*")) return null;
        return Datum.parse(s);
    }

    private static LocalDate spaeter(LocalDate a, LocalDate b) {
        if (a == null) return b;
        if (b == null) return a;
        return a.isAfter(b) ? a : b;
    }

    private static LocalDate frueher(LocalDate a, LocalDate b) {
        if (a == null) return b;
        if (b == null) return a;
        return a.isBefore(b) ? a : b;
    }

    /** Letzter Tag vor dem n-ten Geburtstag – mit ihm ist das n-te Lebensjahr vollendet. */
    static LocalDate vollendung(LocalDate geburt, int jahre) {
        return geburt.plusYears(jahre).minusDays(1);
    }

    private static String d(LocalDate x) {
        return Datum.format(x);
    }

    // ---------------------------------------------------------------- Einkommen

    /** Regelmäßiges monatliches Gesamteinkommen aus den Angaben unter {@code einkommen}. */
    public static double gesamteinkommen(JsonNode person, LocalDate stichtag) {
        JsonNode e = person.path("einkommen");
        double summe = betrag(e, "arbeitsentgelt") + betrag(e, "einmalzahlungenJahr") / 12 + betrag(e, "minijob")
                + betrag(e, "gewinnJahr") / 12 + betrag(e, "vermietungJahr") / 12
                + Math.max(0, betrag(e, "kapitalertraegeJahr") - SPARER_PAUSCHBETRAG) / 12 + betrag(e, "rente")
                + abfindungsanteil(e, stichtag);
        return JsWerte.r2(summe);
    }

    /**
     * Eine Abfindung gilt nach dem Ende der Beschäftigung für so viele Monate als Einkommen in Höhe des letzten
     * Monatsentgelts, wie sie Monatsentgelte umfasst.
     */
    static double abfindungsanteil(JsonNode e, LocalDate stichtag) {
        double abfindung = betrag(e, "abfindung"), entgelt = betrag(e, "abfindungLetztesEntgelt");
        LocalDate ende = datum(e, "abfindungBeschaeftigungsende");
        if (abfindung <= 0 || entgelt <= 0 || ende == null) return 0;
        int monate = (int) Math.floor(abfindung / entgelt);
        return stichtag.isAfter(ende) && !stichtag.isAfter(ende.plusMonths(monate)) ? entgelt : 0;
    }

    /** Bei einem Minijob gilt für das gesamte Einkommen die Geringfügigkeitsgrenze. */
    static boolean mitMinijob(JsonNode person) {
        return betrag(person.path("einkommen"), "minijob") > 0;
    }

    /** Kalendertage der Dienste unter {@code dienste}; es zählen nur die Dienstarten nach {@link #DIENSTARTEN}. */
    public static long dienstTage(JsonNode p) {
        long tage = 0;
        for (JsonNode dienst : p.path("dienste")) {
            if (!DIENSTARTEN.contains(text(dienst, "art"))) continue;
            LocalDate von = datum(dienst, "von"), bis = datum(dienst, "bis");
            if (von != null && bis != null && !bis.isBefore(von)) tage += ChronoUnit.DAYS.between(von, bis) + 1;
        }
        return tage;
    }

    // ---------------------------------------------------------------- Prüfung

    /** Beginn: Wunschtermin, frühestens nach dem Ende der Vorversicherung, ab Geburt bzw. ab Aufnahme in Adoptionspflege. */
    public static LocalDate beginn(JsonNode p) {
        LocalDate b = datum(p, "beginn");
        LocalDate vorEnde = datum(p, "vorversicherungEnde");
        if (vorEnde != null && List.of("GESETZLICH", "PRIVAT", "FAMILIENVERSICHERT").contains(text(p, "vorversicherung"))) {
            b = spaeter(b, vorEnde.plusDays(1));
        }
        b = spaeter(b, datum(p, "geburtsdatum"));
        if ("ADOPTIONSPFLEGE".equals(text(p, "beziehung"))) b = spaeter(b, datum(p, "adoptionAufnahmedatum"));
        return b;
    }

    public static Ergebnis pruefen(JsonNode p, Kontext k) {
        List<Grund> gruende = new ArrayList<>();
        List<String> hinweise = new ArrayList<>();
        Set<String> nachweise = new LinkedHashSet<>();
        String beziehung = text(p, "beziehung");
        boolean partner = PARTNER.contains(beziehung), kind = KINDER.contains(beziehung);
        LocalDate geburt = datum(p, "geburtsdatum");
        LocalDate wunsch = datum(p, "beginn");
        LocalDate beginn = beginn(p);
        if (beginn == null) beginn = k.heute();
        Grenzwerte.Jahreswerte gw = Grenzwerte.fuer(beginn);
        int alter = geburt == null ? 0 : Datum.alterAm(geburt.toString(), beginn);
        double einkommen = gesamteinkommen(p, beginn);
        double grenze = mitMinijob(p) ? gw.minijob() : gw.gesamteinkommen();
        LocalDate ende = null;

        if (k.mitgliedFamilienversichert()) {
            gruende.add(new Grund(Einstufung.NICHT_MOEGLICH, "Sie sind selbst familienversichert. Angehörige kann nur anmelden, wer selbst Mitglied ist.", "beziehung"));
        }
        if (!partner && !kind) gruende.add(new Grund(Einstufung.NICHT_MOEGLICH, "Mitversichert werden können nur Ehe- oder Lebenspartner und Kinder.", "beziehung"));

        // Beginn
        if (wunsch != null) {
            if (wunsch.isBefore(Datum.plusMonate(k.heute(), -RUECKWIRKEND_MONATE))) {
                gruende.add(new Grund(Einstufung.PRUEFUNG, "Der Beginn liegt mehr als " + RUECKWIRKEND_MONATE
                        + " Monate zurück. Ob die Familienversicherung so weit rückwirkend besteht, prüfen wir persönlich.", "beginn"));
            }
            if (wunsch.isAfter(Datum.plusMonate(k.heute(), VORAUS_MONATE))) {
                gruende.add(new Grund(Einstufung.NICHT_MOEGLICH, "Eine Anmeldung ist höchstens " + VORAUS_MONATE + " Monate im Voraus möglich.", "beginn"));
            }
            if (!beginn.equals(wunsch)) {
                hinweise.add("Die Familienversicherung kann frühestens am " + d(beginn) + " beginnen.");
            }
        }

        // Für alle: Wohnsitz, eigene Versicherung, Versicherungsfreiheit, Selbstständigkeit, Einkommen
        if (!ja(p, "wohnsitzDeutschland")) {
            gruende.add(new Grund(Einstufung.NICHT_MOEGLICH, "Familienversichert werden kann nur, wer in Deutschland wohnt oder sich gewöhnlich hier aufhält.", "wohnsitzDeutschland"));
        }
        String vorversicherung = text(p, "vorversicherung");
        if (List.of("GESETZLICH", "PRIVAT").contains(vorversicherung) && datum(p, "vorversicherungEnde") == null) {
            gruende.add(new Grund(Einstufung.NICHT_MOEGLICH, "Solange eine eigene " + ("PRIVAT".equals(vorversicherung) ? "private" : "gesetzliche")
                    + " Versicherung besteht, ist eine Familienversicherung nicht möglich. Bitte geben Sie an, wann sie endet.", "vorversicherungEnde"));
        }
        if (ja(p, "versicherungsfreiOderBefreit")) {
            gruende.add(new Grund(Einstufung.NICHT_MOEGLICH, "Wer versicherungsfrei ist (z. B. als Beamtin oder Beamter) oder sich von der Versicherungspflicht hat befreien lassen, kann nicht familienversichert werden.", "versicherungsfreiOderBefreit"));
        }
        if (ja(p, "selbststaendig")) {
            double stunden = betrag(p, "wochenstunden");
            double beschaeftigte = betrag(p, "beschaeftigte");
            if (stunden > 20 || beschaeftigte >= 1) {
                gruende.add(new Grund(Einstufung.NICHT_MOEGLICH, "Die Selbstständigkeit gilt als hauptberuflich (" + (stunden > 20
                        ? "mehr als 20 Wochenstunden" : "mindestens eine mehr als geringfügig beschäftigte Person") + "). Das schließt die Familienversicherung aus.",
                        stunden > 20 ? "wochenstunden" : "beschaeftigte"));
            }
        }
        JsonNode e = p.path("einkommen");
        if (betrag(e, "minijob") > gw.minijob()) {
            gruende.add(new Grund(Einstufung.NICHT_MOEGLICH, "Ein Minijob liegt nur bis " + JsWerte.euro(gw.minijob())
                    + " im Monat vor. Darüber ist die Beschäftigung versicherungspflichtig.", "einkommen.minijob"));
        } else if (einkommen > grenze) {
            gruende.add(new Grund(Einstufung.NICHT_MOEGLICH, "Das regelmäßige Gesamteinkommen von " + JsWerte.euro(einkommen) + " im Monat liegt über der Grenze von "
                    + JsWerte.euro(grenze) + (mitMinijob(p) ? " für einen Minijob" : "") + " (" + gw.jahr() + ").", "einkommen"));
        }
        if (einkommen > 0) nachweise.add("EINKOMMEN");
        if (abfindungsanteil(e, beginn) > 0) hinweise.add("Ihre Abfindung zählt vorübergehend als Einkommen in Höhe des letzten Monatsentgelts.");
        if (List.of("GESETZLICH", "PRIVAT", "FAMILIENVERSICHERT").contains(vorversicherung)) nachweise.add("VORVERSICHERUNG");

        // Ehe- und Lebenspartner
        if (partner) {
            nachweise.add("EHEPARTNER".equals(beziehung) ? "HEIRATSURKUNDE" : "LEBENSPARTNERSCHAFTSURKUNDE");
            if (k.partnerVorhanden()) {
                gruende.add(new Grund(Einstufung.NICHT_MOEGLICH, "Es ist bereits ein Ehe- bzw. Lebenspartner familienversichert oder angemeldet.", "beziehung"));
            }
            if (ja(p, "mutterschutzOderElternzeit") && !List.of("GESETZLICH", "FAMILIENVERSICHERT").contains(vorversicherung)) {
                gruende.add(new Grund(Einstufung.NICHT_MOEGLICH, "Während Mutterschutz oder Elternzeit ist eine Familienversicherung nicht möglich, wenn unmittelbar vorher keine gesetzliche Krankenversicherung bestand.", "mutterschutzOderElternzeit"));
            }
            // Teilrente wegen Alters: maßgeblich ist das Einkommen mit der Vollrente, wenn vorher keine gesetzliche Krankenversicherung bestand
            if (ja(p, "teilrente") && !ja(p, "vorTeilrenteGesetzlich")) {
                double mitVollrente = JsWerte.r2(einkommen - betrag(e, "rente") + betrag(p, "vollrenteMonat"));
                if (mitVollrente > grenze) {
                    gruende.add(new Grund(Einstufung.NICHT_MOEGLICH, "Bei einer Teilrente wegen Alters ist eine Familienversicherung nicht möglich, wenn das Einkommen mit der Vollrente ("
                            + JsWerte.euro(mitVollrente) + ") über der Grenze von " + JsWerte.euro(grenze)
                            + " läge und unmittelbar vor der Teilrente keine gesetzliche Krankenversicherung bestand.", "vollrenteMonat"));
                }
            }
        }

        // Kinder
        if (kind && geburt != null) {
            nachweise.add("GEBURTSURKUNDE");
            switch (beziehung) {
                case "STIEFKIND" -> {
                    if (!ja(p, "imHaushalt") && !ja(p, "ueberwiegendUnterhalten")) {
                        gruende.add(new Grund(Einstufung.NICHT_MOEGLICH, "Stiefkinder sind mitversichert, wenn sie in Ihrem Haushalt leben oder Sie sie überwiegend unterhalten.", "imHaushalt"));
                    }
                    if (ja(p, "imHaushalt")) nachweise.add("MELDEBESCHEINIGUNG");
                }
                case "ENKELKIND" -> {
                    if (ja(p, "elternteilFamilienversichert")) {
                        hinweise.add("Als Kind eines familienversicherten Kindes ist Ihr Enkelkind ohne weitere Voraussetzungen mitversicherbar.");
                    } else if (!ja(p, "imHaushalt") && !ja(p, "ueberwiegendUnterhalten")) {
                        gruende.add(new Grund(Einstufung.NICHT_MOEGLICH, "Enkelkinder sind mitversichert, wenn sie in Ihrem Haushalt leben oder Sie sie überwiegend unterhalten.", "ueberwiegendUnterhalten"));
                    }
                    if (ja(p, "imHaushalt")) nachweise.add("MELDEBESCHEINIGUNG");
                }
                case "PFLEGEKIND" -> {
                    nachweise.add("PFLEGE_ADOPTION");
                    if (ja(p, "pflegeBerufsmaessig")) {
                        gruende.add(new Grund(Einstufung.NICHT_MOEGLICH, "Kinder in berufsmäßiger Pflege (z. B. gegen Entgelt in einer Erziehungsstelle) gelten nicht als Pflegekinder.", "pflegeBerufsmaessig"));
                    } else if (!ja(p, "pflegeLangfristig")) {
                        gruende.add(new Grund(Einstufung.NICHT_MOEGLICH, "Ein Pflegekind muss auf längere Dauer wie ein eigenes Kind in Ihrem Haushalt leben.", "pflegeLangfristig"));
                    }
                }
                case "ADOPTIONSPFLEGE" -> {
                    nachweise.add("PFLEGE_ADOPTION");
                    if (!ja(p, "adoptionEinwilligung")) {
                        gruende.add(new Grund(Einstufung.NICHT_MOEGLICH, "Ein Kind in Adoptionspflege ist mitversichert, sobald die leiblichen Eltern in die Adoption eingewilligt haben.", "adoptionEinwilligung"));
                    }
                }
                default -> {
                }
            }

            // Altersgrenzen
            String taetigkeit = text(p, "taetigkeit");
            LocalDate bis18 = vollendung(geburt, 18), bis23 = vollendung(geburt, 23), bis25 = vollendung(geburt, 25);
            long dienstTage = dienstTage(p);
            for (JsonNode dienst : p.path("dienste")) {
                if (!DIENSTARTEN.contains(text(dienst, "art"))) {
                    hinweise.add("Die Altersgrenze verlängern nur Wehrdienst, Freiwilligendienst oder Entwicklungsdienst; andere Zeiten zählen nicht.");
                    break;
                }
            }
            long verlaengerung = Math.min(dienstTage, VERLAENGERUNG_MAX_TAGE);
            LocalDate bis25verlaengert = bis25.plusDays(verlaengerung);
            if (dienstTage > 0) nachweise.add("DIENSTZEIT");
            if (dienstTage > VERLAENGERUNG_MAX_TAGE) hinweise.add("Dienstzeiten verlängern die Altersgrenze um höchstens zwölf Monate.");

            if (alter < 18) {
                ende = bis18;
            } else if (AUSBILDUNG.contains(taetigkeit)) {
                nachweise.add("SCHULBESCHEINIGUNG");
                LocalDate ausbildungEnde = datum(p, "ausbildungEnde");
                ende = frueher(ausbildungEnde, bis25verlaengert);
            } else if ("NICHT_ERWERBSTAETIG".equals(taetigkeit)) {
                ende = bis23;
            } else {
                ende = bis18;
            }
            if (ende != null && ende.isBefore(bis18)) ende = bis18;

            boolean behinderung = ja(p, "behinderung");
            boolean ueberAltersgrenze = ende != null && beginn.isAfter(ende);
            if (behinderung) {
                nachweise.add("BEHINDERUNG");
                LocalDate seit = datum(p, "behinderungSeit");
                boolean innerhalb = seit != null && !seit.isAfter(bis25verlaengert);
                if (ja(p, "selbstUnterhalt")) {
                    if (beginn.isAfter(ende)) {
                        gruende.add(new Grund(Einstufung.NICHT_MOEGLICH, "Über die Altersgrenze hinaus sind Kinder mit Behinderung nur mitversichert, wenn sie sich nicht selbst unterhalten können.", "selbstUnterhalt"));
                    }
                } else if (!innerhalb) {
                    if (beginn.isAfter(ende)) {
                        gruende.add(new Grund(Einstufung.NICHT_MOEGLICH, "Ohne Altersgrenze mitversichert ist ein Kind mit Behinderung nur, wenn die Behinderung schon bestand, als es wegen seines Alters familienversichert sein konnte.", "behinderungSeit"));
                    }
                } else {
                    // § 10 Abs. 2 Nr. 4: keine Altersgrenze – voraussichtlich möglich; die Behinderung wird über den Nachweis belegt
                    if (beginn.isAfter(ende)) {
                        hinweise.add("Wegen der Behinderung gilt für Ihr Kind keine Altersgrenze. Bitte weisen Sie die Behinderung nach (z. B. Schwerbehindertenausweis oder ärztliches Gutachten).");
                    }
                    ende = null;
                }
            }
            if (ueberAltersgrenze && !behinderung) {
                gruende.add(new Grund(Einstufung.NICHT_MOEGLICH, altersgrund(alter, taetigkeit, ende, geburt), alter >= 18 ? "taetigkeit" : "geburtsdatum"));
            }
            if (ende != null && verlaengerung > 0 && AUSBILDUNG.contains(taetigkeit) && ende.isAfter(bis25)) {
                hinweise.add("Durch Ihre Dienstzeit verlängert sich die Familienversicherung über den 25. Geburtstag hinaus bis zum " + d(ende) + ".");
            }

            // Anderer Elternteil: Einkommensvergleich und Wahlrecht
            JsonNode anderer = p.path("andererElternteil");
            if (LEIBLICH_ODER_STIEF.contains(beziehung) && anderer.isObject()) {
                String versicherung = text(anderer, "versicherung");
                double ek = betrag(anderer, "einkommenMonat");
                if (ja(anderer, "verheiratetMitMitglied") && !"GESETZLICH".equals(versicherung)
                        && ek > gw.jahresarbeitsentgeltgrenzeMonat() && ek > k.mitgliedEinkommenMonat()) {
                    gruende.add(new Grund(Einstufung.NICHT_MOEGLICH, "Der andere Elternteil ist nicht gesetzlich versichert und verdient regelmäßig mehr als "
                            + JsWerte.euro(gw.jahresarbeitsentgeltgrenzeMonat()) + " im Monat und mehr als Sie. In diesem Fall ist das Kind nicht familienversichert.",
                            "andererElternteil.einkommenMonat"));
                }
                if ("GESETZLICH".equals(versicherung)) {
                    String wahl = text(anderer, "wahl");
                    if (wahl.isEmpty()) {
                        gruende.add(new Grund(Einstufung.PRUEFUNG, "Beide Elternteile sind gesetzlich versichert. Bitte wählen Sie, über wen Ihr Kind familienversichert sein soll.", "andererElternteil.wahl"));
                    } else if ("ANDERER".equals(wahl)) {
                        gruende.add(new Grund(Einstufung.NICHT_MOEGLICH, "Sie haben gewählt, dass Ihr Kind über den anderen Elternteil versichert wird. Bitte melden Sie es dort an.", "andererElternteil.wahl"));
                    }
                }
            }
        }

        Einstufung einstufung = gruende.stream().anyMatch(g -> g.art() == Einstufung.NICHT_MOEGLICH) ? Einstufung.NICHT_MOEGLICH
                : gruende.isEmpty() ? Einstufung.MOEGLICH : Einstufung.PRUEFUNG;
        if (!gw.endgueltig()) hinweise.add("Die Grenzwerte für " + gw.jahr() + " sind vorläufig.");
        if (Grenzwerte.fortgeschrieben(beginn)) hinweise.add("Für " + beginn.getYear() + " liegen noch keine Grenzwerte vor; wir rechnen mit denen von " + gw.jahr() + ".");
        return new Ergebnis(einstufung, gruende, hinweise, beginn, alter, einkommen, grenze, ende, List.copyOf(nachweise), gw);
    }

    private static String altersgrund(int alter, String taetigkeit, LocalDate ende, LocalDate geburt) {
        if (alter >= 25 || AUSBILDUNG.contains(taetigkeit)) {
            return "Kinder in Schule, Ausbildung, Studium oder Freiwilligendienst sind höchstens bis zum 25. Geburtstag mitversichert (verlängert um Dienstzeiten). "
                    + "Nach Ihren Angaben endet die Familienversicherung am " + d(ende) + ".";
        }
        if ("NICHT_ERWERBSTAETIG".equals(taetigkeit) || alter >= 23) {
            return "Kinder, die nicht erwerbstätig sind, sind bis zum 23. Geburtstag mitversichert – ein Minijob zählt dabei nicht als Erwerbstätigkeit.";
        }
        return "Erwerbstätige Kinder sind nur bis zum 18. Geburtstag (" + d(vollendung(geburt, 18).plusDays(1)) + ") mitversichert. Danach ist eine eigene Versicherung nötig.";
    }
}
