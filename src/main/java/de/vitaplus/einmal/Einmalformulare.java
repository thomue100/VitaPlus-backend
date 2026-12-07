package de.vitaplus.einmal;

import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import de.vitaplus.einmal.internal.Fragebogenauswertung;
import de.vitaplus.einmal.internal.EinmalPin;
import de.vitaplus.anmeldung.Angemeldet;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.familie.BestandspruefungFaellig;
import de.vitaplus.familie.Familienkontext;
import de.vitaplus.formulare.Formularkatalog;
import de.vitaplus.formulare.Formularpruefung;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.Kalender;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.Protokoll;
import de.vitaplus.kommunikation.Protokoll.Stufe;
import de.vitaplus.kommunikation.Versand;
import de.vitaplus.versicherung.EinkommensanfrageFaellig;
import de.vitaplus.versicherung.FreiwilligeVersicherung;
import de.vitaplus.vorgaenge.Vorgaenge;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Einmalformulare: Die Kasse stößt einen Fragebogen an und schickt per Brief eine Einmal-PIN. Mit Versichertennummer und
 * PIN wird genau dieser Fragebogen freigeschaltet – ohne Benutzerkonto. Danach gilt ein kurzlebiger Zugang, der nur für
 * diesen Fragebogen gilt und nur von {@link EinmalformularController} ausgewertet wird.
 */
@Service
public class Einmalformulare {

    public static final int GUELTIG_TAGE = 30;
    public static final int ERINNERUNG_TAGE = 14;
    public static final int MAX_FEHLVERSUCHE = 5;
    public static final int ZUGANG_MINUTEN = 60;
    static final int MAX_DATEN_ZEICHEN = 100_000;
    public static final List<String> OFFEN = List.of("VERSENDET", "GEOEFFNET", "ZWISCHENGESPEICHERT");
    public static final String UNGUELTIG = "Versichertennummer oder PIN stimmen nicht. Bitte prüfen Sie Ihre Eingaben.";
    private static final String KENNUNG_ZEICHEN = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    private static final SecureRandom ZUFALL = new SecureRandom();

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;
    private final BenutzerRepository benutzer;
    private final Formularkatalog katalog;
    private final Familienkontext familienkontext;
    private final Vorgaenge vorgaenge;
    private final Versand versand;
    private final Protokoll protokoll;
    private final de.vitaplus.familie.FamilieRepository familie;
    private final de.vitaplus.vorgaenge.VorgangRepository vorgangRepo;
    private final Fragebogenauswertung auswertung;

    public Einmalformulare(JdbcClient jdbc, JsonMapper json, Zeit zeit, BenutzerRepository benutzer, Formularkatalog katalog, Familienkontext familienkontext,
                           Vorgaenge vorgaenge, Versand versand, Protokoll protokoll, de.vitaplus.familie.FamilieRepository familie,
                           de.vitaplus.vorgaenge.VorgangRepository vorgangRepo, Fragebogenauswertung auswertung) {
        this.auswertung = auswertung;
        this.familie = familie;
        this.vorgangRepo = vorgangRepo;
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
        this.benutzer = benutzer;
        this.katalog = katalog;
        this.familienkontext = familienkontext;
        this.vorgaenge = vorgaenge;
        this.versand = versand;
        this.protokoll = protokoll;
    }

    /** Ein Einmalformular (ohne PIN-Hash nach außen) */
    public record Eintrag(String id, String kennung, String benutzerId, String typ, String anlass, String status, String pinHash, int fehlversuche,
                          LocalDate versendet, LocalDate zustellung, LocalDate gueltigBis, LocalDate erinnert, String daten, String kontext,
                          String vorgangId, String abgesendet, String weg, String von) {
    }

    private static final String SPALTEN = "id, kennung, benutzer_id, typ, anlass, status, pin_hash, fehlversuche, versendet, zustellung, gueltig_bis, erinnert, "
            + "daten, kontext, vorgang_id, abgesendet, weg, von";

    private static Eintrag zeile(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new Eintrag(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getInt(8),
                rs.getObject(9, LocalDate.class), rs.getObject(10, LocalDate.class), rs.getObject(11, LocalDate.class), rs.getObject(12, LocalDate.class),
                rs.getString(13), rs.getString(14), rs.getString(15), rs.getTimestamp(16) == null ? null : rs.getTimestamp(16).toInstant().toString(),
                rs.getString(17), rs.getString(18));
    }

    public Optional<Eintrag> nachId(String id) {
        return jdbc.sql("select " + SPALTEN + " from einmalformular where id = ?").param(id).query(Einmalformulare::zeile).optional();
    }

    public Optional<Eintrag> nachKennung(String kennung) {
        return jdbc.sql("select " + SPALTEN + " from einmalformular where kennung = ?").param(kennung).query(Einmalformulare::zeile).optional();
    }

    public List<Eintrag> vonBenutzer(String benutzerId) {
        return jdbc.sql("select " + SPALTEN + " from einmalformular where benutzer_id = ? order by erstellt desc").param(benutzerId).query(Einmalformulare::zeile).list();
    }

    public List<Eintrag> alle() {
        return jdbc.sql("select " + SPALTEN + " from einmalformular order by erstellt desc").query(Einmalformulare::zeile).list();
    }

    public JsonNode definition(String typ) {
        return katalog.einmalformular(typ).orElseThrow(() -> new ApiFehler(400, "Unbekannter Fragebogen.", "typ"));
    }

    private void status(String id, String status) {
        jdbc.sql("update einmalformular set status = ? where id = ?").params(status, id).update();
    }

    private static String neueKennung() {
        StringBuilder s = new StringBuilder("FB-");
        for (int i = 0; i < 8; i++) {
            if (i == 4) s.append('-');
            s.append(KENNUNG_ZEICHEN.charAt(ZUFALL.nextInt(KENNUNG_ZEICHEN.length())));
        }
        return s.toString();
    }

    // ------------------------------------------------------------------ Anstoßen und Brief

    public record Angestossen(String id, String kennung, LocalDate gueltigBis) {
    }

    /** Einmalformular anlegen und Brief mit neuer PIN versenden */
    public Angestossen anstossen(Benutzer b, String typ, String anlass, String von) {
        return anstossen(b, typ, anlass, von, null);
    }

    /** Mit vorgegebener PIN (nur Testdaten), sonst zufällig */
    public Angestossen anstossen(Benutzer b, String typ, String anlass, String von, String festePin) {
        return anstossen(b, typ, anlass, von, festePin, null);
    }

    /** Mit Vorbelegung einzelner Angaben (z. B. Ende der bisherigen Versicherung aus der Abmeldung) */
    public Angestossen anstossen(Benutzer b, String typ, String anlass, String von, String festePin, ObjectNode vorbelegung) {
        if (!b.istVersicherter()) throw new ApiFehler(400, "Fragebögen gehen nur an Versicherte.");
        JsonNode def = definition(typ);
        if (anlass == null || anlass.isBlank()) anlass = def.path("hinweis").asString(def.path("titel").asString());
        if (anlass.length() > 300) anlass = anlass.substring(0, 300);
        boolean offen = vonBenutzer(b.id).stream().anyMatch(e -> e.typ().equals(typ) && OFFEN.contains(e.status()));
        if (offen) throw new ApiFehler(409, "Zu diesem Fragebogen ist bereits ein Brief unterwegs. Erzeugen Sie bei Bedarf einen neuen Brief.", null, "BEREITS_OFFEN");
        String id = Ids.neu("ef");
        String kennung = neueKennung();
        LocalDate heute = zeit.heute();
        LocalDate zustellung = Kalender.plusWerktage(heute, Kalender.POSTLAUFZEIT_WERKTAGE, Kalender.bundesland(b));
        String pin = festePin == null ? EinmalPin.neu() : festePin;
        LocalDate gueltig = zustellung.plusDays(GUELTIG_TAGE);
        jdbc.sql("insert into einmalformular (id, kennung, benutzer_id, typ, anlass, status, pin_hash, versendet, zustellung, gueltig_bis, von, erstellt, kontext) "
                        + "values (?, ?, ?, ?, ?, 'VERSENDET', ?, ?, ?, ?, ?, ?, ?)")
                .params(id, kennung, b.id, typ, anlass, EinmalPin.hash(pin), heute, zustellung, gueltig, von, Timestamp.from(zeit.jetzt()),
                        vorbelegung == null ? null : json.writeValueAsString(vorbelegung)).update();
        brief(b, def, kennung, anlass, pin, zustellung, gueltig, false);
        protokoll.eintragen(b.id, null, "EINMALFORMULAR_VERSANDT", def.path("kurz").asString() + " " + kennung + " per Brief versandt", null, Stufe.INFO);
        return new Angestossen(id, kennung, gueltig);
    }

    /** Neue PIN für ein bestehendes Einmalformular (Erinnerung oder neuer Brief): die alte PIN wird ungültig */
    public LocalDate neuePin(Eintrag e, boolean erinnerung, String festePin) {
        Benutzer b = benutzer.nachId(e.benutzerId()).orElseThrow();
        JsonNode def = definition(e.typ());
        LocalDate heute = zeit.heute();
        LocalDate zustellung = Kalender.plusWerktage(heute, Kalender.POSTLAUFZEIT_WERKTAGE, Kalender.bundesland(b));
        LocalDate gueltig = zustellung.plusDays(GUELTIG_TAGE);
        String pin = festePin == null ? EinmalPin.neu() : festePin;
        String neuerStatus = e.daten() != null ? "ZWISCHENGESPEICHERT" : "VERSENDET";
        jdbc.sql("update einmalformular set pin_hash = ?, fehlversuche = 0, briefe = briefe + 1, status = ?, versendet = ?, zustellung = ?, gueltig_bis = ?"
                        + (erinnerung ? ", erinnert = ?" : ", erinnert = erinnert") + " where id = ?")
                .params(erinnerung ? new Object[]{EinmalPin.hash(pin), neuerStatus, heute, zustellung, gueltig, heute, e.id()}
                        : new Object[]{EinmalPin.hash(pin), neuerStatus, heute, zustellung, gueltig, e.id()}).update();
        jdbc.sql("delete from einmal_zugang where einmalformular_id = ?").param(e.id()).update();
        brief(b, def, e.kennung(), e.anlass(), pin, zustellung, gueltig, erinnerung);
        protokoll.eintragen(b.id, null, erinnerung ? "EINMALFORMULAR_ERINNERT" : "EINMALFORMULAR_NEUER_BRIEF",
                def.path("kurz").asString() + " " + e.kennung() + (erinnerung ? ": Erinnerung mit neuer PIN" : ": neuer Brief mit neuer PIN"), null, Stufe.INFO);
        return gueltig;
    }

    static String anrede(Benutzer b) {
        String a = b.profilText("anrede");
        if ("FRAU".equals(a)) return "Sehr geehrte Frau " + b.nachname;
        if ("HERR".equals(a)) return "Sehr geehrter Herr " + b.nachname;
        return "Guten Tag " + b.vorname + " " + b.nachname;
    }

    static String anschrift(Benutzer b) {
        JsonNode adr = b.profil == null ? null : b.profil.path("adresse");
        if (adr == null || adr.isMissingNode()) return b.vollerName();
        return b.vollerName() + ", " + adr.path("strasse").asString("") + " " + adr.path("hausnummer").asString("") + ", " + adr.path("plz").asString("") + " "
                + adr.path("ort").asString("");
    }

    /** Folge bei Nichtbeantwortung je Fragebogen (Text für Brief und Seite) */
    public static String folgeText(JsonNode def) {
        return def.path("folgeHinweis").asString("Ohne Ihre Antwort entscheiden wir nach Aktenlage.");
    }

    private void brief(Benutzer b, JsonNode def, String kennung, String anlass, String pin, LocalDate zustellung, LocalDate gueltig, boolean erinnerung) {
        String text = anrede(b) + ",\n\n"
                + (erinnerung ? "wir haben Ihnen vor einigen Tagen einen Fragebogen geschickt und noch keine Antwort erhalten. Mit diesem Brief erhalten Sie eine neue PIN; "
                + "die PIN aus dem ersten Brief gilt nicht mehr.\n\n" : "")
                + "Anlass: " + anlass + "\n\n"
                + "Bitte beantworten Sie den Fragebogen „" + def.path("titel").asString() + "“ bis zum " + Datum.format(gueltig) + ".\n\n"
                + "So geht es online – ohne Benutzerkonto:\n"
                + "1. Öffnen Sie den Link oder scannen Sie den QR-Code. Sie finden den Fragebogen auch auf unserer Website unter „Fragebogen mit Brief-PIN beantworten“.\n"
                + "2. Geben Sie Ihre Versichertennummer und die Einmal-PIN ein.\n\n"
                + "Vorgangskennung: " + kennung + "\n"
                + "Versichertennummer: " + b.versichertennummer + "\n"
                + "Einmal-PIN: " + pin + "\n\n"
                + "Die PIN gilt einmal und nur für diesen Fragebogen bis zum " + Datum.format(gueltig) + ". Sie können Ihre Angaben zwischenspeichern und später "
                + "mit derselben PIN weitermachen. Geben Sie die PIN nicht weiter; wir fragen sie nie telefonisch oder per E-Mail ab.\n\n"
                + "Sie möchten nicht online antworten? Rufen Sie uns an, dann schicken wir Ihnen den Fragebogen auf Papier.\n\n"
                + "Wenn wir keine Antwort erhalten: " + folgeText(def) + "\n\n"
                + "Mit freundlichen Grüßen\nIhre VitaPlus";
        versand.versenden(Versand.Kanal.BRIEF, anschrift(b), (erinnerung ? "Erinnerung: " : "") + def.path("titel").asString(), text,
                new Versand.Link("Fragebogen online beantworten", "/fragebogen?kennung=" + kennung), b.id, true);
    }

    // ------------------------------------------------------------------ Anstöße aus anderen Modulen (Ereignisse)

    /** Bei der Anmeldung (Modul anmeldung): Erinnerungen und Fristabläufe nachholen; nach Familie, Krankengeld und Beiträgen */
    @EventListener
    @Order(4)
    public void angemeldet(Angemeldet ereignis) {
        nachholen(ereignis.benutzer().id);
    }

    /** Jährliche Bestandsprüfung für Familienversicherte ohne Online-Konto (Modul familie) */
    @EventListener
    public void bestandspruefungFaellig(BestandspruefungFaellig ereignis) {
        try {
            anstossen(ereignis.versicherter(), "BESTANDSPRUEFUNG_FAMILIE", "Jährliche Bestandsprüfung der Familienversicherung", "Mitgliedschaft & Beiträge");
        } catch (ApiFehler bereitsOffen) {
            // ein Fragebogen ist schon unterwegs
        }
    }

    /** Jährliche Einkommensanfrage für freiwillige Mitglieder ohne Online-Konto (Modul versicherung), höchstens einmal im Kalenderjahr */
    @EventListener
    public void einkommensanfrageFaellig(EinkommensanfrageFaellig ereignis) {
        Benutzer b = ereignis.versicherter();
        boolean diesesJahr = jdbc.sql("select count(*) from einmalformular where benutzer_id = ? and typ = 'EINKOMMENSANFRAGE' and extract(year from versendet) = ?")
                .params(b.id, ereignis.jahr()).query(Long.class).single() > 0;
        if (diesesJahr) return;
        try {
            anstossen(b, "EINKOMMENSANFRAGE", "Jährliche Überprüfung Ihrer Beiträge als freiwilliges Mitglied (§ 240 SGB V)", FreiwilligeVersicherung.BEITRAGSABTEILUNG);
        } catch (ApiFehler bereitsOffen) {
            // schon unterwegs
        }
    }

    // ------------------------------------------------------------------ Fristen (ohne Timer, bei Anfragen nachgeholt)

    /**
     * Fälliges der Person nachholen: 14 Tage nach Zustellung ohne Antwort eine Erinnerung mit neuer PIN (einmal), nach Ablauf
     * der Frist die fachliche Folge als Brief und Vorgang.
     */
    public void nachholen(String benutzerId) {
        LocalDate heute = zeit.heute();
        for (Eintrag e : vonBenutzer(benutzerId)) {
            if (!OFFEN.contains(e.status())) continue;
            if (heute.isAfter(e.gueltigBis())) {
                jdbc.sql("update einmalformular set status = 'ABGELAUFEN', pin_hash = null where id = ?").param(e.id()).update();
                jdbc.sql("delete from einmal_zugang where einmalformular_id = ?").param(e.id()).update();
                protokoll.eintragen(benutzerId, null, "EINMALFORMULAR_ABGELAUFEN", e.kennung() + " ohne Antwort abgelaufen", null, Stufe.INFO);
                folge(e);
            } else if (e.erinnert() == null && !heute.isBefore(e.zustellung().plusDays(ERINNERUNG_TAGE))) {
                neuePin(e, true, null);
            }
        }
    }

    /** Für alle Personen mit offenen Einmalformularen (Sachbearbeitung, Demo-Datum) */
    public void nachholenAlle() {
        for (String id : jdbc.sql("select distinct benutzer_id from einmalformular where status in ('VERSENDET', 'GEOEFFNET', 'ZWISCHENGESPEICHERT')")
                .query(String.class).list()) {
            nachholen(id);
        }
    }

    /** Fachliche Folge bei Nichtbeantwortung: Brief an die Person und Vorgang für das zuständige Team */
    void folge(Eintrag e) {
        Benutzer b = benutzer.nachId(e.benutzerId()).orElseThrow();
        JsonNode def = definition(e.typ());
        ObjectNode daten = json.createObjectNode();
        daten.put("einmalformular", e.kennung());
        daten.put("ergebnis", "NICHT_BEANTWORTET");
        ObjectNode v = vorgaenge.neu(b, e.typ(), def.path("kurz").asString() + " – nicht beantwortet", daten, json.createArrayNode(), null);
        v.put("zustaendig", def.path("zustaendig").asString());
        vorgaenge.statusSetzen(v, "EINGEREICHT", "Frist abgelaufen, Fragebogen nicht beantwortet", "Fristenüberwachung");
        vorgaenge.eingangErfassen(v);
        // Fachliche Folge je Fragebogen (z. B. Ende der Familienversicherung, Höchstbeitrag, Anschlussversicherung)
        String fachlich = auswertung.folge(b, e.typ(), v);
        String text = fachlich != null ? fachlich : folgeFachlich(e, b, def, daten);
        if (fachlich != null) vorgaenge.statusSetzen(v, "GENEHMIGT", "Folge bei Nichtbeantwortung umgesetzt", "Fristenüberwachung");
        // Die weitere Klärung übernimmt das Team selbst – keine automatische Entscheidung
        ObjectNode p = v.path("verarbeitung").isObject() ? (ObjectNode) v.path("verarbeitung") : v.putObject("verarbeitung");
        p.put("manuell", true);
        vorgangRepo.speichern(v);
        jdbc.sql("update einmalformular set vorgang_id = ? where id = ?").params(v.path("id").asString(), e.id()).update();
        versand.versenden(Versand.Kanal.BRIEF, anschrift(b), "Fragebogen nicht beantwortet: " + def.path("titel").asString(),
                anrede(b) + ",\n\nleider haben wir auf unseren Fragebogen „" + def.path("titel").asString() + "“ (Vorgangskennung " + e.kennung()
                        + ") bis zum " + Datum.format(e.gueltigBis()) + " keine Antwort erhalten.\n\n" + text
                        + "\n\nSie können die Angaben jederzeit nachreichen – rufen Sie uns an oder schreiben Sie uns.\n\nMit freundlichen Grüßen\nIhre VitaPlus",
                null, b.id, true);
    }

    /** Fachliche Wirkung je Fragebogen; liefert den Text für den Folgebrief */
    String folgeFachlich(Eintrag e, Benutzer b, JsonNode def, ObjectNode daten) {
        return "Wir entscheiden deshalb nach Aktenlage. " + folgeText(def);
    }

    // ------------------------------------------------------------------ Neuer Brief

    static final int MAX_BRIEFE = 4;

    /**
     * Neuen Brief anfordern (öffentliches Kontaktformular): Versichertennummer und Geburtsdatum müssen passen; die Antwort ist
     * immer gleich, damit sich nicht erkennen lässt, ob es die Person oder einen offenen Fragebogen gibt.
     */
    public void neuerBriefAnfordern(String versichertennummer, String geburtsdatum, String kennung, String geraet) {
        String vnr = versichertennummer == null ? "" : versichertennummer.trim().toUpperCase(java.util.Locale.ROOT);
        LocalDate geb;
        try {
            geb = LocalDate.parse(geburtsdatum == null ? "" : geburtsdatum.trim());
        } catch (java.time.format.DateTimeParseException ex) {
            throw new ApiFehler(400, "Bitte geben Sie Ihr Geburtsdatum an.", "geburtsdatum");
        }
        if (vnr.isEmpty()) throw new ApiFehler(400, "Bitte geben Sie Ihre Versichertennummer an.", "versichertennummer");
        Optional<Benutzer> b = benutzer.nachVersichertennummer(vnr).filter(Benutzer::istVersicherter).filter(x -> geb.equals(x.geburtsdatum));
        if (b.isEmpty()) return;
        nachholen(b.get().id);
        String k = kennung == null ? "" : kennung.trim().toUpperCase(java.util.Locale.ROOT);
        for (Eintrag e : vonBenutzer(b.get().id)) {
            boolean passt = (OFFEN.contains(e.status()) || "GESPERRT".equals(e.status())) && (k.isEmpty() || k.equals(e.kennung()));
            int briefe = jdbc.sql("select briefe from einmalformular where id = ?").param(e.id()).query(Integer.class).single();
            if (passt && briefe < MAX_BRIEFE) {
                neuePin(e, false, null);
                protokoll.eintragen(e.benutzerId(), null, "EINMALFORMULAR_BRIEF_ANGEFORDERT", e.kennung() + ": neuer Brief über das Kontaktformular angefordert",
                        geraet, Stufe.INFO);
            }
        }
    }

    // ------------------------------------------------------------------ Freischaltung und Zugang

    public record Freischaltung(String token, String kennung, int minuten) {
    }

    public Freischaltung freischalten(String versichertennummer, String kennung, String pinEingabe, String geraet) {
        ApiFehler ungueltig = new ApiFehler(400, UNGUELTIG, null, "EINMAL_UNGUELTIG");
        String vnr = versichertennummer == null ? "" : versichertennummer.trim().toUpperCase(java.util.Locale.ROOT);
        String pin = EinmalPin.normalisieren(pinEingabe);
        if (vnr.isEmpty() || pin.isEmpty()) throw ungueltig;
        Optional<Benutzer> b = benutzer.nachVersichertennummer(vnr).filter(Benutzer::istVersicherter);
        if (b.isEmpty()) {
            // Gleicher Aufwand wie bei einer bekannten Nummer, damit die Antwortzeit nichts verrät
            EinmalPin.pruefen(pin, EinmalPin.hash("XXXXXXXX"));
            throw ungueltig;
        }
        nachholen(b.get().id);
        String k = kennung == null ? "" : kennung.trim().toUpperCase(java.util.Locale.ROOT);
        List<Eintrag> kandidaten = vonBenutzer(b.get().id).stream()
                .filter(e -> OFFEN.contains(e.status()) && e.pinHash() != null && (k.isEmpty() || k.equals(e.kennung()))).toList();
        for (Eintrag e : kandidaten) {
            if (EinmalPin.pruefen(pin, e.pinHash())) {
                if ("VERSENDET".equals(e.status())) status(e.id(), "GEOEFFNET");
                jdbc.sql("update einmalformular set fehlversuche = 0 where id = ?").param(e.id()).update();
                protokoll.eintragen(e.benutzerId(), null, "EINMALFORMULAR_GEOEFFNET", e.kennung() + " mit Brief-PIN geöffnet", geraet, Stufe.INFO);
                return new Freischaltung(zugangErstellen(e.id()), e.kennung(), ZUGANG_MINUTEN);
            }
        }
        for (Eintrag e : kandidaten) {
            int n = e.fehlversuche() + 1;
            if (n >= MAX_FEHLVERSUCHE) {
                jdbc.sql("update einmalformular set fehlversuche = ?, status = 'GESPERRT', pin_hash = null where id = ?").params(n, e.id()).update();
                jdbc.sql("delete from einmal_zugang where einmalformular_id = ?").param(e.id()).update();
                protokoll.eintragen(e.benutzerId(), null, "EINMALFORMULAR_GESPERRT", e.kennung() + ": PIN nach " + n + " Fehlversuchen gesperrt", geraet, Stufe.WARNUNG);
            } else {
                jdbc.sql("update einmalformular set fehlversuche = ? where id = ?").params(n, e.id()).update();
            }
        }
        if (!kandidaten.isEmpty()) {
            protokoll.eintragen(b.get().id, null, "EINMALFORMULAR_PIN_FALSCH", "Falsche Brief-PIN", geraet, Stufe.WARNUNG);
        }
        throw ungueltig;
    }

    private String zugangErstellen(String einmalformularId) {
        byte[] roh = new byte[32];
        ZUFALL.nextBytes(roh);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(roh);
        jdbc.sql("delete from einmal_zugang where ablauf < ?").param(Timestamp.from(zeit.echt())).update();
        jdbc.sql("insert into einmal_zugang (token_hash, einmalformular_id, ablauf) values (?, ?, ?)")
                .params(EinmalPin.sha256(token), einmalformularId, Timestamp.from(zeit.echt().plus(Duration.ofMinutes(ZUGANG_MINUTEN)))).update();
        return token;
    }

    /** Zugang prüfen und verlängern; liefert das (noch offene) Einmalformular */
    public Eintrag zugang(String token) {
        ApiFehler abgelaufen = new ApiFehler(401, "Ihr Zugang zum Fragebogen ist abgelaufen. Bitte geben Sie Versichertennummer und PIN erneut ein.", null,
                "EINMAL_ZUGANG_ABGELAUFEN");
        if (token == null || token.isBlank() || token.length() > 100) throw abgelaufen;
        String hash = EinmalPin.sha256(token.trim());
        String id = jdbc.sql("select einmalformular_id from einmal_zugang where token_hash = ? and ablauf > ?").params(hash, Timestamp.from(zeit.echt()))
                .query(String.class).optional().orElseThrow(() -> abgelaufen);
        Eintrag e = nachId(id).orElseThrow(() -> abgelaufen);
        nachholen(e.benutzerId());
        e = nachId(id).orElseThrow(() -> abgelaufen);
        if (!OFFEN.contains(e.status())) {
            jdbc.sql("delete from einmal_zugang where token_hash = ?").param(hash).update();
            throw abgelaufen;
        }
        jdbc.sql("update einmal_zugang set ablauf = ? where token_hash = ?").params(Timestamp.from(zeit.echt().plus(Duration.ofMinutes(ZUGANG_MINUTEN))), hash).update();
        return e;
    }

    public void abmelden(String token) {
        if (token != null) jdbc.sql("delete from einmal_zugang where token_hash = ?").param(EinmalPin.sha256(token.trim())).update();
    }

    // ------------------------------------------------------------------ Ansicht, Zwischenspeichern, Absenden

    /** Kontext für Bedingungen und Vorbelegung (Formularkontext der Person) */
    private JsonNode formularKontext(Benutzer b) {
        return familienkontext.formular(b);
    }

    public Map<String, Object> ansicht(Eintrag e) {
        Benutzer b = benutzer.nachId(e.benutzerId()).orElseThrow();
        JsonNode def = definition(e.typ());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kennung", e.kennung());
        m.put("typ", e.typ());
        m.put("titel", def.path("titel").asString());
        m.put("anlass", e.anlass());
        m.put("frist", e.gueltigBis().toString());
        m.put("status", e.status());
        m.put("folge", folgeText(def));
        m.put("name", b.vollerName());
        m.put("daten", e.daten() == null ? vorbelegung(e, b) : json.readTree(e.daten()));
        m.put("kontext", formularKontext(b));
        m.put("hatKonto", "AKTIV".equals(b.konto));
        return m;
    }

    /** Formularbeschreibung (JSON Schema, UI Schema) für den Assistenten – nur mit Angaben der Person selbst */
    public ObjectNode beschreibung(Eintrag e) {
        Benutzer b = benutzer.nachId(e.benutzerId()).orElseThrow();
        List<Formularpruefung.Option> angehoerige = familie.aktive(b.id).stream()
                .map(f -> new Formularpruefung.Option(f.path("id").asString(), f.path("vorname").asString() + " " + f.path("nachname").asString())).toList();
        List<Formularpruefung.Option> personen = new java.util.ArrayList<>();
        personen.add(new Formularpruefung.Option("SELBST", b.vorname + " " + b.nachname + " (ich)"));
        personen.addAll(angehoerige);
        var kontext = new de.vitaplus.formulare.Formularbeschreibung.Auswahlkontext(personen, angehoerige, List.of(), formularKontext(b));
        ObjectNode o = new de.vitaplus.formulare.Formularbeschreibung(zeit.heute(), kontext).beschreiben(definition(e.typ()));
        // Kein Zwischenspeichern im Browser-Speicher des Assistenten: Zwischenstände liegen beim Einmalformular
        o.put("entwurfErlaubt", false);
        // Für die Eingangsbestätigung: nur Angaben, die ohnehin im Brief stehen
        ObjectNode a = o.putObject("antragsteller");
        a.put("name", b.vollerName());
        a.put("versichertennummer", b.versichertennummer);
        a.put("anschrift", anschrift(b).substring(Math.min(anschrift(b).length(), b.vollerName().length() + 2)));
        a.put("geburtsdatum", "");
        a.put("vorgangskennung", e.kennung());
        return o;
    }

    /** Vorabprüfung eines Schritts (formal, alle Felder bis einschließlich des Schritts) */
    public Map<String, Object> pruefung(Eintrag e, JsonNode body) {
        Benutzer b = benutzer.nachId(e.benutzerId()).orElseThrow();
        JsonNode def = definition(e.typ());
        JsonNode roh = body == null ? null : body.get("daten");
        ObjectNode daten = roh != null && roh.isObject() ? (ObjectNode) roh : json.createObjectNode();
        int letzter = def.path("schritte").size() - 1;
        int schritt = body == null || !body.path("schritt").isNumber() ? letzter : Math.max(0, Math.min(body.path("schritt").asInt(), letzter));
        JsonNode kontext = formularKontext(b);
        List<Formularpruefung.FeldFehler> fehler = new java.util.ArrayList<>();
        for (int i = 0; i <= schritt; i++) fehler.addAll(Formularpruefung.pruefeFormular(def, daten, i, zeit.heute(), kontext));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("gueltig", fehler.isEmpty());
        m.put("fehler", fehler);
        m.put("hinweise", List.of());
        return m;
    }

    /** Startwerte, solange nichts gespeichert ist: Vorbelegung beim Anstoßen, bei der Bestandsprüfung die familienversicherten Angehörigen */
    private ObjectNode vorbelegung(Eintrag e, Benutzer b) {
        ObjectNode d = e.kontext() == null ? json.createObjectNode() : (ObjectNode) json.readTree(e.kontext());
        if ("BESTANDSPRUEFUNG_FAMILIE".equals(e.typ()) && !d.has("angehoerige")) {
            ArrayNode l = d.putArray("angehoerige");
            for (ObjectNode f : familie.aktive(b.id)) l.addObject().put("angehoeriger", f.path("id").asString());
        }
        return d;
    }

    public void zwischenspeichern(Eintrag e, JsonNode daten) {
        if (daten == null || !daten.isObject()) throw new ApiFehler(400, "Keine Angaben übermittelt.");
        String s = json.writeValueAsString(daten);
        if (s.length() > MAX_DATEN_ZEICHEN) throw new ApiFehler(413, "Die Angaben sind zu umfangreich.");
        jdbc.sql("update einmalformular set daten = ?, status = 'ZWISCHENGESPEICHERT' where id = ?").params(s, e.id()).update();
    }

    public record Eingang(String vorgangId, String vorgangsnummer, String eingang, String titel, JsonNode daten) {
    }

    /**
     * Hochgeladene Dateien der Dateifelder übernehmen: nur Dateien ohne Eigentümer (Upload ohne Konto) oder der Person selbst –
     * nie Dateien anderer Personen. Dateien ohne Eigentümer gehören danach der Person.
     */
    private ArrayNode dateienUebernehmen(JsonNode def, ObjectNode daten, Benutzer b) {
        ArrayNode alle = json.createArrayNode();
        for (JsonNode feld : Formularkatalog.alleFelder(def)) {
            if (!"datei".equals(feld.path("typ").asString())) continue;
            String name = feld.path("name").asString();
            for (JsonNode d : daten.path(name)) {
                String id = d.path("id").asString("");
                String eigentuemer = jdbc.sql("select coalesce(benutzer_id, '') from datei where id = ?").param(id).query(String.class).optional()
                        .orElseThrow(() -> new ApiFehler(400, "Eine Datei liegt uns nicht vor. Bitte laden Sie sie erneut hoch.", name, "DATEI_UNBEKANNT"));
                if (!eigentuemer.isEmpty() && !eigentuemer.equals(b.id)) {
                    throw new ApiFehler(400, "Eine Datei liegt uns nicht vor. Bitte laden Sie sie erneut hoch.", name, "DATEI_UNBEKANNT");
                }
                if (eigentuemer.isEmpty()) jdbc.sql("update datei set benutzer_id = ? where id = ? and benutzer_id is null").params(b.id, id).update();
                alle.add(json.createObjectNode().put("id", id).put("feld", name));
            }
        }
        return vorgaenge.anhaengePruefen(alle, false, 10);
    }

    /** Personenfelder (auch in Listen) dürfen nur die Person selbst oder ihre eigenen familienversicherten Angehörigen nennen */
    private void personenPruefen(JsonNode felder, JsonNode daten, java.util.Set<String> erlaubt) {
        for (JsonNode feld : felder) {
            String name = feld.path("name").asString();
            String typ = feld.path("typ").asString();
            JsonNode wert = daten.path(name);
            if (("person".equals(typ) || "kind".equals(typ)) && wert.isString() && !wert.asString().isEmpty()) {
                boolean ok = erlaubt.contains(wert.asString()) && ("person".equals(typ) || !"SELBST".equals(wert.asString()));
                if (!ok) throw new ApiFehler(400, "Bitte wählen Sie eine Person aus der Liste.", name, "VALIDIERUNG");
            }
            if ("liste".equals(typ) && wert.isArray()) for (JsonNode eintrag : wert) personenPruefen(feld.path("unterfelder"), eintrag, erlaubt);
            if ("gruppe".equals(typ) && wert.isObject()) personenPruefen(feld.path("unterfelder"), wert, erlaubt);
        }
    }

    /** Antworten prüfen, als Vorgang anlegen und das Einmalformular schließen (PIN und Zugänge ungültig) */
    public Eingang absenden(Eintrag e, JsonNode roh, String weg, String geraet) {
        Benutzer b = benutzer.nachId(e.benutzerId()).orElseThrow();
        JsonNode def = definition(e.typ());
        ObjectNode daten = roh != null && roh.isObject() ? (ObjectNode) roh : json.createObjectNode();
        JsonNode kontext = formularKontext(b);
        List<Formularpruefung.FeldFehler> fehler = Formularpruefung.pruefeFormular(def, daten, null, zeit.heute(), kontext);
        if (!fehler.isEmpty()) throw new ApiFehler(400, fehler.getFirst().meldung(), fehler.getFirst().feld(), "VALIDIERUNG", fehler);
        ObjectNode bereinigt = Formularpruefung.bereinige(def, daten, json.createObjectNode(), zeit.heute(), kontext);
        java.util.Set<String> erlaubt = new java.util.HashSet<>(List.of("SELBST"));
        familie.aktive(b.id).forEach(f -> erlaubt.add(f.path("id").asString()));
        for (JsonNode schritt : def.path("schritte")) personenPruefen(schritt.path("felder"), bereinigt, erlaubt);
        bereinigt.put("einmalformular", e.kennung());
        ArrayNode anhaenge = dateienUebernehmen(def, bereinigt, b);
        ObjectNode v = vorgaenge.neu(b, e.typ(), def.path("kurz").asString(), bereinigt, anhaenge, null);
        v.put("zustaendig", def.path("zustaendig").asString());
        vorgaenge.statusSetzen(v, "EINGEREICHT", "BRIEF".equals(weg) ? "Fragebogen mit Brief-PIN beantwortet" : "Fragebogen im Online-Konto beantwortet", b.vollerName());
        vorgaenge.eingangErfassen(v);
        // Fachliche Auswertung: sofort erledigt oder Prüfung durch das Team (keine automatische Entscheidung)
        Fragebogenauswertung.Auswertung a = auswertung.absenden(b, e.typ(), bereinigt, v);
        ((ObjectNode) v.path("daten")).set("auswertung", a.ergebnis());
        ObjectNode p = v.path("verarbeitung").isObject() ? (ObjectNode) v.path("verarbeitung") : v.putObject("verarbeitung");
        p.put("manuell", true);
        if (a.status() != null) {
            vorgaenge.statusSetzen(v, a.status(), a.statusText(), "Automatische Prüfung");
            v.put("bescheidAm", zeit.heute().toString());
        }
        vorgangRepo.speichern(v);
        versand.versenden(Versand.Kanal.BRIEF, anschrift(b), "Ihre Antwort: " + def.path("titel").asString(), anrede(b) + ",\n\n" + a.brief()
                + "\n\nVorgangsnummer: " + v.path("vorgangsnummer").asString() + "\n\nMit freundlichen Grüßen\nIhre VitaPlus", null, b.id, true);
        // Anschlussversicherung: Beitrag nach den Einnahmen – Einkommensanfrage gleich mitschicken
        if ("STATUSKLAERUNG".equals(e.typ()) && "ANSCHLUSSVERSICHERUNG".equals(a.ergebnis().path("ergebnis").asString())) {
            try {
                anstossen(b, "EINKOMMENSANFRAGE", "Ihre Versicherung setzt sich als freiwillige Mitgliedschaft fort. Bitte teilen Sie uns Ihre Einnahmen mit.",
                        "Mitgliedschaft & Beiträge");
            } catch (ApiFehler bereitsOffen) {
                // Es ist schon eine Einkommensanfrage unterwegs
            }
        }
        jdbc.sql("update einmalformular set status = 'ABGESENDET', pin_hash = null, daten = ?, vorgang_id = ?, abgesendet = ?, weg = ? where id = ?")
                .params(json.writeValueAsString(bereinigt), v.path("id").asString(), Timestamp.from(zeit.jetzt()), weg, e.id()).update();
        jdbc.sql("delete from einmal_zugang where einmalformular_id = ?").param(e.id()).update();
        protokoll.eintragen(b.id, null, "EINMALFORMULAR_ABGESENDET", e.kennung() + " beantwortet (" + ("BRIEF".equals(weg) ? "Brief-PIN" : "Online-Konto") + ")",
                geraet, Stufe.INFO);
        return new Eingang(v.path("id").asString(), v.path("vorgangsnummer").asString(), zeit.jetztIso(), def.path("titel").asString(), bereinigt);
    }

    // ------------------------------------------------------------------ Sachbearbeitung

    public void sperren(Eintrag e, String status, String von) {
        if (!OFFEN.contains(e.status())) throw new ApiFehler(409, "Dieser Fragebogen ist nicht mehr offen.");
        jdbc.sql("update einmalformular set status = ?, pin_hash = null where id = ?").params(status, e.id()).update();
        jdbc.sql("delete from einmal_zugang where einmalformular_id = ?").param(e.id()).update();
        protokoll.eintragen(e.benutzerId(), null, "GESPERRT".equals(status) ? "EINMALFORMULAR_GESPERRT" : "EINMALFORMULAR_WIDERRUFEN",
                e.kennung() + ("GESPERRT".equals(status) ? " gesperrt" : " widerrufen") + " durch " + von, null, Stufe.INFO);
    }
}
