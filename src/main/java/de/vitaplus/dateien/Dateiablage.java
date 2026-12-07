package de.vitaplus.dateien;

import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import de.vitaplus.gemeinsam.Hash;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.Zeit;

/**
 * Ablage der hochgeladenen und erzeugten Dateien (Tabelle {@code datei}). Andere Module legen Dateien nur hierüber ab und lesen
 * sie nur hierüber; die Inhalte liegen in der Datenbank, weil der Render-Dienst keinen dauerhaften Datenträger hat.
 */
@Service
public class Dateiablage {

    /** Metadaten einer Datei; {@code benutzerId} ist leer bei Uploads ohne Anmeldung, bis ein Antrag sie zuordnet. */
    public record Datei(String id, String name, long groesseBytes, String mimeType, String hochgeladenAm, String benutzerId) {
    }

    /** Datei mit Inhalt und Prüfsumme (SHA-256) */
    public record MitInhalt(Datei datei, String pruefsumme, byte[] inhalt) {
    }

    private static final String SPALTEN = "id, name, groesse_bytes, mime_type, hochgeladen_am, benutzer_id";

    private final JdbcClient jdbc;
    private final Zeit zeit;

    public Dateiablage(JdbcClient jdbc, Zeit zeit) {
        this.jdbc = jdbc;
        this.zeit = zeit;
    }

    public Optional<Datei> finden(String id) {
        return jdbc.sql("select " + SPALTEN + " from datei where id = ?").param(id)
                .query((rs, n) -> new Datei(rs.getString(1), rs.getString(2), rs.getLong(3), rs.getString(4), rs.getString(5), rs.getString(6))).optional();
    }

    /** Datei, die genau dieser Person gehört */
    public Optional<Datei> eigene(String id, String benutzerId) {
        return finden(id).filter(d -> benutzerId.equals(d.benutzerId()));
    }

    public Optional<byte[]> inhalt(String id) {
        return jdbc.sql("select inhalt from datei where id = ?").param(id).query((rs, n) -> rs.getBytes(1)).optional();
    }

    /** Eigene Datei mit Inhalt; eine fehlende Prüfsumme (ältere Dateien) wird berechnet und gespeichert. */
    public Optional<MitInhalt> eigeneMitInhalt(String id, String benutzerId) {
        return eigene(id, benutzerId).map(d -> {
            byte[] inhalt = inhalt(id).orElse(new byte[0]);
            String summe = jdbc.sql("select pruefsumme from datei where id = ?").param(id).query(String.class).optional().orElse(null);
            if (summe == null) {
                summe = Hash.sha256(inhalt);
                jdbc.sql("update datei set pruefsumme = ? where id = ?").params(summe, id).update();
            }
            return new MitInhalt(d, summe, inhalt);
        });
    }

    /** Weitere Dateien derselben Person mit gleichem Inhalt (Prüfsumme) */
    public List<String> gleicherInhalt(String benutzerId, String pruefsumme, String ausserId) {
        return jdbc.sql("select id from datei where benutzer_id = ? and pruefsumme = ? and id <> ?").params(benutzerId, pruefsumme, ausserId)
                .query(String.class).list();
    }

    /**
     * Ordnet eine noch herrenlose Datei (Upload ohne Anmeldung) der Person zu.
     *
     * @return {@code true}, wenn die Datei jetzt dieser Person gehört (auch, wenn sie ihr schon gehörte); {@code false}, wenn es sie nicht gibt
     *         oder sie jemand anderem gehört
     */
    public boolean zuordnen(String id, String benutzerId) {
        return jdbc.sql("update datei set benutzer_id = ? where id = ? and (benutzer_id is null or benutzer_id = ?)").params(benutzerId, id, benutzerId)
                .update() == 1;
    }

    /** Legt eine Datei ab (Upload oder erzeugtes Dokument) und gibt ihre Metadaten zurück. */
    public Datei ablegen(String benutzerId, String name, String mimeType, byte[] inhalt) {
        Datei d = new Datei(Ids.neu("d"), name.length() > 120 ? name.substring(0, 120) : name, inhalt.length, mimeType, zeit.jetztUtc(), benutzerId);
        jdbc.sql("insert into datei (id, name, groesse_bytes, mime_type, hochgeladen_am, benutzer_id, inhalt, pruefsumme) values (?, ?, ?, ?, ?, ?, ?, ?)")
                .params(d.id(), d.name(), d.groesseBytes(), d.mimeType(), d.hochgeladenAm(), benutzerId, inhalt, Hash.sha256(inhalt)).update();
        return d;
    }
}
