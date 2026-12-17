package de.vitaplus.kommunikation;

import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import de.vitaplus.kommunikation.internal.EmailVersand;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.Zeit;
import tools.jackson.databind.json.JsonMapper;

/**
 * Übergabe an E-Mail-, SMS- und Briefversand. Alles landet im Demo-Postausgang (Tabelle {@code ausgehende_nachricht});
 * E-Mails an erlaubte Empfänger verschickt zusätzlich {@link EmailVersand}. SMS und Briefe bleiben simuliert.
 */
@Service
public class Versand {

    /** PUSH: Mitteilung in App bzw. Online-Geschäftsstelle (im Demo-Postausgang sichtbar) */
    public enum Kanal { EMAIL, SMS, BRIEF, PUSH }

    public record Link(String text, String ziel) {
    }

    private final JdbcClient jdbc;
    private final Zeit zeit;
    private final JsonMapper json;
    private final EmailVersand email;

    public Versand(JdbcClient jdbc, Zeit zeit, JsonMapper json, EmailVersand email) {
        this.jdbc = jdbc;
        this.zeit = zeit;
        this.json = json;
        this.email = email;
    }

    public void versenden(Kanal kanal, String an, String betreff, String text, Link link, String empfaengerId, boolean ohneAnmeldung) {
        if (kanal == Kanal.BRIEF) {
            // Postlaufzeit: zwei Werktage (Montag bis Samstag ohne Feiertag) im Bundesland der Anschrift
            java.util.regex.Matcher plz = java.util.regex.Pattern.compile("\\b(\\d{5})\\b").matcher(an == null ? "" : an);
            String land = plz.find() ? de.vitaplus.gemeinsam.Kalender.ausPlz(plz.group(1)).orElse(de.vitaplus.gemeinsam.Kalender.STANDARD) : de.vitaplus.gemeinsam.Kalender.STANDARD;
            java.time.LocalDate zustellung = de.vitaplus.gemeinsam.Kalender.plusWerktage(zeit.heute(), de.vitaplus.gemeinsam.Kalender.POSTLAUFZEIT_WERKTAGE, land);
            text = "Voraussichtliche Zustellung: " + de.vitaplus.gemeinsam.Kalender.text(zustellung) + " (Postlaufzeit zwei Werktage)\n\n" + text;
        }
        jdbc.sql("""
                        insert into ausgehende_nachricht (id, kanal, an, betreff, text, zeitpunkt, link, empfaenger_id, ohne_anmeldung)
                        values (?, ?, ?, ?, ?, ?, cast(? as jsonb), ?, ?)""")
                .params(Ids.neu("out"), kanal.name(), an, betreff, text, zeit.jetztIso(),
                        link == null ? null : json.writeValueAsString(Map.of("text", link.text(), "ziel", link.ziel())),
                        empfaengerId, ohneAnmeldung)
                .update();
        if (kanal == Kanal.EMAIL) email.senden(an, betreff, text, link);
    }

    /** Nach erfolgreicher Anmeldung gehören die SMS-Codes wieder nur der angemeldeten Person. */
    public void smsNurNochAngemeldet(String empfaengerId) {
        jdbc.sql("update ausgehende_nachricht set ohne_anmeldung = false where empfaenger_id = ? and kanal = 'SMS'").param(empfaengerId).update();
    }
}
