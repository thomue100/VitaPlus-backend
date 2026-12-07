package de.vitaplus.anmeldung.internal;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import de.vitaplus.gemeinsam.Pruefregeln;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.benutzer.Profilvorgaben;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Eingabe;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.kommunikation.Postfach;
import de.vitaplus.kommunikation.Protokoll;
import de.vitaplus.kommunikation.Protokoll.Stufe;
import de.vitaplus.kommunikation.Versand;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Online-Zugang für bestehende Mitglieder: Prüfung der Mitgliedschaft, Einrichtung und Aktivierung per Brief. */
@Service
@Transactional(noRollbackFor = ApiFehler.class)
public class RegistrierungService {

    public record Registrierungsergebnis(boolean ok, boolean aktivierungPerPost, String entwicklerCode) {
    }

    private static final int MAX_AKTIVIERUNGSVERSUCHE = 5;

    private record Treffer(String versichertennummer, LocalDate geburtsdatum, ObjectNode daten) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final BenutzerRepository benutzer;
    private final PasswordEncoder passwoerter;
    private final Versand versand;
    private final Protokoll protokoll;
    private final Postfach postfach;
    private final de.vitaplus.gemeinsam.VitaPlusEigenschaften eigenschaften;

    public RegistrierungService(JdbcClient jdbc, JsonMapper json, BenutzerRepository benutzer, PasswordEncoder passwoerter, Versand versand,
                                Protokoll protokoll, Postfach postfach, de.vitaplus.gemeinsam.VitaPlusEigenschaften eigenschaften) {
        this.jdbc = jdbc;
        this.json = json;
        this.benutzer = benutzer;
        this.passwoerter = passwoerter;
        this.versand = versand;
        this.protokoll = protokoll;
        this.postfach = postfach;
        this.eigenschaften = eigenschaften;
    }

    public Map<String, Object> pruefen(Eingabe e) {
        ObjectNode st = mitgliedschaft(e).daten();
        Map<String, Object> antwort = new LinkedHashMap<>();
        antwort.put("vorname", st.path("vorname").asString());
        antwort.put("nachname", st.path("nachname").asString());
        antwort.put("ort", st.path("adresse").path("ort").asString());
        if (st.hasNonNull("email")) antwort.put("email", st.path("email").asString());
        return antwort;
    }

    private Treffer mitgliedschaft(Eingabe e) {
        e.pflicht("versichertennummer");
        String geburtsdatum = e.pflicht("geburtsdatum");
        String nr = e.getrimmt("versichertennummer").toUpperCase();
        if (!Pruefregeln.istVersichertennummerFormal(nr)) {
            throw new ApiFehler(400, "Die Versichertennummer hat ein ungültiges Format.", "versichertennummer");
        }
        ApiFehler nichtGefunden = new ApiFehler(404, "Zu diesen Angaben konnten wir keine Mitgliedschaft finden.");
        LocalDate datum = Pruefregeln.datum(geburtsdatum).orElseThrow(() -> nichtGefunden);
        var treffer = jdbc.sql("select registriert, daten from stammdatensatz where versichertennummer = ? and geburtsdatum = ?")
                .params(nr, datum)
                .query((rs, n) -> Map.entry(rs.getBoolean(1), (ObjectNode) json.readTree(rs.getString(2))))
                .optional().orElseThrow(() -> nichtGefunden);
        if (treffer.getKey() || benutzer.versichertennummerVergeben(nr)) {
            throw new ApiFehler(409, "Für diese Versichertennummer besteht bereits ein Online-Zugang.", null, "BEREITS_REGISTRIERT");
        }
        return new Treffer(nr, datum, treffer.getValue());
    }

    public Registrierungsergebnis registrieren(Eingabe e) {
        String identifizierung = e.text("identifizierung");
        if (!"EID".equals(identifizierung) && !"GESUNDHEITSID".equals(identifizierung) && !"POST".equals(identifizierung)) {
            throw new ApiFehler(400, "Bitte wählen Sie ein Verfahren zur Identifizierung.", "identifizierung");
        }
        Treffer t = mitgliedschaft(e);
        ObjectNode st = t.daten();
        String email = e.pflicht("email");
        String passwort = e.pflicht("passwort");
        if (!e.wahr("nutzungsbedingungen") || !e.wahr("datenschutz")) {
            throw new ApiFehler(400, "Bitte stimmen Sie den Nutzungsbedingungen und der Datenschutzerklärung zu.");
        }
        if (!Pruefregeln.istEmailGueltig(email)) throw new ApiFehler(400, "Bitte geben Sie eine gültige E-Mail-Adresse ein.", "email");
        if (benutzer.emailVergeben(email)) throw new ApiFehler(409, "Diese E-Mail-Adresse wird bereits verwendet.", "email");
        if (!Pruefregeln.istPasswortRegelkonform(passwort)) {
            throw new ApiFehler(400, "Das Passwort erfüllt nicht die Sicherheitsanforderungen.", "passwort");
        }
        String vorname = st.path("vorname").asString();
        String nachname = st.path("nachname").asString();
        if (Pruefregeln.enthaeltPersoenlicheDaten(passwort, vorname, nachname, e.getrimmt("geburtsdatum").substring(0, 4))) {
            throw new ApiFehler(400, "Das Passwort darf weder Ihren Namen noch Ihr Geburtsjahr enthalten.", "passwort");
        }

        jdbc.sql("update stammdatensatz set registriert = true where versichertennummer = ?").param(t.versichertennummer()).update();
        Benutzer b = neuerBenutzer(t, st, email.trim(), passwort, e.text("mobil"));
        benutzer.anlegen(b);
        kartenUndFamilieAnlegen(b, st);

        if ("POST".equals(identifizierung)) {
            b.konto = "NICHT_AKTIVIERT";
            b.aktivierungscode = "VP" + Ids.zahl(10, 100) + "-" + Ids.zufall(4).toUpperCase();
            benutzer.speichern(b);
            JsonNode a = b.profil.path("adresse");
            String anschrift = (b.vorname + " " + b.nachname + ", " + a.path("strasse").asString() + " " + a.path("hausnummer").asString() + ", "
                    + a.path("plz").asString() + " " + a.path("ort").asString()).replaceAll("\\s+,", ",");
            versand.versenden(Versand.Kanal.BRIEF, anschrift, "Ihr Aktivierungscode für die Online-Geschäftsstelle",
                    "Guten Tag " + b.vorname + " " + b.nachname + ",\n\nSie haben einen Zugang zur Online-Geschäftsstelle eingerichtet. Ihr persönlicher Aktivierungscode lautet:\n\n"
                            + b.aktivierungscode + "\n\nGeben Sie den Code zusammen mit Ihrer Versichertennummer " + b.versichertennummer
                            + " unter „Aktivierungscode eingeben“ ein.\n\nIhre VitaPlus",
                    new Versand.Link("Zugang aktivieren", "/aktivieren?nr=" + b.versichertennummer), b.id, true);
        } else {
            versand.versenden(Versand.Kanal.EMAIL, b.email, "Willkommen in der Online-Geschäftsstelle",
                    "Guten Tag " + b.vorname + " " + b.nachname + ",\n\nIhr Online-Zugang ist eingerichtet. Sie können sich ab sofort mit Ihrer E-Mail-Adresse anmelden.\n\nIhre VitaPlus",
                    new Versand.Link("Jetzt anmelden", "/anmelden"), b.id, true);
        }
        protokoll.eintragen(b.id, b.id, "REGISTRIERUNG", "Online-Zugang eingerichtet (Identifizierung: " + identifizierung + ")", null, Stufe.INFO);
        postfach.nachricht(b, "Willkommen in der Online-Geschäftsstelle",
                "Guten Tag " + b.vorname + " " + b.nachname + ",\n\nIhr Online-Zugang ist eingerichtet. Bitte ergänzen Sie in Ihrem Profil Ihre Anrede und Ihre Bankverbindung.\n\nIhre VitaPlus",
                "SYSTEM", "VitaPlus", false);
        return new Registrierungsergebnis(true, "NICHT_AKTIVIERT".equals(b.konto), eigenschaften.demo() ? b.aktivierungscode : null);
    }

    private Benutzer neuerBenutzer(Treffer t, ObjectNode st, String email, String passwort, String mobil) {
        Benutzer b = new Benutzer();
        b.id = Ids.neu("u");
        b.rolle = Benutzer.VERSICHERTER;
        b.email = email;
        b.passwortHash = passwoerter.encode(passwort);
        b.versichertennummer = t.versichertennummer();
        b.vorname = st.path("vorname").asString();
        b.nachname = st.path("nachname").asString();
        b.geburtsdatum = t.geburtsdatum();
        b.zweiFaktorCode = String.valueOf(Ids.zahl(100000, 1000000));

        ObjectNode p = Profilvorgaben.standard(json);
        String anrede = st.path("anrede").asString("");
        p.put("anrede", anrede.isEmpty() ? "DIVERS" : anrede);
        if (mobil != null) p.put("mobil", mobil);
        kopieren(st, p, "telefon", "tarif", "beschaeftigung", "arbeitgeber", "bruttoMonat");
        p.set("adresse", st.path("adresse").deepCopy());
        p.put("mitgliedSeit", st.path("mitgliedSeit").asString("2020-01-01"));
        p.put("versicherungsart", "STUDENT".equals(st.path("beschaeftigung").asString()) ? "STUDENT" : "PFLICHT");
        b.profil = p;
        return b;
    }

    private static void kopieren(ObjectNode von, ObjectNode nach, String... felder) {
        for (String f : felder) if (von.hasNonNull(f)) nach.set(f, von.get(f).deepCopy());
    }

    private void kartenUndFamilieAnlegen(Benutzer b, ObjectNode st) {
        String nr = b.versichertennummer;
        ObjectNode karte = json.createObjectNode();
        karte.put("id", Ids.neu("k"));
        karte.put("benutzerId", b.id);
        karte.put("inhaber", b.vorname + " " + b.nachname);
        karte.put("kartennummer", "80276 " + nr.substring(1, 6) + " " + nr.substring(6) + "0 0");
        karte.put("gueltigBis", "2030-12-31");
        karte.put("status", "AKTIV");
        karte.put("fotoVorhanden", true);
        karteSpeichern(karte, null);

        int i = 0;
        for (JsonNode f : st.path("familie")) {
            i++;
            String id = Ids.neu("f");
            String fnr = f.path("versichertennummer").asString();
            ObjectNode m = json.createObjectNode();
            m.put("id", id);
            m.put("hauptversicherterId", b.id);
            m.put("vorname", f.path("vorname").asString());
            m.put("nachname", f.path("nachname").asString());
            m.put("geburtsdatum", f.path("geburtsdatum").asString());
            m.put("geschlecht", "D");
            m.put("beziehung", f.path("beziehung").asString());
            m.put("status", "AKTIV");
            m.put("einkommenMonat", 0);
            m.put("inAusbildung", false);
            m.put("anderweitigVersichert", false);
            m.put("beantragtAm", st.path("mitgliedSeit").asString(b.profil.path("mitgliedSeit").asString()));
            m.put("versichertennummer", fnr);
            jdbc.sql("insert into familienmitglied (id, hauptversicherter_id, daten) values (?, ?, cast(? as jsonb))")
                    .params(id, b.id, json.writeValueAsString(m)).update();

            ObjectNode k = json.createObjectNode();
            k.put("id", "k" + id);
            k.put("benutzerId", b.id);
            k.put("familienmitgliedId", id);
            k.put("inhaber", m.path("vorname").asString() + " " + m.path("nachname").asString());
            k.put("kartennummer", "80276 " + fnr.substring(1, 6) + " " + fnr.substring(6) + "0 " + i);
            k.put("gueltigBis", "2030-12-31");
            k.put("status", "VERSENDET");
            k.put("fotoVorhanden", false);
            karteSpeichern(k, id);
        }
    }

    private void karteSpeichern(ObjectNode karte, String familienmitgliedId) {
        jdbc.sql("insert into gesundheitskarte (id, benutzer_id, familienmitglied_id, daten) values (?, ?, ?, cast(? as jsonb))")
                .params(karte.path("id").asString(), karte.path("benutzerId").asString(), familienmitgliedId, json.writeValueAsString(karte))
                .update();
    }

    public void aktivieren(Eingabe e) {
        Benutzer b = benutzer.nachVersichertennummer(e.getrimmt("versichertennummer").toUpperCase()).filter(x -> x.aktivierungscode != null)
                .orElseThrow(() -> new ApiFehler(404, "Für diese Versichertennummer ist keine Aktivierung offen."));
        if (b.gesperrt) {
            throw new ApiFehler(423, "Der Aktivierungscode wurde zu oft falsch eingegeben. Bitte wenden Sie sich an unseren Kundenservice.", null, "GESPERRT");
        }
        if (!b.aktivierungscode.equals(e.getrimmt("aktivierungscode").toUpperCase())) {
            // Ohne Begrenzung ließe sich der Code (rund 150 Mio. Möglichkeiten) mit genug Zeit durchprobieren
            b.fehlversuche++;
            if (b.fehlversuche >= MAX_AKTIVIERUNGSVERSUCHE) {
                b.gesperrt = true;
                benutzer.speichern(b);
                protokoll.eintragen(b.id, null, "KONTO_GESPERRT", "Sperre nach " + MAX_AKTIVIERUNGSVERSUCHE + " falschen Aktivierungscodes", null, Stufe.KRITISCH);
                throw new ApiFehler(423, "Der Aktivierungscode wurde zu oft falsch eingegeben. Bitte wenden Sie sich an unseren Kundenservice.", null, "GESPERRT");
            }
            benutzer.speichern(b);
            throw new ApiFehler(400, "Der Aktivierungscode ist nicht korrekt.", "aktivierungscode");
        }
        b.aktivierungscode = null;
        b.fehlversuche = 0;
        b.konto = "AKTIV";
        benutzer.speichern(b);
        protokoll.eintragen(b.id, b.id, "AKTIVIERUNG", "Zugang mit Aktivierungscode freigeschaltet", null, Stufe.INFO);
    }
}
