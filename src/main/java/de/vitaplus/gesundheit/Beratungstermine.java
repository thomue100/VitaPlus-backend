package de.vitaplus.gesundheit;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.Postfach;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Beratungstermine (Tabelle {@code termin}): freie Zeiten und Buchung – durch die versicherte Person selbst oder für sie durch
 * den Kundenservice. Die Person erhält in beiden Fällen eine Bestätigung im Postfach.
 */
@Service
public class Beratungstermine {

    public static final List<String> FILIALEN = List.of("Berlin-Mitte, Friedrichstraße 112", "Hamburg-Altona, Große Bergstraße 45",
            "München-Schwabing, Leopoldstraße 78", "Köln-Innenstadt, Hohe Straße 21", "Frankfurt, Zeil 90", "Leipzig, Petersstraße 15");
    public static final List<String> THEMEN = List.of("Mitgliedschaft & Versicherungsschutz", "Beiträge & Zahlungen", "Familienversicherung", "Krankengeld",
            "Zahnersatz", "Pflege", "Bonusprogramm", "Auslandsaufenthalt", "Sonstiges");
    public static final List<String> KANAELE = List.of("FILIALE", "TELEFON", "VIDEO");
    public static final int MAX_OFFENE_TERMINE = 3;

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;
    private final Postfach postfach;

    public Beratungstermine(JdbcClient jdbc, JsonMapper json, Zeit zeit, Postfach postfach) {
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
        this.postfach = postfach;
    }

    private List<ObjectNode> dokumente(String sql, Object... parameter) {
        return jdbc.sql(sql).params(parameter).query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).list();
    }

    /** Buchbare Tage: die nächsten 60 Tage ohne Wochenenden und Feiertage. */
    public List<String> tage() {
        List<String> l = new ArrayList<>();
        for (int i = 1; i <= 60; i++) {
            LocalDate d = zeit.heute().plusDays(i);
            if (!Datum.istWochenende(d) && !Datum.istFeiertag(d)) l.add(d.toString());
        }
        return l;
    }

    public List<Map<String, Object>> slots(String datum, String kanal, String filiale) {
        String k = kanal == null || kanal.isEmpty() ? "TELEFON" : kanal;
        String dt = datum == null ? "" : datum;
        datumPruefen(dt);
        if ("FILIALE".equals(k) && (filiale == null || filiale.isEmpty())) throw new ApiFehler(400, "Bitte wählen Sie eine Filiale.", "filiale");
        return slotsFuer(dt, k, !"FILIALE".equals(k) || filiale == null || filiale.isEmpty() ? null : filiale);
    }

    private List<Map<String, Object>> slotsFuer(String datum, String kanal, String filiale) {
        LocalDate d = Datum.parse(datum);
        boolean freitag = d.getDayOfWeek() == java.time.DayOfWeek.FRIDAY;
        int start = "VIDEO".equals(kanal) ? 9 * 60 : 8 * 60;
        int ende = freitag ? 14 * 60 : "VIDEO".equals(kanal) ? 16 * 60 : 18 * 60;
        List<ObjectNode> gebucht = dokumente("select daten from termin where daten ->> 'datum' = ? and daten ->> 'status' = 'GEBUCHT' and daten ->> 'kanal' = ?", datum, kanal)
                .stream().filter(t -> !"FILIALE".equals(kanal) || String.valueOf(filiale).equals(t.path("filiale").asString(null))).toList();
        List<Map<String, Object>> slots = new ArrayList<>();
        for (int m = start; m < ende; m += 30) {
            if (m >= 12 * 60 && m < 13 * 60 && "FILIALE".equals(kanal)) continue; // Mittagspause
            String uhrzeit = "%02d:%02d".formatted(m / 60, m % 60);
            int saat = (d.getDayOfMonth() * 31 + (d.getMonthValue() - 1) * 7 + m + (filiale != null ? filiale.length() : kanal.length())) % 10;
            boolean frei = saat > 3 && gebucht.stream().noneMatch(t -> uhrzeit.equals(t.path("uhrzeit").asString()));
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("uhrzeit", uhrzeit);
            s.put("frei", frei);
            slots.add(s);
        }
        return slots;
    }

    private void datumPruefen(String datum) {
        LocalDate d = Datum.parse(datum.isEmpty() ? "0000-01-01" : datum);
        if (!d.isAfter(zeit.heute())) throw new ApiFehler(400, "Termine können frühestens für morgen gebucht werden.", "datum");
        if (d.isAfter(zeit.heute().plusDays(60))) throw new ApiFehler(400, "Termine können höchstens 60 Tage im Voraus gebucht werden.", "datum");
        if (Datum.istWochenende(d) || Datum.istFeiertag(d)) throw new ApiFehler(400, "An Wochenenden und Feiertagen sind keine Termine möglich.", "datum");
    }

    /**
     * Bucht einen Beratungstermin für die Person.
     *
     * @param gebuchtVon {@code null}, wenn die Person selbst bucht; sonst der Name der Mitarbeiterin bzw. des Mitarbeiters
     */
    @Transactional
    public ObjectNode buchen(Benutzer b, JsonNode body, String gebuchtVon) {
        JsonNode d = body == null ? json.createObjectNode() : body;
        String thema = d.path("thema").asString(""), kanal = d.path("kanal").asString("");
        // Die Geschäftsstelle zählt nur bei Terminen vor Ort – sonst wären Belegung und Zeitenliste verschieden
        String filiale = "FILIALE".equals(kanal) ? d.path("filiale").asString(null) : null;
        if (!THEMEN.contains(thema)) throw new ApiFehler(400, "Bitte wählen Sie ein Thema.", "thema");
        if (!KANAELE.contains(kanal)) throw new ApiFehler(400, "Bitte wählen Sie, wie die Beratung stattfinden soll.", "kanal");
        if ("FILIALE".equals(kanal) && !FILIALEN.contains(String.valueOf(filiale))) throw new ApiFehler(400, "Bitte wählen Sie eine Filiale.", "filiale");
        String telefon = JsWerte.wahr(d.path("telefon")) ? JsWerte.text(d.path("telefon")) : null;
        if ("TELEFON".equals(kanal) && telefon == null) throw new ApiFehler(400, "Bitte geben Sie an, unter welcher Nummer wir Sie erreichen.", "telefon");
        String anmerkung = JsWerte.wahr(d.path("anmerkung")) ? JsWerte.text(d.path("anmerkung")) : null;
        if (anmerkung != null && anmerkung.length() > 500) throw new ApiFehler(400, "Die Anmerkung darf höchstens 500 Zeichen lang sein.", "anmerkung");
        for (String f : List.of("datum", "uhrzeit")) {
            JsonNode n = d.path(f);
            if (n.isMissingNode() || n.isNull() || (n.isString() && n.stringValue().isBlank())) throw new ApiFehler(400, "Pflichtfeld", f, "PFLICHTFELD");
        }
        String datum = JsWerte.text(d.path("datum")), uhrzeit = JsWerte.text(d.path("uhrzeit"));
        datumPruefen(datum);
        boolean selbst = gebuchtVon == null;
        List<ObjectNode> offen = dokumente("select daten from termin where benutzer_id = ? and daten ->> 'status' = 'GEBUCHT'", b.id);
        if (offen.size() >= MAX_OFFENE_TERMINE) {
            throw new ApiFehler(409, (selbst ? "Sie können" : "Die Person kann") + " höchstens " + MAX_OFFENE_TERMINE + " offene Termine gleichzeitig haben.");
        }
        if (offen.stream().anyMatch(t -> datum.equals(t.path("datum").asString()))) {
            throw new ApiFehler(409, (selbst ? "Sie haben" : "Die Person hat") + " an diesem Tag bereits einen Termin.", "datum");
        }
        if (offen.stream().anyMatch(t -> thema.equals(t.path("thema").asString()) && !"Sonstiges".equals(thema))) {
            throw new ApiFehler(409, "Zu diesem Thema ist bereits ein Termin gebucht.", "thema");
        }
        Optional<Map<String, Object>> slot = slotsFuer(datum, kanal, filiale).stream().filter(s -> uhrzeit.equals(s.get("uhrzeit"))).findFirst();
        if (slot.isEmpty() || !Boolean.TRUE.equals(slot.get().get("frei"))) {
            throw new ApiFehler(409, "Dieser Termin wurde inzwischen vergeben. Bitte wählen Sie einen anderen.", "uhrzeit");
        }
        ObjectNode t = json.createObjectNode();
        t.put("id", Ids.neu("t"));
        t.put("benutzerId", b.id);
        t.put("thema", thema);
        t.put("kanal", kanal);
        if ("FILIALE".equals(kanal)) t.put("filiale", filiale);
        t.put("datum", datum);
        t.put("uhrzeit", uhrzeit);
        if ("TELEFON".equals(kanal)) t.put("telefon", telefon);
        if (anmerkung != null) t.put("anmerkung", anmerkung);
        t.put("status", "GEBUCHT");
        t.put("gebuchtAm", zeit.jetztIso());
        if (!selbst) t.put("gebuchtVon", gebuchtVon);
        jdbc.sql("insert into termin (id, benutzer_id, daten) values (?, ?, cast(? as jsonb))").params(t.path("id").asString(), b.id, json.writeValueAsString(t)).update();
        String wie = "FILIALE".equals(kanal) ? "in unserer Filiale " + filiale : "TELEFON".equals(kanal) ? "telefonisch unter " + telefon
                : "per Video (den Link erhalten Sie am Vortag)";
        postfach.nachricht(b, "Terminbestätigung " + Datum.format(datum) + " " + uhrzeit + " Uhr", Postfach.anrede(b)
                        + (selbst ? ",\n\nvielen Dank für Ihre Terminbuchung zum Thema „" + thema + "“." : ",\n\nwie mit Ihnen vereinbart, haben wir einen Beratungstermin zum Thema „" + thema + "“ für Sie gebucht.")
                        + " Wir beraten Sie am " + Datum.format(datum) + " um " + uhrzeit + " Uhr " + wie
                        + ".\n\nIhre VitaPlus",
                Postfach.Optionen.von("ALLGEMEIN", null));
        return t;
    }
}
