package de.vitaplus.anmeldung.internal;


import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import de.vitaplus.anmeldung.ZweiterFaktor;
import de.vitaplus.anmeldung.Angemeldet;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Eingabe;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.VitaPlusEigenschaften;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.Benachrichtigungen;
import de.vitaplus.kommunikation.Protokoll;
import de.vitaplus.kommunikation.Protokoll.Stufe;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Sitzung;
import de.vitaplus.zugang.SitzungRepository;
import de.vitaplus.zugang.Systemzustand;
import tools.jackson.databind.node.ObjectNode;

/**
 * Anmeldung mit Passwort, Code aus der Authenticator-App (zweiter Faktor) oder externer Identität. Fehlversuche und Sperren bleiben auch bei
 * einer Fehlerantwort gespeichert, deshalb kein Rollback bei {@link ApiFehler}.
 */
@Service
@Transactional(noRollbackFor = ApiFehler.class)
public class AnmeldungService {

    /**
     * @param verfahren beim zweiten Faktor: {@code AUTHENTICATOR_APP} oder {@code SMS} (Code per SMS verschickt, App-Code gilt ebenso)
     */
    public record Anmeldeergebnis(boolean zweiFaktorErforderlich, String token, ObjectNode benutzer, String letzterLogin, String ziel, String verfahren) {
    }

    private static final String UNBEKANNT = "Die Kombination aus Benutzerkennung und Passwort ist nicht bekannt.";
    private static final int CODE_MINUTEN = 5;

    private final BenutzerRepository benutzer;
    private final SitzungRepository sitzungen;
    private final Systemzustand system;
    private final PasswordEncoder passwoerter;
    private final Protokoll protokoll;
    private final Benachrichtigungen benachrichtigungen;
    private final ZweiterFaktor zweiterFaktor;
    private final ApplicationEventPublisher ereignisse;
    private final java.util.List<de.vitaplus.anmeldung.GesundheitsIdPruefung> gesundheitsId;
    private final JdbcClient jdbc;
    private final org.springframework.beans.factory.ObjectProvider<de.vitaplus.kommunikation.Versand> versand;
    private final org.springframework.beans.factory.ObjectProvider<de.vitaplus.ausweis.Identitaetsanbieter> identitaet;
    private final Zeit zeit;
    private final VitaPlusEigenschaften eigenschaften;
    /** Vergleichswert für unbekannte Kennungen (siehe {@link #login}). */
    private final String platzhalterHash;

    public AnmeldungService(BenutzerRepository benutzer, SitzungRepository sitzungen, Systemzustand system, PasswordEncoder passwoerter,
                            Protokoll protokoll, Benachrichtigungen benachrichtigungen, ZweiterFaktor zweiterFaktor, JdbcClient jdbc, Zeit zeit,
                            VitaPlusEigenschaften eigenschaften, ApplicationEventPublisher ereignisse,
                            java.util.List<de.vitaplus.anmeldung.GesundheitsIdPruefung> gesundheitsId,
                            org.springframework.beans.factory.ObjectProvider<de.vitaplus.ausweis.Identitaetsanbieter> identitaet,
                            org.springframework.beans.factory.ObjectProvider<de.vitaplus.kommunikation.Versand> versand) {
        this.identitaet = identitaet;
        this.versand = versand;
        this.ereignisse = ereignisse;
        this.gesundheitsId = gesundheitsId;
        this.benutzer = benutzer;
        this.sitzungen = sitzungen;
        this.system = system;
        this.passwoerter = passwoerter;
        this.protokoll = protokoll;
        this.benachrichtigungen = benachrichtigungen;
        this.zweiterFaktor = zweiterFaktor;
        this.jdbc = jdbc;
        this.zeit = zeit;
        this.eigenschaften = eigenschaften;
        this.platzhalterHash = passwoerter.encode(Ids.zufall(24));
    }

    public Anmeldeergebnis login(Eingabe e, String geraet) {
        String kennung = e.pflicht("kennung");
        String passwort = e.pflicht("passwort");
        Benutzer b = benutzer.nachKennung(kennung).filter(x -> !"GELOESCHT".equals(x.konto)).orElse(null);
        if (b == null) {
            // Gleich lange Antwortzeit wie bei bekannter Kennung, damit sich Konten nicht über die Laufzeit erkennen lassen
            passwoerter.matches(passwort, platzhalterHash);
            throw new ApiFehler(401, UNBEKANNT, null, "LOGIN_FEHLER");
        }
        Systemzustand.Zustand z = system.lesen();
        if (z.wartungsmodus() && b.istVersicherter()) throw new ApiFehler(503, z.wartungstext(), null, "WARTUNG");
        if ("NICHT_AKTIVIERT".equals(b.konto) && b.istExtern()) {
            throw new ApiFehler(423, "Bitte bestätigen Sie zuerst Ihre E-Mail-Adresse bzw. nehmen Sie die Einladung über den Link in unserer E-Mail an.", null,
                    "NICHT_AKTIVIERT");
        }
        if ("NICHT_AKTIVIERT".equals(b.konto)) {
            throw new ApiFehler(423, "Bitte aktivieren Sie Ihren Zugang zuerst mit dem Aktivierungscode aus unserem Brief.", null, "NICHT_AKTIVIERT");
        }
        if ("SELBST_GESPERRT".equals(b.konto)) {
            throw new ApiFehler(423, "Sie haben Ihren Zugang selbst gesperrt. Zum Entsperren setzen Sie Ihr Passwort zurück oder wenden sich an den Kundenservice.",
                    null, "GESPERRT");
        }
        if (b.gesperrt && b.istExtern()) {
            throw new ApiFehler(423, b.profil.path("portal").has("gesperrtDurch") ? "Ihr Zugang zum Partnerportal ist gesperrt. Bitte wenden Sie sich an Ihre "
                    + "Partnerbetreuung bzw. Ihr Partnerunternehmen." : "Ihr Zugang ist nach mehreren Fehlversuchen gesperrt. Über „Passwort vergessen“ entsperren Sie ihn.",
                    null, "GESPERRT");
        }
        if (b.gesperrt) {
            throw new ApiFehler(423, "Ihr Zugang ist gesperrt. Setzen Sie Ihr Passwort zurück oder wenden Sie sich an unseren Kundenservice.", null, "GESPERRT");
        }
        if (!passwoerter.matches(passwort, b.passwortHash)) {
            int max = eigenschaften.maxLoginFehlversuche();
            b.fehlversuche++;
            protokoll.eintragen(b.id, null, "ANMELDUNG_FEHLGESCHLAGEN", "Falsches Passwort (Versuch " + b.fehlversuche + ")", geraet, Stufe.WARNUNG);
            if (b.fehlversuche >= max) {
                b.gesperrt = true;
                String zustellung = entsperrcodeSenden(b);
                benutzer.speichern(b);
                protokoll.eintragen(b.id, null, "KONTO_GESPERRT", "Automatische Sperre nach " + max + " Fehlversuchen", geraet, Stufe.KRITISCH);
                throw b.istExtern() ? new ApiFehler(423, "Ihr Zugang wurde nach " + max + " fehlgeschlagenen Anmeldeversuchen gesperrt. Über „Passwort vergessen“ "
                        + "im Partnerportal entsperren Sie ihn.", null, "GESPERRT") : new ApiFehler(423, "Ihr Zugang wurde nach " + max + " fehlgeschlagenen Anmeldeversuchen gesperrt. Zum Entsperren schicken wir Ihnen einen Code per Brief"
                        + (zustellung == null ? "" : " (Zustellung voraussichtlich am " + zustellung + ")")
                        + ". Sie können den Zugang auch über „Passwort vergessen“ oder mit Ihrem Online-Ausweis entsperren.", null, "GESPERRT");
            }
            benutzer.speichern(b);
            // Dieselbe Meldung wie bei unbekannter Kennung – keine Restversuche, sonst verriete die Antwort, dass das Konto existiert
            throw new ApiFehler(401, UNBEKANNT, null, "LOGIN_FEHLER");
        }
        einstiegPruefen(b, e.text("einstieg"));
        // Fehlversuche erst nach vollständiger Anmeldung zurücksetzen – sonst ließe sich der Code durch erneutes
        // Anmelden mit dem (bekannten) Passwort beliebig oft durchprobieren
        if (ZweiterFaktor.aktiv(b)) {
            Sitzung s = sitzungen.erstellen(b.id, true, CODE_MINUTEN, geraet);
            if (ZweiterFaktor.smsAktiv(b)) {
                // Zusätzlich zur App: Code per SMS an die hinterlegte Mobilnummer (in der Demo: Postausgang)
                String code = zweiterFaktor.smsCode(b);
                benutzer.speichern(b);
                versand.ifAvailable(v -> v.versenden(de.vitaplus.kommunikation.Versand.Kanal.SMS, b.profilText("mobil"), "VitaPlus-Sicherheitscode",
                        "Ihr VitaPlus-Sicherheitscode lautet " + code + ". Er gilt " + ZweiterFaktor.SMS_MINUTEN
                                + " Minuten. Geben Sie ihn niemals am Telefon weiter – wir fragen nie danach.", null, b.id, true));
                return new Anmeldeergebnis(true, s.roh, null, null, null, "SMS");
            }
            return new Anmeldeergebnis(true, s.roh, null, null, null, "AUTHENTICATOR_APP");
        }
        return abschliessen(b, "Passwort", geraet);
    }

    /** Zweiter Schritt: Code aus der Authenticator-App oder ein Wiederherstellungscode. */
    public Anmeldeergebnis zweiFaktor(Eingabe e, String geraet) {
        Sitzung s = sitzungen.finden(e.text("token")).filter(x -> x.vorlaeufig)
                .orElseThrow(() -> new ApiFehler(401, "Die Sitzung ist abgelaufen. Bitte melden Sie sich erneut an.", null, "SITZUNG_ABGELAUFEN"));
        Benutzer b = benutzer.nachId(s.benutzerId).filter(x -> !x.gesperrt).orElseThrow(() -> {
            sitzungen.entfernen(s.token);
            return new ApiFehler(423, "Ihr Zugang ist gesperrt. Setzen Sie Ihr Passwort zurück oder wenden Sie sich an unseren Kundenservice.", null, "GESPERRT");
        });
        ZweiterFaktor.Ergebnis ergebnis = zweiterFaktor.pruefen(b, e.getrimmt("code"));
        if (ergebnis == ZweiterFaktor.Ergebnis.FALSCH) {
            // Jeder falsche Code zählt als Fehlversuch des Kontos (gemeinsamer Zähler mit falschen Passwörtern)
            int max = eigenschaften.maxLoginFehlversuche();
            b.fehlversuche++;
            s.codeFehlversuche++;
            protokoll.eintragen(b.id, null, "ZWEI_FAKTOR_FEHLGESCHLAGEN", "Falscher Code (Fehlversuch " + b.fehlversuche + ")", s.geraet, Stufe.WARNUNG);
            if (b.fehlversuche >= max) {
                b.gesperrt = true;
                String zustellung = entsperrcodeSenden(b);
                benutzer.speichern(b);
                sitzungen.entfernen(s.token);
                protokoll.eintragen(b.id, null, "KONTO_GESPERRT", "Automatische Sperre nach " + max + " Fehlversuchen", s.geraet, Stufe.KRITISCH);
                throw b.istExtern() ? new ApiFehler(423, "Ihr Zugang wurde nach " + max + " fehlgeschlagenen Anmeldeversuchen gesperrt. Über „Passwort vergessen“ "
                        + "im Partnerportal entsperren Sie ihn.", null, "GESPERRT") : new ApiFehler(423, "Ihr Zugang wurde nach " + max + " fehlgeschlagenen Anmeldeversuchen gesperrt. Zum Entsperren schicken wir Ihnen einen Code per Brief"
                        + (zustellung == null ? "" : " (Zustellung voraussichtlich am " + zustellung + ")")
                        + ". Sie können den Zugang auch über „Passwort vergessen“ oder mit Ihrem Online-Ausweis entsperren.", null, "GESPERRT");
            }
            benutzer.speichern(b);
            if (s.codeFehlversuche >= 3) {
                sitzungen.entfernen(s.token);
                throw new ApiFehler(401, "Der Code wurde zu oft falsch eingegeben. Bitte melden Sie sich erneut an.", null, "SITZUNG_ABGELAUFEN");
            }
            sitzungen.aktualisieren(s);
            throw new ApiFehler(400, ZweiterFaktor.smsAktiv(b) ? "Der Code ist nicht korrekt. Bitte geben Sie den Code aus der SMS oder aus Ihrer Authenticator-App ein."
                    : "Der Code ist nicht korrekt. Bitte geben Sie den aktuellen Code aus Ihrer Authenticator-App ein.", "code");
        }
        sitzungen.entfernen(s.token);
        if (ergebnis == ZweiterFaktor.Ergebnis.WIEDERHERSTELLUNGSCODE) {
            protokoll.eintragen(b.id, b.id, "WIEDERHERSTELLUNGSCODE", "Anmeldung mit Wiederherstellungscode (noch " + b.wiederherstellungscodes.size() + " übrig)",
                    s.geraet, Stufe.WARNUNG);
            benachrichtigungen.benachrichtigen(b, "SICHERHEIT", "Anmeldung mit Wiederherstellungscode",
                    "Noch " + b.wiederherstellungscodes.size() + " Codes übrig. Haben Sie Ihr Smartphone verloren? Richten Sie die Authenticator-App neu ein.",
                    "/einstellungen/sicherheit");
            return abschliessen(b, "Passwort + Wiederherstellungscode", geraet);
        }
        if (ergebnis == ZweiterFaktor.Ergebnis.SMS) return abschliessen(b, "Passwort + SMS-Code", geraet);
        return abschliessen(b, "Passwort + Authenticator-App", geraet);
    }

    /** Anmeldung mit Passkey (Besitz und Nutzerverifikation am Gerät – gilt als starke Anmeldung ohne zweiten Faktor) */
    public Anmeldeergebnis mitPasskey(String benutzerId, String einstieg, String geraet) {
        Benutzer b = benutzer.nachId(benutzerId).orElseThrow(() -> new ApiFehler(401, "Dieser Passkey ist bei uns nicht (mehr) hinterlegt.", null, "PASSKEY_UNBEKANNT"));
        if (b.gesperrt || !"AKTIV".equals(b.konto)) {
            throw new ApiFehler(423, "Ihr Zugang ist gesperrt. Entsperren Sie ihn mit dem Brief-Code, über „Passwort vergessen“ oder mit dem Online-Ausweis.", null, "GESPERRT");
        }
        einstiegPruefen(b, einstieg);
        return abschliessen(b, "Passkey", geraet);
    }

    /**
     * Jede Anwendung hat ihre eigene Anmeldung: die Online-Geschäftsstelle (Versicherte, Sachbearbeitung, Administration),
     * VitaSale (interne Rollen des Vertriebs und Kundenservice) und das Partnerportal (externe Konten). Nennt die Anfrage
     * ihren Einstieg, werden Konten der anderen Anwendungen abgewiesen – erst nach korrektem Passwort, damit die Antwort
     * nichts über fremde Konten verrät.
     */
    static void einstiegPruefen(Benutzer b, String einstieg) {
        if (einstieg == null || einstieg.isBlank()) return;
        boolean passt = switch (einstieg) {
            case "GESCHAEFTSSTELLE" -> b.istVersicherter() || Benutzer.GESCHAEFTSSTELLE_ROLLEN.contains(b.rolle);
            case "VITASALE" -> b.istVitasale();
            case "PARTNERPORTAL" -> b.istExtern();
            default -> throw new ApiFehler(400, "Unbekannter Einstieg", "einstieg");
        };
        if (!passt) {
            throw new ApiFehler(403, switch (einstieg) {
                case "VITASALE" -> "Mit diesem Zugang ist keine Anmeldung in VitaSale möglich.";
                case "PARTNERPORTAL" -> "Mit diesem Zugang ist keine Anmeldung im Partnerportal möglich.";
                default -> "Mit diesem Zugang ist keine Anmeldung in der Online-Geschäftsstelle möglich.";
            }, null, "FALSCHER_EINSTIEG");
        }
    }

    // ------------------------------------------------------------------ Entsperrcode per Brief

    static final int ENTSPERRCODE_TAGE = 30;
    static final int ENTSPERRCODE_VERSUCHE = 5;
    private static final String CODE_ZEICHEN = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final java.security.SecureRandom ZUFALL = new java.security.SecureRandom();

    private static String hash(String s) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Entsperrcode erzeugen und per Brief an die Anschrift senden; liefert den voraussichtlichen Zustelltag (TT.MM.JJJJ) */
    String entsperrcodeSenden(Benutzer b) {
        if (!b.istVersicherter() || b.profil == null) return null;
        StringBuilder c = new StringBuilder();
        for (int i = 0; i < 8; i++) c.append(CODE_ZEICHEN.charAt(ZUFALL.nextInt(CODE_ZEICHEN.length())));
        String code = c.substring(0, 4) + "-" + c.substring(4);
        b.profil.putObject("entsperrung").put("hash", hash(code.replace("-", ""))).put("ablauf", zeit.heute().plusDays(ENTSPERRCODE_TAGE).toString()).put("versuche", 0);
        var adr = b.profil.path("adresse");
        String land = de.vitaplus.gemeinsam.Kalender.bundesland(b);
        java.time.LocalDate zustellung = de.vitaplus.gemeinsam.Kalender.plusWerktage(zeit.heute(), de.vitaplus.gemeinsam.Kalender.POSTLAUFZEIT_WERKTAGE, land);
        versand.ifAvailable(v -> v.versenden(de.vitaplus.kommunikation.Versand.Kanal.BRIEF, b.vollerName() + ", " + adr.path("strasse").asString("") + " "
                        + adr.path("hausnummer").asString("") + ", " + adr.path("plz").asString("") + " " + adr.path("ort").asString(""), "Ihr Entsperrcode für die Online-Geschäftsstelle",
                "Guten Tag " + b.vollerName() + ",\n\nIhr Zugang zur Online-Geschäftsstelle wurde nach mehreren falschen Passworteingaben gesperrt. Mit diesem Code "
                        + "entsperren Sie ihn unter „Anmelden“ → „Zugang mit Brief-Code entsperren“:\n\n    " + code + "\n\nDer Code gilt " + ENTSPERRCODE_TAGE
                        + " Tage. Haben Sie die Anmeldeversuche nicht selbst unternommen, ändern Sie nach dem Entsperren bitte Ihr Passwort.\n\nIhre VitaPlus",
                null, b.id, true));
        return de.vitaplus.gemeinsam.Datum.format(zustellung);
    }

    /** Zugang mit dem Code aus dem Brief entsperren */
    public java.util.Map<String, Object> entsperren(Eingabe e, String geraet) {
        String kennung = e.getrimmt("kennung"), code = e.getrimmt("code").toUpperCase().replaceAll("[^A-Z0-9]", "");
        ApiFehler ungueltig = new ApiFehler(400, "Der Code ist ungültig oder abgelaufen.", "code", "CODE_UNGUELTIG");
        Benutzer b = benutzer.nachKennung(kennung.toLowerCase()).filter(Benutzer::istVersicherter).orElseThrow(() -> ungueltig);
        var ent = b.profil.path("entsperrung");
        if (!b.gesperrt || !ent.isObject() || zeit.heute().isAfter(java.time.LocalDate.parse(ent.path("ablauf").asString()))) throw ungueltig;
        if (!hash(code).equals(ent.path("hash").asString())) {
            int versuche = ent.path("versuche").asInt(0) + 1;
            if (versuche >= ENTSPERRCODE_VERSUCHE) b.profil.remove("entsperrung");
            else ((tools.jackson.databind.node.ObjectNode) ent).put("versuche", versuche);
            benutzer.speichern(b);
            protokoll.eintragen(b.id, null, "ENTSPERRCODE_FALSCH", "Falscher Entsperrcode (Versuch " + versuche + ")", geraet, Stufe.WARNUNG);
            throw ungueltig;
        }
        b.gesperrt = false;
        b.fehlversuche = 0;
        b.profil.remove("entsperrung");
        benutzer.speichern(b);
        protokoll.eintragen(b.id, b.id, "KONTO_ENTSPERRT", "Entsperrung mit Brief-Code", geraet, Stufe.INFO);
        benachrichtigungen.benachrichtigen(b, "SICHERHEIT", "Zugang entsperrt", "Ihr Zugang wurde mit dem Brief-Code entsperrt.", "/einstellungen/sicherheit");
        return java.util.Map.of("ok", true);
    }

    /**
     * Frühere Anmeldung mit Versichertennummer und beliebiger PIN – ersetzt durch den Identitätsanbieter
     * ({@link #mitAusweis}). Außerhalb des Demo-Betriebs gibt es keinen Identitätsdienst.
     */
    public Anmeldeergebnis extern(Eingabe e, String geraet) {
        if (!eigenschaften.demo()) {
            throw new ApiFehler(503, "Die Anmeldung mit GesundheitsID oder Online-Ausweis ist derzeit nicht verfügbar. Bitte melden Sie sich mit E-Mail-Adresse und Passwort an.",
                    null, "VERFAHREN_NICHT_VERFUEGBAR");
        }
        throw new ApiFehler(410, "Bitte melden Sie sich über den Identitätsdienst mit Ihrem Online-Ausweis an.", null, "VERFAHREN_ERSETZT");
    }

    /**
     * Anmeldung mit bestätigter Identität aus dem (Demo-)Identitätsanbieter: einmaliger Code nach Ausweis und PIN. Gilt als
     * starke Anmeldung (ohne zweiten Faktor); mit GesundheitsID nur, wenn sie eingerichtet ist.
     */
    public Anmeldeergebnis mitAusweis(Eingabe e, String geraet) {
        if (!eigenschaften.demo()) {
            throw new ApiFehler(503, "Die Anmeldung mit GesundheitsID oder Online-Ausweis ist derzeit nicht verfügbar. Bitte melden Sie sich mit E-Mail-Adresse und Passwort an.",
                    null, "VERFAHREN_NICHT_VERFUEGBAR");
        }
        String zweck = "GESUNDHEITSID".equals(e.text("verfahren")) ? "ANMELDUNG_GESUNDHEITSID" : "ANMELDUNG_EID";
        de.vitaplus.ausweis.Identitaetsanbieter.Identitaet id = identitaet.getObject().einloesen(e.getrimmt("code"), zweck);
        Benutzer b = (id.benutzerId() == null ? java.util.Optional.<Benutzer>empty() : benutzer.nachId(id.benutzerId())).filter(Benutzer::istVersicherter)
                .orElseThrow(() -> new ApiFehler(401, "Zu diesem Ausweis gibt es keinen Online-Zugang. Bitte registrieren Sie sich zuerst.", null, "LOGIN_FEHLER"));
        String verfahren = "ANMELDUNG_GESUNDHEITSID".equals(zweck) ? "GESUNDHEITSID" : "EID";
        if ("GESUNDHEITSID".equals(verfahren)) {
            // Die GesundheitsID verwaltet das Modul konto (Patientenakte); es prüft über den Erweiterungspunkt
            if (gesundheitsId.stream().noneMatch(p -> p.aktiv(b.id))) throw new ApiFehler(409, "Für Sie ist noch keine GesundheitsID eingerichtet.", null, "KEINE_GESUNDHEITSID");
        }
        if (b.gesperrt) {
            b.gesperrt = false;
            b.fehlversuche = 0;
            benutzer.speichern(b);
            protokoll.eintragen(b.id, null, "KONTO_ENTSPERRT", "Entsperrung durch Identifizierung (" + verfahren + ")", null, Stufe.INFO);
        }
        if (!"AKTIV".equals(b.konto)) throw new ApiFehler(423, "Ihr Online-Zugang ist nicht aktiv.", null, "GESPERRT");
        return abschliessen(b, "EID".equals(verfahren) ? "Online-Ausweis" : "GesundheitsID", geraet);
    }

    public void logout(Anfragekontext k) {
        sitzungen.finden(k.token()).ifPresent(s -> protokoll.eintragen(s.benutzerId, s.benutzerId, "ABMELDUNG", "Abmeldung", s.geraet, Stufe.INFO));
        if (k.token() != null) sitzungen.entfernen(k.sitzungsschluessel());
    }

    private Anmeldeergebnis abschliessen(Benutzer b, String methode, String geraet) {
        Sitzung s = sitzungen.erstellen(b.id, false, eigenschaften.sitzungMinuten(), geraet);
        b.fehlversuche = 0;
        protokoll.eintragen(b.id, b.id, "ANMELDUNG", "Erfolgreiche Anmeldung (" + methode + ")", s.geraet, Stufe.INFO);
        // Fälliges nachholen: Fristen der Familienversicherung, Krankengeldzahlungen, Beitragskonto, Fragebögen (je in ihrem Modul)
        ereignisse.publishEvent(new Angemeldet(b));
        if (b.istVersicherter() && !b.bekannteGeraete.contains(s.geraet)) {
            b.bekannteGeraete.add(s.geraet);
            if (b.bekannteGeraete.size() > 1) {
                protokoll.eintragen(b.id, b.id, "NEUES_GERAET", "Anmeldung von neuem Gerät: " + s.geraet, s.geraet, Stufe.WARNUNG);
                benachrichtigungen.benachrichtigen(b, "SICHERHEIT", "Anmeldung von einem neuen Gerät",
                        s.geraet + " – waren Sie das nicht? Ändern Sie sofort Ihr Passwort.", "/einstellungen/sicherheit");
                // Hinweis-E-Mail unabhängig von den Benachrichtigungseinstellungen (Sicherheitsinformation)
                if (b.email != null && !b.email.endsWith(".invalid")) {
                    versand.ifAvailable(v -> v.versenden(de.vitaplus.kommunikation.Versand.Kanal.EMAIL, b.email, "Neue Anmeldung bei Ihrer VitaPlus",
                            "Guten Tag " + b.vollerName() + ",\n\nam " + de.vitaplus.gemeinsam.Datum.format(zeit.heute()) + " um "
                                    + zeit.jetztLokal().toLocalTime().withNano(0).withSecond(0) + " Uhr hat sich jemand von einem neuen Gerät angemeldet: " + s.geraet
                                    + " (Verfahren: " + methode + ").\n\nWaren Sie das? Dann ist nichts zu tun. Andernfalls ändern Sie bitte sofort Ihr Passwort "
                                    + "und melden Sie unter „Sicherheit“ alle anderen Geräte ab.\n\nIhre VitaPlus",
                            new de.vitaplus.kommunikation.Versand.Link("Sicherheitseinstellungen öffnen", "/einstellungen/sicherheit"), b.id, false));
                }
            }
        }
        String vorher = b.letzterLogin;
        b.letzterLogin = zeit.jetztIso();
        benutzer.speichern(b);
        return new Anmeldeergebnis(false, s.roh, b.alsAntwort(), vorher, null, null);
    }


}
