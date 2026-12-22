package de.vitaplus.kundenservice;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.Kundenauskunft;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kundenservice.internal.KundenRepository;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * Auskunft und Umsetzung von Betroffenenrechten für die Daten des Kundenservice: Stammdaten (Anzeige), Kontakte und Rückrufe,
 * Vorgänge und interne Hinweise. Inhalte mit Leistungsbezug erscheinen nur als Kategorie – die Inhalte selbst stellt die
 * Kundenberatung bereit, die Person sieht sie in der Online-Geschäftsstelle.
 */
@Component
class KundenserviceAuskunft implements Kundenauskunft {

    private static final String AUFBEWAHRUNG = "Nachweis- und Aufbewahrungspflicht (Art. 17 Abs. 3 Buchst. b DSGVO, § 84 Abs. 2 SGB X, § 304 SGB V)";

    private final Versichertenuebersicht uebersicht;
    private final KundenRepository repo;
    private final JsonMapper json;
    private final Zeit zeit;

    KundenserviceAuskunft(Versichertenuebersicht uebersicht, KundenRepository repo, JsonMapper json, Zeit zeit) {
        this.uebersicht = uebersicht;
        this.repo = repo;
        this.json = json;
        this.zeit = zeit;
    }

    private Optional<Versichertenuebersicht.Person> person(String kundenId) {
        try {
            return Optional.of(uebersicht.person(kundenId));
        } catch (ApiFehler e) {
            return Optional.empty();
        }
    }

    @Override
    public Optional<String> name(String kundenId) {
        return person(kundenId).map(Versichertenuebersicht.Person::name);
    }

    @Override
    public List<Bereich> fuer(String kundenId) {
        List<Bereich> l = new ArrayList<>();
        person(kundenId).ifPresent(p -> {
            List<String> e = new ArrayList<>();
            e.add("Name: " + p.name());
            if (p.versichertennummer() != null) e.add("Versichertennummer: " + p.versichertennummer());
            if (p.geburtsdatum() != null && !"null".equals(p.geburtsdatum())) e.add("Geburtsdatum: " + Datum.format(p.geburtsdatum()));
            if (p.anschrift() != null) e.add("Anschrift: " + p.anschrift());
            if (p.email() != null) e.add("E-Mail: " + p.email());
            if (p.telefon() != null) e.add("Telefon: " + p.telefon());
            if (p.mobil() != null) e.add("Mobil: " + p.mobil());
            boolean interessent = "INTERESSENT".equals(p.art());
            l.add(new Bereich("STAMMDATEN", "Stammdaten", interessent ? "Beratung zur Mitgliedschaft" : "Durchführung der Versicherung, Kontakt mit der Person",
                    interessent ? "Art. 6 Abs. 1 Buchst. b DSGVO (vorvertragliche Maßnahmen)" : "§ 284 Abs. 1 SGB V, § 288 SGB V (Versichertenverzeichnis)",
                    "keine Weitergabe; Auftragsverarbeiter: Hosting", interessent ? "Frist im Löschkonzept festzulegen" : "Dauer der Versicherung, danach nach § 304 SGB V",
                    interessent ? "Angaben der Person (Anfrage, Vermittlung)" : "Mitgliedsantrag, Arbeitgebermeldung, Online-Geschäftsstelle", e, false,
                    interessent ? "Löschung über das Interessentenmanagement (Vertrieb)" : "Für die laufende Versicherung erforderlich (Art. 17 Abs. 3 Buchst. b DSGVO); Berichtigung möglich"));
        });
        List<ObjectNode> kontakte = repo.kontakteVon(kundenId);
        List<ObjectNode> rueckrufe = repo.rueckrufeVon(kundenId);
        if (!kontakte.isEmpty() || !rueckrufe.isEmpty()) {
            List<String> e = new ArrayList<>();
            if (!kontakte.isEmpty()) {
                List<String> tage = kontakte.stream().map(c -> c.path("eingang").asString("")).filter(s -> s.length() >= 10).map(s -> s.substring(0, 10)).sorted().toList();
                Map<String, Integer> kanaele = new TreeMap<>();
                Map<String, Integer> anliegen = new TreeMap<>();
                for (ObjectNode c : kontakte) {
                    kanaele.merge(Kontaktregeln.KANAELE.getOrDefault(c.path("kanal").asString(""), c.path("kanal").asString("")), 1, Integer::sum);
                    anliegen.merge(Kontaktregeln.leistungsbezogen(c) ? "Anliegen zu Leistungen" : Kontaktregeln.ANLIEGEN.getOrDefault(c.path("anliegen").asString(""), "Sonstiges"), 1, Integer::sum);
                }
                e.add(kontakte.size() + (kontakte.size() == 1 ? " Kontakt" : " Kontakte") + (tage.isEmpty() ? "" : " vom " + Datum.format(tage.getFirst()) + " bis " + Datum.format(tage.getLast())));
                e.add("Kanäle: " + liste(kanaele));
                e.add("Anliegen: " + liste(anliegen));
            }
            if (!rueckrufe.isEmpty()) e.add(rueckrufe.size() + (rueckrufe.size() == 1 ? " Rückrufwunsch" : " Rückrufwünsche"));
            l.add(new Bereich("KONTAKTE", "Kontakte und Rückrufe", "Bearbeitung der Anliegen, Nachweis der Kommunikation", "Art. 6 Abs. 1 Buchst. c und e DSGVO, § 284 Abs. 1 SGB V",
                    "Fachabteilungen der Krankenkasse; keine Weitergabe an Dritte", "Frist im Löschkonzept festzulegen (Vorschlag: 6 Jahre nach dem letzten Kontakt)",
                    "Angaben der Person (Telefon, E-Mail, Brief, Chat, Postfach)", e, false, AUFBEWAHRUNG));
        }
        List<ObjectNode> vorgaenge = repo.servicevorgaengeVon(kundenId);
        if (!vorgaenge.isEmpty()) {
            List<String> e = new ArrayList<>();
            for (ObjectNode v : vorgaenge) {
                boolean lb = v.path("leistungsbezug").asBoolean(false);
                String erstellt = v.path("erstellt").asString("");
                e.add((lb ? "Vorgang mit Leistungsbezug (Inhalt über die Kundenberatung)" : v.path("titel").asString(""))
                        + (erstellt.length() >= 10 ? ", angelegt am " + Datum.format(erstellt.substring(0, 10)) : "") + " – " + v.path("nummer").asString(v.path("id").asString()));
            }
            l.add(new Bereich("VORGAENGE", "Vorgänge und Beschwerden", "Bearbeitung von Anträgen, Anfragen und Beschwerden", "Art. 6 Abs. 1 Buchst. c und e DSGVO, §§ 284, 304 SGB V",
                    "Fachabteilungen; bei Leistungen ggf. Medizinischer Dienst nach § 276 SGB V", "Frist im Löschkonzept festzulegen (Vorschlag: 10 bzw. 6 Jahre nach Abschluss)",
                    "Angaben der Person und der Fachabteilungen", e, false, AUFBEWAHRUNG));
        }
        List<ObjectNode> hinweise = repo.hinweise(kundenId);
        if (!hinweise.isEmpty()) {
            long service = hinweise.stream().filter(h -> !"LEISTUNG".equals(h.path("sichtbarkeit").asString())).count();
            List<String> e = new ArrayList<>();
            if (service > 0) e.add(service + (service == 1 ? " interner Hinweis" : " interne Hinweise") + " des Kundenservice");
            if (hinweise.size() > service) e.add((hinweise.size() - service) + " Hinweis(e) mit Leistungsbezug (Inhalt über die Kundenberatung)");
            l.add(new Bereich("HINWEISE", "Interne Hinweise", "Absprachen und Wiedervorlagen für die Betreuung", "Art. 6 Abs. 1 Buchst. e DSGVO",
                    "keine Weitergabe", "bis zur Löschung auf Verlangen oder Ende der Versicherung", "Kundenservice", e, true,
                    "Hinweise ohne offene Wiedervorlage werden gelöscht"));
        }
        return l;
    }

    private static String liste(Map<String, Integer> m) {
        return String.join(", ", m.entrySet().stream().map(x -> x.getKey() + " " + x.getValue()).toList());
    }

    @Override
    public List<String> umsetzen(String kundenId, String art, String anfrageId, Benutzer b) {
        List<String> s = new ArrayList<>();
        switch (art) {
            case "LOESCHUNG" -> {
                int n = repo.hinweiseOhneWiedervorlageLoeschen(kundenId);
                s.add(n == 0 ? "Kundenservice: keine löschbaren internen Hinweise." : "Kundenservice: " + n + (n == 1 ? " interner Hinweis" : " interne Hinweise") + " gelöscht.");
                if (!repo.kontakteVon(kundenId).isEmpty() || !repo.servicevorgaengeVon(kundenId).isEmpty()) {
                    s.add("Kundenservice: Kontakte und Vorgänge bleiben wegen der " + AUFBEWAHRUNG + " gespeichert.");
                }
            }
            case "EINSCHRAENKUNG" -> {
                if (person(kundenId).isEmpty()) break;
                ObjectNode h = json.createObjectNode();
                h.put("id", Ids.neu("kh")).put("kundenId", kundenId).put("sichtbarkeit", "SERVICE").put("erstellt", zeit.jetztIso())
                        .put("text", "Verarbeitung eingeschränkt nach Art. 18 DSGVO (Anfrage " + anfrageId + "): Daten nur speichern; jede weitere Nutzung vorher mit dem Datenschutz abstimmen.")
                        .put("vonId", b.id).put("von", b.vollerName()).put("rolle", b.rolle).put("erledigt", false).put("datenschutz", anfrageId);
                repo.hinweisAnlegen(h);
                s.add("Kundenservice: Einschränkungsvermerk in der Versichertenübersicht angelegt.");
            }
            default -> {
            }
        }
        return s;
    }

}
