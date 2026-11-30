package de.vitaplus.kommunikation;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.Zeit;

/** Hinweise in der Glocke der Online-Geschäftsstelle; nur für Versicherte und abschaltbar je Kategorie (außer Sicherheit). */
@Service
public class Benachrichtigungen {

    private final JdbcClient jdbc;
    private final Zeit zeit;

    public Benachrichtigungen(JdbcClient jdbc, Zeit zeit) {
        this.jdbc = jdbc;
        this.zeit = zeit;
    }

    public void benachrichtigen(Benutzer b, String kategorie, String titel, String text, String link) {
        if (b == null || !b.istVersicherter()) return;
        var schalter = b.profil.path("benachrichtigungen").path("kategorien").path(kategorie);
        if (!"SICHERHEIT".equals(kategorie) && schalter.isBoolean() && !schalter.booleanValue()) return;
        jdbc.sql("insert into benachrichtigung (id, benutzer_id, zeitpunkt, kategorie, titel, text, link) values (?, ?, ?, ?, ?, ?, ?)")
                .params(Ids.neu("bn"), b.id, zeit.jetztIso(), kategorie, titel, text, link).update();
    }
}
