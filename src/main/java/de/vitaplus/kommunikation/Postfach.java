package de.vitaplus.kommunikation;

import java.util.regex.Pattern;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.Zeit;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Legt Nachrichten im Postfach ab – mit Benachrichtigung und, bei wichtigen Nachrichten, Hinweis-E-Mail ohne Inhalt. */
@Service
public class Postfach {

    private static final Pattern HINWEISWUERDIG = Pattern.compile("^(Rückfrage|Entscheidung|Bescheid|Zahlungsavis|AW:|Widerspruchsbescheid)");

    /** Angaben einer Nachricht über Betreff und Text hinaus; {@code null} heißt „wie üblich“. */
    public record Optionen(String kategorie, String absender, String vorgangId, Boolean wichtig, Boolean gelesen, ArrayNode anhaenge, String antwortAufId) {
        public static Optionen von(String kategorie, String absender) {
            return new Optionen(kategorie, absender, null, null, null, null, null);
        }

        public Optionen zumVorgang(String id) {
            return new Optionen(kategorie, absender, id, wichtig, gelesen, anhaenge, antwortAufId);
        }

        public Optionen alsWichtig() {
            return new Optionen(kategorie, absender, vorgangId, true, gelesen, anhaenge, antwortAufId);
        }

        public Optionen mitAnhaengen(ArrayNode a) {
            return new Optionen(kategorie, absender, vorgangId, wichtig, gelesen, a, antwortAufId);
        }

        public Optionen alsAntwortAuf(String id) {
            return new Optionen(kategorie, absender, vorgangId, wichtig, gelesen, anhaenge, id);
        }
    }

    private final JdbcClient jdbc;
    private final Zeit zeit;
    private final JsonMapper json;
    private final Benachrichtigungen benachrichtigungen;
    private final Versand versand;

    public Postfach(JdbcClient jdbc, Zeit zeit, JsonMapper json, Benachrichtigungen benachrichtigungen, Versand versand) {
        this.jdbc = jdbc;
        this.zeit = zeit;
        this.json = json;
        this.benachrichtigungen = benachrichtigungen;
        this.versand = versand;
    }

    public void nachricht(Benutzer empfaenger, String betreff, String text, String kategorie, String absender, boolean wichtig) {
        nachricht(empfaenger, betreff, text, new Optionen(kategorie, absender, null, wichtig, null, null, null));
    }

    /** Verweis auf eine Seite der Online-Geschäftsstelle, die die Nachricht als Schaltfläche zeigt (z. B. eine Befragung). */
    public record Verweis(String pfad, String text) {
    }

    public ObjectNode nachricht(Benutzer empfaenger, String betreff, String text, Optionen o) {
        return nachricht(empfaenger, betreff, text, o, null);
    }

    public ObjectNode nachricht(Benutzer empfaenger, String betreff, String text, Optionen o, Verweis verweis) {
        String id = Ids.neu("n");
        String datum = zeit.jetztIso();
        String kategorie = o.kategorie() == null ? "ALLGEMEIN" : o.kategorie();
        ArrayNode anhaenge = o.anhaenge() == null ? json.createArrayNode() : o.anhaenge();
        boolean wichtig = Boolean.TRUE.equals(o.wichtig());
        ObjectNode n = json.createObjectNode();
        n.put("id", id);
        n.put("benutzerId", empfaenger.id);
        n.put("ordner", "EINGANG");
        n.put("betreff", betreff);
        n.put("text", text);
        n.put("absender", o.absender() == null ? "VitaPlus Kundenservice" : o.absender());
        n.put("empfaenger", empfaenger.vollerName());
        n.put("datum", datum);
        n.put("gelesen", Boolean.TRUE.equals(o.gelesen()));
        n.put("kategorie", kategorie);
        n.set("anhaenge", anhaenge);
        n.put("wichtig", wichtig);
        if (o.antwortAufId() != null) n.put("antwortAufId", o.antwortAufId());
        if (o.vorgangId() != null) n.put("vorgangId", o.vorgangId());
        if (verweis != null) n.putObject("verweis").put("pfad", verweis.pfad()).put("text", verweis.text());
        jdbc.sql("insert into nachricht (id, benutzer_id, datum, daten) values (?, ?, ?, cast(? as jsonb))")
                .params(id, empfaenger.id, datum, json.writeValueAsString(n)).update();

        boolean mitAnhang = !anhaenge.isEmpty();
        benachrichtigungen.benachrichtigen(empfaenger, mitAnhang ? "DOKUMENT" : "BONUS".equals(kategorie) ? "BONUS" : "NACHRICHT",
                mitAnhang ? "Neues Dokument im Postfach" : "Neue Nachricht", betreff, "/postfach/" + id);
        var emailErlaubt = empfaenger.profil.path("kommunikation").path("email");
        boolean hinweis = wichtig || mitAnhang || HINWEISWUERDIG.matcher(betreff).find();
        if (hinweis && empfaenger.istVersicherter() && !(emailErlaubt.isBoolean() && !emailErlaubt.booleanValue())) {
            versand.versenden(Versand.Kanal.EMAIL, empfaenger.email, "Neue Nachricht in Ihrer Online-Geschäftsstelle",
                    "Guten Tag " + empfaenger.vollerName() + ",\n\nin Ihrem Postfach der VitaPlus Online-Geschäftsstelle liegt eine neue Nachricht für Sie: „"
                            + betreff + "“.\n\nAus Datenschutzgründen versenden wir die Inhalte nicht per E-Mail. Bitte melden Sie sich an, um die Nachricht zu lesen.\n\nIhre VitaPlus",
                    new Versand.Link("Zum Postfach", "/postfach/" + id), empfaenger.id, false);
        }
        return n;
    }

    /** Briefanrede, z. B. „Sehr geehrte Frau Dr. Schmidt“ */
    public static String anrede(Benutzer b) {
        String titel = b.profilText("titel");
        String t = titel != null && !titel.isEmpty() ? titel + " " : "";
        String anrede = b.profilText("anrede");
        if ("FRAU".equals(anrede)) return "Sehr geehrte Frau " + t + b.nachname;
        if ("HERR".equals(anrede)) return "Sehr geehrter Herr " + t + b.nachname;
        return "Guten Tag " + b.vorname + " " + b.nachname;
    }
}
