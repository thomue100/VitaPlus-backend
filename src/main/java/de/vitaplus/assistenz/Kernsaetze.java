package de.vitaplus.assistenz;

import java.util.HashSet;
import java.util.regex.Pattern;

/**
 * Extraktive Zusammenfassung einer Nachricht: der Satz mit dem meisten Inhalt. Gezählt werden die verschiedenen Inhaltswörter;
 * Fragen, Bitten und genannte Fristen zählen zusätzlich. Anrede und Grußformel werden übergangen. Der Satz wird unverändert
 * übernommen (höchstens gekürzt) – es wird kein Text erzeugt.
 */
public final class Kernsaetze {

    private Kernsaetze() {
    }

    private static final Pattern SATZENDE = Pattern.compile("(?<=[.!?])\\s+|\\n+");
    private static final Pattern ANREDE = Pattern.compile("(?iu)^(guten\\s+(tag|morgen|abend)|hallo|moin|sehr\\s+geehrte[^,]*|liebe[sr]?\\s+[^,]*)\\s*[,!.]?\\s*");
    private static final Pattern GRUSS = Pattern.compile("(?iu)^((viele|beste|freundliche|liebe|herzliche)\\s+grü(ß|ss)e|mit\\s+freundlichen\\s+grü(ß|ss)en|vielen\\s+dank|danke|mfg)\\b.*");
    private static final Pattern BITTE = Pattern.compile("(?iu)\\b(bitte|brauch\\w*|benötig\\w*|beantrag\\w*|möchte|können\\s+sie|kann\\s+(er|sie|ich)|muss\\s+ich|wann|warum|erklären)\\b");
    private static final Pattern FRIST = Pattern.compile("(?iu)\\b(bis|frist|montag|dienstag|mittwoch|donnerstag|freitag|samstag|sonntag|morgen|sofort|dringend|umgehend)\\b|\\d{1,2}\\.\\d{1,2}\\.");

    /**
     * Der Kernsatz des Textes: der Satz mit dem meisten Inhalt und – wenn es ein anderer ist – die wichtigste Frage oder Bitte;
     * leer, wenn der Text keinen Inhalt hat; höchstens {@code max} Zeichen.
     */
    public static String kernsatz(String text, int max) {
        if (text == null || text.isBlank()) return "";
        String aussage = "", frage = "";
        int aussageWert = 0, frageWert = 0, aussageNr = -1, frageNr = -1, nr = 0;
        for (String roh : SATZENDE.split(text.strip())) {
            String s = ANREDE.matcher(roh.strip()).replaceFirst("").strip();
            if (s.isEmpty() || GRUSS.matcher(s).matches()) continue;
            int inhalt = new HashSet<>(Textaufbereitung.grundformen(s)).size();
            if (inhalt == 0) continue;
            int wert = inhalt + (FRIST.matcher(s).find() ? 1 : 0);
            boolean bittet = s.contains("?") || BITTE.matcher(s).find();
            if (wert > aussageWert) {
                aussageWert = wert;
                aussage = s;
                aussageNr = nr;
            }
            if (bittet && wert > frageWert) {
                frageWert = wert;
                frage = s;
                frageNr = nr;
            }
            nr++;
        }
        String r = frage.isEmpty() || frageNr == aussageNr ? aussage : aussageNr < frageNr ? aussage + " " + frage : frage + " " + aussage;
        if (!r.isEmpty()) r = Character.toUpperCase(r.charAt(0)) + r.substring(1);
        return r.length() <= max ? r : r.substring(0, max - 1).strip() + "…";
    }
}
