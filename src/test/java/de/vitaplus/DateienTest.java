package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class DateienTest extends TestBasis {

    private static final byte[] PDF = "%PDF-1.4\n%Beleg\n".getBytes(StandardCharsets.US_ASCII);

    @Test
    @DisplayName("Hochladen, Metadaten und Inhalt abrufen")
    void hochladenUndAbrufen() throws Exception {
        String anna = anmelden(ANNA, ANNA_PW);
        Antwort a = hochladen("Rechnung.pdf", "application/pdf", PDF, anna);
        assertThat(a.status()).isEqualTo(201);
        String id = a.text("id");
        assertThat(a.text("mimeType")).isEqualTo("application/pdf");
        assertThat(a.body().path("groesseBytes").asLong()).isEqualTo(PDF.length);

        assertThat(get("/api/dateien/" + id, anna).text("name")).isEqualTo("Rechnung.pdf");
        Antwort inhalt = get("/api/dateien/" + id + "/inhalt", anna);
        assertThat(inhalt.status()).isEqualTo(200);
        assertThat(inhalt.kopf("Content-Type")).isEqualTo("application/pdf");
        assertThat(inhalt.roh().body()).isEqualTo(PDF);
        assertThat(get("/api/dateien/" + id, null).status()).isEqualTo(401);
    }

    @Test
    @DisplayName("Fremde Dateien sind nur mit Vollmacht oder für Mitarbeitende sichtbar")
    void zugriff() throws Exception {
        String erika = anmelden("erika.weber@example.de", "Erika!Weber1");
        String id = hochladen("Pflegegutachten.pdf", "application/pdf", PDF, erika).text("id");

        Antwort anna = get("/api/dateien/" + id, anmelden(ANNA, ANNA_PW));
        assertThat(anna.status()).isEqualTo(404);
        assertThat(anna.text("code")).isEqualTo("KEIN_DIGITALES_ORIGINAL");

        // Paul Weber hat eine Vorsorgevollmacht seiner Mutter mit Online-Zugriff
        assertThat(get("/api/dateien/" + id, anmelden("paul.weber@example.de", "Paul#Weber90")).status()).isEqualTo(200);
    }

    @Test
    @DisplayName("Anhänge der Beispielvorgänge lassen sich öffnen; die Größe im Vorgang stimmt")
    void anhaengeDerStartdaten() throws Exception {
        String anna = anmelden(ANNA, ANNA_PW);
        Antwort pdf = get("/api/dateien/a20/inhalt", anna);
        assertThat(pdf.status()).isEqualTo(200);
        assertThat(pdf.kopf("Content-Type")).isEqualTo("application/pdf");
        assertThat(new String(pdf.roh().body(), StandardCharsets.ISO_8859_1)).startsWith("%PDF").contains("OP-55120");
        Antwort bild = get("/api/dateien/d3/inhalt", anna);
        assertThat(bild.status()).isEqualTo(200);
        assertThat(bild.kopf("Content-Type")).isEqualTo("image/jpeg");

        long groesse = 0;
        for (var v : get("/api/vorgaenge", anna).body()) {
            for (var a : v.path("anhaenge")) if ("a20".equals(a.path("id").asString())) groesse = a.path("groesseBytes").asLong();
        }
        assertThat(groesse).isEqualTo(pdf.roh().body().length);
        // Fremde Beispielanhänge bleiben verborgen
        assertThat(get("/api/dateien/a21/inhalt", anna).status()).isEqualTo(404);
    }

    @Test
    @DisplayName("Uploads ohne Anmeldung (z. B. Mitgliedsantrag) gehören niemandem")
    void ohneAnmeldung() throws Exception {
        String id = hochladen("Nachweis.png", "image/png", new byte[] {(byte) 0x89, 'P', 'N', 'G'}, null).text("id");
        assertThat(jdbc.sql("select benutzer_id from datei where id = ?").param(id).query(String.class).optional()).isEmpty();
        assertThat(get("/api/dateien/" + id, anmelden(ANNA, ANNA_PW)).status()).isEqualTo(200);
    }

    @Test
    @DisplayName("Format, Größe und leere Dateien werden geprüft")
    void pruefungen() throws Exception {
        Antwort exe = hochladen("virus.exe", "application/x-msdownload", new byte[] {'M', 'Z'}, null);
        assertThat(exe.status()).isEqualTo(415);
        assertThat(exe.text("detail")).isEqualTo("„virus.exe“ hat ein nicht unterstütztes Format. Erlaubt sind PDF, JPG und PNG.");

        Antwort gross = hochladen("scan.jpg", "image/jpeg", new byte[5 * 1024 * 1024 + 1], null);
        assertThat(gross.status()).isEqualTo(413);
        assertThat(gross.text("detail")).isEqualTo("„scan.jpg“ ist größer als 5 MB.");

        assertThat(hochladen("leer.pdf", "application/pdf", new byte[0], null).text("code")).isEqualTo("DATEI_LEER");
        assertThat(hochladen("ohne-typ.pdf", null, PDF, null).text("mimeType")).isEqualTo("application/pdf");

        Antwort ohneDatei = post("/api/dateien", null);
        assertThat(ohneDatei.status()).isEqualTo(400);
    }

    @Test
    @DisplayName("Bei einer Störung sind Uploads nicht möglich")
    void stoerung() throws Exception {
        jdbc.sql("update systemzustand set stoerung = true").update();
        Antwort a = hochladen("Rechnung.pdf", "application/pdf", PDF, null);
        assertThat(a.status()).isEqualTo(503);
        assertThat(a.text("code")).isEqualTo("DIENST_NICHT_ERREICHBAR");
    }
}
