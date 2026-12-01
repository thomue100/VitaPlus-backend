package de.vitaplus.anmeldung;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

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
import de.vitaplus.kommunikation.Versand;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Sitzung;
import de.vitaplus.zugang.SitzungRepository;
import de.vitaplus.zugang.Systemzustand;
import tools.jackson.databind.node.ObjectNode;

/**
 * Anmeldung mit Passwort, SMS-Code (zweiter Faktor) oder externer Identität. Fehlversuche und Sperren bleiben auch bei
 * einer Fehlerantwort gespeichert, deshalb kein Rollback bei {@link ApiFehler}.
 */
@Service
@Transactional(noRollbackFor = ApiFehler.class)
public class AnmeldungService {

    public record Anmeldeergebnis(boolean zweiFaktorErforderlich, String token, ObjectNode benutzer, String letzterLogin, String ziel) {
    }

    private static final String UNBEKANNT = "Die Kombination aus Benutzerkennung und Passwort ist nicht bekannt.";
    private static final int CODE_MINUTEN = 5;

    private final BenutzerRepository benutzer;
    private final SitzungRepository sitzungen;
    private final Systemzustand system;
    private final PasswordEncoder passwoerter;
    private final Protokoll protokoll;
    private final Benachrichtigungen benachrichtigungen;
    private final Versand versand;
    private final JdbcClient jdbc;
    private final Zeit zeit;
    private final VitaPlusEigenschaften eigenschaften;
    /** Vergleichswert für unbekannte Kennungen (siehe {@link #login}). */
    private final String platzhalterHash;

    public AnmeldungService(BenutzerRepository benutzer, SitzungRepository sitzungen, Systemzustand system, PasswordEncoder passwoerter,
                            Protokoll protokoll, Benachrichtigungen benachrichtigungen, Versand versand, JdbcClient jdbc, Zeit zeit,
                            VitaPlusEigenschaften eigenschaften) {
        this.benutzer = benutzer;
        this.sitzungen = sitzungen;
        this.system = system;
        this.passwoerter = passwoerter;
        this.protokoll = protokoll;
        this.benachrichtigungen = benachrichtigungen;
        this.versand = versand;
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
        // Fehlversuche erst nach vollständiger Anmeldung zurücksetzen – sonst ließe sich der SMS-Code durch erneutes
        // Anmelden mit dem (bekannten) Passwort beliebig oft durchprobieren
        if (b.zweiFaktorAktiv) {
            Sitzung s = sitzungen.erstellen(b.id, true, CODE_MINUTEN, geraet);
            if (!eigenschaften.demo()) neuerCode(b);
            benutzer.speichern(b);
            smsCodeSenden(b);
            String ziel = maskiereNummer(b.profilText("mobil") != null ? b.profilText("mobil") : b.profilText("telefon"));
            return new Anmeldeergebnis(true, s.roh, null, null, ziel.isEmpty() ? "Ihre hinterlegte Rufnummer" : ziel);
        }
        return abschliessen(b, "Passwort", geraet);
    }

    public Anmeldeergebnis zweiFaktor(Eingabe e, String geraet) {
        Sitzung s = sitzungen.finden(e.text("token")).filter(x -> x.vorlaeufig)
                .orElseThrow(() -> new ApiFehler(401, "Die Sitzung ist abgelaufen. Bitte melden Sie sich erneut an.", null, "SITZUNG_ABGELAUFEN"));
        Benutzer b = benutzer.nachId(s.benutzerId).filter(x -> !x.gesperrt).orElseThrow(() -> {
            sitzungen.entfernen(s.token);
            return new ApiFehler(423, "Ihr Zugang ist gesperrt. Setzen Sie Ihr Passwort zurück oder wenden Sie sich an unseren Kundenservice.", null, "GESPERRT");
        });
        if (!gleich(e.getrimmt("code"), b.zweiFaktorCode)) {
            s.codeFehlversuche++;
            if (s.codeFehlversuche >= 3) {
                sitzungen.entfernen(s.token);
                protokoll.eintragen(b.id, null, "ZWEI_FAKTOR_FEHLGESCHLAGEN", "Sicherheitscode dreimal falsch eingegeben", s.geraet, Stufe.WARNUNG);
                // Jede verbrauchte Code-Abfrage zählt als Fehlversuch des Kontos: nach wenigen Runden ist der Zugang gesperrt
                int max = eigenschaften.maxLoginFehlversuche();
                b.fehlversuche++;
                if (b.fehlversuche >= max) {
                    b.gesperrt = true;
                    protokoll.eintragen(b.id, null, "KONTO_GESPERRT", "Automatische Sperre nach wiederholt falschem Sicherheitscode", s.geraet, Stufe.KRITISCH);
                }
                benutzer.speichern(b);
                throw new ApiFehler(401, "Der Sicherheitscode wurde zu oft falsch eingegeben. Bitte melden Sie sich erneut an.", null, "SITZUNG_ABGELAUFEN");
            }
            sitzungen.aktualisieren(s);
            throw new ApiFehler(400, "Der Sicherheitscode ist nicht korrekt.", "code");
        }
        sitzungen.entfernen(s.token);
        versand.smsNurNochAngemeldet(b.id);
        return abschliessen(b, "Passwort + SMS-Code", geraet);
    }

    /**
     * Anmeldung über GesundheitsID oder Online-Ausweis. Es gibt keinen angebundenen Identitätsdienst: Die Demo nimmt jede
     * 6-stellige PIN an. Außerhalb des Demo-Betriebs wäre das eine Anmeldung allein mit der Versichertennummer – deshalb
     * ist das Verfahren dort abgeschaltet.
     */
    public Anmeldeergebnis extern(Eingabe e, String geraet) {
        if (!eigenschaften.demo()) {
            throw new ApiFehler(503, "Die Anmeldung mit GesundheitsID oder Online-Ausweis ist derzeit nicht verfügbar. Bitte melden Sie sich mit E-Mail-Adresse und Passwort an.",
                    null, "VERFAHREN_NICHT_VERFUEGBAR");
        }
        String verfahren = e.text("verfahren");
        if (!"GESUNDHEITSID".equals(verfahren) && !"EID".equals(verfahren)) throw new ApiFehler(400, "Unbekanntes Verfahren");
        Benutzer b = benutzer.nachVersichertennummer(e.getrimmt("versichertennummer").toUpperCase()).filter(Benutzer::istVersicherter)
                .orElseThrow(() -> new ApiFehler(401, "Die Identität konnte nicht bestätigt werden.", null, "LOGIN_FEHLER"));
        if (!e.getrimmt("pin").matches("\\d{6}")) throw new ApiFehler(400, "Die PIN besteht aus 6 Ziffern.", "pin");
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

    public void codeErneutSenden(Eingabe e) {
        Sitzung s = sitzungen.finden(e.text("token")).filter(x -> x.vorlaeufig)
                .orElseThrow(() -> new ApiFehler(401, "Die Sitzung ist abgelaufen.", null, "SITZUNG_ABGELAUFEN"));
        Benutzer b = benutzer.nachId(s.benutzerId).orElseThrow();
        if (!eigenschaften.demo()) {
            neuerCode(b);
            benutzer.speichern(b);
        }
        smsCodeSenden(b);
    }

    public void logout(Anfragekontext k) {
        sitzungen.finden(k.token()).ifPresent(s -> protokoll.eintragen(s.benutzerId, s.benutzerId, "ABMELDUNG", "Abmeldung", s.geraet, Stufe.INFO));
        if (k.token() != null) sitzungen.entfernen(k.sitzungsschluessel());
    }

    /**
     * Neuer, zufälliger Sicherheitscode für diese Anmeldung. Im Demo-Betrieb bleiben die festen Codes der Testzugänge
     * (siehe README), dort steht der Code ohnehin im Demo-Postausgang.
     */
    private static void neuerCode(Benutzer b) {
        b.zweiFaktorCode = String.format("%06d", Ids.zahl(0, 1_000_000));
    }

    /** Vergleich in konstanter Zeit. */
    private static boolean gleich(String eingabe, String erwartet) {
        if (eingabe == null || erwartet == null) return false;
        return MessageDigest.isEqual(eingabe.getBytes(StandardCharsets.UTF_8), erwartet.getBytes(StandardCharsets.UTF_8));
    }

    private Anmeldeergebnis abschliessen(Benutzer b, String methode, String geraet) {
        Sitzung s = sitzungen.erstellen(b.id, false, eigenschaften.sitzungMinuten(), geraet);
        b.fehlversuche = 0;
        protokoll.eintragen(b.id, b.id, "ANMELDUNG", "Erfolgreiche Anmeldung (" + methode + ")", s.geraet, Stufe.INFO);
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
        return new Anmeldeergebnis(false, s.roh, b.alsAntwort(), vorher, null);
    }

    private void smsCodeSenden(Benutzer b) {
        String nummer = b.profilText("mobil") != null ? b.profilText("mobil") : b.profilText("telefon") != null ? b.profilText("telefon") : "unbekannt";
        versand.versenden(Versand.Kanal.SMS, nummer, "VitaPlus Sicherheitscode",
                "Ihr VitaPlus-Sicherheitscode lautet " + b.zweiFaktorCode + ". Er ist 5 Minuten gültig. Geben Sie ihn niemals am Telefon weiter.",
                null, b.id, true);
    }

    static String maskiereNummer(String nr) {
        if (nr == null || nr.isEmpty()) return "";
        String z = nr.replaceAll("\\D", "");
        return z.substring(0, Math.min(4, z.length())) + " ••• " + z.substring(Math.max(0, z.length() - 3));
    }
}
