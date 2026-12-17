package de.vitaplus.kundenservice;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.benutzer.Stammdaten;
import de.vitaplus.familie.FamilieRepository;
import de.vitaplus.gemeinsam.Berichtsquelle;
import de.vitaplus.kundenservice.internal.KundenRepository;
import de.vitaplus.versicherung.Versicherungsstatus;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Reporting (VitaSale Modul 9): Fakten des Kundenservice ohne Personenbezug – Versichertenbestand, Kontakte, Servicequalität,
 * Zufriedenheit, Produktivität je Team (nur Teams ab {@value Servicecenterregeln#MINDEST_TEAMGROESSE} Personen), CRM-Vorgänge,
 * Beschwerden und die automatische Zuordnung eingehender Kontakte.
 */
@Component
class KundenserviceBerichte implements Berichtsquelle {

    static final String VERSICHERTE = "VERSICHERTE", KONTAKTE = "KONTAKTE", SERVICE = "SERVICE", ZUFRIEDENHEIT = "ZUFRIEDENHEIT",
            PRODUKTIVITAET = "PRODUKTIVITAET", VORGAENGE = "VORGAENGE", BESCHWERDEN = "BESCHWERDEN", AUTOMATISIERUNG = "AUTOMATISIERUNG";

    /** Kanalgruppen für die Kanalverteilung */
    static final Set<String> DIGITAL = Set.of("EMAIL", "WEBSITE", "LIVECHAT", "CHATBOT", "APP", "DIGITALER_POSTEINGANG");

    private final BenutzerRepository benutzer;
    private final Stammdaten stammdaten;
    private final FamilieRepository familie;
    private final Versicherungsstatus versicherungsstatus;
    private final Servicecenter servicecenter;
    private final KundenRepository repo;

    KundenserviceBerichte(BenutzerRepository benutzer, Stammdaten stammdaten, FamilieRepository familie, Versicherungsstatus versicherungsstatus,
                          Servicecenter servicecenter, KundenRepository repo) {
        this.benutzer = benutzer;
        this.stammdaten = stammdaten;
        this.familie = familie;
        this.versicherungsstatus = versicherungsstatus;
        this.servicecenter = servicecenter;
        this.repo = repo;
    }

    @Override
    public Set<String> themen() {
        return Set.of(VERSICHERTE, KONTAKTE, SERVICE, ZUFRIEDENHEIT, PRODUKTIVITAET, VORGAENGE, BESCHWERDEN, AUTOMATISIERUNG);
    }

    @Override
    public List<Fakt> fakten(String thema, LocalDate von, LocalDate bis) {
        List<Fakt> l = new ArrayList<>();
        switch (thema) {
            case VERSICHERTE -> versicherte(l);
            case KONTAKTE -> kontakte(l, von, bis);
            case SERVICE -> service(l, von, bis);
            case ZUFRIEDENHEIT -> zufriedenheit(l);
            case PRODUKTIVITAET -> produktivitaet(l, von, bis);
            case VORGAENGE -> vorgaenge(l);
            case BESCHWERDEN -> beschwerden(l);
            case AUTOMATISIERUNG -> automatisierung(l);
            default -> {
            }
        }
        return l.stream().filter(f -> !f.tag().isBefore(von) && !f.tag().isAfter(bis)).toList();
    }

    // ------------------------------------------------------------------ Hilfen

    private static String t(JsonNode n, String feld) {
        JsonNode x = n.path(feld);
        return x.isMissingNode() || x.isNull() ? "" : x.asString("");
    }

    private static LocalDate datum(String s) {
        if (s == null || s.length() < 10) return null;
        try {
            return LocalDate.parse(s.substring(0, 10));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static Map<String, String> m(String... paare) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < paare.length; i += 2) if (paare[i + 1] != null && !paare[i + 1].isEmpty()) m.put(paare[i], paare[i + 1]);
        return m;
    }

    private static Map<String, Double> w(Object... paare) {
        Map<String, Double> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < paare.length; i += 2) m.put((String) paare[i], ((Number) paare[i + 1]).doubleValue());
        return m;
    }

    // ------------------------------------------------------------------ Versichertenbestand

    /** Zugang am Beginn, Abgang am letzten Tag der Mitgliedschaft; der Bestand sinkt am Tag danach. */
    private void bewegung(List<Fakt> l, LocalDate seit, LocalDate bisTag, Map<String, String> merkmale) {
        if (seit == null) return;
        l.add(new Fakt(VERSICHERTE, seit, merkmale, w("zugaenge", 1, "bestand", 1, "faelle", 1)));
        if (bisTag != null) {
            l.add(new Fakt(VERSICHERTE, bisTag, merkmale, w("abgaenge", 1, "faelle", 1)));
            l.add(new Fakt(VERSICHERTE, bisTag.plusDays(1), merkmale, w("bestand", -1)));
        }
    }

    private void versicherte(List<Fakt> l) {
        Set<String> nummern = new HashSet<>();
        for (Benutzer b : benutzer.mitRolle(Benutzer.VERSICHERTER)) {
            if (b.versichertennummer == null || b.versichertennummer.isEmpty()) continue;
            nummern.add(b.versichertennummer);
            ObjectNode st = versicherungsstatus.fuer(b);
            String art = b.profilText("versicherungsart") == null ? "PFLICHT" : b.profilText("versicherungsart");
            String gs = Versichertenuebersicht.organisationseinheit(b.profil.path("adresse").path("plz").asString(""));
            bewegung(l, datum(t(st, "mitgliedSeit")), datum(t(st, "mitgliedBis")),
                    m("organisation", gs, "versicherungsart", Versicherungsstatus.VERSICHERUNGSARTEN.getOrDefault(art, art)));
            for (ObjectNode f : familie.alle(b.id)) {
                String s = t(f, "status");
                if (!"AKTIV".equals(s) && !"BEENDET".equals(s)) continue;
                bewegung(l, datum(t(f, "beginn").isEmpty() ? t(f, "beantragtAm") : t(f, "beginn")), datum(t(f, "ende")),
                        m("organisation", gs, "versicherungsart", "Familienversicherung"));
            }
        }
        for (Stammdaten.Mitgliedschaft s : stammdaten.ohneZugang()) {
            if (nummern.contains(s.versichertennummer())) continue;
            JsonNode d = s.daten();
            String art = t(d, "versicherungsart").isEmpty() ? "PFLICHT" : t(d, "versicherungsart");
            bewegung(l, datum(t(d, "mitgliedSeit")), null, m("organisation", Versichertenuebersicht.organisationseinheit(t(d.path("adresse"), "plz")),
                    "versicherungsart", Versicherungsstatus.VERSICHERUNGSARTEN.getOrDefault(art, art)));
        }
    }

    // ------------------------------------------------------------------ Kontakte und Servicequalität (Gesamtwerte je Tag)

    private static String kanalgruppe(String kanal) {
        if (DIGITAL.contains(kanal)) return "Digital";
        if ("TELEFON".equals(kanal) || "VIDEO".equals(kanal)) return "Telefon und Video";
        if ("GESCHAEFTSSTELLE".equals(kanal)) return "Persönlich";
        return "Brief";
    }

    private void kontakte(List<Fakt> l, LocalDate von, LocalDate bis) {
        servicecenter.gesamtwerte(von, bis).forEach((tag, g) -> {
            for (var e : g.path("kanaele").properties()) {
                long n = e.getValue().asLong(0);
                if (n <= 0) continue;
                String gruppe = kanalgruppe(e.getKey());
                l.add(new Fakt(KONTAKTE, tag, m("kanal", Kontaktregeln.KANAELE.getOrDefault(e.getKey(), e.getKey()), "kanalgruppe", gruppe),
                        w("kontakte", n, "digital", "Digital".equals(gruppe) ? n : 0, "faelle", n)));
            }
        });
    }

    private void service(List<Fakt> l, LocalDate von, LocalDate bis) {
        servicecenter.gesamtwerte(von, bis).forEach((tag, g) -> {
            Map<String, Double> v = new LinkedHashMap<>();
            for (String f : List.of("angeboten", "angenommen", "imServicelevel", "wartezeitSek", "mitPerson", "wiederkontakt", "kategorisiert", "erstloesung")) {
                v.put(f, (double) g.path(f).asLong(0));
            }
            v.put("faelle", (double) g.path("angenommen").asLong(0));
            l.add(new Fakt(SERVICE, tag, Map.of(), v));
        });
    }

    /** Zufriedenheitsbefragungen nach Beschwerden (B5): beantwortete, am Tag der Einladung; Sterne addierbar. */
    private void zufriedenheit(List<Fakt> l) {
        for (ObjectNode f : repo.befragungen()) {
            if (!f.path("beantwortet").asBoolean(false)) continue;
            LocalDate d = datum(t(f, "eingeladen"));
            int s = f.path("antwort").path("sterne").asInt(0);
            if (d == null || s < 1) continue;
            l.add(new Fakt(ZUFRIEDENHEIT, d, Map.of(), w("antworten", 1, "sterne", s, "zufrieden", s >= 4 ? 1 : 0, "faelle", 1)));
        }
    }

    // ------------------------------------------------------------------ Produktivität je Team (Entscheidung: nur Team-Ebene)

    /** Team je Person (aus dem Mitarbeiterprofil); Teams unter der Mindestgröße fallen weg. */
    private Map<String, String> teamVonPerson() {
        Map<String, String> namen = new HashMap<>();
        for (ObjectNode tm : repo.serviceteams()) namen.put(t(tm, "id"), t(tm, "name"));
        Map<String, String> team = new HashMap<>();
        Map<String, Integer> groesse = new HashMap<>();
        for (ObjectNode p : repo.mitarbeiterprofile()) {
            String id = t(p, "teamId");
            if (id.isEmpty() || !namen.containsKey(id)) continue;
            team.put(t(p, "benutzerId"), namen.get(id));
            groesse.merge(namen.get(id), 1, Integer::sum);
        }
        team.values().removeIf(n -> groesse.getOrDefault(n, 0) < Servicecenterregeln.MINDEST_TEAMGROESSE);
        return team;
    }

    private void produktivitaet(List<Fakt> l, LocalDate von, LocalDate bis) {
        Map<String, String> team = teamVonPerson();
        servicecenter.personenwerte(von, bis).forEach((tag, personen) -> {
            Map<String, double[]> jeTeam = new LinkedHashMap<>();
            personen.forEach((id, p) -> {
                String tm = team.get(id);
                if (tm == null) return;
                double[] s = jeTeam.computeIfAbsent(tm, k -> new double[3]);
                s[0] += p.path("kontakte").asLong(0);
                s[1] += p.path("bearbeitet").asLong(0);
                s[2] += 1;
            });
            jeTeam.forEach((tm, s) -> l.add(new Fakt(PRODUKTIVITAET, tag, m("team", tm), w("kontakte", s[0], "erledigt", s[1], "personentage", s[2], "faelle", s[0]))));
        });
        for (ObjectNode v : repo.servicevorgaenge()) {
            LocalDate d = datum(t(v.path("abschluss"), "am"));
            String tm = team.get(t(v, "bearbeiterId"));
            if (d == null || tm == null) continue;
            l.add(new Fakt(PRODUKTIVITAET, d, m("team", tm), w("vorgaenge", 1, "faelle", 1)));
        }
    }

    // ------------------------------------------------------------------ Vorgänge und Beschwerden

    private Map<String, String> artNamen() {
        Map<String, String> m = new HashMap<>();
        for (ObjectNode a : repo.konfiguration("vorgangsart")) m.put(t(a, "code"), t(a, "name"));
        return m;
    }

    private void vorgaenge(List<Fakt> l) {
        Map<String, String> arten = artNamen();
        for (ObjectNode v : repo.servicevorgaenge()) {
            LocalDate ein = datum(t(v, "erstellt"));
            if (ein == null) continue;
            Map<String, String> mm = m("quelle", "CRM-Vorgang", "art", arten.getOrDefault(t(v, "art"), t(v, "art")),
                    "abteilung", Kontaktregeln.ABTEILUNGEN.getOrDefault(t(v, "abteilung"), t(v, "abteilung")),
                    "kanal", Kontaktregeln.KANAELE.getOrDefault(t(v, "kanal"), t(v, "kanal")));
            l.add(new Fakt(VORGAENGE, ein, mm, w("eingang", 1, "faelle", 1)));
            LocalDate ab = datum(t(v.path("abschluss"), "am"));
            if (ab == null) continue;
            LocalDate frist = datum(t(v, "frist"));
            Map<String, Double> wa = w("abgeschlossen", 1, "dauerTage", ChronoUnit.DAYS.between(ein, ab), "faelle", 1);
            if (frist != null) {
                wa.put("fristBewertet", 1.0);
                wa.put("inFrist", ab.isAfter(frist) ? 0.0 : 1.0);
            }
            l.add(new Fakt(VORGAENGE, ab, mm, wa));
        }
    }

    private void beschwerden(List<Fakt> l) {
        for (ObjectNode v : repo.servicevorgaenge()) {
            if (!Beschwerderegeln.istBeschwerde(v)) continue;
            LocalDate ein = datum(t(v, "erstellt"));
            if (ein == null) continue;
            JsonNode bs = v.path("beschwerde");
            String erg = t(bs.path("loesung"), "ergebnis");
            Map<String, Double> wv = w("beschwerden", 1, "aufsicht", bs.path("aufsicht").asBoolean(false) ? 1 : 0,
                    "wiederholung", bs.path("wiederholung").path("anzahl").asInt(0) > 0 ? 1 : 0, "faelle", 1);
            if (!erg.isEmpty()) {
                wv.put("geprueft", 1.0);
                wv.put("berechtigt", "BERECHTIGT".equals(erg) || "TEILWEISE".equals(erg) ? 1.0 : 0.0);
            }
            l.add(new Fakt(BESCHWERDEN, ein, m("kategorie", Beschwerderegeln.KATEGORIEN.getOrDefault(t(bs, "kategorie"), "Noch ohne Kategorie"),
                    "kanal", Kontaktregeln.KANAELE.getOrDefault(t(v, "kanal"), t(v, "kanal"))), wv));
        }
    }

    // ------------------------------------------------------------------ Automatisierung: Zuordnung eingehender Kontakte

    private static final Map<String, String> ZUORDNUNG = Map.of("AUTOMATISCH", "Automatisch (Kennung erkannt)", "IDENTIFIZIERT", "Identifiziert im Gespräch",
            "MANUELL", "Manuell zugeordnet");

    private void automatisierung(List<Fakt> l) {
        for (ObjectNode c : repo.kontakte()) {
            if ("AUS".equals(t(c, "richtung"))) continue;
            String art = t(c.path("zuordnung"), "art");
            LocalDate d = datum(t(c, "eingang"));
            if (d == null || !ZUORDNUNG.containsKey(art)) continue;
            l.add(new Fakt(AUTOMATISIERUNG, d, m("bereich", "Zuordnung eingehender Kontakte", "verfahren", ZUORDNUNG.get(art)),
                    w("gesamt", 1, "automatisch", "AUTOMATISCH".equals(art) ? 1 : 0, "faelle", 1)));
        }
    }
}
