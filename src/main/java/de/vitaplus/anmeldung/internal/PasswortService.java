package de.vitaplus.anmeldung.internal;

import java.sql.Timestamp;
import java.time.Duration;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import de.vitaplus.gemeinsam.Pruefregeln;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Eingabe;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.VitaPlusEigenschaften;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.Postfach;
import de.vitaplus.kommunikation.Protokoll;
import de.vitaplus.kommunikation.Protokoll.Stufe;
import de.vitaplus.kommunikation.Versand;
import de.vitaplus.zugang.SitzungRepository;

/** „Passwort vergessen“: Link per E-Mail (24 Stunden gültig), neues Passwort setzen und Zugang entsperren. */
@Service
@Transactional(noRollbackFor = ApiFehler.class)
public class PasswortService {

    public record Vergessenergebnis(String meldung, String entwicklerLink) {
    }

    private final JdbcClient jdbc;
    private final BenutzerRepository benutzer;
    private final SitzungRepository sitzungen;
    private final PasswordEncoder passwoerter;
    private final Versand versand;
    private final Protokoll protokoll;
    private final Postfach postfach;
    private final Zeit zeit;
    private final VitaPlusEigenschaften eigenschaften;

    public PasswortService(JdbcClient jdbc, BenutzerRepository benutzer, SitzungRepository sitzungen, PasswordEncoder passwoerter,
                           Versand versand, Protokoll protokoll, Postfach postfach, Zeit zeit, VitaPlusEigenschaften eigenschaften) {
        this.jdbc = jdbc;
        this.benutzer = benutzer;
        this.sitzungen = sitzungen;
        this.passwoerter = passwoerter;
        this.versand = versand;
        this.protokoll = protokoll;
        this.postfach = postfach;
        this.zeit = zeit;
        this.eigenschaften = eigenschaften;
    }

    public Vergessenergebnis vergessen(Eingabe e) {
        String email = e.pflicht("email");
        String geburtsdatum = e.pflicht("geburtsdatum");
        String link = null;
        var b = Pruefregeln.datum(geburtsdatum).flatMap(d -> benutzer.nachEmailUndGeburtsdatum(email, d)).filter(Benutzer::istVersicherter);
        if (b.isPresent()) {
            Benutzer x = b.get();
            String token = Ids.zufall(32);
            jdbc.sql("delete from passwort_reset_token where benutzer_id = ?").param(x.id).update();
            // Gespeichert wird nur der Hash: Wer die Datenbank liest, kann damit keine Passwörter zurücksetzen
            jdbc.sql("insert into passwort_reset_token (token, benutzer_id, gueltig_bis) values (?, ?, ?)")
                    .params(SitzungRepository.schluessel(token), x.id, Timestamp.from(zeit.echt().plus(Duration.ofDays(1)))).update();
            link = "/passwort-neu?token=" + token;
            versand.versenden(Versand.Kanal.EMAIL, x.email, "Passwort zurücksetzen",
                    "Guten Tag " + x.vorname + " " + x.nachname + ",\n\nüber die Online-Geschäftsstelle wurde ein neues Passwort angefordert. Der Link ist 24 Stunden gültig. Falls Sie das nicht waren, ignorieren Sie diese E-Mail.\n\nIhre VitaPlus",
                    new Versand.Link("Neues Passwort festlegen", link), x.id, true);
        }
        // Aus Sicherheitsgründen immer dieselbe Antwort; den Link gibt es nur im Demo-Betrieb.
        return new Vergessenergebnis("Falls die Angaben zu einem Zugang passen, haben wir Ihnen eine E-Mail mit einem Link gesendet.",
                eigenschaften.demo() ? link : null);
    }

    private String gueltigerToken(String token) {
        return jdbc.sql("select benutzer_id from passwort_reset_token where token = ? and gueltig_bis >= ?")
                .params(SitzungRepository.schluessel(token == null ? "" : token), Timestamp.from(zeit.echt())).query(String.class).optional()
                .orElseThrow(() -> new ApiFehler(410, "Der Link ist ungültig oder abgelaufen."));
    }

    public void tokenPruefen(String token) {
        gueltigerToken(token);
    }

    public void zuruecksetzen(Eingabe e) {
        String token = e.text("token");
        Benutzer b = benutzer.nachId(gueltigerToken(token)).orElseThrow();
        String passwort = e.text("passwort");
        if (!Pruefregeln.istPasswortRegelkonform(passwort)) {
            throw new ApiFehler(400, "Das Passwort erfüllt nicht die Sicherheitsanforderungen.", "passwort");
        }
        if (passwoerter.matches(passwort, b.passwortHash)) {
            throw new ApiFehler(400, "Das neue Passwort muss sich vom bisherigen unterscheiden.", "passwort");
        }
        b.passwortHash = passwoerter.encode(passwort);
        b.gesperrt = false;
        b.fehlversuche = 0;
        if ("SELBST_GESPERRT".equals(b.konto)) b.konto = "AKTIV";
        b.passwortGeaendertAm = zeit.jetztIso();
        benutzer.speichern(b);
        protokoll.eintragen(b.id, b.id, "PASSWORT_ZURUECKGESETZT", "Passwort über E-Mail-Link zurückgesetzt, Zugang entsperrt", null, Stufe.WARNUNG);
        jdbc.sql("delete from passwort_reset_token where token = ?").param(SitzungRepository.schluessel(token)).update();
        sitzungen.alleEntfernenFuer(b.id);
        postfach.nachricht(b, "Ihr Passwort wurde geändert",
                "Ihr Passwort für die Online-Geschäftsstelle wurde zurückgesetzt. Falls Sie das nicht waren, kontaktieren Sie uns bitte umgehend.",
                "SYSTEM", "VitaPlus Sicherheit", true);
    }
}
