package de.vitaplus.anmeldung;


import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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
     * @param verfahren beim zweiten Faktor: {@code AUTHENTICATOR_APP}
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
    private final org.springframework.beans.factory.ObjectProvider<de.vitaplus.familie.Familienfristen> fristen;
    private final org.springframework.beans.factory.ObjectProvider<de.vitaplus.krankengeld.Krankengeldfaelle> krankengeld;
    private final org.springframework.beans.factory.ObjectProvider<de.vitaplus.versicherung.FreiwilligeVersicherung> freiwillig;
    private final JdbcClient jdbc;
    private final org.springframework.beans.factory.ObjectProvider<de.vitaplus.ausweis.Identitaetsanbieter> identitaet;
    private final Zeit zeit;
    private final VitaPlusEigenschaften eigenschaften;
    /** Vergleichswert für unbekannte Kennungen (siehe {@link #login}). */
    private final String platzhalterHash;

    public AnmeldungService(BenutzerRepository benutzer, SitzungRepository sitzungen, Systemzustand system, PasswordEncoder passwoerter,
                            Protokoll protokoll, Benachrichtigungen benachrichtigungen, ZweiterFaktor zweiterFaktor, JdbcClient jdbc, Zeit zeit,
                            VitaPlusEigenschaften eigenschaften, org.springframework.beans.factory.ObjectProvider<de.vitaplus.familie.Familienfristen> fristen,
                            org.springframework.beans.factory.ObjectProvider<de.vitaplus.krankengeld.Krankengeldfaelle> krankengeld,
                            org.springframework.beans.factory.ObjectProvider<de.vitaplus.versicherung.FreiwilligeVersicherung> freiwillig,
                            org.springframework.beans.factory.ObjectProvider<de.vitaplus.ausweis.Identitaetsanbieter> identitaet) {
        this.identitaet = identitaet;
        this.fristen = fristen;
        this.krankengeld = krankengeld;
        this.freiwillig = freiwillig;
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
        if ("NICHT_AKTIVIERT".equals(b.konto)) {
            throw new ApiFehler(423, "Bitte aktivieren Sie Ihren Zugang zuerst mit dem Aktivierungscode aus unserem Brief.", null, "NICHT_AKTIVIERT");
        }
        if ("SELBST_GESPERRT".equals(b.konto)) {
            throw new ApiFehler(423, "Sie haben Ihren Zugang selbst gesperrt. Zum Entsperren setzen Sie Ihr Passwort zurück oder wenden sich an den Kundenservice.",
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
                benutzer.speichern(b);
                protokoll.eintragen(b.id, null, "KONTO_GESPERRT", "Automatische Sperre nach " + max + " Fehlversuchen", geraet, Stufe.KRITISCH);
                throw new ApiFehler(423, "Ihr Zugang wurde nach " + max + " fehlgeschlagenen Anmeldeversuchen gesperrt.", null, "GESPERRT");
            }
            benutzer.speichern(b);
            int rest = max - b.fehlversuche;
            throw new ApiFehler(401, UNBEKANNT + " Noch " + rest + " Versuch" + (rest == 1 ? "" : "e") + ".", null, "LOGIN_FEHLER");
        }
        // Fehlversuche erst nach vollständiger Anmeldung zurücksetzen – sonst ließe sich der Code durch erneutes
        // Anmelden mit dem (bekannten) Passwort beliebig oft durchprobieren
        if (ZweiterFaktor.aktiv(b)) {
            Sitzung s = sitzungen.erstellen(b.id, true, CODE_MINUTEN, geraet);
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
            s.codeFehlversuche++;
            if (s.codeFehlversuche >= 3) {
                sitzungen.entfernen(s.token);
                protokoll.eintragen(b.id, null, "ZWEI_FAKTOR_FEHLGESCHLAGEN", "Code dreimal falsch eingegeben", s.geraet, Stufe.WARNUNG);
                // Jede verbrauchte Code-Abfrage zählt als Fehlversuch des Kontos: nach wenigen Runden ist der Zugang gesperrt
                int max = eigenschaften.maxLoginFehlversuche();
                b.fehlversuche++;
                if (b.fehlversuche >= max) {
                    b.gesperrt = true;
                    protokoll.eintragen(b.id, null, "KONTO_GESPERRT", "Automatische Sperre nach wiederholt falschem Code", s.geraet, Stufe.KRITISCH);
                }
                benutzer.speichern(b);
                throw new ApiFehler(401, "Der Code wurde zu oft falsch eingegeben. Bitte melden Sie sich erneut an.", null, "SITZUNG_ABGELAUFEN");
            }
            sitzungen.aktualisieren(s);
            throw new ApiFehler(400, "Der Code ist nicht korrekt. Bitte geben Sie den aktuellen Code aus Ihrer Authenticator-App ein.", "code");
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
        return abschliessen(b, "Passwort + Authenticator-App", geraet);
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
        Benutzer b = benutzer.nachId(id.benutzerId()).filter(Benutzer::istVersicherter)
                .orElseThrow(() -> new ApiFehler(401, "Zu diesem Ausweis gibt es keinen Online-Zugang.", null, "LOGIN_FEHLER"));
        String verfahren = "ANMELDUNG_GESUNDHEITSID".equals(zweck) ? "GESUNDHEITSID" : "EID";
        if ("GESUNDHEITSID".equals(verfahren)) {
            String gid = jdbc.sql("select gesundheits_id from epa_akte where benutzer_id = ?").param(b.id).query(String.class).optional().orElse(null);
            if (!"AKTIV".equals(gid)) throw new ApiFehler(409, "Für Sie ist noch keine GesundheitsID eingerichtet.", null, "KEINE_GESUNDHEITSID");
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
        // Fristen der Familienversicherung nachholen (Anfragen, Ende ohne Nachweis, Bestandsprüfung)
        fristen.ifAvailable(f -> f.nachholen(b));
        // Fällige Krankengeldzahlungen nachholen
        krankengeld.ifAvailable(f -> f.nachholen(b));
        freiwillig.ifAvailable(f -> f.nachholen(b));
        if (b.istVersicherter() && !b.bekannteGeraete.contains(s.geraet)) {
            b.bekannteGeraete.add(s.geraet);
            if (b.bekannteGeraete.size() > 1) {
                protokoll.eintragen(b.id, b.id, "NEUES_GERAET", "Anmeldung von neuem Gerät: " + s.geraet, s.geraet, Stufe.WARNUNG);
                benachrichtigungen.benachrichtigen(b, "SICHERHEIT", "Anmeldung von einem neuen Gerät",
                        s.geraet + " – waren Sie das nicht? Ändern Sie sofort Ihr Passwort.", "/einstellungen/sicherheit");
            }
        }
        String vorher = b.letzterLogin;
        b.letzterLogin = zeit.jetztIso();
        benutzer.speichern(b);
        return new Anmeldeergebnis(false, s.roh, b.alsAntwort(), vorher, null, null);
    }


}
