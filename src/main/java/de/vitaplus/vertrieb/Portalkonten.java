package de.vitaplus.vertrieb;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.formulare.Formularpruefung.FeldFehler;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.Pruefregeln;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.Protokoll;
import de.vitaplus.kommunikation.Versand;
import de.vitaplus.vertrieb.internal.PartnerRepository;
import de.vitaplus.vertrieb.internal.PortalRepository;
import de.vitaplus.zugang.SitzungRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Konten des Partnerportals: Online-Registrierung mit Bestätigung der E-Mail-Adresse, Einladung von Vermittlern (durch das
 * Partnerunternehmen) und von Unternehmenskonten (durch die Partnerbetreuung), Passwort vergessen und ändern, Sperre. Die Anmeldung
 * selbst (Passwort, Authenticator-App) läuft über das Modul anmeldung; die App ist für externe Konten Pflicht.
 *
 * <p>Berechtigung: Ein Unternehmenskonto ({@code EXTERNER_PARTNER}) sieht seinen Partner und alle dessen Vermittler, ein
 * Vermittlerkonto ({@code EXTERNER_VERMITTLER}) nur sich selbst ({@link Kontext}).
 */
@Service
public class Portalkonten {

    static final Duration AKTIVIERUNG = Duration.ofDays(7);
    static final Duration EINLADUNG = Duration.ofDays(14);
    static final Duration PASSWORT = Duration.ofHours(24);
    static final String GESENDET = "Vielen Dank. Wir haben Ihnen eine E-Mail geschickt. Bitte bestätigen Sie darin Ihre E-Mail-Adresse, um die Registrierung "
            + "abzuschließen. Danach prüfen wir Ihre Angaben und Nachweise.";
    static final String PASSWORT_GESENDET = "Wenn zu dieser E-Mail-Adresse ein Konto im Partnerportal besteht, haben wir Ihnen einen Link zum Zurücksetzen geschickt.";
    public static final Map<String, String> ROLLEN = Map.of(Benutzer.EXTERNER_PARTNER, "Partnerunternehmen", Benutzer.EXTERNER_VERMITTLER, "Vermittler");

    /** Wer im Portal angemeldet ist: Partner und, bei Vermittlerkonten oder Einzelpersonen, der Vermittler. */
    public record Kontext(Benutzer konto, ObjectNode partner, ObjectNode vermittler) {
        public String partnerId() {
            return partner.path("id").asString();
        }

        /** Unternehmenskonto: sieht alle Vermittler des Partners. */
        public boolean unternehmen() {
            return Benutzer.EXTERNER_PARTNER.equals(konto.rolle);
        }

        /** Darf diese Person Daten des Vermittlers sehen? */
        public boolean siehtVermittler(String vermittlerId) {
            return unternehmen() || (vermittler != null && vermittler.path("id").asString().equals(vermittlerId));
        }

        /** Gesperrte Partner und Vermittler sehen ihre Daten, ändern aber nichts. */
        public boolean nurLesen() {
            return "GESPERRT".equals(partner.path("status").asString()) || (vermittler != null && "GESPERRT".equals(vermittler.path("status").asString()));
        }
    }

    private final BenutzerRepository benutzer;
    private final Partnerverwaltung partner;
    private final PartnerRepository partnerRepo;
    private final PortalRepository portal;
    private final PasswordEncoder passwoerter;
    private final ObjectProvider<Versand> versand;
    private final Protokoll sicherheit;
    private final SitzungRepository sitzungen;
    private final Zeit zeit;
    private final JsonMapper json;

    public Portalkonten(BenutzerRepository benutzer, Partnerverwaltung partner, PartnerRepository partnerRepo, PortalRepository portal, PasswordEncoder passwoerter,
                        ObjectProvider<Versand> versand, Protokoll sicherheit, SitzungRepository sitzungen, Zeit zeit, JsonMapper json) {
        this.benutzer = benutzer;
        this.partner = partner;
        this.partnerRepo = partnerRepo;
        this.portal = portal;
        this.passwoerter = passwoerter;
        this.versand = versand;
        this.sicherheit = sicherheit;
        this.sitzungen = sitzungen;
        this.zeit = zeit;
        this.json = json;
    }

    private static String t(JsonNode d, String feld) {
        JsonNode n = d == null ? null : d.path(feld);
        return n == null || n.isNull() || n.isMissingNode() ? "" : n.asString("").strip();
    }

    private static ApiFehler validierung(List<FeldFehler> f) {
        return new ApiFehler(400, f.size() == 1 ? f.get(0).meldung() : "Bitte prüfen Sie Ihre Angaben.", f.get(0).feld(), "VALIDIERUNG", f);
    }

    private void senden(String an, String betreff, String text, String linkText, String ziel, String empfaengerId) {
        versand.ifAvailable(v -> v.versenden(Versand.Kanal.EMAIL, an, betreff, text, linkText == null ? null : new Versand.Link(linkText, ziel), empfaengerId, true));
    }

    private Instant bis(Duration d) {
        return zeit.echt().plus(d);
    }

    /** Passwortregeln wie in der Online-Geschäftsstelle; ohne Namen der Person. */
    static void passwortPruefen(String pw, String vorname, String nachname, String feld, List<FeldFehler> f) {
        if (!Pruefregeln.istPasswortRegelkonform(pw)) {
            f.add(new FeldFehler(feld, "Das Passwort braucht mindestens 10 Zeichen mit Groß- und Kleinbuchstaben, Ziffer und Sonderzeichen."));
        } else if (Pruefregeln.enthaeltPersoenlicheDaten(pw, vorname, nachname)) {
            f.add(new FeldFehler(feld, "Das Passwort darf Ihren Namen nicht enthalten."));
        }
    }

    // ------------------------------------------------------------------ Online-Registrierung

    /**
     * Registrierung eines Partners mit Unternehmenskonto. Die Antwort ist immer dieselbe, damit sich nicht ausforschen lässt, welche
     * E-Mail-Adressen ein Konto haben: Bei einer bereits vergebenen Adresse geht stattdessen ein Hinweis an diese Adresse.
     */
    public Map<String, Object> registrieren(JsonNode e, String geraet) {
        JsonNode person = e.path("person");
        String vorname = t(person, "vorname"), nachname = t(person, "nachname"), email = t(person, "email").toLowerCase(Locale.ROOT);
        String pw = e.path("passwort").asString("");
        List<FeldFehler> f = new ArrayList<>();
        if (vorname.isEmpty()) f.add(new FeldFehler("vorname", "Bitte geben Sie Ihren Vornamen an."));
        if (nachname.isEmpty()) f.add(new FeldFehler("nachname", "Bitte geben Sie Ihren Nachnamen an."));
        if (!Pruefregeln.istEmailGueltig(email)) f.add(new FeldFehler("email", "Bitte geben Sie eine gültige E-Mail-Adresse an."));
        passwortPruefen(pw, vorname, nachname, "passwort", f);
        if (!e.path("datenschutz").asBoolean(false)) f.add(new FeldFehler("datenschutz", "Bitte bestätigen Sie, dass Sie die Datenschutzhinweise gelesen haben."));
        if (!e.path("richtigkeit").asBoolean(false)) {
            f.add(new FeldFehler("richtigkeit", "Bitte bestätigen Sie, dass Ihre Angaben richtig sind und Sie für das Unternehmen handeln dürfen."));
        }
        Benutzer b = new Benutzer();
        b.id = Ids.neu("pk");
        b.rolle = Benutzer.EXTERNER_PARTNER;
        b.email = email;
        b.vorname = vorname;
        b.nachname = nachname;
        if (benutzer.emailVergeben(email)) {
            partner.portalRegistrierung(e, b, f, true);
            Benutzer vorhanden = benutzer.nachKennung(email).orElseThrow();
            senden(email, "Ihre Registrierung im Partnerportal", "Guten Tag,\n\nfür diese E-Mail-Adresse besteht bei der VitaPlus bereits ein Konto. Eine zweite "
                    + "Registrierung ist deshalb nicht möglich. Haben Sie Ihr Passwort vergessen, setzen Sie es auf der Anmeldeseite des Partnerportals zurück. "
                    + "Möchten Sie als Versicherte bzw. Versicherter zusätzlich vermitteln, verwenden Sie bitte eine andere E-Mail-Adresse.\n\n"
                    + "Haben Sie sich nicht registriert, können Sie diese E-Mail ignorieren.\n\nIhre VitaPlus Partnerbetreuung", "Zum Partnerportal", "/partnerportal/anmelden",
                    vorhanden.id);
            return Map.of("ok", true, "meldung", GESENDET);
        }
        b.passwortHash = passwoerter.encode(pw);
        b.konto = "NICHT_AKTIVIERT";
        b.passwortGeaendertAm = zeit.jetztIso();
        b.profil = json.createObjectNode().put("funktion", t(person, "funktion")).put("telefon", t(person, "telefon"));
        Partnerverwaltung.Registrierung r = partner.portalRegistrierung(e, b, f, false);
        b.profil.put("partnerId", r.partner().path("id").asString());
        if (r.vermittlerId() != null) b.profil.put("vermittlerId", r.vermittlerId());
        b.profil.putObject("portal").put("registriertAm", zeit.jetztIso());
        benutzer.anlegen(b);
        String token = portal.tokenAnlegen("AKTIVIERUNG", b.id, bis(AKTIVIERUNG));
        senden(email, "Bitte bestätigen Sie Ihre E-Mail-Adresse", "Guten Tag " + b.vollerName() + ",\n\nvielen Dank für Ihre Registrierung als Partner der VitaPlus ("
                + r.partner().path("name").asString() + ", Partnernummer " + r.partner().path("id").asString() + "). Bitte bestätigen Sie Ihre E-Mail-Adresse "
                + "innerhalb von 7 Tagen über den folgenden Link. Danach melden Sie sich an, richten die Authenticator-App ein und laden die erforderlichen "
                + "Nachweise hoch. Vermittlungen sind möglich, sobald wir Ihre Registrierung geprüft und freigegeben haben.\n\nIhre VitaPlus Partnerbetreuung",
                "E-Mail-Adresse bestätigen", "/partnerportal/aktivieren?token=" + token, b.id);
        sicherheit.eintragen(b.id, b.id, "PORTAL_REGISTRIERT", "Registrierung im Partnerportal für " + r.partner().path("id").asString(), geraet, Protokoll.Stufe.INFO);
        return Map.of("ok", true, "meldung", GESENDET);
    }

    /** Bestätigung der E-Mail-Adresse aus der Registrierung. */
    public Map<String, Object> aktivieren(String token) {
        String id = portal.tokenKonto("AKTIVIERUNG", token, zeit.echt())
                .orElseThrow(() -> new ApiFehler(400, "Der Link ist ungültig oder abgelaufen. Bitte registrieren Sie sich erneut oder wenden Sie sich an uns.", null,
                        "LINK_UNGUELTIG"));
        Benutzer b = benutzer.nachId(id).orElseThrow();
        portal.tokenVerbrauchen(token);
        b.konto = "AKTIV";
        benutzer.speichern(b);
        ObjectNode pr = partner.protokoll(b.profilText("partnerId"), "PORTALKONTO", b.id, "BESTAETIGT", b, "E-Mail-Adresse des Portalkontos bestätigt: " + b.email);
        partnerRepo.protokollieren(pr);
        return Map.of("ok", true, "kennung", b.email);
    }

    // ------------------------------------------------------------------ Einladungen

    /** Angaben zu einer offenen Einladung, damit die Seite die Person begrüßen kann. */
    public Map<String, Object> einladung(String token) {
        Benutzer b = portal.tokenKonto("EINLADUNG", token, zeit.echt()).flatMap(benutzer::nachId)
                .orElseThrow(() -> new ApiFehler(404, "Die Einladung ist ungültig oder abgelaufen. Bitten Sie um eine neue Einladung.", null, "LINK_UNGUELTIG"));
        String name = partnerRepo.partner(b.profilText("partnerId")).map(p -> t(p, "name")).orElse("");
        return Map.of("vorname", b.vorname, "nachname", b.nachname, "email", b.email, "partner", name, "rolle", ROLLEN.get(b.rolle));
    }

    /** Einladung annehmen: Passwort festlegen; danach Anmeldung und Einrichtung der Authenticator-App. */
    public Map<String, Object> einladungAnnehmen(JsonNode e) {
        String token = t(e, "token");
        Benutzer b = portal.tokenKonto("EINLADUNG", token, zeit.echt()).flatMap(benutzer::nachId)
                .orElseThrow(() -> new ApiFehler(400, "Die Einladung ist ungültig oder abgelaufen. Bitten Sie um eine neue Einladung.", null, "LINK_UNGUELTIG"));
        List<FeldFehler> f = new ArrayList<>();
        passwortPruefen(e.path("passwort").asString(""), b.vorname, b.nachname, "passwort", f);
        if (!e.path("datenschutz").asBoolean(false)) f.add(new FeldFehler("datenschutz", "Bitte bestätigen Sie, dass Sie die Datenschutzhinweise gelesen haben."));
        if (!f.isEmpty()) throw validierung(f);
        portal.tokenVerbrauchen(token);
        b.passwortHash = passwoerter.encode(e.path("passwort").asString(""));
        b.passwortGeaendertAm = zeit.jetztIso();
        b.konto = "AKTIV";
        benutzer.speichern(b);
        partnerRepo.protokollieren(partner.protokoll(b.profilText("partnerId"), "PORTALKONTO", b.id, "BESTAETIGT", b, "Einladung ins Partnerportal angenommen: " + b.email));
        return Map.of("ok", true, "kennung", b.email);
    }

    private Benutzer neuesKonto(String rolle, String vorname, String nachname, String email, String partnerId, String vermittlerId) {
        if (!Pruefregeln.istEmailGueltig(email)) throw new ApiFehler(400, "Für die Einladung ist eine gültige E-Mail-Adresse nötig.", "email");
        if (benutzer.emailVergeben(email)) {
            throw new ApiFehler(409, "Für diese E-Mail-Adresse besteht bereits ein Konto. Jede Person braucht eine eigene E-Mail-Adresse.", "email", "EMAIL_VERGEBEN");
        }
        Benutzer b = new Benutzer();
        b.id = Ids.neu("pk");
        b.rolle = rolle;
        b.email = email.toLowerCase(Locale.ROOT);
        b.vorname = vorname;
        b.nachname = nachname;
        // Zufälliges Passwort, bis die Person die Einladung annimmt
        b.passwortHash = passwoerter.encode(Ids.zufall(32));
        b.konto = "NICHT_AKTIVIERT";
        b.profil = json.createObjectNode().put("partnerId", partnerId);
        if (vermittlerId != null) b.profil.put("vermittlerId", vermittlerId);
        b.profil.putObject("portal").put("eingeladenAm", zeit.jetztIso());
        benutzer.anlegen(b);
        return b;
    }

    private void einladungSenden(Benutzer b, String partnerName, Benutzer von) {
        String token = portal.tokenAnlegen("EINLADUNG", b.id, bis(EINLADUNG));
        senden(b.email, "Einladung in das Partnerportal der VitaPlus", "Guten Tag " + b.vollerName() + ",\n\n" + von.vollerName() + " hat Sie als "
                + ROLLEN.get(b.rolle) + (partnerName.isEmpty() ? "" : " für " + partnerName) + " in das Partnerportal der VitaPlus eingeladen. Bitte legen Sie innerhalb "
                + "von 14 Tagen über den folgenden Link Ihr Passwort fest. Bei der ersten Anmeldung richten Sie die Authenticator-App ein.\n\nIhre VitaPlus Partnerbetreuung",
                "Einladung annehmen", "/partnerportal/einladung?token=" + token, b.id);
    }

    /** Vermittlerkonto einladen (Unternehmenskonto im Portal) – nur für eigene Vermittler mit E-Mail-Adresse und ohne Konto. */
    public Map<String, Object> vermittlerEinladen(Kontext k, String vermittlerId) {
        if (!k.unternehmen()) throw new ApiFehler(403, "Vermittler lädt das Partnerunternehmen ein.");
        if (k.nurLesen()) throw new ApiFehler(409, "Ihr Zugang ist gesperrt; Einladungen sind nicht möglich.", null, "GESPERRT");
        ObjectNode v = partnerRepo.vermittler(vermittlerId).filter(x -> k.partnerId().equals(t(x, "partnerId")))
                .orElseThrow(() -> new ApiFehler(404, "Vermittler nicht gefunden.", null, "NICHT_GEFUNDEN"));
        if (List.of("GESPERRT", "INAKTIV", "VERTRAGSBEENDIGUNG").contains(t(v, "status"))) {
            throw new ApiFehler(409, "Gesperrte oder ausgeschiedene Vermittler erhalten keinen Zugang.", null, "STATUS");
        }
        if (benutzer.mitProfilwert("vermittlerId", vermittlerId).stream().anyMatch(x -> Benutzer.EXTERNER_VERMITTLER.equals(x.rolle))) {
            throw new ApiFehler(409, "Dieser Vermittler hat bereits einen Zugang.", null, "KONTO_VORHANDEN");
        }
        Benutzer b = neuesKonto(Benutzer.EXTERNER_VERMITTLER, t(v, "vorname"), t(v, "nachname"), t(v, "email"), k.partnerId(), vermittlerId);
        einladungSenden(b, t(k.partner(), "name"), k.konto());
        partnerRepo.protokollieren(partner.protokoll(k.partnerId(), "PORTALKONTO", b.id, "EINGELADEN", k.konto(), "Vermittler " + vermittlerId + " ins Partnerportal eingeladen ("
                + b.email + ")"));
        return Map.of("ok", true, "konto", konto(b));
    }

    /** Unternehmenskonto für einen bestehenden Partner einladen (Partnerbetreuung, Vertriebsleitung). */
    public Map<String, Object> unternehmenEinladen(String partnerId, JsonNode e, Benutzer mitarbeiter) {
        if (!Partnerregeln.darfPflegen(mitarbeiter)) throw new ApiFehler(403, "Zugänge zum Partnerportal vergibt die Partnerbetreuung.");
        ObjectNode p = partner.sichtbarerPartner(partnerId, mitarbeiter);
        if (List.of("GESPERRT", "INAKTIV", "VERTRAGSBEENDIGUNG").contains(t(p, "status"))) {
            throw new ApiFehler(409, "Gesperrte oder ausgeschiedene Partner erhalten keinen neuen Zugang.", null, "STATUS");
        }
        List<FeldFehler> f = new ArrayList<>();
        if (t(e, "vorname").isEmpty()) f.add(new FeldFehler("vorname", "Bitte geben Sie den Vornamen an."));
        if (t(e, "nachname").isEmpty()) f.add(new FeldFehler("nachname", "Bitte geben Sie den Nachnamen an."));
        if (!Pruefregeln.istEmailGueltig(t(e, "email"))) f.add(new FeldFehler("email", "Bitte geben Sie eine gültige E-Mail-Adresse an."));
        if (!f.isEmpty()) throw validierung(f);
        // Einzelpersonen: das Konto gehört zum einzigen Vermittler
        String vermittlerId = Partnerverwaltung.EINZELPERSON.containsKey(t(p, "typ"))
                ? partnerRepo.vermittlerVon(partnerId).stream().map(v -> t(v, "id")).findFirst().orElse(null) : null;
        Benutzer b = neuesKonto(Benutzer.EXTERNER_PARTNER, t(e, "vorname"), t(e, "nachname"), t(e, "email"), partnerId, vermittlerId);
        einladungSenden(b, t(p, "name"), mitarbeiter);
        partnerRepo.protokollieren(partner.protokoll(partnerId, "PORTALKONTO", b.id, "EINGELADEN", mitarbeiter, "Unternehmenskonto ins Partnerportal eingeladen: "
                + b.vollerName() + " (" + b.email + ")"));
        return Map.of("ok", true, "konto", konto(b));
    }

    // ------------------------------------------------------------------ Passwort

    public Map<String, Object> passwortVergessen(JsonNode e) {
        String email = t(e, "email");
        benutzer.nachKennung(email).filter(Benutzer::istExtern).filter(b -> !"GELOESCHT".equals(b.konto) && !"NICHT_AKTIVIERT".equals(b.konto)).ifPresent(b -> {
            String token = portal.tokenAnlegen("PASSWORT", b.id, bis(PASSWORT));
            senden(b.email, "Neues Passwort für das Partnerportal", "Guten Tag " + b.vollerName() + ",\n\nüber den folgenden Link legen Sie innerhalb von 24 Stunden ein neues "
                    + "Passwort fest. Ein gesperrter Zugang wird dabei entsperrt. Haben Sie das nicht angefordert, ignorieren Sie diese E-Mail.\n\nIhre VitaPlus",
                    "Neues Passwort festlegen", "/partnerportal/passwort-neu?token=" + token, b.id);
        });
        return Map.of("ok", true, "meldung", PASSWORT_GESENDET);
    }

    public Map<String, Object> passwortNeu(JsonNode e, String geraet) {
        String token = t(e, "token");
        Benutzer b = portal.tokenKonto("PASSWORT", token, zeit.echt()).flatMap(benutzer::nachId)
                .orElseThrow(() -> new ApiFehler(400, "Der Link ist ungültig oder abgelaufen. Bitte fordern Sie einen neuen an.", null, "LINK_UNGUELTIG"));
        List<FeldFehler> f = new ArrayList<>();
        passwortPruefen(e.path("passwort").asString(""), b.vorname, b.nachname, "passwort", f);
        if (!f.isEmpty()) throw validierung(f);
        portal.tokenVerbrauchen(token);
        b.passwortHash = passwoerter.encode(e.path("passwort").asString(""));
        b.passwortGeaendertAm = zeit.jetztIso();
        // Eine Sperre nach Fehlversuchen hebt das neue Passwort auf, nicht aber eine Sperre durch die Krankenkasse
        if (!b.profil.path("portal").path("gesperrtDurch").isString()) {
            b.gesperrt = false;
            b.fehlversuche = 0;
        }
        benutzer.speichern(b);
        sitzungen.alleEntfernenFuer(b.id);
        sicherheit.eintragen(b.id, b.id, "PASSWORT_ZURUECKGESETZT", "Passwort über das Partnerportal zurückgesetzt", geraet, Protokoll.Stufe.WARNUNG);
        return Map.of("ok", true, "kennung", b.email);
    }

    public Map<String, Object> passwortAendern(Benutzer b, JsonNode e, String geraet) {
        List<FeldFehler> f = new ArrayList<>();
        if (!passwoerter.matches(e.path("altesPasswort").asString(""), b.passwortHash)) f.add(new FeldFehler("altesPasswort", "Das aktuelle Passwort ist nicht korrekt."));
        String neu = e.path("neuesPasswort").asString("");
        passwortPruefen(neu, b.vorname, b.nachname, "neuesPasswort", f);
        if (f.isEmpty() && neu.equals(e.path("altesPasswort").asString(""))) f.add(new FeldFehler("neuesPasswort", "Das neue Passwort muss sich vom bisherigen unterscheiden."));
        if (!f.isEmpty()) throw validierung(f);
        b.passwortHash = passwoerter.encode(neu);
        b.passwortGeaendertAm = zeit.jetztIso();
        benutzer.speichern(b);
        sitzungen.alleEntfernenFuer(b.id);
        sicherheit.eintragen(b.id, b.id, "PASSWORT_GEAENDERT", "Passwort im Partnerportal geändert", geraet, Protokoll.Stufe.WARNUNG);
        return Map.of("ok", true, "neuAnmelden", true);
    }

    // ------------------------------------------------------------------ Kontext, Konten, Sperre

    /** Kontext der angemeldeten Person; ausgeschiedene Partner haben keinen Zugang mehr. */
    public Kontext kontext(Benutzer b) {
        if (!b.istExtern()) throw new ApiFehler(403, "Keine Berechtigung für diese Funktion.");
        ObjectNode p = partnerRepo.partner(b.profilText("partnerId")).orElseThrow(() -> new ApiFehler(403, "Ihr Zugang ist keinem Partner zugeordnet.", null, "PORTAL_BEENDET"));
        if ("INAKTIV".equals(t(p, "status"))) {
            throw new ApiFehler(403, "Die Zusammenarbeit ist beendet; der Zugang zum Partnerportal besteht nicht mehr. Bei Fragen wenden Sie sich an Ihre Partnerbetreuung.",
                    null, "PORTAL_BEENDET");
        }
        String vid = b.profilText("vermittlerId");
        ObjectNode v = vid == null ? null : partnerRepo.vermittler(vid).filter(x -> t(p, "id").equals(t(x, "partnerId"))).orElse(null);
        if (Benutzer.EXTERNER_VERMITTLER.equals(b.rolle) && (v == null || "INAKTIV".equals(t(v, "status")))) {
            throw new ApiFehler(403, "Ihr Zugang als Vermittler besteht nicht mehr. Bitte wenden Sie sich an Ihr Partnerunternehmen.", null, "PORTAL_BEENDET");
        }
        return new Kontext(b, p, v);
    }

    /** Kontostatus für Anzeigen: eingeladen, E-Mail nicht bestätigt, aktiv, gesperrt. */
    private ObjectNode konto(Benutzer b) {
        ObjectNode o = json.createObjectNode();
        o.put("id", b.id).put("name", b.vollerName()).put("email", b.email).put("rolle", b.rolle).put("rolleText", ROLLEN.get(b.rolle));
        if (b.profilText("vermittlerId") != null) o.put("vermittlerId", b.profilText("vermittlerId"));
        boolean eingeladen = b.profil.path("portal").has("eingeladenAm");
        String status = b.gesperrt ? "GESPERRT" : "NICHT_AKTIVIERT".equals(b.konto) ? (eingeladen ? "EINGELADEN" : "NICHT_BESTAETIGT") : "AKTIV";
        o.put("status", status).put("statusText", Map.of("GESPERRT", "Gesperrt", "EINGELADEN", "Eingeladen", "NICHT_BESTAETIGT", "E-Mail nicht bestätigt",
                "AKTIV", "Aktiv").get(status));
        o.put("zweiFaktor", b.zweiFaktorAktiv);
        if (b.letzterLogin != null) o.put("letzteAnmeldung", b.letzterLogin);
        JsonNode sperre = b.profil.path("portal");
        if (b.gesperrt && sperre.has("gesperrtDurch")) o.put("sperrgrund", t(sperre, "sperrgrund")).put("gesperrtDurch", t(sperre, "gesperrtDurch"));
        return o;
    }

    public ArrayNode konten(String partnerId) {
        ArrayNode l = json.createArrayNode();
        benutzer.mitProfilwert("partnerId", partnerId).stream().filter(Benutzer::istExtern).forEach(b -> l.add(konto(b)));
        return l;
    }

    /** Portalkonten eines Partners für VitaSale (Partnerbetreuung, Compliance, Leitung – sichtbare Partner). */
    public ArrayNode kontenIntern(String partnerId, Benutzer mitarbeiter) {
        partner.sichtbarerPartner(partnerId, mitarbeiter);
        return konten(partnerId);
    }

    /**
     * Konto sperren oder entsperren: intern durch Partnerbetreuung, Compliance oder Leitung; im Portal durch das Unternehmenskonto für
     * die Konten seiner Vermittler. Gesperrte Konten melden sich nicht mehr an, offene Sitzungen enden.
     */
    public ObjectNode kontoSperren(String kontoId, boolean sperren, String grund, Benutzer akteur, Optional<Kontext> imPortal) {
        Benutzer b = benutzer.nachId(kontoId).filter(Benutzer::istExtern).orElseThrow(() -> new ApiFehler(404, "Konto nicht gefunden.", null, "NICHT_GEFUNDEN"));
        String partnerId = b.profilText("partnerId");
        if (imPortal.isPresent()) {
            Kontext k = imPortal.get();
            if (!k.unternehmen() || !k.partnerId().equals(partnerId) || !Benutzer.EXTERNER_VERMITTLER.equals(b.rolle)) {
                throw new ApiFehler(404, "Konto nicht gefunden.", null, "NICHT_GEFUNDEN");
            }
        } else {
            if (!Partnerregeln.darfPflegen(akteur) && !Partnerregeln.darfFreigeben(akteur)) throw new ApiFehler(403, "Keine Berechtigung für diese Funktion.");
            partner.sichtbarerPartner(partnerId, akteur);
        }
        if (sperren && (grund == null || grund.strip().length() < 5)) throw new ApiFehler(400, "Bitte geben Sie einen Grund für die Sperre an.", "grund");
        // Eine Sperre durch die Krankenkasse hebt nur die Krankenkasse auf
        if (!sperren && imPortal.isPresent() && "INTERN".equals(t(b.profil.path("portal"), "gesperrtVon"))) {
            throw new ApiFehler(409, "Diesen Zugang hat die VitaPlus gesperrt; entsperren kann ihn nur Ihre Partnerbetreuung.", null, "INTERN_GESPERRT");
        }
        ObjectNode portalDaten = b.profil.path("portal").isObject() ? (ObjectNode) b.profil.path("portal") : b.profil.putObject("portal");
        b.gesperrt = sperren;
        b.fehlversuche = 0;
        if (sperren) {
            portalDaten.put("gesperrtDurch", akteur.vollerName()).put("gesperrtVon", imPortal.isPresent() ? "PARTNER" : "INTERN").put("sperrgrund", grund.strip())
                    .put("gesperrtAm", zeit.jetztIso());
        } else {
            for (String f : List.of("gesperrtDurch", "gesperrtVon", "sperrgrund", "gesperrtAm")) portalDaten.remove(f);
        }
        benutzer.speichern(b);
        if (sperren) sitzungen.alleEntfernenFuer(b.id);
        ObjectNode pr = partner.protokoll(partnerId, "PORTALKONTO", b.id, sperren ? "GESPERRT" : "ENTSPERRT", akteur,
                "Portalkonto " + (sperren ? "gesperrt" : "entsperrt") + ": " + b.vollerName() + " (" + b.email + ")" + (sperren ? " – " + grund.strip() : ""));
        if (sperren) pr.put("grund", grund.strip());
        partnerRepo.protokollieren(pr);
        return konto(b);
    }

    /** Übersicht für die Startseite und die Kopfzeile des Portals. */
    public ObjectNode ich(Kontext k) {
        ObjectNode o = json.createObjectNode();
        o.set("konto", konto(k.konto()));
        ObjectNode p = o.putObject("partner");
        p.put("id", k.partnerId()).put("name", t(k.partner(), "name")).put("typ", t(k.partner(), "typ"))
                .put("typName", partnerRepo.typ(t(k.partner(), "typ")).map(x -> t(x, "name")).orElse(t(k.partner(), "typ")))
                .put("status", t(k.partner(), "status")).put("statusText", Partnerregeln.STATUS.getOrDefault(t(k.partner(), "status"), t(k.partner(), "status")));
        if (k.vermittler() != null) {
            o.putObject("vermittler").put("id", t(k.vermittler(), "id")).put("name", t(k.vermittler(), "vorname") + " " + t(k.vermittler(), "nachname"))
                    .put("status", t(k.vermittler(), "status")).put("statusText", Partnerregeln.STATUS.getOrDefault(t(k.vermittler(), "status"), t(k.vermittler(), "status")));
        }
        o.put("unternehmen", k.unternehmen());
        o.put("nurLesen", k.nurLesen());
        // Kann diese Person (bzw. einer der Vermittler) gerade vermitteln? Begründung aus derselben Prüfung wie bei der Lead-Anlage
        List<String> gruende = new ArrayList<>();
        if (!Partnerregeln.VERMITTLUNG_ERLAUBT.contains(t(k.partner(), "status"))) {
            gruende.add("GESPERRT".equals(t(k.partner(), "status")) ? "Ihr Zugang ist gesperrt. Bitte wenden Sie sich an Ihre Partnerbetreuung."
                    : "Ihre Registrierung ist noch nicht freigegeben (Status „" + Partnerregeln.STATUS.get(t(k.partner(), "status")) + "“). Bitte laden Sie die "
                    + "erforderlichen Nachweise hoch; die Partnerbetreuung prüft dann Ihre Angaben.");
        }
        o.put("kannVermitteln", gruende.isEmpty());
        ArrayNode h = o.putArray("hinweise");
        gruende.forEach(h::add);
        Map<String, Object> betreuung = new LinkedHashMap<>();
        benutzer.nachId(t(k.partner(), "betreuerId")).ifPresent(x -> {
            betreuung.put("name", x.vollerName());
            betreuung.put("email", x.email);
        });
        o.set("betreuung", json.valueToTree(betreuung));
        return o;
    }
}
