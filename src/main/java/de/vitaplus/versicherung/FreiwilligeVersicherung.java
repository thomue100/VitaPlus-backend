package de.vitaplus.versicherung;

import static de.vitaplus.gemeinsam.JsWerte.euro;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import de.vitaplus.antraege.Berechnungen;
import de.vitaplus.antraege.Bestaende;
import de.vitaplus.antraege.Fachwerte;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.Kalender;
import de.vitaplus.gemeinsam.PdfSchreiber;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.NachrichtController;
import de.vitaplus.kommunikation.Postfach;
import de.vitaplus.kommunikation.Versand;
import de.vitaplus.vorgaenge.VorgangRepository;
import de.vitaplus.vorgaenge.Vorgaenge;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Freiwillig Versicherte (Selbstzahler): monatliche Sollstellung, SEPA-Lastschrift mit Mandat und Vorabankündigung,
 * Rücklastschrift mit Mahnstufen und Säumniszuschlag (§ 24 SGB IV), jährliche Einkommensanfrage mit neuem
 * Beitragsbescheid bzw. Höchstbeitrag ohne Nachweis (§ 240 SGB V). Ohne Zeitgeber: nachgeholt bei Abruf und Anmeldung.
 */
@Service
public class FreiwilligeVersicherung {

    public static final String GLAEUBIGER_ID = "DE98ZZZ09999999999";
    static final int VORABANKUENDIGUNG_TAGE = 14;
    static final int NACHWEIS_TAGE = 42;
    static final double RUECKLASTSCHRIFT_GEBUEHR = 3.50;
    static final double MAHNGEBUEHR = 5.00;
    private static final String ABSENDER = "VitaPlus Beitragsabteilung";

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;
    private final Bestaende bestaende;
    private final BenutzerRepository benutzer;
    private final VorgangRepository repo;
    private final Vorgaenge vorgaenge;
    private final Postfach postfach;
    private final Versand versand;

    public FreiwilligeVersicherung(JdbcClient jdbc, JsonMapper json, Zeit zeit, Bestaende bestaende, BenutzerRepository benutzer, VorgangRepository repo,
                                   Vorgaenge vorgaenge, Postfach postfach, Versand versand,
                                   org.springframework.beans.factory.ObjectProvider<de.vitaplus.einmal.Einmalformulare> einmal) {
        this.einmal = einmal;
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
        this.bestaende = bestaende;
        this.benutzer = benutzer;
        this.repo = repo;
        this.vorgaenge = vorgaenge;
        this.postfach = postfach;
        this.versand = versand;
    }

    public static boolean betroffen(Benutzer b) {
        return b != null && b.istVersicherter() && "FREIWILLIG".equals(b.profilText("versicherungsart"));
    }

    private static double r2(double x) {
        return Math.round(x * 100) / 100.0;
    }

    double monatsbeitrag(Benutzer b) {
        int alter = b.geburtsdatum == null ? 40 : Datum.alterAm(b.geburtsdatum.toString(), zeit.heute());
        return Berechnungen.beitrag("SELBSTSTAENDIG", b.profil.path("bruttoMonat").asDouble(0), b.profil.path("kinderAnzahl").asInt(0), alter,
                b.profil.path("krankengeldWahl").asBoolean(false), zeit.heute()).summeVersicherter();
    }

    private void buchen(Benutzer b, ObjectNode x) {
        x.put("id", Ids.neu("bk")).put("benutzerId", b.id);
        jdbc.sql("insert into beitragsbuchung (id, benutzer_id, daten) values (?, ?, cast(? as jsonb))").params(x.path("id").asString(), b.id, json.writeValueAsString(x)).update();
    }

    private void aktualisieren(JsonNode x) {
        jdbc.sql("update beitragsbuchung set daten = cast(? as jsonb) where id = ?").params(json.writeValueAsString(x), x.path("id").asString()).update();
    }

    public Optional<JsonNode> mandat(Benutzer b) {
        JsonNode bank = b.profil.path("bank");
        return bank.path("sepaMandat").asBoolean(false) && bank.hasNonNull("mandatsreferenz") ? Optional.of(bank) : Optional.empty();
    }

    private String konto(String iban) {
        return iban.length() > 8 ? iban.substring(0, 4) + " **** **** " + iban.substring(iban.length() - 4) : iban;
    }

    /** Fälliges nachholen: Sollstellung, Vorabankündigung, Einzug, Mahnstufen, Einkommensanfrage */
    public void nachholen(Benutzer b) {
        if (!betroffen(b)) return;
        LocalDate heute = zeit.heute();
        String land = Kalender.bundesland(b);
        List<JsonNode> buchungen = bestaende.buchungen(b.id);
        // 1) Monatliche Sollstellung bis zum laufenden Monat
        String letzter = buchungen.stream().filter(x -> "SOLL".equals(x.path("art").asString())).map(x -> x.path("monat").asString("")).max(String::compareTo).orElse("");
        LocalDate monat = letzter.isEmpty() ? heute.withDayOfMonth(1) : LocalDate.parse(letzter + "-01").plusMonths(1);
        double beitrag = monatsbeitrag(b);
        for (int i = 0; i < 24 && !monat.isAfter(heute); i++, monat = monat.plusMonths(1)) {
            String mm = monat.toString().substring(0, 7);
            ObjectNode x = json.createObjectNode().put("datum", monat.toString()).put("faellig", monat.plusMonths(1).withDayOfMonth(15).toString())
                    .put("monat", mm).put("art", "SOLL").put("betrag", beitrag).put("text", "Beitrag " + mm.substring(5) + "/" + mm.substring(0, 4));
            buchen(b, x);
        }
        buchungen = bestaende.buchungen(b.id);
        Optional<JsonNode> mandat = mandat(b);
        java.util.Set<String> bezahlt = new java.util.HashSet<>();
        for (JsonNode x : buchungen) if ("ZAHLUNG".equals(x.path("art").asString()) && x.hasNonNull("monat")) bezahlt.add(x.path("monat").asString());
        for (JsonNode x : buchungen) if ("RUECKLASTSCHRIFT".equals(x.path("art").asString())) bezahlt.remove(x.path("monat").asString());
        for (JsonNode x : buchungen) {
            if (!"SOLL".equals(x.path("art").asString()) || bezahlt.contains(x.path("monat").asString()) || mandat.isEmpty()) continue;
            if (x.path("rueckbelastet").asBoolean(false)) continue;
            LocalDate faellig = Kalender.naechsterArbeitstag(Datum.parse(x.path("faellig").asString()), land);
            // 2) Vorabankündigung (Pre-Notification) spätestens 14 Tage vor dem Einzug
            if (!x.path("angekuendigt").asBoolean(false) && !heute.isBefore(faellig.minusDays(VORABANKUENDIGUNG_TAGE)) && !heute.isAfter(faellig)) {
                ((ObjectNode) x).put("angekuendigt", true);
                aktualisieren(x);
                postfach.nachricht(b, "Vorabankündigung: Lastschrift am " + Datum.format(faellig), NachrichtController.anrede(b) + ",\n\nam "
                                + Datum.format(faellig) + " ziehen wir " + euro(x.path("betrag").asDouble()) + " für Ihren Beitrag " + x.path("text").asString().replace("Beitrag ", "")
                                + " von Ihrem Konto " + konto(mandat.get().path("iban").asString("")) + " ein.\n\nGläubiger-Identifikationsnummer: " + GLAEUBIGER_ID
                                + "\nMandatsreferenz: " + mandat.get().path("mandatsreferenz").asString() + "\n\nBitte sorgen Sie für ausreichende Deckung.\n\nIhre VitaPlus",
                        Postfach.Optionen.von("BEITRAG", ABSENDER));
            }
            // 3) Einzug am Fälligkeitstag
            if (!heute.isBefore(faellig)) {
                buchen(b, json.createObjectNode().put("datum", faellig.toString()).put("monat", x.path("monat").asString()).put("art", "ZAHLUNG")
                        .put("betrag", x.path("betrag").asDouble()).put("text", "SEPA-Lastschrift").put("mandatsreferenz", mandat.get().path("mandatsreferenz").asString()));
                bezahlt.add(x.path("monat").asString());
            }
        }
        mahnen(b);
        einkommensanfrage(b);
    }

    // ------------------------------------------------------------------ Mahnwesen

    private void mahnen(Benutzer b) {
        Map<String, Object> stand = bestaende.kontostand(b.id, zeit.heute());
        int stufe = (int) stand.get("mahnstufe");
        int bisher = b.profil.path("mahnung").path("stufe").asInt(0);
        if (stufe == 0) {
            if (bisher != 0) {
                b.profil.remove("mahnung");
                benutzer.speichern(b);
            }
            return;
        }
        if (stufe <= bisher) return;
        double ueberfaellig = (double) stand.get("ueberfaellig");
        String text;
        String betreff;
        if (stufe == 1) {
            betreff = "Zahlungserinnerung";
            text = "auf Ihrem Beitragskonto ist ein Betrag von " + euro(ueberfaellig) + " offen. Sicher haben Sie die Zahlung nur übersehen. "
                    + "Bitte überweisen Sie den Betrag innerhalb von 14 Tagen.";
        } else {
            double zuschlag = r2(Math.floor(ueberfaellig / 50) * 50 * Fachwerte.SAEUMNISZUSCHLAG_PROZENT / 100);
            if (zuschlag > 0) {
                buchen(b, json.createObjectNode().put("datum", zeit.heute().toString()).put("art", "SAEUMNISZUSCHLAG").put("betrag", zuschlag)
                        .put("text", "Säumniszuschlag (§ 24 SGB IV)"));
            }
            buchen(b, json.createObjectNode().put("datum", zeit.heute().toString()).put("art", "MAHNGEBUEHR").put("betrag", MAHNGEBUEHR).put("text", "Mahngebühr"));
            betreff = stufe == 2 ? "Mahnung" : "Letzte Mahnung vor Einleitung der Vollstreckung";
            text = "trotz unserer Erinnerung ist ein Betrag von " + euro(ueberfaellig) + " weiterhin offen. Für jeden angefangenen Monat der Säumnis erheben wir "
                    + "einen Säumniszuschlag von 1 % des auf 50 € abgerundeten Rückstands (§ 24 SGB IV)" + (zuschlag > 0 ? ", hier " + euro(zuschlag) : "")
                    + ", sowie eine Mahngebühr von " + euro(MAHNGEBUEHR) + ". "
                    + (stufe == 3 ? "Gleichen Sie den Rückstand bitte innerhalb von 7 Tagen aus; andernfalls leiten wir die Vollstreckung ein. " : "")
                    + "Können Sie nicht auf einmal zahlen, beantragen Sie gern eine Ratenzahlung oder Stundung.";
        }
        b.profil.putObject("mahnung").put("stufe", stufe).put("am", zeit.heute().toString());
        benutzer.speichern(b);
        String voll = NachrichtController.anrede(b) + ",\n\n" + text + "\n\nIhre VitaPlus";
        postfach.nachricht(b, betreff, voll, Postfach.Optionen.von("BEITRAG", ABSENDER).alsWichtig());
        if (stufe >= 2) {
            JsonNode adr = b.profil.path("adresse");
            versand.versenden(Versand.Kanal.BRIEF, b.vollerName() + ", " + adr.path("strasse").asString("") + " " + adr.path("hausnummer").asString("") + ", "
                    + adr.path("plz").asString("") + " " + adr.path("ort").asString(""), betreff, voll, null, b.id, false);
        }
    }

    /** Demo: Die Bank gibt die letzte Lastschrift zurück (z. B. mangels Deckung) */
    public Map<String, Object> ruecklastschrift(Benutzer b) {
        if (!betroffen(b)) throw new ApiFehler(409, "Rücklastschriften gibt es nur bei freiwillig Versicherten mit Lastschrift.");
        JsonNode letzte = bestaende.buchungen(b.id).stream().filter(x -> "ZAHLUNG".equals(x.path("art").asString()) && "SEPA-Lastschrift".equals(x.path("text").asString()))
                .max(java.util.Comparator.comparing((JsonNode x) -> x.path("datum").asString()))
                .orElseThrow(() -> new ApiFehler(409, "Es gibt noch keine Lastschrift, die die Bank zurückgeben könnte."));
        buchen(b, json.createObjectNode().put("datum", zeit.heute().toString()).put("monat", letzte.path("monat").asString()).put("art", "RUECKLASTSCHRIFT")
                .put("betrag", letzte.path("betrag").asDouble()).put("text", "Rücklastschrift (mangels Deckung)"));
        buchen(b, json.createObjectNode().put("datum", zeit.heute().toString()).put("art", "MAHNGEBUEHR").put("betrag", RUECKLASTSCHRIFT_GEBUEHR)
                .put("text", "Bankgebühr Rücklastschrift"));
        for (JsonNode x : bestaende.buchungen(b.id)) {
            if ("SOLL".equals(x.path("art").asString()) && letzte.path("monat").asString().equals(x.path("monat").asString())) {
                ((ObjectNode) x).put("rueckbelastet", true);
                aktualisieren(x);
            }
        }
        postfach.nachricht(b, "Ihre Lastschrift wurde zurückgegeben", NachrichtController.anrede(b) + ",\n\nIhre Bank hat die Lastschrift über "
                        + euro(letzte.path("betrag").asDouble()) + " (Beitrag " + letzte.path("monat").asString() + ") zurückgegeben. Dafür sind uns Bankgebühren von "
                        + euro(RUECKLASTSCHRIFT_GEBUEHR) + " entstanden. Bitte überweisen Sie den offenen Betrag – andernfalls folgt eine Mahnung.\n\nIhre VitaPlus",
                Postfach.Optionen.von("BEITRAG", ABSENDER).alsWichtig());
        mahnen(b);
        return bestaende.kontostand(b.id, zeit.heute());
    }

    /** Demo: Rückstand überweisen */
    public Map<String, Object> rueckstandZahlen(Benutzer b) {
        Map<String, Object> stand = bestaende.kontostand(b.id, zeit.heute());
        double offen = (double) stand.get("offen");
        if (offen <= 0) throw new ApiFehler(409, "Ihr Beitragskonto ist ausgeglichen.");
        buchen(b, json.createObjectNode().put("datum", zeit.heute().toString()).put("art", "ZAHLUNG").put("betrag", offen).put("text", "Überweisung"));
        mahnen(b);
        return bestaende.kontostand(b.id, zeit.heute());
    }

    // ------------------------------------------------------------------ SEPA-Mandat

    public JsonNode mandatErteilen(Benutzer b, String iban, String kontoinhaber, boolean einwilligung) {
        if (!einwilligung) throw new ApiFehler(400, "Bitte erteilen Sie das SEPA-Lastschriftmandat.", "einwilligung");
        String i = iban == null ? "" : iban.replaceAll("\\s", "").toUpperCase();
        if (!i.matches("DE\\d{20}") || !ibanGueltig(i)) throw new ApiFehler(400, "Bitte geben Sie eine gültige deutsche IBAN an.", "iban");
        if (kontoinhaber == null || kontoinhaber.isBlank()) throw new ApiFehler(400, "Bitte geben Sie den Kontoinhaber an.", "kontoinhaber");
        ObjectNode bank = b.profil.path("bank").isObject() ? (ObjectNode) b.profil.path("bank") : b.profil.putObject("bank");
        int lfd = bank.path("mandatNummer").asInt(0) + 1;
        bank.put("iban", i).put("kontoinhaber", kontoinhaber.strip()).put("sepaMandat", true).put("mandatNummer", lfd)
                .put("mandatsreferenz", "VP-" + b.versichertennummer + "-" + String.format("%02d", lfd)).put("mandatErteiltAm", zeit.heute().toString());
        bank.remove("mandatWiderrufenAm");
        benutzer.speichern(b);
        postfach.nachricht(b, "Bestätigung Ihres SEPA-Lastschriftmandats", NachrichtController.anrede(b) + ",\n\nvielen Dank für Ihr SEPA-Lastschriftmandat. "
                        + "Wir ziehen Ihre Beiträge künftig von Ihrem Konto " + konto(i) + " ein und kündigen jede Lastschrift vorher an.\n\nGläubiger-Identifikationsnummer: "
                        + GLAEUBIGER_ID + "\nMandatsreferenz: " + bank.path("mandatsreferenz").asString() + "\n\nIhre VitaPlus",
                Postfach.Optionen.von("BEITRAG", ABSENDER));
        return bank;
    }

    public void mandatWiderrufen(Benutzer b) {
        ObjectNode bank = (ObjectNode) b.profil.path("bank");
        if (!bank.isObject() || !bank.path("sepaMandat").asBoolean(false)) throw new ApiFehler(409, "Es besteht kein SEPA-Lastschriftmandat.");
        bank.put("sepaMandat", false).put("mandatWiderrufenAm", zeit.heute().toString());
        benutzer.speichern(b);
    }

    static boolean ibanGueltig(String iban) {
        String r = iban.substring(4) + iban.substring(0, 4);
        StringBuilder z = new StringBuilder();
        for (char c : r.toCharArray()) z.append(Character.isLetter(c) ? String.valueOf(c - 'A' + 10) : String.valueOf(c));
        return new java.math.BigInteger(z.toString()).mod(java.math.BigInteger.valueOf(97)).intValue() == 1;
    }

    // ------------------------------------------------------------------ Einkommen

    static final String TYP = "EINKOMMENSNACHWEIS";

    public Optional<ObjectNode> offeneAnfrage(Benutzer b) {
        return repo.vonBenutzerUndTyp(b.id, TYP).stream().filter(v -> "RUECKFRAGE".equals(v.path("status").asString())).findFirst();
    }

    private final org.springframework.beans.factory.ObjectProvider<de.vitaplus.einmal.Einmalformulare> einmal;

    private void einkommensanfrage(Benutzer b) {
        LocalDate heute = zeit.heute();
        int jahr = heute.getYear();
        if (!"AKTIV".equals(b.konto)) {
            // Ohne Online-Konto: Einkommensanfrage als Fragebogen mit Brief-PIN (einmal im Jahr)
            boolean diesesJahr = jdbc.sql("select count(*) from einmalformular where benutzer_id = ? and typ = 'EINKOMMENSANFRAGE' and extract(year from versendet) = ?")
                    .params(b.id, jahr).query(Long.class).single() > 0;
            if (!diesesJahr) einmal.ifAvailable(e -> {
                try {
                    e.anstossen(b, "EINKOMMENSANFRAGE", "Jährliche Überprüfung Ihrer Beiträge als freiwilliges Mitglied (§ 240 SGB V)", ABSENDER);
                } catch (ApiFehler bereitsOffen) {
                    // schon unterwegs
                }
            });
            return;
        }
        List<ObjectNode> anfragen = repo.vonBenutzerUndTyp(b.id, TYP);
        Optional<ObjectNode> offen = offeneAnfrage(b);
        if (offen.isPresent()) {
            // Frist abgelaufen ohne Nachweis: Höchstbeitrag
            ObjectNode v = offen.get();
            if (heute.isAfter(Datum.parse(v.path("rueckfrageFrist").asString()))) {
                double vorher = monatsbeitrag(b);
                b.profil.put("bruttoMonat", Fachwerte.BEMESSUNGSGRENZE_MONAT);
                b.profil.put("hoechstbeitragSeit", heute.withDayOfMonth(1).plusMonths(1).toString());
                benutzer.speichern(b);
                double neu = monatsbeitrag(b);
                v.remove("rueckfrage");
                v.put("bescheidAm", heute.toString());
                vorgaenge.statusSetzen(v, "GENEHMIGT", "Beitrag festgesetzt: Höchstbeitrag mangels Einkommensnachweis", ABSENDER);
                repo.speichern(v);
                bescheid(b, v, vorher, neu, "Da uns bis zum " + Datum.format(v.path("rueckfrageFrist").asString()) + " kein Einkommensnachweis vorlag, "
                        + "setzen wir Ihren Beitrag nach der Beitragsbemessungsgrenze fest (§ 240 Abs. 1 SGB V). Reichen Sie den Einkommensteuerbescheid nach, "
                        + "setzen wir den Beitrag rückwirkend neu fest.");
            }
            return;
        }
        boolean diesesJahr = anfragen.stream().anyMatch(v -> v.path("daten").path("jahr").asInt(0) == jahr);
        if (diesesJahr) return;
        LocalDate frist = Kalender.frist(heute, NACHWEIS_TAGE, Kalender.bundesland(b));
        ObjectNode daten = json.createObjectNode().put("jahr", jahr).put("steuerjahr", jahr - 1);
        ObjectNode v = vorgaenge.neu(b, TYP, "Einkommensnachweis " + (jahr - 1), daten, null, null);
        v.put("zustaendig", "Mitgliedschaft & Beiträge");
        String text = "Ihre Beiträge als freiwilliges Mitglied richten sich nach Ihren Einnahmen (§ 240 SGB V). Bitte reichen Sie bis " + Datum.format(frist)
                + " Ihren Einkommensteuerbescheid für " + (jahr - 1) + " ein. Ohne Nachweis müssen wir den Höchstbeitrag festsetzen.";
        v.put("rueckfrage", text);
        v.put("rueckfrageFrist", frist.toString());
        vorgaenge.statusSetzen(v, "RUECKFRAGE", "Einkommensnachweis angefordert", ABSENDER);
        repo.anlegen(v);
        postfach.nachricht(b, "Bitte reichen Sie Ihren Einkommensnachweis ein", NachrichtController.anrede(b) + ",\n\n" + text
                        + "\n\nSie können den Bescheid unter „Beiträge“ hochladen.\n\nIhre VitaPlus",
                Postfach.Optionen.von("BEITRAG", ABSENDER).zumVorgang(v.path("id").asString()).alsWichtig());
    }

    /** Nachweis: Einkommen laut Steuerbescheid (jährlich) und hochgeladener Bescheid → neuer Beitrag ab dem Folgemonat */
    public ObjectNode einkommenMelden(Benutzer b, double jahreseinkommen, String dateiId) {
        ObjectNode v = offeneAnfrage(b).orElseThrow(() -> new ApiFehler(409, "Es liegt keine Einkommensanfrage vor."));
        if (!(jahreseinkommen > 0) || jahreseinkommen > 10_000_000) throw new ApiFehler(400, "Bitte geben Sie Ihre Einkünfte laut Steuerbescheid an.", "jahreseinkommen");
        JsonNode datei = jdbc.sql("select id, name, mime_type, groesse_bytes, hochgeladen_am from datei where id = ? and benutzer_id = ?").params(dateiId, b.id)
                .query((rs, i) -> (JsonNode) json.createObjectNode().put("id", rs.getString(1)).put("name", rs.getString(2)).put("mimeType", rs.getString(3))
                        .put("groesseBytes", rs.getLong(4)).put("hochgeladenAm", rs.getString(5))).optional()
                .orElseThrow(() -> new ApiFehler(400, "Bitte laden Sie Ihren Einkommensteuerbescheid hoch.", "dateiId"));
        double vorher = monatsbeitrag(b);
        double monat = r2(jahreseinkommen / 12);
        b.profil.put("bruttoMonat", Math.max(monat, Fachwerte.MINDESTBEMESSUNG_SELBSTSTAENDIG));
        b.profil.remove("hoechstbeitragSeit");
        benutzer.speichern(b);
        double neu = monatsbeitrag(b);
        ((ArrayNode) v.path("anhaenge")).add(datei);
        ((ObjectNode) v.path("daten")).put("jahreseinkommen", jahreseinkommen).put("beitragAlt", vorher).put("beitragNeu", neu);
        v.remove("rueckfrage");
        v.put("bescheidAm", zeit.heute().toString());
        vorgaenge.statusSetzen(v, "GENEHMIGT", "Beitrag neu festgesetzt: " + euro(neu) + " monatlich", ABSENDER);
        repo.speichern(v);
        bescheid(b, v, vorher, neu, "Grundlage sind Ihre Einkünfte laut Einkommensteuerbescheid von " + euro(jahreseinkommen) + " jährlich ("
                + euro(monat) + " monatlich" + (monat < Fachwerte.MINDESTBEMESSUNG_SELBSTSTAENDIG ? ", mindestens die Mindestbemessungsgrundlage von "
                + euro(Fachwerte.MINDESTBEMESSUNG_SELBSTSTAENDIG) : "") + ").");
        return v;
    }

    /**
     * Fragebogen mit Brief-PIN (Einkommensanfrage): Beitrag nach den angegebenen monatlichen Einnahmen festsetzen – endgültig mit
     * Steuerbescheid, sonst vorläufig (§ 240 Abs. 4a SGB V). Eine offene Einkommensanfrage im Konto gilt damit als beantwortet.
     * Liefert den neuen Monatsbeitrag.
     */
    public double festsetzenNachFragebogen(Benutzer b, double einnahmenMonat, boolean vorlaeufig, ObjectNode v) {
        double vorher = monatsbeitrag(b);
        double bemessung = Math.min(Math.max(r2(einnahmenMonat), Fachwerte.MINDESTBEMESSUNG_SELBSTSTAENDIG), Fachwerte.BEMESSUNGSGRENZE_MONAT);
        b.profil.put("bruttoMonat", bemessung);
        b.profil.remove("hoechstbeitragSeit");
        if (vorlaeufig) b.profil.put("beitragVorlaeufig", true);
        else b.profil.remove("beitragVorlaeufig");
        benutzer.speichern(b);
        double neu = monatsbeitrag(b);
        offeneAnfrage(b).ifPresent(a -> {
            a.remove("rueckfrage");
            vorgaenge.statusSetzen(a, "GENEHMIGT", "Über den Fragebogen beantwortet", ABSENDER);
            repo.speichern(a);
        });
        bescheid(b, v, vorher, neu, (vorlaeufig ? "Vorläufige Festsetzung nach Ihrer Erklärung über die voraussichtlichen Einnahmen von " : "Grundlage sind Ihre Einnahmen laut Steuerbescheid von ")
                + euro(einnahmenMonat) + " monatlich" + (einnahmenMonat < Fachwerte.MINDESTBEMESSUNG_SELBSTSTAENDIG ? ", mindestens die Mindestbemessungsgrundlage von "
                + euro(Fachwerte.MINDESTBEMESSUNG_SELBSTSTAENDIG) : "") + (einnahmenMonat > Fachwerte.BEMESSUNGSGRENZE_MONAT ? ", höchstens die Beitragsbemessungsgrenze" : "")
                + (vorlaeufig ? ". Sobald der Steuerbescheid vorliegt, setzen wir den Beitrag endgültig fest (§ 240 Abs. 4a SGB V)." : "."));
        return neu;
    }

    /** Höchstbeitrag mangels Einkommensnachweis (§ 240 Abs. 1 SGB V); liefert den neuen Monatsbeitrag */
    public double hoechstbeitragFestsetzen(Benutzer b, ObjectNode v, String grund) {
        double vorher = monatsbeitrag(b);
        b.profil.put("bruttoMonat", Fachwerte.BEMESSUNGSGRENZE_MONAT);
        b.profil.put("hoechstbeitragSeit", zeit.heute().withDayOfMonth(1).plusMonths(1).toString());
        benutzer.speichern(b);
        double neu = monatsbeitrag(b);
        bescheid(b, v, vorher, neu, grund + " Wir setzen Ihren Beitrag deshalb nach der Beitragsbemessungsgrenze fest (§ 240 Abs. 1 SGB V). Reichen Sie den Nachweis "
                + "innerhalb von zwölf Monaten nach, setzen wir den Beitrag rückwirkend neu fest.");
        return neu;
    }

    private void bescheid(Benutzer b, ObjectNode v, double vorher, double neu, String grundlage) {
        LocalDate ab = zeit.heute().withDayOfMonth(1).plusMonths(1);
        List<String> z = new ArrayList<>(List.of(b.vollerName() + ", Versichertennummer " + b.versichertennummer, "Datum: " + Datum.format(zeit.heute()), "",
                "# Festsetzung", "Ihr monatlicher Beitrag zur Kranken- und Pflegeversicherung ab " + Datum.format(ab) + ": " + euro(neu),
                "Bisher: " + euro(vorher), "", "# Begründung", grundlage, "",
                "# Rechtsbehelfsbelehrung", "Gegen diesen Bescheid kann innerhalb eines Monats nach Bekanntgabe Widerspruch erhoben werden."));
        byte[] pdf = PdfSchreiber.erzeugen("Beitragsbescheid", z);
        String id = Ids.neu("d");
        String name = "Beitragsbescheid_" + ab + ".pdf";
        jdbc.sql("insert into datei (id, name, groesse_bytes, mime_type, hochgeladen_am, benutzer_id, inhalt) values (?, ?, ?, 'application/pdf', ?, ?, ?)")
                .params(id, name, (long) pdf.length, zeit.jetztUtc(), b.id, pdf).update();
        ArrayNode anhaenge = json.createArrayNode();
        anhaenge.addObject().put("id", id).put("name", name).put("groesseBytes", pdf.length).put("mimeType", "application/pdf").put("hochgeladenAm", zeit.jetztUtc());
        postfach.nachricht(b, "Ihr Beitragsbescheid ab " + Datum.format(ab), NachrichtController.anrede(b) + ",\n\nab dem " + Datum.format(ab)
                        + " beträgt Ihr monatlicher Beitrag " + euro(neu) + " (bisher " + euro(vorher) + "). " + grundlage + "\n\nDen Bescheid finden Sie im Anhang.\n\nIhre VitaPlus",
                Postfach.Optionen.von("BEITRAG", ABSENDER).zumVorgang(v.path("id").asString()).alsWichtig().mitAnhaengen(anhaenge));
    }

    /** Zusatzangaben für die Seite „Beiträge“ */
    public Map<String, Object> uebersicht(Benutzer b) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("glaeubigerId", GLAEUBIGER_ID);
        m.put("mandat", b.profil.path("bank").isObject() ? b.profil.path("bank") : null);
        m.put("einkommensanfrage", offeneAnfrage(b).orElse(null));
        m.put("mahnung", b.profil.path("mahnung").isObject() ? b.profil.path("mahnung") : null);
        m.put("hoechstbeitragSeit", b.profil.path("hoechstbeitragSeit").asString(null));
        m.put("monatsbeitrag", monatsbeitrag(b));
        LocalDate heute = zeit.heute();
        bestaende.buchungen(b.id).stream().filter(x -> "SOLL".equals(x.path("art").asString()) && !Datum.parse(x.path("faellig").asString()).isBefore(heute))
                .min(java.util.Comparator.comparing((JsonNode x) -> x.path("faellig").asString()))
                .ifPresent(x -> m.put("naechsteFaelligkeit", Map.of("datum", Kalender.naechsterArbeitstag(Datum.parse(x.path("faellig").asString()), Kalender.bundesland(b)).toString(),
                        "betrag", x.path("betrag").asDouble(), "angekuendigt", x.path("angekuendigt").asBoolean(false))));
        return m;
    }
}
