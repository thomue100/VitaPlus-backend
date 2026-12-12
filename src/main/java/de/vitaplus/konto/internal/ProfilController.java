package de.vitaplus.konto.internal;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.gemeinsam.Pruefregeln;
import de.vitaplus.anmeldung.ZweiterFaktor;
import de.vitaplus.kommunikation.Protokoll;
import de.vitaplus.zugang.Zugang.Begrenzt;
import de.vitaplus.zugang.Zugang.ZweiFaktorEinrichtung;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.familie.FamilieRepository;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.VitaPlusEigenschaften;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.Postfach;
import de.vitaplus.kommunikation.Versand;
import de.vitaplus.vorgaenge.VorgangRepository;
import de.vitaplus.vorgaenge.Vorgaenge;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.SitzungRepository;
import de.vitaplus.zugang.Zugang.NurRolle;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Persönliche Daten: Anschrift, Kontakt, E-Mail, Bankverbindung, Kommunikation, Passwort, Zwei-Faktor, Name. */
@RestController
@RequestMapping("/api")
public class ProfilController {

    private static final List<String> SEPA_LAENDER = List.of("DE", "AT", "BE", "CH", "DK", "ES", "FR", "IT", "LU", "NL", "PL");
    private static final Map<String, String[]> BANKEN = Map.of(
            "10050000", new String[]{"Berliner Sparkasse", "BELADEBEXXX"}, "20040000", new String[]{"Commerzbank Hamburg", "COBADEHHXXX"},
            "70020270", new String[]{"UniCredit Bank", "HYVEDEMMXXX"}, "50010517", new String[]{"ING-DiBa", "INGDDEFFXXX"},
            "37040044", new String[]{"Commerzbank Köln", "COBADEFFXXX"}, "86055592", new String[]{"Sparkasse Leipzig", "WELADE8LXXX"});

    private final BenutzerRepository benutzer;
    private final SitzungRepository sitzungen;
    private final FamilieRepository familie;
    private final VorgangRepository vorgaengeRepo;
    private final Vorgaenge vorgaenge;
    private final Postfach postfach;
    private final Versand versand;
    private final PasswordEncoder passwoerter;
    private final VitaPlusEigenschaften eigenschaften;
    private final JsonMapper json;
    private final Zeit zeit;
    private final ZweiterFaktor zweiterFaktor;
    private final Protokoll protokoll;

    public ProfilController(BenutzerRepository benutzer, SitzungRepository sitzungen, FamilieRepository familie, VorgangRepository vorgaengeRepo,
                            Vorgaenge vorgaenge, Postfach postfach, Versand versand, PasswordEncoder passwoerter, VitaPlusEigenschaften eigenschaften,
                            JsonMapper json, Zeit zeit, ZweiterFaktor zweiterFaktor, Protokoll protokoll) {
        this.zweiterFaktor = zweiterFaktor;
        this.protokoll = protokoll;
        this.benutzer = benutzer;
        this.sitzungen = sitzungen;
        this.familie = familie;
        this.vorgaengeRepo = vorgaengeRepo;
        this.vorgaenge = vorgaenge;
        this.postfach = postfach;
        this.versand = versand;
        this.passwoerter = passwoerter;
        this.eigenschaften = eigenschaften;
        this.json = json;
        this.zeit = zeit;
    }

    static String normalisiereIban(String iban) {
        return iban == null ? "" : iban.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
    }

    static String maskiereIban(String iban) {
        String n = normalisiereIban(iban);
        if (n.length() < 8) return n;
        String maskiert = n.substring(0, 4) + "*".repeat(n.length() - 8) + n.substring(n.length() - 4);
        return maskiert.replaceAll("(.{4})", "$1 ").strip();
    }

    /** Eigene Stammdaten ohne Passwort und Sicherheitscodes; die IBAN zusätzlich maskiert. */
    static ObjectNode profil(Benutzer b) {
        ObjectNode o = b.alsAntwort();
        if (b.zweiFaktorAktiv) o.put("wiederherstellungscodesUebrig", b.wiederherstellungscodes.size());
        if (o.path("bank").isObject()) ((ObjectNode) o.path("bank")).put("ibanMaskiert", maskiereIban(o.path("bank").path("iban").asString("")));
        return o;
    }

    private static Eingaben e(JsonNode body) {
        return new Eingaben(body);
    }

    /** Ungetypter JSON-Rumpf mit Hilfen zum Lesen der Werte. */
    record Eingaben(JsonNode d) {
        Eingaben {
            d = d == null ? tools.jackson.databind.node.JsonNodeFactory.instance.objectNode() : d;
        }

        String s(String f) {
            return JsWerte.wahr(d.path(f)) ? JsWerte.text(d.path(f)) : null;
        }

        boolean wahr(String f) {
            return JsWerte.wahr(d.path(f));
        }

        JsonNode w(String f) {
            return d.path(f);
        }

        void pflicht(String f) {
            JsonNode n = d.path(f);
            if (n.isMissingNode() || n.isNull() || (n.isString() && n.stringValue().isBlank())) throw new ApiFehler(400, "Pflichtfeld", f, "PFLICHTFELD");
        }
    }

    @GetMapping("/profil")
    public ObjectNode profil(Anfragekontext k) {
        return profil(k.angemeldet());
    }

    @GetMapping("/bank/suche")
    public ObjectNode bankSuche(@RequestParam(required = false) String iban) {
        String n = normalisiereIban(iban);
        if (!Pruefregeln.istIbanGueltig(n)) throw new ApiFehler(400, "Die IBAN ist ungültig.", "iban");
        String[] treffer = n.startsWith("DE") ? BANKEN.get(n.substring(4, 12)) : null;
        ObjectNode m = json.createObjectNode();
        if (treffer == null) m.putNull("bankname").putNull("bic");
        else m.put("bankname", treffer[0]).put("bic", treffer[1]);
        return m;
    }

    @NurRolle("VERSICHERTER")
    @PutMapping("/profil/adresse")
    @Transactional
    public ObjectNode adresse(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        Eingaben d = e(body);
        for (String f : List.of("strasse", "hausnummer", "plz", "ort", "gueltigAb")) d.pflicht(f);
        String land = d.s("land");
        if (land != null && !"Deutschland".equals(land)) {
            throw new ApiFehler(422, "Ein Umzug ins Ausland kann nicht online gemeldet werden, da sich Ihr Versicherungsschutz ändern kann. Bitte vereinbaren Sie einen Beratungstermin.",
                    "land", "AUSLAND");
        }
        String plz = JsWerte.text(d.w("plz"));
        if (!plz.matches("^(0[1-9]|[1-9]\\d)\\d{3}$")) throw new ApiFehler(400, "Bitte geben Sie eine gültige Postleitzahl ein.", "plz");
        String hausnummer = JsWerte.text(d.w("hausnummer")).strip();
        if (!hausnummer.matches("^\\d+\\s?[a-zA-Z]?(\\s?[-/]\\s?\\d+\\s?[a-zA-Z]?)?$")) throw new ApiFehler(400, "Bitte prüfen Sie die Hausnummer.", "hausnummer");
        LocalDate ab = Datum.parse(JsWerte.text(d.w("gueltigAb")));
        if (ab.isBefore(Datum.plusMonate(zeit.heute(), -3)) || ab.isAfter(Datum.plusMonate(zeit.heute(), 3))) {
            throw new ApiFehler(400, "Das Umzugsdatum darf höchstens 3 Monate in der Vergangenheit oder Zukunft liegen.", "gueltigAb");
        }
        JsonNode alt = b.profil.path("adresse").deepCopy();
        ObjectNode neu = b.profil.putObject("adresse");
        neu.put("strasse", JsWerte.text(d.w("strasse")).strip()).put("hausnummer", hausnummer).put("plz", plz).put("ort", JsWerte.text(d.w("ort")).strip())
                .put("land", "Deutschland");
        benutzer.speichern(b);
        long angehoerige = d.wahr("fuerFamilie") ? familie.aktive(b.id).size() : 0;
        postfach.nachricht(b, "Bestätigung Ihrer Adressänderung", Postfach.anrede(b) + ",\n\nwir haben Ihre neue Anschrift ab " + deutschesDatum(ab)
                        + " gespeichert:\n" + neu.path("strasse").asString() + " " + neu.path("hausnummer").asString() + "\n" + plz + " " + neu.path("ort").asString() + "\n\n"
                        + (angehoerige > 0 ? "Die Anschrift wurde auch für " + angehoerige + " mitversicherte Familienangehörige übernommen.\n\n" : "")
                        + "Ihre bisherige Anschrift: " + alt.path("strasse").asString("") + " " + alt.path("hausnummer").asString("") + ", " + alt.path("plz").asString("")
                        + " " + alt.path("ort").asString("") + "\n\nMit freundlichen Grüßen\nIhre VitaPlus",
                Postfach.Optionen.von("MITGLIEDSCHAFT", null));
        return profil(b);
    }

    /** {@code toLocaleDateString('de-DE')}: Tag und Monat ohne führende Null. */
    private static String deutschesDatum(LocalDate d) {
        return d.getDayOfMonth() + "." + d.getMonthValue() + "." + d.getYear();
    }

    private static boolean telefonGueltig(String tel) {
        return tel == null || tel.isEmpty() || tel.strip().matches("^(\\+\\d{2}|0)[\\d\\s/-]{6,18}$");
    }

    @PutMapping("/profil/kontakt")
    @Transactional
    public ObjectNode kontakt(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        Eingaben d = e(body);
        String telefon = d.s("telefon"), mobil = d.s("mobil");
        if (!telefonGueltig(telefon)) throw new ApiFehler(400, "Bitte prüfen Sie die Telefonnummer.", "telefon");
        if (!telefonGueltig(mobil)) throw new ApiFehler(400, "Bitte prüfen Sie die Mobilnummer.", "mobil");
        if (telefon != null) b.profil.put("telefon", telefon);
        else b.profil.remove("telefon");
        if (mobil != null) b.profil.put("mobil", mobil);
        else b.profil.remove("mobil");
        benutzer.speichern(b);
        return profil(b);
    }

    private void passwortPruefen(Benutzer b, JsonNode w, String feld, String meldung) {
        String pw = w == null || w.isMissingNode() || w.isNull() ? null : JsWerte.text(w);
        if (pw == null || !passwoerter.matches(pw, b.passwortHash)) throw new ApiFehler(403, meldung, feld);
    }

    @PutMapping("/profil/email")
    @Transactional
    public ObjectNode email(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        Eingaben d = e(body);
        d.pflicht("email");
        passwortPruefen(b, d.w("passwort"), "passwort", "Das Passwort ist nicht korrekt.");
        String neu = JsWerte.text(d.w("email")).strip();
        if (!Pruefregeln.istEmailGueltig(neu)) throw new ApiFehler(400, "Bitte geben Sie eine gültige E-Mail-Adresse ein.", "email");
        if (neu.equalsIgnoreCase(b.email)) throw new ApiFehler(400, "Die neue E-Mail-Adresse entspricht der bisherigen.", "email");
        if (benutzer.emailVergeben(neu)) throw new ApiFehler(409, "Diese E-Mail-Adresse wird bereits verwendet.", "email");
        String alt = b.email;
        b.email = neu;
        benutzer.speichern(b);
        postfach.nachricht(b, "Ihre E-Mail-Adresse wurde geändert", Postfach.anrede(b) + ",\n\nIhre E-Mail-Adresse wurde von " + alt + " auf " + neu
                        + " geändert. Bitte verwenden Sie die neue Adresse ab sofort für die Anmeldung.\n\nIhre VitaPlus",
                Postfach.Optionen.von("SYSTEM", "VitaPlus Sicherheit"));
        return profil(b);
    }

    @NurRolle("VERSICHERTER")
    @PutMapping("/profil/bank")
    @Transactional
    public ObjectNode bankSpeichern(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        Eingaben d = e(body);
        d.pflicht("kontoinhaber");
        d.pflicht("iban");
        String n = normalisiereIban(JsWerte.text(d.w("iban")));
        if (!Pruefregeln.istIbanGueltig(n)) throw new ApiFehler(400, "Die IBAN ist ungültig.", "iban");
        String land = n.substring(0, 2);
        if (!SEPA_LAENDER.contains(land)) throw new ApiFehler(422, "Wir können nur Konten aus dem SEPA-Raum verwenden. Bitte geben Sie eine andere IBAN an.", "iban");
        String bic = d.s("bic");
        if (!"DE".equals(land) && bic == null) throw new ApiFehler(400, "Für ausländische Konten ist die BIC erforderlich.", "bic");
        String inhaberText = JsWerte.text(d.w("kontoinhaber")).strip();
        String inhaber = inhaberText.toLowerCase(Locale.ROOT).replaceFirst("^dr\\.?\\s+", "");
        String eigenerName = (b.vorname + " " + b.nachname).toLowerCase(Locale.ROOT);
        if (!inhaber.contains(b.nachname.toLowerCase(Locale.ROOT)) && !inhaber.equals(eigenerName) && !d.wahr("zustimmungKontoinhaber")) {
            throw new ApiFehler(400, "Bei abweichendem Kontoinhaber ist dessen Zustimmung erforderlich.", "zustimmungKontoinhaber");
        }
        String[] treffer = BANKEN.get(n.substring(4, 12));
        ObjectNode bank = b.profil.putObject("bank");
        bank.put("kontoinhaber", inhaberText);
        bank.put("iban", n);
        String bicWert = bic != null ? bic : treffer != null ? treffer[1] : null;
        if (bicWert != null) bank.put("bic", bicWert);
        String bankname = treffer != null ? treffer[0] : "DE".equals(land) ? "Unbekanntes Kreditinstitut" : null;
        if (bankname != null) bank.put("bankname", bankname);
        bank.put("sepaMandat", d.wahr("sepaMandat"));
        benutzer.speichern(b);
        postfach.nachricht(b, "Ihre Bankverbindung wurde geändert", Postfach.anrede(b) + ",\n\nab sofort verwenden wir für Erstattungen die IBAN "
                        + maskiereIban(n) + "." + (d.wahr("sepaMandat") ? "\n\nDas SEPA-Lastschriftmandat für Ihre Beiträge wurde erteilt." : "") + "\n\nIhre VitaPlus",
                Postfach.Optionen.von("BEITRAG", "VitaPlus Beitragsabteilung"));
        return profil(b);
    }

    @NurRolle("VERSICHERTER")
    @DeleteMapping("/profil/bank")
    @Transactional
    public ObjectNode bankLoeschen(Anfragekontext k) {
        Benutzer b = k.angemeldet();
        long offen = vorgaengeRepo.vonBenutzer(b.id).stream()
                .filter(v -> List.of("KOSTENERSTATTUNG", "BONUS_AUSZAHLUNG").contains(v.path("typ").asString())
                        && List.of("EINGEREICHT", "IN_BEARBEITUNG", "RUECKFRAGE", "GENEHMIGT", "TEILWEISE_GENEHMIGT").contains(v.path("status").asString()))
                .count();
        if (offen > 0) throw new ApiFehler(409, "Die Bankverbindung wird noch für " + offen + " offene" + (offen == 1 ? "n" : "") + " Vorgang/Vorgänge benötigt.");
        if (b.profil.path("bank").path("sepaMandat").asBoolean(false) && "SELBSTSTAENDIG".equals(b.profilText("beschaeftigung"))) {
            throw new ApiFehler(409, "Ihre Beiträge werden per Lastschrift eingezogen. Bitte hinterlegen Sie statt einer Löschung eine neue Bankverbindung.");
        }
        b.profil.remove("bank");
        benutzer.speichern(b);
        return profil(b);
    }

    @PutMapping("/profil/kommunikation")
    @Transactional
    public ObjectNode kommunikation(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        Eingaben d = e(body);
        if (!d.wahr("email") && !d.wahr("post")) throw new ApiFehler(400, "Mindestens ein Kanal (E-Mail oder Post) muss für wichtige Mitteilungen aktiv bleiben.");
        if (d.wahr("sms") && b.profilText("mobil") == null) throw new ApiFehler(400, "Für SMS-Benachrichtigungen hinterlegen Sie bitte eine Mobilnummer.", "sms");
        ObjectNode kom = b.profil.putObject("kommunikation");
        for (String f : List.of("email", "post", "sms", "newsletter", "erinnerungVorsorge")) kom.put(f, d.wahr(f));
        benutzer.speichern(b);
        return profil(b);
    }

    @PutMapping("/profil/passwort")
    @Transactional
    public Map<String, Boolean> passwort(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        Eingaben d = e(body);
        passwortPruefen(b, d.w("altesPasswort"), "altesPasswort", "Das aktuelle Passwort ist nicht korrekt.");
        String neu = d.w("neuesPasswort").isString() ? d.w("neuesPasswort").stringValue() : null;
        if (!Pruefregeln.istPasswortRegelkonform(neu)) throw new ApiFehler(400, "Das neue Passwort erfüllt nicht die Sicherheitsanforderungen.", "neuesPasswort");
        if (neu.equals(JsWerte.text(d.w("altesPasswort")))) throw new ApiFehler(400, "Das neue Passwort muss sich vom bisherigen unterscheiden.", "neuesPasswort");
        if (Pruefregeln.enthaeltPersoenlicheDaten(neu, b.vorname, b.nachname, String.valueOf(b.geburtsdatum.getYear()))) {
            throw new ApiFehler(400, "Das Passwort darf weder Ihren Namen noch Ihr Geburtsjahr enthalten.", "neuesPasswort");
        }
        b.passwortHash = passwoerter.encode(neu);
        benutzer.speichern(b);
        sitzungen.alleEntfernenFuer(b.id);
        return Map.of("ok", true, "neuAnmelden", true);
    }

    // ------------------------------------------------------------------ Anmeldung mit Authenticator-App

    /** Einrichtung starten: neuer Schlüssel samt QR-Adresse; aktiv erst, wenn ein Code ihn bestätigt. */
    @ZweiFaktorEinrichtung
    @Begrenzt(anzahl = 10)
    @PostMapping("/profil/zwei-faktor/einrichten")
    @Transactional
    public ZweiterFaktor.Einrichtung zweiFaktorEinrichten(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        passwortPruefen(b, e(body).w("passwort"), "passwort", "Das Passwort ist nicht korrekt.");
        ZweiterFaktor.Einrichtung einrichtung = zweiterFaktor.beginnen(b);
        benutzer.speichern(b);
        return einrichtung;
    }

    /** Einrichtung mit dem ersten Code bestätigen; die Wiederherstellungscodes gibt es nur in dieser Antwort. */
    @ZweiFaktorEinrichtung
    @Begrenzt(anzahl = 10)
    @PostMapping("/profil/zwei-faktor/bestaetigen")
    @Transactional
    public Map<String, Object> zweiFaktorBestaetigen(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        boolean neu = !ZweiterFaktor.aktiv(b);
        List<String> codes = zweiterFaktor.bestaetigen(b, e(body).s("code"));
        benutzer.speichern(b);
        protokoll.eintragen(b.id, b.id, "ZWEI_FAKTOR_EINGERICHTET", neu ? "Anmeldung mit Authenticator-App eingerichtet" : "Authenticator-App neu eingerichtet",
                k.geraet(), Protokoll.Stufe.WARNUNG);
        postfach.nachricht(b, "Anmeldung mit Authenticator-App eingerichtet", Postfach.anrede(b)
                        + ",\n\nab sofort geben Sie bei der Anmeldung zusätzlich den Code aus Ihrer Authenticator-App ein. Bewahren Sie Ihre "
                        + "Wiederherstellungscodes sicher auf. Falls Sie das nicht waren, wenden Sie sich bitte umgehend an uns.\n\nIhre VitaPlus",
                Postfach.Optionen.von("SYSTEM", "VitaPlus Sicherheit"));
        return Map.of("benutzer", profil(b), "wiederherstellungscodes", codes);
    }

    /** SMS-Code zusätzlich zur Authenticator-App ein- oder ausschalten (Code an die hinterlegte Mobilnummer). */
    @ZweiFaktorEinrichtung
    @Begrenzt(anzahl = 10)
    @PutMapping("/profil/zwei-faktor/sms")
    @Transactional
    public ObjectNode zweiFaktorSms(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        Eingaben d = e(body);
        passwortPruefen(b, d.w("passwort"), "passwort", "Das Passwort ist nicht korrekt.");
        boolean an = d.wahr("aktiv");
        if (an && !ZweiterFaktor.aktiv(b)) throw new ApiFehler(409, "Bitte richten Sie zuerst die Authenticator-App ein. Die SMS ist ein zusätzlicher Weg zum Code.");
        if (an && (b.profilText("mobil") == null || b.profilText("mobil").isBlank())) {
            throw new ApiFehler(400, "Bitte hinterlegen Sie zuerst Ihre Mobilnummer in Ihren persönlichen Daten.", "mobil");
        }
        if (an) b.profil.put("smsZweitfaktor", true);
        else b.profil.remove("smsZweitfaktor");
        benutzer.speichern(b);
        protokoll.eintragen(b.id, b.id, an ? "ZWEI_FAKTOR_SMS_EIN" : "ZWEI_FAKTOR_SMS_AUS", an ? "SMS-Code zur Anmeldung eingeschaltet" : "SMS-Code zur Anmeldung ausgeschaltet",
                k.geraet(), Protokoll.Stufe.WARNUNG);
        if (an) {
            postfach.nachricht(b, "Sicherheitscode per SMS eingeschaltet", Postfach.anrede(b)
                            + ",\n\nbei der Anmeldung schicken wir Ihnen ab sofort zusätzlich einen Code per SMS an Ihre Mobilnummer. Der Code aus Ihrer "
                            + "Authenticator-App gilt weiterhin. Falls Sie das nicht waren, wenden Sie sich bitte umgehend an uns.\n\nIhre VitaPlus",
                    Postfach.Optionen.von("SYSTEM", "VitaPlus Sicherheit"));
        }
        return profil(b);
    }

    /** Neue Wiederherstellungscodes (die alten werden ungültig). */
    @ZweiFaktorEinrichtung
    @PostMapping("/profil/zwei-faktor/wiederherstellungscodes")
    @Transactional
    public Map<String, Object> wiederherstellungscodes(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        passwortPruefen(b, e(body).w("passwort"), "passwort", "Das Passwort ist nicht korrekt.");
        if (!ZweiterFaktor.aktiv(b)) throw new ApiFehler(409, "Bitte richten Sie zuerst die Authenticator-App ein.");
        List<String> codes = zweiterFaktor.neueWiederherstellungscodes(b);
        benutzer.speichern(b);
        protokoll.eintragen(b.id, b.id, "WIEDERHERSTELLUNGSCODES_ERNEUERT", "Neue Wiederherstellungscodes erzeugt", k.geraet(), Protokoll.Stufe.INFO);
        return Map.of("benutzer", profil(b), "wiederherstellungscodes", codes);
    }

    /** Ausschalten (nur Versicherte); eingerichtet wird über {@code /profil/zwei-faktor/einrichten}. */
    @PutMapping("/profil/zwei-faktor")
    @Transactional
    public ObjectNode zweiFaktor(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        Eingaben d = e(body);
        passwortPruefen(b, d.w("passwort"), "passwort", "Das Passwort ist nicht korrekt.");
        if (d.wahr("aktiv")) throw new ApiFehler(400, "Bitte richten Sie die Authenticator-App über „Einrichten“ ein.", null, "EINRICHTEN");
        if (!b.istVersicherter()) throw new ApiFehler(403, "Für Mitarbeitende ist die Zwei-Faktor-Anmeldung verpflichtend.");
        zweiterFaktor.entfernen(b);
        benutzer.speichern(b);
        protokoll.eintragen(b.id, b.id, "ZWEI_FAKTOR_ENTFERNT", "Anmeldung mit Authenticator-App ausgeschaltet", k.geraet(), Protokoll.Stufe.WARNUNG);
        return profil(b);
    }

    @PutMapping("/profil/schriftgroesse")
    @Transactional
    public ObjectNode schriftgroesse(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        String w = body == null ? null : body.path("schriftgroesse").asString(null);
        if (!List.of("NORMAL", "GROSS", "SEHR_GROSS").contains(String.valueOf(w))) throw new ApiFehler(400, "Ungültiger Wert");
        b.profil.put("schriftgroesse", w);
        benutzer.speichern(b);
        return profil(b);
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/profil/namensaenderung")
    @Transactional
    public ObjectNode namensaenderung(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        Eingaben d = e(body);
        d.pflicht("nachname");
        d.pflicht("grund");
        String nachname = JsWerte.text(d.w("nachname"));
        if (!nachname.matches("^[A-Za-zÄÖÜäöüßéèáàçğışİ' -]{2,60}$")) throw new ApiFehler(400, "Der Name enthält ungültige Zeichen.", "nachname");
        if (nachname.strip().equals(b.nachname)) throw new ApiFehler(400, "Der neue Name entspricht dem bisherigen.", "nachname");
        if (!d.w("anhaenge").isArray() || d.w("anhaenge").isEmpty()) throw new ApiFehler(400, "Bitte laden Sie einen Nachweis (z. B. Heiratsurkunde) hoch.", "anhaenge");
        ArrayNode anhaenge = vorgaenge.anhaengePruefen(d.w("anhaenge"), true, 3);
        boolean offen = vorgaengeRepo.vonBenutzerUndTyp(b.id, "NAMENSAENDERUNG").stream().anyMatch(Vorgaenge::offen);
        if (offen) throw new ApiFehler(409, "Es liegt bereits eine Namensänderung zur Bearbeitung vor.");
        ObjectNode daten = json.createObjectNode().put("bisherigerName", b.nachname).put("neuerName", nachname.strip());
        daten.set("grund", d.w("grund"));
        if (d.w("gueltigAb").isValueNode()) daten.set("gueltigAb", d.w("gueltigAb"));
        ObjectNode v = vorgaenge.neu(b, "NAMENSAENDERUNG", "Namensänderung " + b.nachname + " → " + nachname.strip(), daten, anhaenge, null);
        vorgaenge.statusSetzen(v, "EINGEREICHT", "Namensänderung online beantragt", b.vollerName());
        vorgaenge.eingangErfassen(v);
        return v;
    }
}
