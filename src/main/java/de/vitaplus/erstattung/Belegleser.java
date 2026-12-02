package de.vitaplus.erstattung;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.Inflater;

/**
 * Liest Rechnungen: Textebene aus PDFs (unkomprimiert oder FlateDecode, Objektströme, Schriften mit ToUnicode-Tabelle) und
 * daraus Betrag, Rechnungsdatum, Rechnungsnummer und Rechnungssteller als Vorschlag. Bewusst ohne große Bibliothek: wenig
 * Speicher im Native Image, harte Grenzen gegen präparierte Dateien. Bilder werden nicht gelesen (keine Texterkennung).
 */
public final class Belegleser {

    static final int MAX_ENTPACKT = 8 * 1024 * 1024;
    static final int MAX_OBJEKTE = 20_000;
    static final int MAX_TEXT = 200_000;
    private static final Charset LATIN1 = StandardCharsets.ISO_8859_1;

    private Belegleser() {
    }

    public record Ergebnis(boolean lesbar, boolean bild, Double betrag, String rechnungsdatum, String rechnungsnummer, String leistungserbringer, String hinweis) {
        public boolean vollstaendig() {
            return lesbar && betrag != null && rechnungsdatum != null && leistungserbringer != null;
        }

        public List<String> fehlend() {
            List<String> l = new ArrayList<>();
            if (leistungserbringer == null) l.add("Rechnungssteller");
            if (rechnungsdatum == null) l.add("Rechnungsdatum");
            if (betrag == null) l.add("Rechnungsbetrag");
            return l;
        }
    }

    public static String pruefsumme(byte[] inhalt) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(inhalt));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static Ergebnis lesen(byte[] inhalt, String mimeType) {
        if (mimeType == null || !mimeType.equals("application/pdf")) {
            return new Ergebnis(false, true, null, null, null, null,
                    "Fotos und Scans können wir nicht automatisch lesen. Bitte prüfen Sie Ihre Angaben – die Sachbearbeitung gleicht sie mit dem Beleg ab.");
        }
        String text;
        try {
            text = pdfText(inhalt);
        } catch (RuntimeException e) {
            text = "";
        }
        if (text.replaceAll("\\s", "").length() < 20) {
            return new Ergebnis(false, false, null, null, null, null,
                    "Diese PDF-Datei enthält keinen lesbaren Text (z. B. ein eingescanntes Bild). Bitte prüfen Sie Ihre Angaben.");
        }
        return auswerten(text);
    }

    // ------------------------------------------------------------------ Auswertung

    private static final String BETRAG = "(\\d{1,3}(?:\\.\\d{3})*,\\d{2}|\\d+,\\d{2})";
    private static final Pattern BETRAG_STICHWORT = Pattern.compile(
            "(Gesamtbetrag|Rechnungsbetrag|Endbetrag|Zahlbetrag|zu zahlen(?:der Betrag)?|Gesamtsumme|Summe|Gesamt|Total)\\b[^\\n\\d]{0,40}" + BETRAG,
            Pattern.CASE_INSENSITIVE);
    private static final Pattern BETRAG_EURO = Pattern.compile(BETRAG + "\\s*(?:€|EUR)|(?:€|EUR)\\s*" + BETRAG);
    private static final Pattern DATUM_STICHWORT = Pattern.compile("(Rechnungsdatum|Datum der Rechnung|Rechnung vom|Datum)\\s*:?\\s*(\\d{1,2}\\.\\d{1,2}\\.\\d{2,4})",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern DATUM = Pattern.compile("\\b(\\d{1,2})\\.(\\d{1,2})\\.(\\d{4}|\\d{2})\\b");
    private static final Pattern NUMMER = Pattern.compile(
            "(Rechnungs-?\\s?(?:nummer|nr\\.?)|Rechnung\\s+Nr\\.?|Beleg-?\\s?(?:nummer|nr\\.?))\\s*:?\\s*([A-Za-z0-9][A-Za-z0-9\\-/.]{1,30})",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ERBRINGER = Pattern.compile("(Praxis|Dr\\.|Apotheke|Zentrum|Klinik|Krankenhaus|GmbH|MVZ|Physiotherapie|Zahnarzt|Ärzt|Heilpraktiker|Osteopath|Labor|Sanitätshaus)",
            Pattern.CASE_INSENSITIVE);

    static Double zahl(String s) {
        try {
            return Double.parseDouble(s.replace(".", "").replace(",", "."));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static String isoDatum(String d) {
        Matcher m = DATUM.matcher(d);
        if (!m.find()) return null;
        int t = Integer.parseInt(m.group(1)), mo = Integer.parseInt(m.group(2)), j = Integer.parseInt(m.group(3));
        if (j < 100) j += 2000;
        if (t < 1 || t > 31 || mo < 1 || mo > 12 || j < 2000 || j > 2100) return null;
        try {
            return java.time.LocalDate.of(j, mo, t).toString();
        } catch (java.time.DateTimeException e) {
            return null;
        }
    }

    public static Ergebnis auswerten(String text) {
        Double betrag = null;
        Matcher m = BETRAG_STICHWORT.matcher(text);
        // Der letzte Treffer mit Stichwort ist meist die Endsumme
        while (m.find()) betrag = zahl(m.group(2));
        if (betrag == null) {
            Matcher e = BETRAG_EURO.matcher(text);
            while (e.find()) {
                Double z = zahl(e.group(1) != null ? e.group(1) : e.group(2));
                if (z != null && (betrag == null || z > betrag)) betrag = z;
            }
        }
        String datum = null;
        Matcher d = DATUM_STICHWORT.matcher(text);
        if (d.find()) datum = isoDatum(d.group(2));
        if (datum == null) {
            Matcher a = DATUM.matcher(text);
            while (a.find() && datum == null) datum = isoDatum(a.group());
        }
        String nummer = null;
        Matcher n = NUMMER.matcher(text);
        if (n.find()) nummer = n.group(2).replaceAll("[.]$", "");
        String erbringer = null;
        String erste = null;
        for (String zeile : text.split("\\n")) {
            String z = zeile.strip().replaceAll("\\s+", " ");
            if (z.length() < 3 || !z.matches(".*\\p{L}{2,}.*") || z.toLowerCase(Locale.GERMAN).startsWith("rechnung")) continue;
            if (erste == null) erste = z;
            if (ERBRINGER.matcher(z).find()) {
                erbringer = z;
                break;
            }
        }
        if (erbringer == null) erbringer = erste;
        if (erbringer != null && erbringer.length() > 80) erbringer = erbringer.substring(0, 80).strip();
        Ergebnis r = new Ergebnis(true, false, betrag, datum, nummer, erbringer, null);
        String hinweis = r.vollstaendig() ? "Wir haben die Angaben aus Ihrer Rechnung übernommen. Bitte prüfen Sie sie."
                : "Wir konnten nicht alles lesen – es fehlt: " + String.join(", ", r.fehlend()) + ". Bitte ergänzen Sie die Angaben.";
        return new Ergebnis(true, false, betrag, datum, nummer, erbringer, hinweis);
    }

    // ------------------------------------------------------------------ PDF

    private record Objekt(String dict, byte[] stream) {
    }

    private static final Pattern OBJ = Pattern.compile("(\\d+)\\s+\\d+\\s+obj\\b");
    private static final Pattern REF = Pattern.compile("(\\d+)\\s+0\\s+R");

    /** Textebene eines PDFs (leer, wenn nicht lesbar) */
    public static String pdfText(byte[] pdf) {
        String roh = new String(pdf, LATIN1);
        if (!roh.startsWith("%PDF")) return "";
        Map<Integer, Objekt> objekte = new HashMap<>();
        int[] entpackt = {0};
        Matcher m = OBJ.matcher(roh);
        while (m.find() && objekte.size() < MAX_OBJEKTE) {
            int nr = Integer.parseInt(m.group(1));
            int beginn = m.end();
            int ende = roh.indexOf("endobj", beginn);
            if (ende < 0) break;
            String koerper = roh.substring(beginn, ende);
            int s = koerper.indexOf("stream");
            byte[] daten = null;
            String dict = koerper;
            if (s >= 0 && koerper.indexOf("endstream", s) > 0) {
                dict = koerper.substring(0, s);
                int start = s + 6;
                if (start < koerper.length() && koerper.charAt(start) == '\r') start++;
                if (start < koerper.length() && koerper.charAt(start) == '\n') start++;
                int stop = koerper.lastIndexOf("endstream");
                byte[] b = koerper.substring(start, stop).getBytes(LATIN1);
                daten = dict.contains("/FlateDecode") ? entpacken(b, entpackt) : b;
            }
            objekte.put(nr, new Objekt(dict, daten));
            m.region(ende, roh.length());
        }
        // Objektströme (PDF 1.5): darin liegen u. a. Schriften und Seitenressourcen
        for (Objekt o : new ArrayList<>(objekte.values())) {
            if (o.stream() == null || !o.dict().contains("/ObjStm")) continue;
            Matcher first = Pattern.compile("/First\\s+(\\d+)").matcher(o.dict());
            if (!first.find()) continue;
            int ab = Integer.parseInt(first.group(1));
            String inhalt = new String(o.stream(), LATIN1);
            if (ab > inhalt.length()) continue;
            String[] kopf = inhalt.substring(0, ab).trim().split("\\s+");
            for (int i = 0; i + 1 < kopf.length; i += 2) {
                int nr = Integer.parseInt(kopf[i]);
                int von = ab + Integer.parseInt(kopf[i + 1]);
                int bis = i + 3 < kopf.length ? ab + Integer.parseInt(kopf[i + 3]) : inhalt.length();
                if (von < bis && bis <= inhalt.length()) objekte.putIfAbsent(nr, new Objekt(inhalt.substring(von, bis), null));
            }
        }
        // Schriften: Ressourcenname → ToUnicode-Tabelle
        Map<String, Map<String, String>> schriften = new HashMap<>();
        Map<String, Integer> bytesJeZeichen = new HashMap<>();
        Pattern fontDict = Pattern.compile("/Font\\s*(<<(?:[^<>]|<<[^<>]*>>)*>>|(\\d+)\\s+0\\s+R)");
        Pattern eintrag = Pattern.compile("/([A-Za-z0-9_.+-]+)\\s+(\\d+)\\s+0\\s+R");
        for (Objekt o : objekte.values()) {
            Matcher f = fontDict.matcher(o.dict());
            while (f.find()) {
                String fd = f.group(2) != null ? objekte.getOrDefault(Integer.parseInt(f.group(2)), new Objekt("", null)).dict() : f.group(1);
                Matcher e = eintrag.matcher(fd);
                while (e.find()) {
                    String name = e.group(1);
                    if (schriften.containsKey(name)) continue;
                    Objekt font = objekte.get(Integer.parseInt(e.group(2)));
                    if (font == null) continue;
                    Matcher tu = Pattern.compile("/ToUnicode\\s+(\\d+)\\s+0\\s+R").matcher(font.dict());
                    Map<String, String> cmap = new HashMap<>();
                    int breite = font.dict().contains("/Type0") || font.dict().contains("Identity-H") ? 2 : 1;
                    if (tu.find()) {
                        Objekt c = objekte.get(Integer.parseInt(tu.group(1)));
                        if (c != null && c.stream() != null) breite = cmapLesen(new String(c.stream(), LATIN1), cmap, breite);
                    }
                    schriften.put(name, cmap);
                    bytesJeZeichen.put(name, breite);
                }
            }
        }
        StringBuilder text = new StringBuilder();
        for (Objekt o : objekte.values()) {
            if (o.stream() == null || o.dict().contains("/ObjStm") || o.dict().contains("/XRef") || o.dict().contains("/Font")
                    || o.dict().contains("/Subtype /Image") || o.dict().contains("/Subtype/Image")) {
                continue;
            }
            String inhalt = new String(o.stream(), LATIN1);
            if (!inhalt.contains("BT") || !(inhalt.contains("Tj") || inhalt.contains("TJ"))) continue;
            inhaltLesen(inhalt, schriften, bytesJeZeichen, text);
            if (text.length() > MAX_TEXT) break;
        }
        return normalisieren(text.toString());
    }

    /**
     * Schriftsatzprogramme setzen Zeichenfolgen bei Unterschneidungen neu an; dadurch entstehen Lücken mitten in Zahlen und
     * vor Bindestrichen („1 10,50“, „14.1 1.2026“, „PT -2026“). Diese werden geschlossen.
     */
    static String normalisieren(String t) {
        String x = t;
        x = x.replaceAll("(?<=\\S)[ \\t]+-(?=\\S)", "-");
        return x.replaceAll("\\n[ \\t]+", "\n");
    }

    private static byte[] entpacken(byte[] b, int[] bisher) {
        Inflater inf = new Inflater();
        try {
            inf.setInput(b);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] puffer = new byte[8192];
            while (!inf.finished()) {
                int n = inf.inflate(puffer);
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break;
                out.write(puffer, 0, n);
                bisher[0] += n;
                if (bisher[0] > MAX_ENTPACKT) throw new IllegalStateException("PDF zu groß zum Lesen");
            }
            return out.toByteArray();
        } catch (java.util.zip.DataFormatException e) {
            return new byte[0];
        } finally {
            inf.end();
        }
    }

    /** bfchar/bfrange einer ToUnicode-CMap; liefert die Code-Breite in Bytes */
    static int cmapLesen(String cmap, Map<String, String> ziel, int breite) {
        Matcher raum = Pattern.compile("begincodespacerange\\s*<([0-9A-Fa-f]+)>").matcher(cmap);
        if (raum.find()) breite = Math.max(1, raum.group(1).length() / 2);
        Matcher bl = Pattern.compile("beginbfchar(.*?)endbfchar", Pattern.DOTALL).matcher(cmap);
        while (bl.find()) {
            Matcher p = Pattern.compile("<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]*)>").matcher(bl.group(1));
            while (p.find()) ziel.put(p.group(1).toUpperCase(), utf16(p.group(2)));
        }
        Matcher br = Pattern.compile("beginbfrange(.*?)endbfrange", Pattern.DOTALL).matcher(cmap);
        while (br.find()) {
            Matcher p = Pattern.compile("<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>\\s*(<([0-9A-Fa-f]*)>|\\[([^\\]]*)\\])").matcher(br.group(1));
            while (p.find()) {
                int lo = Integer.parseInt(p.group(1), 16), hi = Integer.parseInt(p.group(2), 16);
                if (hi - lo > 5000) continue;
                int stellen = p.group(1).length();
                if (p.group(4) != null) {
                    int basis = p.group(4).isEmpty() ? 0 : Integer.parseInt(p.group(4).substring(Math.max(0, p.group(4).length() - 4)), 16);
                    String praefix = p.group(4).length() > 4 ? utf16(p.group(4).substring(0, p.group(4).length() - 4)) : "";
                    for (int c = lo; c <= hi; c++) ziel.put(String.format("%0" + stellen + "X", c), praefix + (char) (basis + c - lo));
                } else {
                    Matcher w = Pattern.compile("<([0-9A-Fa-f]*)>").matcher(p.group(5));
                    for (int c = lo; c <= hi && w.find(); c++) ziel.put(String.format("%0" + stellen + "X", c), utf16(w.group(1)));
                }
            }
        }
        return breite;
    }

    private static String utf16(String hex) {
        if (hex.isEmpty() || hex.length() % 4 != 0) return "";
        return new String(HexFormat.of().parseHex(hex), StandardCharsets.UTF_16BE);
    }

    /** Textoperatoren eines Inhaltsstroms: Tf, Tj, TJ, ' und " sowie Zeilenwechsel (Td, TD, T*, Tm, ET) */
    private static void inhaltLesen(String s, Map<String, Map<String, String>> schriften, Map<String, Integer> breiten, StringBuilder text) {
        String schrift = null;
        List<Object> operanden = new ArrayList<>();
        int i = 0, n = s.length();
        double letzteY = Double.NaN;
        while (i < n) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (c == '%') {
                while (i < n && s.charAt(i) != '\n' && s.charAt(i) != '\r') i++;
            } else if (c == '(') {
                StringBuilder b = new StringBuilder();
                i = literal(s, i + 1, b);
                operanden.add(b.toString().getBytes(LATIN1));
            } else if (c == '<' && i + 1 < n && s.charAt(i + 1) != '<') {
                int e = s.indexOf('>', i);
                if (e < 0) break;
                String hex = s.substring(i + 1, e).replaceAll("\\s", "");
                if (hex.length() % 2 == 1) hex += "0";
                operanden.add(hex.matches("[0-9A-Fa-f]*") ? HexFormat.of().parseHex(hex) : new byte[0]);
                i = e + 1;
            } else if (c == '[') {
                List<Object> feld = new ArrayList<>();
                i++;
                while (i < n && s.charAt(i) != ']') {
                    char x = s.charAt(i);
                    if (x == '(') {
                        StringBuilder b = new StringBuilder();
                        i = literal(s, i + 1, b);
                        feld.add(b.toString().getBytes(LATIN1));
                    } else if (x == '<') {
                        int e = s.indexOf('>', i);
                        if (e < 0) break;
                        String hex = s.substring(i + 1, e).replaceAll("\\s", "");
                        if (hex.length() % 2 == 1) hex += "0";
                        feld.add(hex.matches("[0-9A-Fa-f]*") ? HexFormat.of().parseHex(hex) : new byte[0]);
                        i = e + 1;
                    } else if (x == '-' || x == '.' || Character.isDigit(x)) {
                        int a = i;
                        while (i < n && (s.charAt(i) == '-' || s.charAt(i) == '.' || Character.isDigit(s.charAt(i)))) i++;
                        try {
                            feld.add(Double.parseDouble(s.substring(a, i)));
                        } catch (NumberFormatException e) {
                            // ignorieren
                        }
                    } else {
                        i++;
                    }
                }
                i++;
                operanden.add(feld);
            } else if (c == '/') {
                int a = ++i;
                while (i < n && !Character.isWhitespace(s.charAt(i)) && "/[]()<>".indexOf(s.charAt(i)) < 0) i++;
                operanden.add("/" + s.substring(a, i));
            } else if (c == '-' || c == '.' || c == '+' || Character.isDigit(c)) {
                int a = i;
                while (i < n && (s.charAt(i) == '-' || s.charAt(i) == '+' || s.charAt(i) == '.' || Character.isDigit(s.charAt(i)))) i++;
                try {
                    operanden.add(Double.parseDouble(s.substring(a, i)));
                } catch (NumberFormatException e) {
                    operanden.add(0d);
                }
            } else if (c == '<' || c == '>' || c == ']' || c == ')' || c == '{' || c == '}') {
                i++;
            } else {
                int a = i;
                while (i < n && !Character.isWhitespace(s.charAt(i)) && "/[]()<>%".indexOf(s.charAt(i)) < 0) i++;
                String op = s.substring(a, Math.max(i, a + 1));
                if (i == a) i++;
                switch (op) {
                    case "Tf" -> {
                        for (Object o : operanden) if (o instanceof String name && name.startsWith("/")) schrift = name.substring(1);
                    }
                    case "Tj", "'", "\"" -> {
                        if ("'".equals(op) || "\"".equals(op)) zeilenende(text);
                        for (Object o : operanden) if (o instanceof byte[] b) text.append(dekodieren(b, schrift, schriften, breiten));
                    }
                    case "TJ" -> {
                        for (Object o : operanden) {
                            if (!(o instanceof List<?> feld)) continue;
                            for (Object x : feld) {
                                if (x instanceof byte[] b) text.append(dekodieren(b, schrift, schriften, breiten));
                                else if (x instanceof Double abstand && abstand < -200) text.append(' ');
                            }
                        }
                    }
                    case "Td", "TD" -> {
                        if (operanden.size() >= 2 && operanden.get(operanden.size() - 1) instanceof Double ty) {
                            if (Math.abs(ty) > 0.5) zeilenende(text);
                        }
                    }
                    case "Tm" -> {
                        if (operanden.size() >= 6 && operanden.get(5) instanceof Double y) {
                            if (Double.isNaN(letzteY) || Math.abs(y - letzteY) > 0.5) zeilenende(text);
                            else text.append(' ');
                            letzteY = y;
                        }
                    }
                    case "T*", "ET" -> zeilenende(text);
                    default -> {
                        // andere Operatoren (Grafik, Farben) ohne Text
                    }
                }
                operanden.clear();
            }
        }
        zeilenende(text);
    }

    private static void zeilenende(StringBuilder t) {
        if (t.length() > 0 && t.charAt(t.length() - 1) != '\n') t.append('\n');
    }

    private static int literal(String s, int i, StringBuilder b) {
        int tiefe = 1, n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < n) {
                char x = s.charAt(i + 1);
                switch (x) {
                    case 'n' -> b.append('\n');
                    case 'r' -> b.append('\r');
                    case 't' -> b.append('\t');
                    case 'b', 'f' -> { }
                    case '(', ')', '\\' -> b.append(x);
                    case '\r', '\n' -> { }
                    default -> {
                        if (x >= '0' && x <= '7') {
                            int a = i + 1, e = a;
                            while (e < n && e < a + 3 && s.charAt(e) >= '0' && s.charAt(e) <= '7') e++;
                            b.append((char) (Integer.parseInt(s.substring(a, e), 8) & 0xFF));
                            i = e;
                            continue;
                        }
                        b.append(x);
                    }
                }
                i += 2;
                continue;
            }
            if (c == '(') tiefe++;
            if (c == ')' && --tiefe == 0) return i + 1;
            b.append(c);
            i++;
        }
        return n;
    }

    private static String dekodieren(byte[] b, String schrift, Map<String, Map<String, String>> schriften, Map<String, Integer> breiten) {
        Map<String, String> cmap = schrift == null ? null : schriften.get(schrift);
        if (cmap == null || cmap.isEmpty()) return windows1252(b, 0, b.length);
        int breite = breiten.getOrDefault(schrift, 1);
        StringBuilder t = new StringBuilder();
        for (int i = 0; i + breite <= b.length; i += breite) {
            String code = HexFormat.of().withUpperCase().formatHex(b, i, i + breite);
            String u = cmap.get(code);
            t.append(u != null ? u : breite == 1 ? windows1252(b, i, 1) : "");
        }
        return t.toString();
    }

    /** Zeichen 0x80–0x9F von Windows-1252 (sonst wie ISO-8859-1); im Native Image ist der Zeichensatz nicht enthalten */
    private static final String CP1252_80 = "€\u0081‚ƒ„…†‡ˆ‰Š‹Œ\u008DŽ\u008F\u0090‘’“”•–—˜™š›œ\u009DžŸ";

    static String windows1252(byte[] b, int von, int anzahl) {
        StringBuilder t = new StringBuilder(anzahl);
        for (int i = von; i < von + anzahl; i++) {
            int c = b[i] & 0xFF;
            t.append(c >= 0x80 && c <= 0x9F ? CP1252_80.charAt(c - 0x80) : (char) c);
        }
        return t.toString();
    }
}
