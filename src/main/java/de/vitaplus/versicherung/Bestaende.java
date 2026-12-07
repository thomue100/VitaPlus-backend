package de.vitaplus.versicherung;

import static de.vitaplus.gemeinsam.JsWerte.r2;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import de.vitaplus.regelwerk.Fachwerte;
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
        return jdbc.sql("select daten from " + tabelle + " where benutzer_id = ? order by nr").param(benutzerId)
                .query((rs, n) -> json.readTree(rs.getString(1))).list();
    }

    public Optional<JsonNode> pflegeakte(String benutzerId) {
        return lesen("pflegeakte", benutzerId).stream().findFirst();
    }

    /** Pflegeakte anlegen oder ersetzen (Sachbearbeitung: Pflegegrad, Leistungen) */
    public void pflegeakteSpeichern(tools.jackson.databind.node.ObjectNode akte) {
        jdbc.sql("""
                        insert into pflegeakte (id, benutzer_id, daten) values (?, ?, cast(? as jsonb))
                        on conflict (id) do update set daten = excluded.daten""")
                .params(akte.path("id").asString(), akte.path("benutzerId").asString(), json.writeValueAsString(akte)).update();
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

    /** Entlastungsbetrag im Überblick: Anspruch, genutzt, Übertrag und verfügbar. */
    public static java.util.Map<String, Object> entlastung(JsonNode akte, LocalDate stichtag) {
        int jahr = stichtag.getYear();
        LocalDate seit = Datum.parse(akte.path("seit").asString());
        int startMonat = seit.getYear() == jahr ? seit.getMonthValue() - 1 : 0;
        int monate = Math.max(0, stichtag.getMonthValue() - 1 - startMonat + 1);
        double anspruch = monate * Fachwerte.ENTLASTUNGSBETRAG_MONAT;
        double genutzt = genutztIm(akte, String.valueOf(jahr));
        double uebertrag = 0;
        if (stichtag.getMonthValue() - 1 < 6 && seit.getYear() < jahr) {
            int vorjahrStart = seit.getYear() == jahr - 1 ? seit.getMonthValue() - 1 : 0;
            uebertrag = Math.max(0, (12 - vorjahrStart) * Fachwerte.ENTLASTUNGSBETRAG_MONAT - genutztIm(akte, String.valueOf(jahr - 1)));
        }
        var m = new java.util.LinkedHashMap<String, Object>();
        m.put("anspruch", anspruch);
        m.put("genutzt", r2(genutzt));
        m.put("uebertrag", r2(uebertrag));
        m.put("verfuegbar", r2(Math.max(0, anspruch + uebertrag - genutzt)));
        return m;
    }

    public static java.util.Map<String, Object> gemeinsamesBudget(JsonNode akte, String jahr) {
        double genutzt = akte.path("verhinderungKurzzeitGenutzt").path(jahr).asDouble(0);
        var m = new java.util.LinkedHashMap<String, Object>();
        m.put("gesamt", Fachwerte.GEMEINSAMER_JAHRESBETRAG);
        m.put("genutzt", genutzt);
        m.put("rest", r2(Math.max(0, Fachwerte.GEMEINSAMER_JAHRESBETRAG - genutzt)));
        return m;
    }

    public List<JsonNode> buchungen(String benutzerId) {
        return lesen("beitragsbuchung", benutzerId);
    }

    /** Beitragskonto: Soll, Zahlungen, offen, überfällig, Mahnstufe und Säumniszuschlag – wie {@code kontostand()} der Simulation. */
    public java.util.Map<String, Object> kontostand(String benutzerId, LocalDate heute) {
        List<JsonNode> b = lesen("beitragsbuchung", benutzerId);
        double soll = 0, zahlungen = 0;
        for (JsonNode x : b) {
            String art = x.path("art").asString();
            if (List.of("SOLL", "SAEUMNISZUSCHLAG", "MAHNGEBUEHR").contains(art)) soll += x.path("betrag").asDouble();
            if ("ZAHLUNG".equals(art) || "RATE".equals(art)) zahlungen += x.path("betrag").asDouble();
            if ("RUECKLASTSCHRIFT".equals(art)) zahlungen -= x.path("betrag").asDouble();
        }
        double offen = r2(soll - zahlungen);
        // Lastschriften mit Mandatsreferenz tilgen genau ihren Monat, Rücklastschriften machen ihn wieder offen;
        // übrige Zahlungen (Überweisung, Rate) werden in der Reihenfolge der Fälligkeit verrechnet
        java.util.Map<String, Double> jeMonat = new java.util.HashMap<>();
        double frei = 0;
        for (JsonNode x : b) {
            String art = x.path("art").asString(), monat = x.path("monat").asString("");
            if ("ZAHLUNG".equals(art) && x.hasNonNull("mandatsreferenz") && !monat.isEmpty()) jeMonat.merge(monat, x.path("betrag").asDouble(), Double::sum);
            else if ("ZAHLUNG".equals(art) || "RATE".equals(art)) frei += x.path("betrag").asDouble();
        }
        for (JsonNode x : b) {
            if (!"RUECKLASTSCHRIFT".equals(x.path("art").asString())) continue;
            String monat = x.path("monat").asString("");
            if (jeMonat.getOrDefault(monat, 0.0) > 0.001) jeMonat.merge(monat, -x.path("betrag").asDouble(), Double::sum);
            else frei -= x.path("betrag").asDouble();
        }
        double rest = frei, ueberfaellig = 0, zuschlag = 0;
        String aelteste = null;
        List<JsonNode> sollbuchungen = b.stream().filter(x -> "SOLL".equals(x.path("art").asString()))
                .sorted(java.util.Comparator.comparing((JsonNode x) -> x.path("faellig").asString(x.path("datum").asString()))).toList();
        for (JsonNode x : sollbuchungen) {
            String monat = x.path("monat").asString("");
            double gedeckt = Math.max(0, Math.min(x.path("betrag").asDouble(), jeMonat.getOrDefault(monat, 0.0)));
            if (gedeckt > 0) jeMonat.merge(monat, -gedeckt, Double::sum);
            double betrag = x.path("betrag").asDouble() - gedeckt;
            if (betrag <= 0.001) continue;
            if (rest >= betrag - 0.001) {
                rest -= betrag;
                continue;
            }
            String faellig = x.hasNonNull("faellig") && !x.path("faellig").asString().isEmpty() ? x.path("faellig").asString() : x.path("datum").asString();
            if (Datum.parse(faellig).isBefore(heute)) {
                ueberfaellig += betrag - Math.max(rest, 0);
                if (aelteste == null) aelteste = faellig;
                long monate = (long) Math.ceil(Datum.tageZwischen(Datum.parse(faellig), heute) / 30.0);
                zuschlag += Math.floor((betrag - Math.max(rest, 0)) / 50) * 50 * Fachwerte.SAEUMNISZUSCHLAG_PROZENT / 100 * monate;
            }
            rest = 0;
        }
        long tage = aelteste == null ? 0 : Datum.tageZwischen(Datum.parse(aelteste), heute);
        int mahnstufe = ueberfaellig <= 0 ? 0 : tage > 60 ? 3 : tage > 30 ? 2 : 1;
        var m = new java.util.LinkedHashMap<String, Object>();
        m.put("soll", r2(soll));
        m.put("gezahlt", r2(zahlungen));
        m.put("offen", Math.max(0, offen));
        m.put("ueberfaellig", r2(ueberfaellig));
        m.put("mahnstufe", mahnstufe);
        if (aelteste != null) m.put("aeltesteFaelligkeit", aelteste);
        m.put("saeumniszuschlagVorschau", r2(zuschlag));
        return m;
    }

    public List<JsonNode> zuzahlungen(String benutzerId) {
        return lesen("zuzahlung", benutzerId);
    }
}
