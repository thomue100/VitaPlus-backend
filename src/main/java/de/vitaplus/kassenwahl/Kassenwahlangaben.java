package de.vitaplus.kassenwahl;

import de.vitaplus.gemeinsam.JsWerte;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.Map;

/**
 * Übersetzt die Angaben des Mitgliedsantrags in die Angaben der Kassenwahlregeln (Beitritt) und Feldnamen der Regeln
 * zurück in Formularfelder. Gegenstück: kassenwahlangaben.ts im Frontend.
 */
public final class Kassenwahlangaben {

    private Kassenwahlangaben() {
    }

    /** Beschäftigungsstatus des Antrags → künftiger Status im Sinne der Regeln */
    private static final Map<String, String> STATUS = Map.of("ANGESTELLT", "BESCHAEFTIGT", "AUSZUBILDEND", "BESCHAEFTIGT", "STUDENT", "STUDENT",
            "SELBSTSTAENDIG", "SELBSTSTAENDIG", "RENTNER", "RENTNER", "ARBEITSLOS", "ALG");

    /** Regelfeld → Formularfeld, wo die Namen abweichen */
    private static final Map<String, String> FELDER = Map.of("statusKuenftig", "status", "bruttoMonat", "brutto", "wunschBeginn", "beginn",
            "wechselart", "statusBisher");

    /** Angaben für {@link Kassenwahlregeln#beitritt}; ausgeblendete Felder fehlen bereits (bereinigte Formulardaten) */
    public static ObjectNode ausMitgliedsantrag(JsonNode d) {
        ObjectNode a = JsonNodeFactory.instance.objectNode();
        String bisher = JsWerte.wahr(d.path("statusBisher")) ? JsWerte.text(d.path("statusBisher")) : "";
        a.put("statusBisher", bisher);
        // Nur bisherige GKV-Mitglieder können „nur die Kasse wechseln“; sonst beginnt immer eine neue Versicherung
        a.put("wechselart", Kassenwahlregeln.MITGLIED_GKV.contains(bisher) && JsWerte.wahr(d.path("wechselart")) ? JsWerte.text(d.path("wechselart")) : "NEUER_STATUS");
        for (String feld : new String[]{"geburtsdatum", "bisherigeKasse", "bisherigeKasseSeit", "ereignisAm", "vorversicherung12", "vorversicherung24", "gkvLetzteFuenfJahre"}) {
            if (JsWerte.wahr(d.path(feld))) a.set(feld, d.path(feld));
        }
        String status = STATUS.get(JsWerte.text(d.path("status")));
        if (status != null) a.put("statusKuenftig", status);
        if (JsWerte.wahr(d.path("brutto"))) a.put("bruttoMonat", JsWerte.zahl(d.path("brutto")));
        if (JsWerte.wahr(d.path("beginn"))) a.put("wunschBeginn", JsWerte.text(d.path("beginn")).substring(0, Math.min(10, JsWerte.text(d.path("beginn")).length())));
        return a;
    }

    /** Formularfeld zu einem Regelfeld */
    public static String mitgliedsantragFeld(String regelfeld) {
        return regelfeld == null ? null : FELDER.getOrDefault(regelfeld, regelfeld);
    }
}
