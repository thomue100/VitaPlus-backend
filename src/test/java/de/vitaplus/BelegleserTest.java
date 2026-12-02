package de.vitaplus;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import de.vitaplus.erstattung.Belegleser;

class BelegleserTest {

    @Test
    @DisplayName("PDF aus dem Browser (komprimiert, Unicode-Schrift): Betrag, Datum, Nummer, Rechnungssteller")
    void chromePdf() throws Exception {
        byte[] pdf = getClass().getResourceAsStream("/belege/rechnung-chrome.pdf").readAllBytes();
        Belegleser.Ergebnis r = Belegleser.lesen(pdf, "application/pdf");
        assertThat(r.lesbar()).as(r.toString()).isTrue();
        assertThat(r.betrag()).isEqualTo(110.50);
        assertThat(r.rechnungsdatum()).isEqualTo("2026-11-14");
        assertThat(r.rechnungsnummer()).isEqualTo("PT-2026-0815");
        assertThat(r.leistungserbringer()).contains("Physiotherapie Müller");
        assertThat(r.vollstaendig()).isTrue();
    }

    @Test
    @DisplayName("Einfaches PDF ohne Kompression; Bild nicht lesbar; PDF ohne Text unvollständig")
    void einfach() {
        String inhalt = "BT /F1 12 Tf 72 720 Td (Zahnarztpraxis Dr. Berg) Tj 0 -20 Td (Rechnung Nr. ZA-77) Tj 0 -20 Td (Datum: 03.11.2026) Tj "
                + "0 -20 Td (Rechnungsbetrag 1.234,56 EUR) Tj ET";
        String pdf = "%PDF-1.4\n1 0 obj << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> endobj\n"
                + "2 0 obj << /Font << /F1 1 0 R >> >> endobj\n3 0 obj << /Length " + inhalt.length() + " >>\nstream\n" + inhalt + "\nendstream\nendobj\n%%EOF";
        Belegleser.Ergebnis r = Belegleser.lesen(pdf.getBytes(StandardCharsets.ISO_8859_1), "application/pdf");
        assertThat(r.betrag()).isEqualTo(1234.56);
        assertThat(r.rechnungsdatum()).isEqualTo("2026-11-03");
        assertThat(r.rechnungsnummer()).isEqualTo("ZA-77");
        assertThat(r.leistungserbringer()).isEqualTo("Zahnarztpraxis Dr. Berg");
        assertThat(Belegleser.lesen(new byte[] {(byte) 0xFF, (byte) 0xD8, 1, 2}, "image/jpeg").bild()).isTrue();
        assertThat(Belegleser.lesen("%PDF-1.4\n%%EOF".getBytes(StandardCharsets.ISO_8859_1), "application/pdf").lesbar()).isFalse();
        Belegleser.Ergebnis teil = Belegleser.auswerten("Praxis Dr. Klein\nVielen Dank für Ihren Besuch\n");
        assertThat(teil.vollstaendig()).isFalse();
        assertThat(teil.fehlend()).contains("Rechnungsbetrag", "Rechnungsdatum");
    }
}
