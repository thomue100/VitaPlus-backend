package de.vitaplus.dateien.internal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.Begrenzt;
import de.vitaplus.zugang.Zugang.Oeffentlich;
import de.vitaplus.zugang.Zugang.StoerungBetroffen;

/**
 * Dateien werden einzeln hochgeladen; Anträge und Nachrichten verweisen nur auf den zurückgegebenen Anhang.
 * Die Inhalte liegen in der Datenbank, weil der Render-Dienst keinen dauerhaften Datenträger hat.
 */
@RestController
@RequestMapping("/api/dateien")
public class DateiController {

    public record Anhang(String id, String name, long groesseBytes, String mimeType, String hochgeladenAm) {
    }

    private record Datei(Anhang anhang, String benutzerId) {
    }

    static final long MAX_BYTES = 5L * 1024 * 1024;
    private static final List<String> ERLAUBT = List.of("application/pdf", "image/jpeg", "image/png");
    private static final String KEIN_ORIGINAL = "Zu diesem Dokument liegt keine digitale Fassung vor.";

    private final JdbcClient jdbc;
    private final Zeit zeit;

    public DateiController(JdbcClient jdbc, Zeit zeit) {
        this.jdbc = jdbc;
        this.zeit = zeit;
    }

    @Oeffentlich
    @StoerungBetroffen
    @Begrenzt(anzahl = 30)
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Transactional
    public Anhang hochladen(@RequestParam(name = "datei", required = false) MultipartFile datei, Anfragekontext k) throws IOException {
        if (datei == null) throw new ApiFehler(400, "Es wurde keine Datei übermittelt.", "datei", "DATEI_FEHLT");
        String name = datei.getOriginalFilename() == null || datei.getOriginalFilename().isBlank() ? "datei" : datei.getOriginalFilename();
        String typ = typErmitteln(datei.getContentType(), name);
        if (!ERLAUBT.contains(typ)) {
            throw new ApiFehler(415, "„" + name + "“ hat ein nicht unterstütztes Format. Erlaubt sind PDF, JPG und PNG.", "datei", "DATEITYP");
        }
        if (datei.getSize() > MAX_BYTES) throw new ApiFehler(413, "„" + name + "“ ist größer als 5 MB.", "datei", "DATEI_ZU_GROSS");
        if (datei.getSize() == 0) throw new ApiFehler(400, "„" + name + "“ ist leer.", "datei", "DATEI_LEER");
        byte[] inhalt = datei.getBytes();
        // Der angegebene Typ stammt vom Client – der Inhalt muss dazu passen (sonst z. B. HTML oder Skript als „Bild“)
        if (!passtZumTyp(inhalt, typ)) {
            String art = typ.equals("application/pdf") ? "PDF" : typ.equals("image/png") ? "PNG" : "JPG";
            throw new ApiFehler(415, "„" + name + "“ ist keine gültige " + art + "-Datei.", "datei", "DATEITYP");
        }

        Anhang a = new Anhang(Ids.neu("d"), name.length() > 120 ? name.substring(0, 120) : name, datei.getSize(), typ, zeit.jetztUtc());
        jdbc.sql("insert into datei (id, name, groesse_bytes, mime_type, hochgeladen_am, benutzer_id, inhalt, pruefsumme) values (?, ?, ?, ?, ?, ?, ?, ?)")
                .params(a.id(), a.name(), a.groesseBytes(), a.mimeType(), a.hochgeladenAm(), k.benutzer().map(b -> b.id).orElse(null), inhalt,
                        de.vitaplus.erstattung.Belegleser.pruefsumme(inhalt))
                .update();
        return a;
    }

    @GetMapping("/{id}")
    public Anhang info(@PathVariable String id, Anfragekontext k) {
        return zugriffPruefen(id, k.angemeldet()).anhang();
    }

    @GetMapping("/{id}/inhalt")
    public ResponseEntity<byte[]> inhalt(@PathVariable String id, Anfragekontext k) {
        Anhang a = zugriffPruefen(id, k.angemeldet()).anhang();
        byte[] inhalt = jdbc.sql("select inhalt from datei where id = ?").param(id).query((rs, n) -> rs.getBytes(1)).single();
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(a.mimeType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline().filename(a.name(), StandardCharsets.UTF_8).build().toString())
                .body(inhalt);
    }

    /** Eigene Dateien, Dateien ohne Eigentümer, Mitarbeitende und Bevollmächtigte mit Online-Zugriff. */
    private Datei zugriffPruefen(String id, Benutzer b) {
        Datei d = jdbc.sql("select id, name, groesse_bytes, mime_type, hochgeladen_am, benutzer_id from datei where id = ?").param(id)
                .query((rs, n) -> new Datei(new Anhang(rs.getString(1), rs.getString(2), rs.getLong(3), rs.getString(4), rs.getString(5)), rs.getString(6)))
                .optional().orElseThrow(() -> new ApiFehler(404, KEIN_ORIGINAL, null, "KEIN_DIGITALES_ORIGINAL"));
        boolean berechtigt = d.benutzerId() == null || d.benutzerId().equals(b.id) || !b.istVersicherter()
                || jdbc.sql("select count(*) from vollmacht where benutzer_id = ? and status = 'AKTIV' and online_zugriff and email = ?")
                .params(d.benutzerId(), b.email).query(Long.class).single() > 0;
        if (!berechtigt) throw new ApiFehler(404, KEIN_ORIGINAL, null, "KEIN_DIGITALES_ORIGINAL");
        return d;
    }

    /** Dateisignatur („Magic Bytes“) passend zum Typ: PDF {@code %PDF}, PNG {@code \x89PNG}, JPEG {@code FF D8 FF}. */
    static boolean passtZumTyp(byte[] d, String typ) {
        return switch (typ) {
            case "application/pdf" -> beginntMit(d, '%', 'P', 'D', 'F');
            case "image/png" -> beginntMit(d, 0x89, 'P', 'N', 'G');
            case "image/jpeg" -> beginntMit(d, 0xFF, 0xD8, 0xFF);
            default -> false;
        };
    }

    private static boolean beginntMit(byte[] d, int... signatur) {
        if (d.length < signatur.length) return false;
        for (int i = 0; i < signatur.length; i++) if ((d[i] & 0xFF) != signatur[i]) return false;
        return true;
    }

    private static String typErmitteln(String angegeben, String name) {
        if (angegeben != null && !angegeben.isBlank() && !"application/octet-stream".equals(angegeben)) return angegeben.toLowerCase(Locale.ROOT);
        String n = name.toLowerCase(Locale.ROOT);
        return n.endsWith(".pdf") ? "application/pdf" : n.endsWith(".png") ? "image/png"
                : (n.endsWith(".jpg") || n.endsWith(".jpeg")) ? "image/jpeg" : "";
    }
}
