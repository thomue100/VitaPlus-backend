package de.vitaplus.antraege;

import static de.vitaplus.gemeinsam.JsWerte.r2;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import de.vitaplus.gemeinsam.Datum;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Lesender Zugriff auf Pflegeakte, Beitragskonto und Zuzahlungen – für Antragsregeln wie in {@code backend/fachlogik.ts}. */
@Component
public class Bestaende {

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public Bestaende(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    private List<JsonNode> lesen(String tabelle, String benutzerId) {
        return jdbc.sql("select daten from " + tabelle + " where benutzer_id = ? order by id").param(benutzerId)
                .query((rs, n) -> json.readTree(rs.getString(1))).list();
    }

    public Optional<JsonNode> pflegeakte(String benutzerId) {
        return lesen("pflegeakte", benutzerId).stream().findFirst();
    }

    /** Offener Saldo des Beitragskontos (Belastungen minus Zahlungen, nicht negativ). */
    public double offenerBeitrag(String benutzerId) {
        double soll = 0, gezahlt = 0;
        for (JsonNode x : lesen("beitragsbuchung", benutzerId)) {
            String art = x.path("art").asString();
            if (List.of("SOLL", "SAEUMNISZUSCHLAG", "MAHNGEBUEHR").contains(art)) soll += x.path("betrag").asDouble();
            if ("ZAHLUNG".equals(art) || "RATE".equals(art)) gezahlt += x.path("betrag").asDouble();
        }
        return Math.max(0, r2(soll - gezahlt));
    }

    public double zuzahlungenSumme(String benutzerId, String jahr) {
        return r2(lesen("zuzahlung", benutzerId).stream().filter(z -> z.path("datum").asString().startsWith(jahr))
                .mapToDouble(z -> z.path("betrag").asDouble()).sum());
    }

    /** Verfügbarer Entlastungsbetrag zum Stichtag, mit Übertrag aus dem Vorjahr bis 30.06. */
    public static double entlastungVerfuegbar(JsonNode akte, LocalDate stichtag) {
        int jahr = stichtag.getYear();
        LocalDate seit = Datum.parse(akte.path("seit").asString());
        int startMonat = seit.getYear() == jahr ? seit.getMonthValue() - 1 : 0;
        int monate = Math.max(0, stichtag.getMonthValue() - 1 - startMonat + 1);
        double anspruch = monate * Fachwerte.ENTLASTUNGSBETRAG_MONAT;
        double genutzt = genutztIm(akte, String.valueOf(jahr));
        double uebertrag = 0;
        if (stichtag.getMonthValue() - 1 < 6 && seit.getYear() < jahr) {
            int vorjahrStart = seit.getYear() == jahr - 1 ? seit.getMonthValue() - 1 : 0;
            double vorjahrAnspruch = (12 - vorjahrStart) * Fachwerte.ENTLASTUNGSBETRAG_MONAT;
            uebertrag = Math.max(0, vorjahrAnspruch - genutztIm(akte, String.valueOf(jahr - 1)));
        }
        return r2(Math.max(0, anspruch + uebertrag - genutzt));
    }

    private static double genutztIm(JsonNode akte, String jahr) {
        double s = 0;
        for (var e : akte.path("entlastungGenutzt").properties()) if (e.getKey().startsWith(jahr)) s += e.getValue().asDouble();
        return s;
    }

    /** Rest des gemeinsamen Jahresbetrags für Verhinderungs- und Kurzzeitpflege. */
    public static double gemeinsamesBudgetRest(JsonNode akte, String jahr) {
        double genutzt = akte.path("verhinderungKurzzeitGenutzt").path(jahr).asDouble(0);
        return r2(Math.max(0, Fachwerte.GEMEINSAMER_JAHRESBETRAG - genutzt));
    }
}
