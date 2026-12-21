package de.vitaplus.kundenservice;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import de.vitaplus.assistenz.KiModelle;
import de.vitaplus.assistenz.KiProtokoll;
import de.vitaplus.assistenz.KiVerzeichnis;
import de.vitaplus.assistenz.Spracherkennung;
import de.vitaplus.assistenz.Textmodell.Einordnung;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * KI im Posteingang des Kontaktcenters: ordnet schriftliche Eingänge einem Anliegen zu (Textmodell, vorher die Schutzregel für
 * Leistungsbezug), erkennt Sprache und Dringlichkeit und schlägt die zuständige Abteilung vor. Das Ergebnis ist ein gekennzeichneter
 * Vorschlag am Kontakt ({@code ki}) und im KI-Protokoll; Mitarbeitende übernehmen, ändern oder lehnen ihn ab.
 */
@Component
public class Posteingangsanalyse {

    public static final String OBJEKT = "KONTAKT";
    public static final String SCHUTZREGEL = "Schutzregel Leistungsbezug";

    private static final Pattern DRINGEND = Pattern.compile("(?iu)\\b(dringend\\w*|eilig\\w*|eilt|sofort|umgehend|unverzüglich|frist\\w*|"
            + "letzte mahnung|mahnung|vollstreckung\\w*|säumnis\\w*|heute noch|spätestens|bis morgen|bis (montag|dienstag|mittwoch|donnerstag|freitag|samstag)|"
            + "bis zum \\d{1,2}\\.)");

    private final KiModelle modelle;
    private final KiProtokoll protokoll;
    private final JsonMapper json;

    public Posteingangsanalyse(KiModelle modelle, KiProtokoll protokoll, JsonMapper json) {
        this.modelle = modelle;
        this.protokoll = protokoll;
        this.json = json;
    }

    /** Wird ein Eingang dieses Kanals in dieser Richtung von der KI eingeordnet? (schriftlich und eingehend) */
    public static boolean zustaendig(String kanal, String richtung) {
        return "EIN".equals(richtung) && !Kontaktregeln.MUENDLICH.contains(kanal);
    }

    /** Dringlichkeit nach Merkwörtern und genannten Terminen */
    static ObjectNode dringlichkeit(String text, JsonMapper json) {
        List<String> m = new ArrayList<>();
        Matcher x = DRINGEND.matcher(text == null ? "" : text);
        while (x.find() && m.size() < 3) {
            String w = x.group(1).toLowerCase(Locale.GERMAN);
            if (!m.contains(w)) m.add(w);
        }
        ObjectNode o = json.createObjectNode().put("stufe", m.isEmpty() ? "NORMAL" : "HOCH");
        o.set("merkmale", json.valueToTree(m));
        return o;
    }

    /**
     * Analysiert den Eingang, setzt Anliegen und KI-Vorschlag am Kontakt und hält den Vorschlag im KI-Protokoll fest.
     * Der Kontakt braucht bereits seine ID.
     */
    public void analysieren(ObjectNode c) {
        String betreff = c.path("betreff").asString(""), inhalt = c.path("inhalt").asString("");
        String text = betreff + "\n" + inhalt;
        ObjectNode ki = json.createObjectNode();
        List<String> begruendung = new ArrayList<>();
        String regel = Kontaktregeln.anliegenErkennen(betreff, inhalt);
        String modell;
        if (Kontaktregeln.leistungsbezogenesAnliegen(regel)) {
            // Schutzregel: Leistungsbezug geht an die Sachbearbeitung, das Textmodell wird nicht angewendet
            ki.put("anliegen", regel).put("wahrscheinlichkeit", 1.0).put("sicher", true).put("schutzregel", true);
            ki.put("schutzwort", Kontaktregeln.schlagwort(regel, betreff, inhalt));
            begruendung.add("Leistungsbezug erkannt – Weiterleitung an die Sachbearbeitung, keine weitere Auswertung des Textes");
            modell = SCHUTZREGEL;
        } else {
            KiModelle.Stand st = modelle.aktuell(KiVerzeichnis.POSTEINGANG_ANLIEGEN);
            Einordnung e = st.modell().einordnen(text);
            ki.put("anliegen", e.klasse()).put("wahrscheinlichkeit", Math.round(e.wahrscheinlichkeit() * 100) / 100.0).put("sicher", e.sicher()).put("schutzregel", false);
            ArrayNode alt = ki.putArray("alternativen");
            for (Map.Entry<String, Double> v : e.verteilung().entrySet()) {
                if (!v.getKey().equals(e.klasse()) && v.getValue() >= 0.05 && alt.size() < 2) {
                    alt.addObject().put("anliegen", v.getKey()).put("anliegenText", Kontaktregeln.ANLIEGEN.get(v.getKey()))
                            .put("wahrscheinlichkeit", Math.round(v.getValue() * 100) / 100.0);
                }
            }
            if (!e.merkmale().isEmpty()) begruendung.add("Ausschlaggebende Wörter: " + String.join(", ", e.merkmale()));
            if (!e.sicher()) begruendung.add("Geringe Sicherheit – bitte besonders prüfen");
            ki.set("merkmale", json.valueToTree(e.merkmale()));
            modell = st.bezeichnung(KiVerzeichnis.POSTEINGANG_ANLIEGEN);
        }
        String anliegen = ki.path("anliegen").asString();
        ki.put("anliegenText", Kontaktregeln.ANLIEGEN.get(anliegen));
        String abteilung = Kontaktregeln.ZUSTAENDIGKEIT.getOrDefault(anliegen, "KUNDENBERATUNG");
        ki.put("weiterleitung", abteilung).put("weiterleitungText", Kontaktregeln.ABTEILUNGEN.get(abteilung));
        Spracherkennung.Ergebnis sp = Spracherkennung.erkennen(text);
        ki.putObject("sprache").put("code", sp.sprache()).put("name", sp.name()).put("sicher", sp.sicher()).set("merkmale", json.valueToTree(sp.merkmale()));
        ki.set("dringlichkeit", dringlichkeit(text, json));
        ki.set("begruendung", json.valueToTree(begruendung));
        ki.put("modell", modell);
        ObjectNode vorschlag = json.createObjectNode().put("anliegen", anliegen).put("weiterleitung", abteilung)
                .put("wahrscheinlichkeit", ki.path("wahrscheinlichkeit").asDouble()).put("sprache", sp.sprache())
                .put("dringlichkeit", ki.path("dringlichkeit").path("stufe").asString());
        vorschlag.put("text", "Anliegen „" + Kontaktregeln.ANLIEGEN.get(anliegen) + "“, Weiterleitung an „" + Kontaktregeln.ABTEILUNGEN.get(abteilung) + "“, "
                + sp.name() + ("HOCH".equals(ki.path("dringlichkeit").path("stufe").asString()) ? ", dringlich" : ""));
        ObjectNode v = protokoll.erfassen(KiVerzeichnis.POSTEINGANG_ANLIEGEN, OBJEKT, c.path("id").asString(), vorschlag, begruendung, modell);
        ki.put("vorschlagId", v.path("id").asString()).put("status", KiProtokoll.OFFEN);
        c.set("ki", ki);
        c.put("anliegen", anliegen).put("anliegenErkannt", true);
    }

    /** Ansicht des KI-Vorschlags: Ohne Leistungsbezug-Berechtigung keine Wörter aus geschützten Texten */
    static void fuerAnsicht(ObjectNode o, boolean geschuetzt) {
        if (!(o.path("ki") instanceof ObjectNode ki)) return;
        ki.put("statusText", KiProtokoll.STATUS.getOrDefault(ki.path("status").asString(), ""));
        if (geschuetzt) {
            ki.remove(List.of("schutzwort", "merkmale"));
            ((ObjectNode) ki.path("sprache")).putArray("merkmale");
            ((ObjectNode) ki.path("dringlichkeit")).putArray("merkmale");
        } else if (ki.path("schutzregel").asBoolean(false) && !ki.path("schutzwort").asString("").isEmpty()) {
            ki.withArray("begruendung").insert(0, "Schutzregel: Wort „" + ki.path("schutzwort").asString() + "“");
        }
    }
}
