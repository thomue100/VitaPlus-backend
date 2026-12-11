package de.vitaplus.startdaten.internal;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.JsWerte;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Weitere Testpersonen mit zwei Jahren Vorgeschichte, relativ zum Ladetag und reproduzierbar (fester Zufall je Person):
 * Rentnerin (KVdR), Student, freiwillig versicherter Selbstständiger, pflegebedürftige Person mit bevollmächtigter Tochter
 * und eine Familie mit zwei Kindern. Vorgänge, Postfach, Beiträge, Zuzahlungen, Leistungsdaten (Patientenquittung), Bonus.
 */
public final class Testpersonen {

    record Person(String id, String email, String passwort, String vnr, String anrede, String vorname, String nachname, String geburtsdatum,
                  String strasse, String nr, String plz, String ort, String tarif, String beschaeftigung, String arbeitgeber, double brutto,
                  String versicherungsart, String familienstand, int kinder, String mitgliedSeit, String iban, String bank) {
    }

    static final List<Person> PERSONEN = List.of(
            new Person("u8", "gertrud.lehmann@example.de", "Gertrud#Leh51", "L551234560", "FRAU", "Gertrud", "Lehmann", "1951-03-22", "Elbchaussee", "112",
                    "22763", "Hamburg", "BASIS", "RENTNER", null, 1650, "KVDR", "VERWITWET", 2, "1971-04-01", "DE02200505501015871393", "Hamburger Sparkasse"),
            new Person("u9", "leon.hartmann@example.de", "Leon!Hart03", "H030814559", "HERR", "Leon", "Hartmann", "2003-08-14", "Hammer Straße", "31", "48153",
                    "Münster", "BASIS", "STUDENT", "Werkstudent bei Münsterland Software", 520, "STUDENT", "LEDIG", 0, "2022-10-01",
                    "DE44400501500034567890", "Sparkasse Münsterland Ost"),
            new Person("u10", "markus.becker@example.de", "Markus#Beck80", "B800130558", "HERR", "Markus", "Becker", "1980-01-30", "Westenriederstraße",
                    "9", "80331", "München", "KOMFORT", "SELBSTSTAENDIG", null, 5200, "FREIWILLIG", "VERHEIRATET", 0, "2014-05-01",
                    "DE89701500000012345678", "Stadtsparkasse München"),
            new Person("u11", "helga.wagner@example.de", "Helga!Wag39", "W390605557", "FRAU", "Helga", "Wagner", "1939-06-05", "Bautzner Straße", "48",
                    "01099", "Dresden", "BASIS", "RENTNER", null, 1420, "KVDR", "VERWITWET", 1, "1960-09-01", "DE12850503003120123456",
                    "Ostsächsische Sparkasse Dresden"),
            new Person("u12", "claudia.wagner@example.de", "Claudia#Wag67", "W670217556", "FRAU", "Claudia", "Wagner", "1967-02-17", "Schandauer Straße",
                    "64", "01277", "Dresden", "KOMFORT", "ANGESTELLT", "Elbland Kliniken gGmbH", 3900, "PFLICHT", "GESCHIEDEN", 1, "1985-08-01",
                    "DE29850503003120654321", "Ostsächsische Sparkasse Dresden"),
            new Person("u13", "julia.neumann@example.de", "Julia!Neu87", "N871109555", "FRAU", "Julia", "Neumann", "1987-11-09", "Rotebühlstraße", "121",
                    "70178", "Stuttgart", "KOMFORT", "ANGESTELLT", "Neckar Automotive GmbH", 4100, "PFLICHT", "VERHEIRATET", 3, "2006-09-01",
                    "DE58600501010002345678", "BW-Bank"));

    private final JsonMapper json;
    private final LocalDate heute;
    private final ObjectNode s;
    private int zaehler;

    public Testpersonen(JsonMapper json, LocalDate heute) {
        this.json = json;
        this.heute = heute;
        this.s = json.createObjectNode();
        for (String k : List.of("benutzer", "epa", "vollmachten", "familie", "vorgaenge", "nachrichten", "pflege", "beitragskonto", "zuzahlungen",
                "leistungsdaten", "bonus", "karten", "arbeitgebermeldungen")) {
            s.putArray(k);
        }
    }

    private ArrayNode liste(String k) {
        return (ArrayNode) s.path(k);
    }

    private static String euro(double b) {
        return String.format(Locale.ROOT, "%.2f", b).replace('.', ',') + " €";
    }

    private static double runden(double x) {
        return Math.round(x * 100) / 100.0;
    }

    private String zeit(LocalDate d, int stunde, int minute) {
        return LocalDateTime.of(d, java.time.LocalTime.of(stunde, minute)).toString() + ":00";
    }

    public ObjectNode erzeugen() {
        for (Person p : PERSONEN) person(p);
        return s;
    }

    private void person(Person p) {
        Random r = new Random(p.id().hashCode() * 31L + 7);
        String name = p.vorname() + " " + p.nachname();
        ObjectNode b = liste("benutzer").addObject();
        b.put("id", p.id()).put("rolle", "VERSICHERTER").put("email", p.email()).put("passwort", p.passwort()).put("versichertennummer", p.vnr())
                .put("anrede", p.anrede()).put("vorname", p.vorname()).put("nachname", p.nachname()).put("geburtsdatum", p.geburtsdatum())
                .put("mobil", "01" + (60 + r.nextInt(30)) + " " + (1000000 + r.nextInt(8999999)));
        b.putObject("adresse").put("strasse", p.strasse()).put("hausnummer", p.nr()).put("plz", p.plz()).put("ort", p.ort()).put("land", "Deutschland");
        ObjectNode bank = b.putObject("bank").put("kontoinhaber", name).put("iban", p.iban()).put("bankname", p.bank()).put("sepaMandat", !"PFLICHT".equals(p.versicherungsart()));
        if (!"PFLICHT".equals(p.versicherungsart())) {
            bank.put("mandatsreferenz", "VP-" + p.vnr() + "-01").put("mandatNummer", 1).put("mandatErteiltAm", p.mitgliedSeit());
        }
        b.put("tarif", p.tarif()).put("beschaeftigung", p.beschaeftigung()).put("bruttoMonat", p.brutto()).put("mitgliedSeit", p.mitgliedSeit())
                .put("versicherungsart", p.versicherungsart()).put("familienstand", p.familienstand()).put("kinderAnzahl", p.kinder())
                .put("staatsangehoerigkeit", "deutsch").put("bonusTeilnahmeSeit", heute.minusYears(3).withDayOfYear(1).toString())
                .put("zweiFaktorAktiv", false).put("zweiFaktorCode", "000000").put("gesperrt", false).put("fehlversuche", 0)
                .put("schriftgroesse", p.geburtsdatum().compareTo("1955") < 0 ? "GROSS" : "NORMAL").put("sprache", "de").put("hoherKontrast", false)
                .put("konto", "AKTIV").put("letzterLogin", zeit(heute.minusDays(2 + r.nextInt(20)), 19, 12));
        if (p.arbeitgeber() != null) b.put("arbeitgeber", p.arbeitgeber());
        b.putObject("kommunikation").put("email", true).put("post", p.geburtsdatum().compareTo("1955") < 0).put("sms", false).put("newsletter", r.nextBoolean())
                .put("erinnerungVorsorge", true);
        b.putArray("bekannteGeraete");
        b.putObject("datenschutzPraeferenzen").put("nutzungsanalyse", false).put("komfortCookies", true);
        b.putObject("benachrichtigungen").put("email", true).put("push", false).put("sms", false).put("ruhezeitAktiv", false)
                .put("ruhezeitVon", "22:00").put("ruhezeitBis", "07:00").putObject("kategorien").put("NACHRICHT", true).put("STATUS", true)
                .put("DOKUMENT", true).put("FRIST", true).put("BONUS", true).put("SICHERHEIT", true);

        liste("karten").addObject().put("id", "k" + p.id()).put("benutzerId", p.id()).put("inhaber", name)
                .put("kartennummer", "80276 " + p.vnr().substring(1, 6) + " " + p.vnr().substring(6) + "0 " + (r.nextInt(9) + 1))
                .put("gueltigBis", heute.plusYears(3).withMonth(12).withDayOfMonth(31).toString()).put("status", "AKTIV").put("fotoVorhanden", true);
        ObjectNode epa = liste("epa").addObject().put("benutzerId", p.id()).put("status", "AKTIV").put("appGekoppelt", false).put("gesundheitsId", "KEINE")
                .put("widerspruchMedikation", false).put("widerspruchForschung", r.nextBoolean());
        epa.putArray("berechtigungen").addObject().put("id", "e" + p.id()).put("einrichtung", "Hausarztpraxis in " + p.ort()).put("art", "Hausarztpraxis")
                .put("bis", heute.plusDays(60).toString()).put("quelle", "EGK").put("aktiv", true);
        epa.putArray("zugriffe").addObject().put("zeitpunkt", zeit(heute.minusDays(12), 10, 5)).put("einrichtung", "Hausarztpraxis in " + p.ort())
                .put("aktion", "Dokument eingestellt: Befundbericht");

        // Zwei Jahre Leistungsdaten (Patientenquittung) und Vorgänge
        for (int q = 0; q < 8; q++) {
            LocalDate tag = heute.minusMonths(3L * q + 1).withDayOfMonth(5 + r.nextInt(20));
            String quartal = ((tag.getMonthValue() - 1) / 3 + 1) + "/" + tag.getYear();
            leistung(p, quartal, tag, "AERZTLICH", "Hausarztpraxis in " + p.ort(), "Versichertenpauschale, Untersuchung und Beratung", 34 + r.nextInt(30));
            if (r.nextInt(3) == 0) leistung(p, quartal, tag.plusDays(9), "ZAHNAERZTLICH", "Zahnarztpraxis in " + p.ort(), "Kontrolluntersuchung, Zahnstein", 48);
            if (r.nextBoolean()) leistung(p, quartal, tag.plusDays(3), "ARZNEIMITTEL", "Apotheke in " + p.ort(), "Arzneimittel laut Rezept", 12 + r.nextInt(80));
        }
        switch (p.beschaeftigung()) {
            case "RENTNER" -> rentnerin(p, r);
            case "STUDENT" -> student(p, r);
            case "SELBSTSTAENDIG" -> selbststaendig(p, r);
            default -> beschaeftigt(p, r);
        }
        // Bonusprogramm über zwei Jahre
        String[][] bonus = {{"CHECKUP", "300"}, {"ZAHN", "150"}, {"IMPFUNG", "100"}, {"FITNESS", "200"}, {"VEREIN", "200"}};
        for (int j = 0; j < 2; j++) {
            for (String[] m : bonus) {
                if (r.nextInt(3) == 0) continue;
                LocalDate d = heute.minusMonths(12L * j + 1 + r.nextInt(10));
                liste("bonus").addObject().put("id", "b" + p.id() + "x" + (++zaehler)).put("benutzerId", p.id()).put("code", m[0]).put("datum", d.toString())
                        .put("punkte", Integer.parseInt(m[1])).put("status", "BESTAETIGT").put("eingereichtAm", zeit(d.plusDays(2), 18, 30)).put("eingeloest", j == 1);
            }
        }
        LocalDate auszahlung = heute.withDayOfYear(1).plusDays(20).minusYears(heute.getDayOfYear() > 25 ? 0 : 1);
        ObjectNode bv = vorgang(p, "BONUS_AUSZAHLUNG", "Bonusauszahlung " + (auszahlung.getYear() - 1), "AUSGEZAHLT", auszahlung, 3, 60.0, 60.0);
        nachricht(p, "BONUS", "Ihr Bonus ist ausgezahlt", "für Ihre Gesundheitsaktivitäten " + (auszahlung.getYear() - 1) + " überweisen wir Ihnen 60,00 €. "
                + "Machen Sie weiter so!", auszahlung.plusDays(3), bv);
        // Allgemeine Post: Jahreswechsel, Vorsorge
        for (int j = 0; j < 2; j++) {
            LocalDate d = heute.withDayOfYear(1).minusYears(j).minusDays(10);
            nachricht(p, "BEITRAG", "Ihr Beitrag ab dem 1. Januar " + (d.getYear() + 1), "zum Jahreswechsel ändern sich Rechengrößen und Zusatzbeitrag. "
                    + "Ihre persönliche Beitragsübersicht finden Sie unter „Beiträge“.", d, null);
        }
        nachricht(p, "SYSTEM", "Vorsorge: Ihr Check-up ist wieder möglich", "ab 35 Jahren können Sie alle drei Jahre einen Gesundheits-Check-up nutzen. "
                + "Dafür gibt es auch Bonuspunkte.", heute.minusMonths(7), null);
        // Gesendete Nachrichten der Person
        String[] fragen = {"Frage zur Erstattung meiner Rechnung", "Adresse für Briefe", "Bescheinigung für das Finanzamt"};
        for (int i = 0; i < fragen.length; i++) {
            LocalDate d = heute.minusMonths(3L + 6L * i).minusDays(r.nextInt(20));
            ObjectNode n = nachricht(p, "ALLGEMEIN", fragen[i], "ich hätte eine kurze Frage dazu. Können Sie mir bitte weiterhelfen?", d, null);
            n.put("ordner", "GESENDET").put("absender", name).put("empfaenger", "VitaPlus Kundenservice").put("text", "Guten Tag,\n\nich hätte eine Frage zu: "
                    + fragen[i] + ". Können Sie mir bitte weiterhelfen?\n\nViele Grüße\n" + name);
            nachricht(p, "ALLGEMEIN", "Antwort: " + fragen[i], "vielen Dank für Ihre Nachricht. Wir haben Ihr Anliegen erledigt; die Unterlagen finden Sie im Postfach.",
                    d.plusDays(2), null);
        }
    }

    private void leistung(Person p, String quartal, LocalDate d, String bereich, String erbringer, String text, double betrag) {
        if (d.isAfter(heute)) return;
        liste("leistungsdaten").addObject().put("id", "ld" + p.id() + "x" + (++zaehler)).put("benutzerId", p.id()).put("person", p.vorname() + " " + p.nachname())
                .put("quartal", quartal).put("datum", d.toString()).put("bereich", bereich).put("leistungserbringer", erbringer).put("beschreibung", text)
                .put("betrag", betrag);
    }

    private ObjectNode vorgang(Person p, String typ, String titel, String status, LocalDate eingang, int dauer, Double beantragt, Double erstattet) {
        int n = ++zaehler;
        String id = "vt" + p.id() + "x" + n;
        LocalDate ende = eingang.plusDays(dauer);
        boolean offen = List.of("EINGEREICHT", "IN_BEARBEITUNG", "RUECKFRAGE").contains(status);
        ObjectNode v = liste("vorgaenge").addObject();
        v.put("id", id).put("vorgangsnummer", "VP-%d-8%05d".formatted(eingang.getYear(), Integer.parseInt(p.id().substring(1)) * 1000 + n))
                .put("benutzerId", p.id()).put("typ", typ).put("titel", titel).put("status", status).put("erstelltAm", zeit(eingang, 9 + n % 9, 10 + n % 40))
                .put("geaendertAm", zeit(offen ? eingang : ende, 11, 15));
        v.put("zustaendig", "Leistungen");
        if (beantragt != null) v.put("betragBeantragt", beantragt);
        if (erstattet != null) v.put("betragErstattet", erstattet);
        if (!offen) v.put("bescheidAm", ende.toString());
        // Abgeschlossene Vorgänge, die älter als ein Jahr sind, liegen zum Teil im Archiv
        if (!offen && ende.isBefore(heute.minusYears(1)) && n % 2 == 0) v.put("archiviert", true);
        v.putObject("daten");
        v.putArray("anhaenge");
        ArrayNode h = v.putArray("historie");
        String name = p.vorname() + " " + p.nachname();
        h.addObject().put("zeitpunkt", zeit(eingang, 9 + n % 9, 10 + n % 40)).put("status", "EINGEREICHT").put("text", "Antrag online eingereicht").put("von", name);
        if (!"EINGEREICHT".equals(status)) {
            h.addObject().put("zeitpunkt", zeit(eingang.plusDays(1), 8, 40)).put("status", "IN_BEARBEITUNG").put("text", "Vorgang dem Team Leistungen zugewiesen")
                    .put("von", "Sabine Müller");
        }
        if (!offen) {
            String t = switch (status) {
                case "ABGELEHNT" -> "Abgelehnt";
                case "AUSGEZAHLT" -> "Ausgezahlt" + (erstattet != null ? ": " + euro(erstattet) : "");
                default -> "Genehmigt" + (erstattet != null ? ": " + euro(erstattet) : "");
            };
            h.addObject().put("zeitpunkt", zeit(ende, 11, 15)).put("status", status).put("text", t).put("von", "Sabine Müller");
        }
        if ("RUECKFRAGE".equals(status)) {
            h.addObject().put("zeitpunkt", zeit(eingang.plusDays(2), 10, 0)).put("status", "RUECKFRAGE").put("text", "Rückfrage an Versicherten gestellt")
                    .put("von", "Sabine Müller");
            v.put("rueckfrage", "Bitte reichen Sie noch die ärztliche Verordnung nach.");
            v.put("rueckfrageFrist", eingang.plusDays(16).toString());
        }
        return v;
    }

    /**
     * Kinderkrankengeld knapp an der Jahresgrenze für alle Kinder zusammen: Paul mit vollem Anspruch je Kind, Mia einen Tag weniger,
     * Ben bis auf zwei Tage an die Gesamtgrenze (Werte aus der Jahrestabelle). Dazu eine Ablehnung für Ben, weil die beantragten Tage
     * über die Gesamtgrenze gingen. Die Zeiträume liegen rückwärts ab heute im laufenden Kalenderjahr; reicht das Jahr dafür
     * noch nicht (Jahresanfang), liegen sie im Vorjahr.
     */
    private void kinderkrankengeld(Person p) {
        String land = de.vitaplus.gemeinsam.Kalender.ausPlz(p.plz()).orElse(de.vitaplus.gemeinsam.Kalender.STANDARD);
        int jahr = heute.getYear();
        LocalDate[][] zeitraeume = null;
        de.vitaplus.regelwerk.Grenzwerte.Kinderkrankengeld anspruch = null;
        int[] tage = null;
        for (int versuch = 0; versuch < 2 && zeitraeume == null; versuch++, jahr--) {
            anspruch = de.vitaplus.regelwerk.Grenzwerte.fuer(LocalDate.of(jahr, 6, 30)).kinderkrankengeld();
            int jeKind = anspruch.jeKind(false), gesamt = anspruch.gesamt(false);
            int mia = jeKind - 1, ben = gesamt - 2 - jeKind - mia;
            // ältester zuerst: Mia, Paul, Mia, Paul, Ben, abgelehnter Antrag für Ben (über den verbleibenden zwei Tagen)
            tage = new int[]{4, 5, mia - 4, jeKind - 5, ben, 5};
            LocalDate cursor = versuch == 0 ? heute.minusDays(10) : LocalDate.of(jahr, 12, 20);
            LocalDate[][] z = new LocalDate[tage.length][];
            for (int i = tage.length - 1; i >= 0; i--) {
                LocalDate bis = cursor;
                while (!de.vitaplus.gemeinsam.Kalender.istArbeitstag(bis, land)) bis = bis.minusDays(1);
                LocalDate von = bis;
                for (int n = 1; n < tage[i]; ) {
                    von = von.minusDays(1);
                    if (de.vitaplus.gemeinsam.Kalender.istArbeitstag(von, land)) n++;
                }
                z[i] = new LocalDate[]{von, bis};
                cursor = von.minusDays(10);
            }
            if (z[0][0].getYear() == jahr) zeitraeume = z;
        }
        jahr++;
        String[][] kind = {{"f60", "Mia"}, {"f61", "Paul"}, {"f60", "Mia"}, {"f61", "Paul"}, {"f62", "Ben"}, {"f62", "Ben"}};
        int genutzt = 0;
        for (int i = 0; i < tage.length; i++) {
            LocalDate von = zeitraeume[i][0], bis = zeitraeume[i][1];
            de.vitaplus.regelwerk.Berechnungen.Kinderkrankengeld b = de.vitaplus.regelwerk.Berechnungen.kinderkrankengeld(124.40 * tage[i], tage[i], false, von);
            boolean abgelehnt = i == tage.length - 1;
            ObjectNode v = vorgang(p, "KINDERKRANKENGELD", "Kinderkrankengeld für " + kind[i][1], abgelehnt ? "ABGELEHNT" : "AUSGEZAHLT", bis.plusDays(1), 4,
                    b.betrag(), abgelehnt ? null : b.betrag());
            ObjectNode d = (ObjectNode) v.path("daten");
            d.put("kindId", kind[i][0]).put("kindName", kind[i][1]).put("von", von.toString()).put("bis", bis.toString()).put("tage", tage[i])
                    .put("alleinerziehend", false).put("keineAndereBetreuung", true).put("nettoAusfall", JsWerte.r2(124.40 * tage[i])).put("einmalzahlung", false)
                    .put("kinderkrankengeld", b.betrag());
            d.putObject("berechnung").put("nettoJeTag", b.nettoJeTag()).put("prozent", b.prozent()).put("hoechstbetragTag", b.hoechstbetragTag())
                    .put("tagessatz", b.tagessatz()).put("gedeckelt", b.gedeckelt());
            if (abgelehnt) {
                int gesamt = anspruch.gesamt(false);
                v.put("ablehnungsgrund", "Für alle Kinder zusammen stehen Ihnen " + jahr + " höchstens " + gesamt + " Arbeitstage Kinderkrankengeld zu. Davon haben Sie "
                        + genutzt + " genutzt; es verbleiben " + (gesamt - genutzt) + ". Beantragt waren " + tage[i] + " Arbeitstage.");
            } else {
                genutzt += tage[i];
            }
        }
    }

    private ObjectNode nachricht(Person p, String kategorie, String betreff, String inhalt, LocalDate d, ObjectNode vorgang) {
        if (d.isAfter(heute)) d = heute;
        String anrede = ("FRAU".equals(p.anrede()) ? "Sehr geehrte Frau " : "Sehr geehrter Herr ") + p.nachname();
        ObjectNode n = liste("nachrichten").addObject();
        n.put("id", "nt" + p.id() + "x" + (++zaehler)).put("benutzerId", p.id()).put("ordner", "EINGANG").put("betreff", betreff)
                .put("absender", "VitaPlus " + switch (kategorie) { case "BEITRAG" -> "Beitragsabteilung"; case "BONUS" -> "Bonusprogramm"; default -> "Kundenservice"; })
                .put("empfaenger", p.vorname() + " " + p.nachname()).put("text", anrede + ",\n\n" + inhalt + "\n\nMit freundlichen Grüßen\nIhre VitaPlus")
                .put("datum", zeit(d, 10, 30)).put("gelesen", d.isBefore(heute.minusDays(14))).put("kategorie", kategorie).put("wichtig", false);
        n.putArray("anhaenge");
        if (vorgang != null) n.put("vorgangId", vorgang.path("id").asString());
        return n;
    }

    /** Erstattungen über zwei Jahre: überwiegend ausgezahlt, eine Ablehnung, eine offen */
    private void erstattungen(Person p, Random r, String[][] leistungen, int anzahl) {
        for (int i = 0; i < anzahl; i++) {
            String[] l = leistungen[i % leistungen.length];
            LocalDate d = heute.minusDays(20 + (long) i * (700 / anzahl) + r.nextInt(15));
            double betrag = Double.parseDouble(l[2]) + r.nextInt(40);
            String status = i == 0 ? "EINGEREICHT" : i == 3 ? "ABGELEHNT" : "AUSGEZAHLT";
            double erstattet = runden(betrag * Double.parseDouble(l[3]) / 100);
            ObjectNode v = vorgang(p, "KOSTENERSTATTUNG", l[1], status, d, 4 + r.nextInt(6), betrag, "ABGELEHNT".equals(status) || i == 0 ? null : erstattet);
            ((ObjectNode) v.path("daten")).put("leistung", l[0]).put("rechnungsdatum", d.minusDays(6).toString()).put("leistungserbringer", l[4])
                    .put("rechnungsnummer", "R-" + d.getYear() + "-" + (1000 + r.nextInt(9000))).put("patient", p.vorname() + " " + p.nachname());
            if ("ABGELEHNT".equals(status)) {
                v.put("ablehnungsgrund", "Die Rechnung lag bei Einreichung länger als zwölf Monate zurück.");
                nachricht(p, "LEISTUNG", "Entscheidung zu Ihrem Antrag " + v.path("vorgangsnummer").asString(),
                        "leider können wir die Kosten für „" + l[1] + "“ nicht übernehmen: Die Rechnung lag bei Einreichung länger als zwölf Monate zurück.",
                        d.plusDays(6), v);
            } else if (i > 0) {
                nachricht(p, "LEISTUNG", "Ihre Kostenerstattung wurde ausgezahlt", "für Ihre Rechnung (" + l[1] + ") haben wir " + euro(erstattet)
                        + " erstattet. Der Betrag wurde auf Ihr Konto überwiesen.", d.plusDays(6), v);
            }
        }
    }

    private void beitraege(Person p, double monatlich, String text) {
        for (int m = 23; m >= 0; m--) {
            LocalDate monat = heute.minusMonths(m).withDayOfMonth(1);
            if (monat.isAfter(heute)) continue;
            String mm = monat.toString().substring(0, 7);
            liste("beitragskonto").addObject().put("id", "bk" + p.id() + "x" + (++zaehler)).put("benutzerId", p.id()).put("datum", monat.toString())
                    .put("faellig", monat.withDayOfMonth(15).plusMonths(1).toString()).put("monat", mm).put("art", "SOLL").put("betrag", monatlich)
                    .put("text", text + " " + mm.substring(5) + "/" + mm.substring(0, 4));
            LocalDate gezahlt = monat.plusMonths(1).withDayOfMonth(14);
            if (!gezahlt.isAfter(heute)) {
                liste("beitragskonto").addObject().put("id", "bk" + p.id() + "x" + (++zaehler)).put("benutzerId", p.id()).put("datum", gezahlt.toString())
                        .put("monat", mm).put("art", "ZAHLUNG").put("betrag", monatlich).put("text", "SEPA-Lastschrift").put("mandatsreferenz", "VP-" + p.vnr() + "-01");
            }
        }
    }

    private void zuzahlungen(Person p, Random r, int anzahl) {
        String[][] arten = {{"ARZNEIMITTEL", "Apotheke in " + p.ort()}, {"HEILMITTEL", "Physiotherapie-Praxis " + p.ort()}, {"KRANKENHAUS", "Städtisches Klinikum " + p.ort()}};
        for (int i = 0; i < anzahl; i++) {
            String[] a = arten[i % 5 == 4 ? 2 : i % 3 == 2 ? 1 : 0];
            double betrag = "KRANKENHAUS".equals(a[0]) ? 50 : "HEILMITTEL".equals(a[0]) ? 18.6 : 5 + r.nextInt(6);
            liste("zuzahlungen").addObject().put("id", "z" + p.id() + "x" + (++zaehler)).put("benutzerId", p.id()).put("person", p.vorname() + " " + p.nachname())
                    .put("datum", heute.minusDays(10 + (long) i * (700 / anzahl)).toString()).put("art", a[0]).put("betrag", betrag).put("leistungserbringer", a[1]);
        }
    }

    private void rentnerin(Person p, Random r) {
        erstattungen(p, r, new String[][] {{"NATUR", "Naturheilverfahren / Homöopathie", "80", "50", "Naturheilpraxis " + p.ort()},
                {"ARZNEI", "Rezeptfreie Arzneimittel (Privatrezept)", "30", "50", "Apotheke in " + p.ort()},
                {"PZR", "Professionelle Zahnreinigung", "90", "50", "Zahnarztpraxis in " + p.ort()}}, 9);
        zuzahlungen(p, r, 22);
        for (int j = 0; j < 2; j++) {
            LocalDate d = heute.withDayOfYear(1).minusYears(j).plusDays(25);
            if (d.isAfter(heute)) continue;
            ObjectNode v = vorgang(p, "ZUZAHLUNGSBEFREIUNG", "Befreiung von Zuzahlungen " + d.getYear(), "GENEHMIGT", d, 6, null, null);
            nachricht(p, "LEISTUNG", "Befreiung von Zuzahlungen " + d.getYear(), "Sie sind für den Rest des Jahres " + d.getYear()
                    + " von Zuzahlungen befreit. Ihren Befreiungsausweis finden Sie unter „Dokumente“.", d.plusDays(6), v);
        }
        ObjectNode h = vorgang(p, "HILFSMITTEL", "Hilfsmittel: Gehhilfe (Rollator)", "GENEHMIGT", heute.minusMonths(14), 9, null, null);
        ((ObjectNode) h.path("daten")).put("hilfsmittel", "Rollator").put("verordnungsdatum", heute.minusMonths(14).minusDays(5).toString());
        vorgang(p, "HILFSMITTEL", "Hilfsmittel: Kompressionsstrümpfe", "RUECKFRAGE", heute.minusDays(6), 0, null, null);
        if ("u11".equals(p.id())) pflege(p);
    }

    private void pflege(Person p) {
        liste("pflege").addObject().put("id", "p" + p.id()).put("benutzerId", p.id()).put("person", p.vorname() + " " + p.nachname()).put("pflegegrad", 3)
                .put("seit", heute.minusMonths(11).withDayOfMonth(1).toString()).put("leistungsart", "KOMBINATION")
                .putArray("pflegepersonen").addObject().put("name", "Claudia Wagner").put("stundenProWoche", 15).put("rentenversichert", true);
        ObjectNode pg = vorgang(p, "PFLEGEGRAD", "Höherstufung des Pflegegrads", "GENEHMIGT", heute.minusMonths(12).minusDays(10), 32, null, null);
        ((ObjectNode) pg.path("daten")).put("pflegegrad", 3);
        nachricht(p, "LEISTUNG", "Ihr Pflegegrad", "nach dem Gutachten des Medizinischen Dienstes stellen wir ab dem "
                + Datum.format(heute.minusMonths(11).withDayOfMonth(1)) + " Pflegegrad 3 fest.", heute.minusMonths(11), pg);
        for (int m = 1; m <= 10; m += 3) vorgang(p, "ENTLASTUNGSBETRAG", "Entlastungsbetrag " + heute.minusMonths(m).toString().substring(0, 7),
                "AUSGEZAHLT", heute.minusMonths(m), 5, 131.0, 131.0);
        ArrayNode umfang = json.createArrayNode().add("POSTFACH").add("ANTRAEGE").add("PFLEGE").add("AUSKUNFT").add("EPA");
        ObjectNode vm = liste("vollmachten").addObject();
        vm.put("id", "vmt" + p.id()).put("benutzerId", p.id()).put("vorname", "Claudia").put("nachname", "Wagner").put("geburtsdatum", "1967-02-17")
                .put("email", "claudia.wagner@example.de").put("beziehung", "Tochter").put("gueltigAb", heute.minusMonths(13).toString()).put("onlineZugriff", true)
                .put("status", "AKTIV").put("erteiltAm", heute.minusMonths(13).minusDays(3).toString()).put("art", "VORSORGEVOLLMACHT");
        vm.set("umfang", umfang);
    }

    private void student(Person p, Random r) {
        erstattungen(p, r, new String[][] {{"REISEIMPF", "Reiseschutzimpfung", "60", "100", "Tropenmedizinische Ambulanz " + p.ort()},
                {"KURS", "Zertifizierter Gesundheitskurs", "90", "80", "Hochschulsport " + p.ort()},
                {"SPORTMED", "Sportmedizinische Untersuchung", "70", "80", "Sportmedizin " + p.ort()}}, 6);
        beitraege(p, 126.15, "Studentischer Beitrag");
        ObjectNode a = vorgang(p, "ARBEITSUNFAEHIGKEIT", "Arbeitsunfähigkeit " + Datum.format(heute.minusMonths(8)) + "–" + Datum.format(heute.minusMonths(8).plusDays(4)),
                "GENEHMIGT", heute.minusMonths(8), 0, null, null);
        ((ObjectNode) a.path("daten")).put("von", heute.minusMonths(8).toString()).put("bis", heute.minusMonths(8).plusDays(4).toString())
                .put("arzt", "Hausarztpraxis in " + p.ort()).put("tage", 5).put("quelle", "EAU");
        vorgang(p, "ERSATZKARTE", "Ersatzkarte (Verlust)", "VERSENDET", heute.minusMonths(15), 6, null, null);
    }

    private void selbststaendig(Person p, Random r) {
        erstattungen(p, r, new String[][] {{"OSTEO", "Osteopathie", "110", "80", "Osteopathie-Praxis " + p.ort()},
                {"PZR", "Professionelle Zahnreinigung", "100", "80", "Zahnarztpraxis in " + p.ort()},
                {"SEHHILFE", "Brille / Kontaktlinsen", "320", "0", "Optiker in " + p.ort()}}, 8);
        beitraege(p, 1088.40, "Beitrag freiwillige Versicherung");
        for (int j = 1; j <= 2; j++) {
            LocalDate d = heute.minusMonths(12L * j - 5);
            if (d.isAfter(heute)) continue;
            ObjectNode v = vorgang(p, "STEUERBESCHEID", "Einkommensteuerbescheid " + (d.getYear() - 1), "GENEHMIGT", d, 10, null, null);
            nachricht(p, "BEITRAG", "Neuer Beitragsbescheid", "aufgrund Ihres Einkommensteuerbescheids " + (d.getYear() - 1)
                    + " haben wir Ihren Beitrag neu festgesetzt. Den Bescheid finden Sie unter „Beiträge“.", d.plusDays(10), v);
        }
    }

    private void beschaeftigt(Person p, Random r) {
        erstattungen(p, r, new String[][] {{"PZR", "Professionelle Zahnreinigung", "95", "80", "Zahnarztpraxis in " + p.ort()},
                {"OSTEO", "Osteopathie", "100", "80", "Osteopathie-Praxis " + p.ort()},
                {"KURS", "Zertifizierter Gesundheitskurs", "120", "80", "Volkshochschule " + p.ort()}}, 7);
        for (int j = 1; j <= 2; j++) {
            liste("arbeitgebermeldungen").addObject().put("id", "am" + p.id() + "x" + j).put("benutzerId", p.id()).put("arbeitgeber", p.arbeitgeber())
                    .put("zeitraumVon", heute.minusYears(j).withDayOfYear(1).toString()).put("zeitraumBis", heute.minusYears(j).withMonth(12).withDayOfMonth(31).toString())
                    .put("grund", "JAHRESMELDUNG").put("entgelt", p.brutto() * 12).put("eingang", heute.minusYears(j - 1).withDayOfYear(1).plusDays(40).toString());
        }
        for (int i = 0; i < 3; i++) {
            LocalDate von = heute.minusMonths(4L + 7L * i);
            ObjectNode a = vorgang(p, "ARBEITSUNFAEHIGKEIT", "Arbeitsunfähigkeit " + Datum.format(von) + "–" + Datum.format(von.plusDays(3 + i)), "GENEHMIGT", von, 0, null, null);
            ((ObjectNode) a.path("daten")).put("von", von.toString()).put("bis", von.plusDays(3 + i).toString()).put("arzt", "Hausarztpraxis in " + p.ort())
                    .put("tage", 4 + i).put("quelle", "EAU").put("arbeitgeber", p.arbeitgeber());
        }
        if ("u13".equals(p.id())) {
            String[][] kinder = {{"f60", "Mia", "8"}, {"f61", "Paul", "5"}, {"f62", "Ben", "3"}};
            for (String[] k : kinder) {
                String geb = heute.minusYears(Integer.parseInt(k[2])).minusMonths(3).toString();
                ObjectNode f = liste("familie").addObject();
                f.put("id", k[0]).put("hauptversicherterId", p.id()).put("vorname", k[1]).put("nachname", p.nachname()).put("geburtsdatum", geb)
                        .put("geschlecht", "Mia".equals(k[1]) ? "W" : "M").put("beziehung", "KIND").put("versichertennummer", "N" + k[0].substring(1) + "1109555")
                        .put("status", "AKTIV").put("einkommenMonat", 0).put("inAusbildung", false).put("anderweitigVersichert", false).put("beantragtAm", geb)
                        .put("letzteBestandspruefung", heute.minusMonths(3).toString());
                liste("karten").addObject().put("id", "k" + k[0]).put("benutzerId", p.id()).put("familienmitgliedId", k[0]).put("inhaber", k[1] + " " + p.nachname())
                        .put("kartennummer", "80276 87110 9555" + k[0].charAt(2) + " 1").put("gueltigBis", heute.plusYears(3).withMonth(12).withDayOfMonth(31).toString())
                        .put("status", "AKTIV").put("fotoVorhanden", false).put("lichtbildErforderlich", false);
            }
            kinderkrankengeld(p);
            vorgang(p, "HAUSHALTSHILFE", "Haushaltshilfe nach Operation", "GENEHMIGT", heute.minusMonths(17), 8, null, null);
        }
    }
}
