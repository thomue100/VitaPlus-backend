package de.vitaplus.gemeinsam;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Einfache PDF-Dokumente aus Textzeilen (A4, Helvetica, WinAnsi, automatischer Seitenumbruch) – ohne Bibliothek, damit
 * das Native Image schlank bleibt. Zeilen, die mit „# “ beginnen, werden als Überschrift gesetzt.
 */
public final class PdfSchreiber {

    private static final int ZEILEN_JE_SEITE = 52;
    private static final int MAX_ZEICHEN = 95;
    private static final String CP1252_80 = "€\u0081‚ƒ„…†‡ˆ‰Š‹Œ\u008DŽ\u008F\u0090‘’“”•–—˜™š›œ\u009DžŸ";

    private PdfSchreiber() {
    }

    /** Zeichen in WinAnsi (Windows-1252) als PDF-Zeichenkette, unbekannte Zeichen als „?“ */
    static String text(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) {
            int code;
            if (c < 0x80 || (c >= 0xA0 && c <= 0xFF)) code = c;
            else {
                int i = CP1252_80.indexOf(c);
                code = i >= 0 ? 0x80 + i : '?';
            }
            if (code == '(' || code == ')' || code == '\\') b.append('\\').append((char) code);
            else if (code < 0x20) b.append(' ');
            else if (code > 0x7E) b.append('\\').append(String.format("%03o", code));
            else b.append((char) code);
        }
        return b.toString();
    }

    private static List<String> umbrechen(List<String> zeilen) {
        List<String> l = new ArrayList<>();
        for (String z : zeilen) {
            String rest = z == null ? "" : z;
            while (rest.length() > MAX_ZEICHEN) {
                int bruch = rest.lastIndexOf(' ', MAX_ZEICHEN);
                if (bruch < 20) bruch = MAX_ZEICHEN;
                l.add(rest.substring(0, bruch));
                rest = "  " + rest.substring(bruch).strip();
            }
            l.add(rest);
        }
        return l;
    }

    public static byte[] erzeugen(String titel, List<String> zeilen) {
        List<String> alle = umbrechen(zeilen);
        List<List<String>> seiten = new ArrayList<>();
        for (int i = 0; i < alle.size(); i += ZEILEN_JE_SEITE) seiten.add(alle.subList(i, Math.min(alle.size(), i + ZEILEN_JE_SEITE)));
        if (seiten.isEmpty()) seiten.add(List.of());
        List<String> objekte = new ArrayList<>();
        objekte.add("<< /Type /Catalog /Pages 2 0 R >>");
        StringBuilder kinder = new StringBuilder();
        for (int i = 0; i < seiten.size(); i++) kinder.append(5 + 2 * i).append(" 0 R ");
        objekte.add("<< /Type /Pages /Kids [" + kinder + "] /Count " + seiten.size() + " >>");
        objekte.add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>");
        objekte.add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold /Encoding /WinAnsiEncoding >>");
        for (int s = 0; s < seiten.size(); s++) {
            StringBuilder inhalt = new StringBuilder("BT\n");
            int y = 800;
            if (s == 0) {
                inhalt.append("/F2 15 Tf 56 ").append(y).append(" Td (").append(text(titel)).append(") Tj\n");
                y -= 26;
                inhalt.append("ET\nBT\n");
            }
            inhalt.append("56 ").append(y).append(" Td\n");
            for (String z : seiten.get(s)) {
                boolean ueberschrift = z.startsWith("# ");
                inhalt.append(ueberschrift ? "/F2 11 Tf" : "/F1 10 Tf").append(" (").append(text(ueberschrift ? z.substring(2) : z)).append(") Tj 0 -14 Td\n");
            }
            inhalt.append("ET\nBT /F1 8 Tf 56 30 Td (").append(text("Seite " + (s + 1) + " von " + seiten.size() + " – VitaPlus")).append(") Tj ET\n");
            int nr = objekte.size() + 1;
            objekte.add("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 3 0 R /F2 4 0 R >> >> /Contents " + (nr + 1) + " 0 R >>");
            byte[] strom = inhalt.toString().getBytes(StandardCharsets.ISO_8859_1);
            objekte.add("<< /Length " + strom.length + " >>\nstream\n" + inhalt + "endstream");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        List<Integer> positionen = new ArrayList<>();
        schreiben(out, "%PDF-1.4\n");
        for (int i = 0; i < objekte.size(); i++) {
            positionen.add(out.size());
            schreiben(out, (i + 1) + " 0 obj\n" + objekte.get(i) + "\nendobj\n");
        }
        int xref = out.size();
        StringBuilder x = new StringBuilder("xref\n0 " + (objekte.size() + 1) + "\n0000000000 65535 f \n");
        for (int p : positionen) x.append(String.format("%010d 00000 n \n", p));
        x.append("trailer\n<< /Size ").append(objekte.size() + 1).append(" /Root 1 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n");
        schreiben(out, x.toString());
        return out.toByteArray();
    }

    private static void schreiben(ByteArrayOutputStream out, String s) {
        out.writeBytes(s.getBytes(StandardCharsets.ISO_8859_1));
    }
}
