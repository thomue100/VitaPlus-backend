package de.vitaplus.kommunikation;

import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.Zeit;
import tools.jackson.databind.json.JsonMapper;

/**
 * Übergabe an E-Mail-, SMS- und Briefversand. Alles landet im Demo-Postausgang (Tabelle {@code ausgehende_nachricht});
 * E-Mails an erlaubte Empfänger verschickt zusätzlich {@link EmailVersand}. SMS und Briefe bleiben simuliert.
 */
@Service
public class Versand {

    public enum Kanal { EMAIL, SMS, BRIEF }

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
