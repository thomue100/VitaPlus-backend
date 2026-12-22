package de.vitaplus.kundenservice;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import de.vitaplus.assistenz.Aehnlichkeit;
import de.vitaplus.assistenz.Dokumentanalyse;
import de.vitaplus.assistenz.KiModelle;
import de.vitaplus.assistenz.KiProtokoll;
import de.vitaplus.assistenz.KiVerzeichnis;
import de.vitaplus.assistenz.Spracherkennung;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.erstattung.Belegleser;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.gesundheit.Beratungstermine;
import de.vitaplus.kommunikation.Postfach;
import de.vitaplus.kommunikation.Versand;
import de.vitaplus.kundenservice.Versichertenuebersicht.Person;
import de.vitaplus.kundenservice.internal.KundenRepository;
import de.vitaplus.vertrieb.Partnerverwaltung;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Kontaktcenter (Omnichannel): Kontakte aller Kanäle zentral erfassen, automatisch oder von Hand einer Person und einem offenen
 * Vorgang zuordnen, Gesprächsnotizen, doppelte Anliegen erkennen, an Abteilungen weiterleiten, Nachrichten mit Vorlagen versenden,
 * Eingangsbestätigungen, Rückrufe und Beratungstermine. Die Telefonie ist simuliert (Warteschlangen, Annahme, Identifikation,
 * Weiterleitung, Statistik); Gespräche werden nicht aufgezeichnet.
 * <p>
 * Jede Handlung steht im Revisionsprotokoll von VitaSale (Objekte {@code KONTAKT} und {@code RUECKRUF}).
 */
@Service
public class Kontaktcenter {

    private static final String KONTAKT = "KONTAKT";
    private static final String RUECKRUF = "RUECKRUF";

    private final Versichertenuebersicht uebersicht;
    private final KundenRepository repo;
    private final Partnerverwaltung revision;
    private final Postfach postfach;
    private final Versand versand;
    private final Beratungstermine termine;
    private final Vorgangsmanagement vorgaenge;
    private final Posteingangsanalyse analyse;
    private final KiProtokoll kiProtokoll;
    private final KiModelle kiModelle;
    private final Dokumentanalyse dokumente;
    private final Wissensmanagement wissen;
    private final JsonMapper json;
    private final Zeit zeit;
    private final org.springframework.context.ApplicationEventPublisher ereignisse;

    public Kontaktcenter(Versichertenuebersicht uebersicht, KundenRepository repo, Partnerverwaltung revision, Postfach postfach, Versand versand,
                         Beratungstermine termine, Vorgangsmanagement vorgaenge, Posteingangsanalyse analyse, KiProtokoll kiProtokoll, KiModelle kiModelle,
                         Dokumentanalyse dokumente, Wissensmanagement wissen, JsonMapper json, Zeit zeit,
                         org.springframework.context.ApplicationEventPublisher ereignisse) {
        this.ereignisse = ereignisse;
        this.dokumente = dokumente;
        this.wissen = wissen;
        this.analyse = analyse;
        this.kiProtokoll = kiProtokoll;
        this.kiModelle = kiModelle;
        this.uebersicht = uebersicht;
        this.repo = repo;
        this.revision = revision;
        this.postfach = postfach;
        this.versand = versand;
        this.termine = termine;
        this.vorgaenge = vorgaenge;
        this.json = json;
        this.zeit = zeit;
    }

    // ------------------------------------------------------------------ Hilfen

    private static String t(JsonNode n, String feld) {
        JsonNode x = n.path(feld);
        return x.isString() ? x.asString().strip() : "";
    }

    private static String text(JsonNode d, String feld, int max, String bezeichnung) {
        String s = t(d, feld);
        if (s.length() > max) throw new ApiFehler(400, bezeichnung + " darf höchstens " + max + " Zeichen lang sein.", feld);
        return s;
    }

    private long sekundenSeit(String iso) {
        if (iso == null || iso.isEmpty()) return 0;
        try {
            return Math.max(0, Duration.between(LocalDateTime.parse(iso.substring(0, Math.min(19, iso.length()))), zeit.jetztLokal()).getSeconds());
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private static String kurz(String s, int n) {
        return s.length() <= n ? s : s.substring(0, n - 1) + "…";
    }

    private ObjectNode kontaktOderFehler(String id) {
        return repo.kontakt(id).orElseThrow(() -> new ApiFehler(404, "Diesen Kontakt gibt es nicht.", null, "NICHT_GEFUNDEN"));
    }

    private void verlauf(ObjectNode c, String text, Benutzer b) {
        c.withArray("verlauf").addObject().put("zeitpunkt", zeit.jetztIso()).put("status", c.path("status").asString())
                .put("text", text).put("von", b == null ? "System" : b.vollerName());
    }

    private void protokoll(String objekt, String id, String aktion, Benutzer b, String text) {
        revision.revisionEintragen(objekt, id, aktion, b, text, null);
    }

    /** CRM-Vorgang (VG-…) der Person oder Fehler. */
    private ObjectNode crmVorgang(String kundenId, String vorgangId, String feld) {
        return repo.servicevorgang(vorgangId).filter(v -> kundenId.equals(t(v, "kundenId")))
                .orElseThrow(() -> new ApiFehler(400, "Dieser Vorgang gehört nicht zu der Person.", feld));
    }

    /** Für das Online-Postfach: verweist der CRM-Vorgang auf einen Portal-Antrag, hängt die Nachricht an diesen. */
    private String fachvorgangZu(String vorgangId) {
        if (vorgangId == null || vorgangId.isEmpty()) return null;
        return repo.servicevorgang(vorgangId).map(v -> t(v, "fachvorgangId")).filter(s -> !s.isEmpty()).orElse(null);
    }

    private static String kanalText(String k) {
        return Kontaktregeln.KANAELE.getOrDefault(k, "SMS".equals(k) ? "SMS" : k);
    }

    /** Ein Kontakt in der Sicht der Rolle: Ohne Leistungsbezug der Rolle kein Wortlaut bei Anliegen mit Leistungsbezug. */
    private ObjectNode ansicht(ObjectNode c, Benutzer b) {
        ObjectNode o = c.deepCopy();
        boolean geschuetzt = Kontaktregeln.leistungsbezogen(c) && !Kundenregeln.leistungsbezug(b);
        o.put("geschuetzt", geschuetzt);
        if (geschuetzt) {
            o.put("betreff", Kontaktregeln.GESCHUETZT);
            o.remove("inhalt");
            for (JsonNode n : o.withArray("notizen")) ((ObjectNode) n).put("text", "Notiz mit Leistungsbezug");
            if (o.path("doppelKi") instanceof ObjectNode dk) for (JsonNode x : dk.path("treffer")) ((ObjectNode) x).putArray("gemeinsam");
        }
        Posteingangsanalyse.fuerAnsicht(o, geschuetzt);
        o.put("kanalText", kanalText(t(c, "kanal")));
        o.put("statusText", Kontaktregeln.STATUS.getOrDefault(t(c, "status"), t(c, "status")));
        o.put("anliegenText", Kontaktregeln.ANLIEGEN.getOrDefault(t(c, "anliegen"), ""));
        if (!t(c, "abteilung").isEmpty()) o.put("abteilungText", Kontaktregeln.ABTEILUNGEN.get(t(c, "abteilung")));
        if (c.path("anruf").isObject()) {
            ObjectNode a = (ObjectNode) o.path("anruf");
            a.put("warteschlangeText", Kontaktregeln.WARTESCHLANGEN.getOrDefault(t(a, "warteschlange"), ""));
            if (Kontaktregeln.WARTEND.equals(t(c, "status"))) a.put("wartetSek", sekundenSeit(t(a, "eingereiht")));
            if (Kontaktregeln.IM_GESPRAECH.equals(t(c, "status"))) a.put("laeuftSek", sekundenSeit(t(a, "beginn")));
        }
        return o;
    }

    /** Kurzform für Listen verknüpfter Kontakte. */
    private ObjectNode kurzansicht(ObjectNode c, Benutzer b) {
        ObjectNode a = ansicht(c, b);
        ObjectNode o = json.createObjectNode();
        for (String f : List.of("id", "kanal", "kanalText", "richtung", "eingang", "betreff", "status", "statusText", "anliegenText", "vorgangNummer", "kundenId", "kundenName")) {
            if (a.has(f)) o.set(f, a.get(f));
        }
        return o;
    }

    /** Katalogwerte für die Oberfläche. */
    public ObjectNode kataloge(Benutzer b) {
        ObjectNode o = json.createObjectNode();
        o.set("kanaele", json.valueToTree(Kontaktregeln.KANAELE));
        o.set("anliegen", json.valueToTree(Kontaktregeln.ANLIEGEN));
        o.set("anliegenMitLeistungsbezug", json.valueToTree(Kontaktregeln.ANLIEGEN_MIT_LEISTUNGSBEZUG));
        o.set("abteilungen", json.valueToTree(Kontaktregeln.ABTEILUNGEN));
        o.set("status", json.valueToTree(Kontaktregeln.STATUS));
        ArrayNode w = o.putArray("warteschlangen");
        Kontaktregeln.WARTESCHLANGEN.forEach((code, txt) -> w.addObject().put("code", code).put("text", txt).put("darf", Kontaktregeln.darfWarteschlange(code, b)));
        ArrayNode v = o.putArray("vorlagen");
        for (Kontaktregeln.Vorlage x : Kontaktregeln.VORLAGEN) v.addObject().put("code", x.code()).put("titel", x.titel());
        o.set("versandkanaele", json.valueToTree(Kontaktregeln.VERSANDKANAELE));
        o.putObject("termine").set("themen", json.valueToTree(Beratungstermine.THEMEN));
        ((ObjectNode) o.path("termine")).set("filialen", json.valueToTree(Beratungstermine.FILIALEN));
        o.putObject("rueckruf").put("ab", Kontaktregeln.RUECKRUF_AB).put("bis", Kontaktregeln.RUECKRUF_BIS).put("maxVersuche", Kontaktregeln.MAX_RUECKRUFVERSUCHE);
        o.put("leistungsbezug", Kundenregeln.leistungsbezug(b));
        o.put("servicelevelSekunden", Kontaktregeln.SERVICELEVEL_SEKUNDEN);
        return o;
    }

    // ------------------------------------------------------------------ Eingangskorb

    /**
     * Kontakte für den Eingangskorb, neueste zuerst. Filter {@code status}: OFFEN (alles außer erledigt und wartenden Anrufen),
     * NEU, ALLE oder ein einzelner Status.
     */
    public Map<String, Object> liste(String status, String kanal, String suche, Benutzer b) {
        String s = status == null || status.isBlank() ? "OFFEN" : status;
        String q = suche == null ? "" : suche.strip().toLowerCase(java.util.Locale.ROOT);
        List<ObjectNode> alle = repo.kontakte();
        List<ObjectNode> l = new ArrayList<>();
        for (ObjectNode c : alle) {
            String st = t(c, "status");
            if (Kontaktregeln.WARTEND.equals(st) && !"ALLE".equals(s) && !Kontaktregeln.WARTEND.equals(s)) continue;
            boolean passt = switch (s) {
                case "ALLE" -> true;
                case "OFFEN" -> !Kontaktregeln.ERLEDIGT.equals(st);
                default -> s.equals(st);
            };
            if (!passt) continue;
            if (kanal != null && !kanal.isBlank() && !kanal.equals(t(c, "kanal"))) continue;
            ObjectNode a = ansicht(c, b);
            if (!q.isEmpty()) {
                String heu = String.join(" ", t(a, "id"), t(a, "kundenName"), t(a, "kundenId"), t(a, "betreff"), t(a.path("absender"), "name"),
                        t(a.path("absender"), "email"), t(a.path("absender"), "telefon"), t(a, "vorgangNummer")).toLowerCase(java.util.Locale.ROOT);
                if (!heu.contains(q)) continue;
            }
            a.remove("verlauf");
            a.remove("notizen");
            a.remove("inhalt");
            l.add(a);
            if (l.size() >= 200) break;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kontakte", l);
        m.put("neu", alle.stream().filter(c -> Kontaktregeln.NEU.equals(t(c, "status"))).count());
        m.put("offen", alle.stream().filter(c -> !List.of(Kontaktregeln.ERLEDIGT, Kontaktregeln.WARTEND).contains(t(c, "status"))).count());
        m.put("wartend", alle.stream().filter(c -> Kontaktregeln.WARTEND.equals(t(c, "status"))).count());
        return m;
    }

    /** Ein Kontakt mit allem, was zur Bearbeitung gehört: Vorschläge, mögliche Doppel, verknüpfte Kontakte, offene Vorgänge der Person. */
    public ObjectNode detail(String id, Benutzer b) {
        ObjectNode c = kontaktOderFehler(id);
        boolean leistung = Kundenregeln.leistungsbezug(b);
        ObjectNode o = ansicht(c, b);
        String kundenId = t(c, "kundenId");
        if (kundenId.isEmpty()) {
            o.set("vorschlaege", json.valueToTree(vorschlaege(c)));
        } else {
            Person p = uebersicht.person(kundenId);
            o.putObject("person").put("kundenId", p.kundenId()).put("name", p.name()).put("art", p.art()).put("onlineKonto", p.konto() != null);
            o.set("vorgaenge", json.valueToTree(vorgaenge.offeneFuerKontakt(kundenId, b)));
        }
        ArrayNode doppel = o.putArray("doppel");
        if (!Kontaktregeln.ERLEDIGT.equals(t(c, "status"))) {
            for (JsonNode x : c.path("moeglicheDoppel")) repo.kontakt(x.asString()).ifPresent(d -> doppel.add(kurzansicht(d, b)));
        }
        ArrayNode verkn = o.putArray("verknuepft");
        for (JsonNode x : c.path("verknuepftMit")) repo.kontakt(x.asString()).ifPresent(d -> verkn.add(kurzansicht(d, b)));
        ArrayNode zumVorgang = o.putArray("vorgangskontakte");
        if (!t(c, "vorgangId").isEmpty()) {
            for (ObjectNode d : repo.kontakteZumVorgang(t(c, "vorgangId"))) if (!id.equals(t(d, "id"))) zumVorgang.add(kurzansicht(d, b));
        }
        if (!t(c, "anliegen").isEmpty()) {
            String vorschlag = Kontaktregeln.ZUSTAENDIGKEIT.get(t(c, "anliegen"));
            if (vorschlag != null) o.put("abteilungVorschlag", vorschlag);
        }
        boolean meinGespraech = Kontaktregeln.IM_GESPRAECH.equals(t(c, "status")) && b.id.equals(t(c, "bearbeiterId"));
        ObjectNode r = o.putObject("rechte");
        r.put("gespraech", meinGespraech);
        r.put("identifizieren", meinGespraech && kundenId.isEmpty() && !c.path("anruf").path("identifikationGesperrt").asBoolean(false));
        r.put("bearbeiten", !c.path("versand").asBoolean(false) && !List.of(Kontaktregeln.WARTEND).contains(t(c, "status"))
                && (!Kontaktregeln.IM_GESPRAECH.equals(t(c, "status")) || meinGespraech));
        r.put("eingangsbestaetigung", "EIN".equals(t(c, "richtung")) && !Kontaktregeln.MUENDLICH.contains(t(c, "kanal")) && !c.has("eingangsbestaetigung"));
        r.put("anliegenAendern", leistung || !Kontaktregeln.leistungsbezogen(c));
        r.put("kiEntscheiden", kiOffen(c) && r.path("bearbeiten").asBoolean() && r.path("anliegenAendern").asBoolean());
        r.put("dokumente", r.path("bearbeiten").asBoolean());
        ArrayNode doks = o.putArray("dokumente");
        for (ObjectNode d : repo.dokumenteZu(id)) doks.add(dokumentAnsicht(d, c, b));
        o.set("dokumenttypen", json.valueToTree(dokumente.typen()));
        return o;
    }

    // ------------------------------------------------------------------ KI-Vorschlag im Posteingang

    private static boolean kiOffen(ObjectNode c) {
        return c.path("ki").isObject() && KiProtokoll.OFFEN.equals(t(c.path("ki"), "status"));
    }

    /**
     * Über den KI-Vorschlag zum Kontakt entscheiden: übernehmen (Anliegen bleibt), ändern (anderes Anliegen; die Korrektur wird
     * pseudonymisiert als Trainingsbeispiel vorgemerkt, außer bei Leistungsbezug) oder ablehnen (Anliegen „Sonstiges“).
     */
    @Transactional
    public ObjectNode kiEntscheiden(String id, JsonNode eingabe, Benutzer b) {
        ObjectNode c = bearbeitbar(id, b);
        JsonNode d = eingabe == null ? json.createObjectNode() : eingabe;
        if (!c.path("ki").isObject()) throw new ApiFehler(404, "Zu diesem Kontakt gibt es keinen KI-Vorschlag.", null, "NICHT_GEFUNDEN");
        if (!kiOffen(c)) throw new ApiFehler(409, "Über diesen KI-Vorschlag ist schon entschieden.", null, "SCHON_ENTSCHIEDEN");
        if (Kontaktregeln.leistungsbezogen(c) && !Kundenregeln.leistungsbezug(b)) {
            throw new ApiFehler(403, "Anliegen mit Leistungsbezug ändert nur die Kundenberatung.", null, "KEIN_LEISTUNGSBEZUG");
        }
        String entscheidung = t(d, "entscheidung");
        String grund = text(d, "grund", 500, "Die Begründung");
        String anliegen = switch (entscheidung) {
            case KiProtokoll.UEBERNOMMEN -> t(c, "anliegen");
            case KiProtokoll.ABGELEHNT -> "SONSTIGES";
            case KiProtokoll.GEAENDERT -> {
                String a = t(d, "anliegen");
                if (!Kontaktregeln.ANLIEGEN.containsKey(a)) throw new ApiFehler(400, "Bitte wählen Sie das zutreffende Anliegen.", "anliegen");
                if (a.equals(t(c.path("ki"), "anliegen"))) throw new ApiFehler(400, "Das ist der Vorschlag – bitte übernehmen Sie ihn oder wählen Sie ein anderes Anliegen.", "anliegen");
                yield a;
            }
            default -> throw new ApiFehler(400, "Bitte übernehmen, ändern oder lehnen Sie den Vorschlag ab.", "entscheidung");
        };
        kiEntscheidungAnwenden(c, entscheidung, anliegen, grund, b);
        if (!anliegen.equals(t(c, "anliegen"))) {
            c.put("anliegen", anliegen);
            c.remove("doppelGeprueft");
            doppelPruefen(c);
        }
        repo.kontaktSpeichern(c);
        protokoll(KONTAKT, id, "KI_VORSCHLAG", b, "KI-Vorschlag " + KiProtokoll.STATUS.get(entscheidung) + ": " + Kontaktregeln.ANLIEGEN.get(anliegen));
        return detail(id, b);
    }

    private void kiEntscheidungAnwenden(ObjectNode c, String entscheidung, String anliegen, String grund, Benutzer b) {
        ObjectNode ki = (ObjectNode) c.path("ki");
        JsonNode wert = KiProtokoll.GEAENDERT.equals(entscheidung) ? json.createObjectNode().put("anliegen", anliegen) : null;
        kiProtokoll.entscheiden(t(ki, "vorschlagId"), entscheidung, wert, grund, b);
        ki.put("status", entscheidung);
        ki.putObject("entscheidung").put("am", zeit.jetztIso()).put("von", b.vollerName()).put("anliegen", anliegen);
        if (grund != null && !grund.isEmpty()) ((ObjectNode) ki.path("entscheidung")).put("grund", grund);
        c.put("anliegenErkannt", KiProtokoll.UEBERNOMMEN.equals(entscheidung));
        verlauf(c, "KI-Vorschlag „" + t(ki, "anliegenText") + "“ " + KiProtokoll.STATUS.get(entscheidung)
                + (KiProtokoll.GEAENDERT.equals(entscheidung) ? " in „" + Kontaktregeln.ANLIEGEN.get(anliegen) + "“" : ""), b);
        // Lernen nur aus Korrekturen ohne Leistungsbezug
        String betreff = t(c, "betreff"), inhalt = t(c, "inhalt");
        if (KiProtokoll.GEAENDERT.equals(entscheidung) && !ki.path("schutzregel").asBoolean(false) && !Kontaktregeln.leistungsbezogenesAnliegen(anliegen)
                && !Kontaktregeln.leistungsbezogenesAnliegen(Kontaktregeln.anliegenErkennen(betreff, inhalt))) {
            kiModelle.korrekturVormerken(KiVerzeichnis.POSTEINGANG_ANLIEGEN, betreff + "\n" + inhalt, anliegen, t(ki, "anliegen"), t(c, "id"), t(ki, "vorschlagId"),
                    List.of(t(c.path("absender"), "name"), t(c, "kundenName")), b);
        }
    }

    private List<Map<String, Object>> vorschlaege(ObjectNode c) {
        String telefon = t(c.path("absender"), "telefon");
        if (telefon.isEmpty()) telefon = t(c.path("anruf"), "rufnummer");
        List<Map<String, Object>> l = uebersicht.kandidaten(t(c.path("absender"), "email"), telefon,
                Kontaktregeln.versichertennummernIn(t(c, "betreff"), t(c, "inhalt")));
        if (c.path("anruf").isObject()) {
            // Am Telefon vor der Identifikation nur, was zur Rückfrage nötig ist
            for (Map<String, Object> m : l) {
                m.remove("geburtsdatum");
                m.remove("versichertennummer");
            }
        }
        return l;
    }

    // ------------------------------------------------------------------ Erfassen und automatische Zuordnung

    /** Neuen Kontakt anlegen (gemeinsamer Teil für Erfassung, Demo-Eingang und Anruf). */
    private ObjectNode neu(String kanal, String richtung, String betreff, String inhalt, ObjectNode absender, String anliegen, Benutzer b) {
        ObjectNode c = json.createObjectNode();
        c.put("id", repo.naechsteNummer("kundenkontakt", "KT-"));
        c.put("kanal", kanal);
        c.put("richtung", richtung);
        c.put("eingang", zeit.jetztIso());
        c.set("absender", absender == null ? json.createObjectNode() : absender);
        c.put("betreff", betreff);
        if (inhalt != null && !inhalt.isEmpty()) c.put("inhalt", inhalt);
        if ((anliegen == null || anliegen.isEmpty()) && Posteingangsanalyse.zustaendig(kanal, richtung)) {
            analyse.analysieren(c);
        } else if (anliegen == null || anliegen.isEmpty()) {
            c.put("anliegen", Kontaktregeln.anliegenErkennen(betreff, inhalt));
            c.put("anliegenErkannt", true);
        } else {
            c.put("anliegen", anliegen);
        }
        c.put("status", Kontaktregeln.NEU);
        c.put("erfasstVon", b == null ? "System" : b.vollerName());
        c.putArray("notizen");
        c.putArray("verlauf");
        return c;
    }

    /** Eindeutig erkannte Person (E-Mail, Telefon oder Versichertennummer) und genannte Vorgangsnummer automatisch zuordnen. */
    private void automatischZuordnen(ObjectNode c) {
        if (!t(c, "kundenId").isEmpty()) return;
        List<Map<String, Object>> k = vorschlaege(c);
        if (k.size() != 1) {
            if (k.size() > 1) verlauf(c, "Automatische Zuordnung nicht eindeutig (" + k.size() + " mögliche Personen)", null);
            return;
        }
        String merkmal = String.valueOf(k.get(0).get("merkmal"));
        zuordnungSetzen(c, String.valueOf(k.get(0).get("kundenId")), "AUTOMATISCH", merkmal, null);
        for (String nr : Kontaktregeln.vorgangsnummernIn(t(c, "betreff"), t(c, "inhalt"))) {
            Optional<ObjectNode> v = vorgaenge.offenerVorgangZuNummer(t(c, "kundenId"), nr);
            if (v.isPresent()) {
                c.put("vorgangId", t(v.get(), "id")).put("vorgangNummer", t(v.get(), "nummer"));
                verlauf(c, "Vorgang " + t(v.get(), "nummer") + (nr.equals(t(v.get(), "nummer")) ? "" : " (Antrag " + nr + ")") + " automatisch verknüpft", null);
                break;
            }
        }
    }

    private void zuordnungSetzen(ObjectNode c, String kundenId, String art, String merkmal, Benutzer b) {
        Person p = uebersicht.person(kundenId);
        boolean wechsel = !t(c, "kundenId").isEmpty() && !t(c, "kundenId").equals(p.kundenId());
        c.put("kundenId", p.kundenId()).put("kundenName", p.name());
        ObjectNode z = c.putObject("zuordnung").put("art", art).put("am", zeit.jetztIso());
        if (merkmal != null) z.put("merkmal", merkmal);
        if (b != null) z.put("von", b.vollerName());
        if (wechsel) c.remove(List.of("vorgangId", "vorgangNummer"));
        if (Kontaktregeln.NEU.equals(t(c, "status"))) c.put("status", Kontaktregeln.ZUGEORDNET);
        String wie = switch (art) {
            case "AUTOMATISCH" -> "automatisch zugeordnet (" + merkmalText(merkmal) + ")";
            case "IDENTIFIZIERT" -> "nach Identifikation zugeordnet (" + merkmal + ")";
            default -> "zugeordnet";
        };
        verlauf(c, p.name() + " (" + p.kundenId() + ") " + wie, b);
        doppelPruefen(c);
    }

    private static String merkmalText(String m) {
        return switch (String.valueOf(m)) {
            case "EMAIL" -> "E-Mail-Adresse";
            case "TELEFON" -> "Telefonnummer";
            case "VERSICHERTENNUMMER" -> "Versichertennummer";
            default -> String.valueOf(m);
        };
    }

    /**
     * Automatische Erkennung doppelter Anliegen: andere, noch nicht erledigte Kontakte derselben Person zum selben Vorgang oder mit
     * demselben Anliegen (außer „Sonstiges“) innerhalb von {@value Kontaktregeln#DOPPEL_TAGE} Tagen.
     */
    private void doppelPruefen(ObjectNode c) {
        if (c.path("doppelGeprueft").asBoolean(false) || t(c, "kundenId").isEmpty()) return;
        LocalDate tag = LocalDate.parse(t(c, "eingang").substring(0, 10));
        List<String> ids = new ArrayList<>();
        for (ObjectNode d : repo.kontakteVon(t(c, "kundenId"))) {
            if (t(d, "id").equals(t(c, "id")) || d.path("versand").asBoolean(false) || Kontaktregeln.ERLEDIGT.equals(t(d, "status"))) continue;
            if (verknuepft(c, t(d, "id"))) continue;
            boolean gleicherVorgang = !t(c, "vorgangId").isEmpty() && t(c, "vorgangId").equals(t(d, "vorgangId"));
            boolean gleichesAnliegen = !"SONSTIGES".equals(t(c, "anliegen")) && t(c, "anliegen").equals(t(d, "anliegen"))
                    && Math.abs(Duration.between(tag.atStartOfDay(), LocalDate.parse(t(d, "eingang").substring(0, 10)).atStartOfDay()).toDays()) <= Kontaktregeln.DOPPEL_TAGE;
            if (gleicherVorgang || gleichesAnliegen) ids.add(t(d, "id"));
        }
        c.set("moeglicheDoppel", json.valueToTree(ids));
        if (!ids.isEmpty()) verlauf(c, "Mögliches doppeltes Anliegen erkannt: " + String.join(", ", ids), null);
        doppelInhaltlich(c, tag, ids);
    }

    /**
     * KI: offene Kontakte derselben Person der letzten {@value #DOPPEL_KI_TAGE} Tage mit inhaltlich ähnlichem Text. Der Hinweis wird einmal
     * je Kontakt ins KI-Protokoll geschrieben; Verknüpfen gilt als übernommen, „Kein Doppel“ als abgelehnt.
     */
    private void doppelInhaltlich(ObjectNode c, LocalDate tag, List<String> ids) {
        if (c.has("doppelKi") || c.path("versand").asBoolean(false)) return;
        String text = t(c, "betreff") + "\n" + t(c, "inhalt");
        List<ObjectNode> treffer = new ArrayList<>();
        for (ObjectNode d : repo.kontakteVon(t(c, "kundenId"))) {
            if (t(d, "id").equals(t(c, "id")) || d.path("versand").asBoolean(false) || Kontaktregeln.ERLEDIGT.equals(t(d, "status")) || verknuepft(c, t(d, "id"))) continue;
            if (Math.abs(Duration.between(tag.atStartOfDay(), LocalDate.parse(t(d, "eingang").substring(0, 10)).atStartOfDay()).toDays()) > DOPPEL_KI_TAGE) continue;
            Aehnlichkeit.Ergebnis e = Aehnlichkeit.vergleichen(text, t(d, "betreff") + "\n" + t(d, "inhalt"));
            if (e.wert() < Aehnlichkeit.DOPPEL_AB) continue;
            ObjectNode x = json.createObjectNode().put("id", t(d, "id")).put("wert", e.wert());
            x.set("gemeinsam", json.valueToTree(e.gemeinsam()));
            treffer.add(x);
        }
        if (treffer.isEmpty()) return;
        treffer.sort(Comparator.comparingDouble((ObjectNode x) -> x.path("wert").asDouble()).reversed());
        ObjectNode dk = c.putObject("doppelKi");
        dk.set("treffer", json.valueToTree(treffer));
        List<String> begruendung = new ArrayList<>();
        for (ObjectNode x : treffer) {
            if (!ids.contains(t(x, "id"))) ids.add(t(x, "id"));
            begruendung.add(t(x, "id") + ": " + Math.round(x.path("wert").asDouble() * 100) + " % ähnlich");
        }
        c.set("moeglicheDoppel", json.valueToTree(ids));
        ObjectNode vorschlag = json.createObjectNode();
        vorschlag.set("doppel", json.valueToTree(treffer.stream().map(x -> t(x, "id")).toList()));
        vorschlag.put("text", "Mögliches Doppel zu " + String.join(", ", treffer.stream().map(x -> t(x, "id")).toList()));
        ObjectNode v = kiProtokoll.erfassen(KiVerzeichnis.DOPPELANFRAGE, Posteingangsanalyse.OBJEKT, t(c, "id"), vorschlag, begruendung,
                "Textähnlichkeit ab " + Math.round(Aehnlichkeit.DOPPEL_AB * 100) + " %");
        dk.put("vorschlagId", t(v, "id")).put("status", KiProtokoll.OFFEN);
        verlauf(c, "KI: inhaltlich ähnliche Kontakte – " + String.join(", ", begruendung), null);
    }

    /** Entscheidung über den KI-Hinweis auf Doppel festhalten (falls noch offen). */
    private void doppelKiEntscheiden(ObjectNode c, String entscheidung, String mitId, Benutzer b) {
        if (!(c.path("doppelKi") instanceof ObjectNode dk) || !KiProtokoll.OFFEN.equals(t(dk, "status"))) return;
        if (mitId != null) {
            boolean dabei = false;
            for (JsonNode x : dk.path("treffer")) dabei |= mitId.equals(t(x, "id"));
            if (!dabei) return;
        }
        kiProtokoll.entscheiden(t(dk, "vorschlagId"), entscheidung, mitId == null ? null : json.getNodeFactory().stringNode(mitId), null, b);
        dk.put("status", entscheidung);
    }

    /** Zeitraum für die inhaltliche Doppel-Erkennung */
    public static final int DOPPEL_KI_TAGE = 30;

    private static boolean verknuepft(ObjectNode c, String id) {
        for (JsonNode x : c.path("verknuepftMit")) if (id.equals(x.asString())) return true;
        return false;
    }

    private ObjectNode absender(JsonNode d) {
        JsonNode a = d.path("absender");
        ObjectNode o = json.createObjectNode();
        for (String f : List.of("name", "email", "telefon", "anschrift")) {
            String s = t(a, f);
            if (s.length() > 200) throw new ApiFehler(400, "Die Angabe ist zu lang.", "absender." + f);
            if (!s.isEmpty()) o.put(f, s);
        }
        if (o.has("telefon") && !Kundenregeln.telefonGueltig(t(o, "telefon"))) throw new ApiFehler(400, "Bitte geben Sie eine gültige Telefonnummer an.", "absender.telefon");
        return o;
    }

    /**
     * Kontakt von Hand erfassen, z. B. ein Gespräch in der Geschäftsstelle oder eine Videoberatung. Ohne angegebene Person ordnet das
     * Kontaktcenter automatisch zu, wenn E-Mail, Telefonnummer oder Versichertennummer eindeutig passen.
     */
    @Transactional
    public ObjectNode erfassen(JsonNode eingabe, Benutzer b) {
        JsonNode d = eingabe == null ? json.createObjectNode() : eingabe;
        String kanal = t(d, "kanal");
        if (!Kontaktregeln.KANAELE.containsKey(kanal)) throw new ApiFehler(400, "Bitte wählen Sie den Kanal.", "kanal");
        String richtung = t(d, "richtung").isEmpty() ? "EIN" : t(d, "richtung");
        if (!List.of("EIN", "AUS").contains(richtung)) throw new ApiFehler(400, "Bitte wählen Sie die Richtung.", "richtung");
        String betreff = text(d, "betreff", Kontaktregeln.MAX_BETREFF, "Der Betreff");
        if (betreff.isEmpty()) throw new ApiFehler(400, "Bitte geben Sie einen Betreff an.", "betreff");
        String inhalt = text(d, "inhalt", Kontaktregeln.MAX_TEXT, "Der Inhalt");
        String anliegen = t(d, "anliegen");
        if (!anliegen.isEmpty() && !Kontaktregeln.ANLIEGEN.containsKey(anliegen)) throw new ApiFehler(400, "Unbekanntes Anliegen.", "anliegen");
        ObjectNode c = neu(kanal, richtung, betreff, inhalt, absender(d), anliegen, b);
        verlauf(c, "Kontakt erfasst (" + kanalText(kanal) + ")", b);
        String kundenId = t(d, "kundenId");
        if (!kundenId.isEmpty()) zuordnungSetzen(c, kundenId, "MANUELL", null, b);
        else automatischZuordnen(c);
        String vorgangId = t(d, "vorgangId");
        if (!vorgangId.isEmpty()) vorgangSetzen(c, vorgangId, b);
        if (d.path("erledigt").asBoolean(false) && !t(c, "kundenId").isEmpty()) {
            c.put("status", Kontaktregeln.ERLEDIGT);
            verlauf(c, "Bei Erfassung abgeschlossen", b);
        }
        repo.kontaktSpeichern(c);
        protokoll(KONTAKT, t(c, "id"), "ERFASST", b, "Kontakt erfasst: " + kanalText(kanal) + (t(c, "kundenId").isEmpty() ? "" : ", " + t(c, "kundenId")));
        return detail(t(c, "id"), b);
    }

    // ------------------------------------------------------------------ Dokumente am Kontakt (Anhänge, Scans) mit KI-Auswertung

    static final int MAX_DOKUMENTE = 10;
    static final long MAX_DOKUMENT_BYTES = 5L * 1024 * 1024;
    private static final List<String> DOKUMENTFORMATE = List.of("application/pdf", "image/jpeg", "image/png");
    static final Map<String, String> DOKUMENTQUELLEN = Map.of("UPLOAD", "hochgeladen", "EMAIL", "E-Mail-Anhang", "SCAN", "Scan (Digitaler Posteingang)");

    /** Dokument hochladen (PDF, JPG, PNG bis 5 MB); die KI liest die Textebene und schlägt Typ und Angaben vor. */
    @Transactional
    public ObjectNode dokumentHochladen(String id, String name, String mimeType, byte[] inhalt, Benutzer b) {
        ObjectNode c = bearbeitbar(id, b);
        String n = name == null || name.isBlank() ? "dokument" : name.strip();
        if (n.length() > 120) n = n.substring(0, 120);
        if (inhalt == null || inhalt.length == 0) throw new ApiFehler(400, "Bitte wählen Sie eine Datei.", "datei", "DATEI_FEHLT");
        if (inhalt.length > MAX_DOKUMENT_BYTES) throw new ApiFehler(413, "„" + n + "“ ist größer als 5 MB.", "datei", "DATEI_ZU_GROSS");
        String typ = formatErkennen(inhalt);
        if (typ == null || !DOKUMENTFORMATE.contains(typ)) {
            throw new ApiFehler(415, "„" + n + "“ hat ein nicht unterstütztes Format. Erlaubt sind PDF, JPG und PNG.", "datei", "DATEITYP");
        }
        if (repo.dokumenteZu(id).size() >= MAX_DOKUMENTE) {
            throw new ApiFehler(409, "An einem Kontakt können höchstens " + MAX_DOKUMENTE + " Dokumente hängen.", "datei", "ZU_VIELE_DOKUMENTE");
        }
        ObjectNode d = dokumentAnlegen(c, n, typ, inhalt, "UPLOAD", null, b);
        repo.kontaktSpeichern(c);
        protokoll(KONTAKT, id, "DOKUMENT", b, "Dokument " + t(d, "id") + " an Kontakt " + id + " hochgeladen");
        return detail(id, b);
    }

    /** Format am Inhalt erkennen, nicht an der Angabe des Browsers */
    static String formatErkennen(byte[] b) {
        if (b.length >= 5 && b[0] == '%' && b[1] == 'P' && b[2] == 'D' && b[3] == 'F' && b[4] == '-') return "application/pdf";
        if (b.length >= 8 && (b[0] & 0xff) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return "image/png";
        if (b.length >= 3 && (b[0] & 0xff) == 0xFF && (b[1] & 0xff) == 0xD8 && (b[2] & 0xff) == 0xFF) return "image/jpeg";
        return null;
    }

    /**
     * Legt ein Dokument an und wertet es aus. {@code scanText} ist der vom Scan-Dienstleister erkannte Text; ohne ihn wird die Textebene
     * des PDFs gelesen. Bilder ohne Text gehen an die manuelle Prüfung.
     */
    private ObjectNode dokumentAnlegen(ObjectNode c, String name, String mimeType, byte[] inhalt, String quelle, String scanText, Benutzer b) {
        String text = scanText;
        if (text == null && "application/pdf".equals(mimeType)) {
            try {
                text = Belegleser.pdfText(inhalt);
            } catch (RuntimeException e) {
                text = "";
            }
        }
        text = text == null ? "" : text.replace('\u0000', ' ').strip();
        if (text.length() > Dokumentanalyse.MAX_TEXT) text = text.substring(0, Dokumentanalyse.MAX_TEXT);
        String did = "DOK-" + java.util.UUID.randomUUID().toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        ObjectNode d = json.createObjectNode();
        d.put("id", did).put("kontaktId", t(c, "id")).put("name", name).put("mimeType", mimeType).put("groesse", inhalt.length)
                .put("erstellt", zeit.jetztIso()).put("quelle", quelle).put("von", b == null ? "System" : b.vollerName());
        boolean lesbar = Dokumentanalyse.lesbar(text);
        d.put("lesbar", lesbar);
        if (lesbar) {
            d.put("text", text);
            Dokumentanalyse.Typ typ = dokumente.typ(text);
            d.put("leistungsbezug", typ.leistungsbezug());
            if (typ.leistungsbezug()) c.put("dokumentLeistungsbezug", true);
            ObjectNode ki = d.putObject("ki");
            ki.put("typ", typ.code()).put("typName", typ.name()).put("wahrscheinlichkeit", typ.wahrscheinlichkeit()).put("sicher", typ.sicher())
                    .put("schutzregel", typ.leistungsbezug()).put("modell", typ.modell());
            ArrayNode alt = ki.putArray("alternativen");
            typ.alternativen().forEach((k, p) -> alt.addObject().put("typ", k).put("typName", dokumente.typName(k)).put("wahrscheinlichkeit", p));
            ki.set("merkmale", json.valueToTree(typ.merkmale()));
            ki.set("begruendung", json.valueToTree(typ.begruendung()));
            dokumentZiele(ki, typ.code());
            ObjectNode vorschlag = json.createObjectNode().put("typ", typ.code()).put("wahrscheinlichkeit", typ.wahrscheinlichkeit())
                    .put("text", "Dokumenttyp „" + typ.name() + "“, Weiterleitung an „" + t(ki, "weiterleitungText") + "“");
            ObjectNode v = kiProtokoll.erfassen(KiVerzeichnis.DOKUMENTTYP, "DOKUMENT", did, vorschlag, typ.begruendung(), typ.modell());
            ki.put("vorschlagId", t(v, "id")).put("status", KiProtokoll.OFFEN);
            ArrayNode angaben = d.putArray("angaben");
            for (Dokumentanalyse.Angabe a : Dokumentanalyse.angaben(text, typ.code(), typ.leistungsbezug())) {
                ObjectNode x = angaben.addObject().put("feld", a.feld()).put("name", a.name()).put("wert", a.wert()).put("fundstelle", a.fundstelle())
                        .put("begruendung", a.begruendung());
                ObjectNode va = kiProtokoll.erfassen(KiVerzeichnis.DOKUMENTANGABEN, "DOKUMENT", did,
                        json.createObjectNode().put("feld", a.feld()).put("text", a.name() + ": " + (typ.leistungsbezug() ? "(Zuordnungsangabe)" : a.wert())),
                        List.of(a.begruendung()), "Muster (Version 1)");
                x.put("vorschlagId", t(va, "id")).put("status", KiProtokoll.OFFEN);
            }
            verlauf(c, (typ.leistungsbezug() ? "Dokument mit Leistungsbezug" : "Dokument „" + name + "“") + " (" + DOKUMENTQUELLEN.get(quelle) + ") – KI-Vorschlag: "
                    + typ.name() + ", " + angaben.size() + " Angaben", b);
        } else {
            d.put("leistungsbezug", false);
            d.put("hinweis", "image/jpeg".equals(mimeType) || "image/png".equals(mimeType)
                    ? "Bild ohne Textebene – bitte Dokumenttyp und Angaben selbst prüfen."
                    : "Kein lesbarer Text (z. B. Scan ohne Texterkennung) – bitte selbst prüfen.");
            verlauf(c, "Dokument „" + name + "“ (" + DOKUMENTQUELLEN.get(quelle) + ") – kein lesbarer Text, manuelle Prüfung", b);
        }
        repo.dokumentAnlegen(d, zeit.jetzt(), inhalt);
        return d;
    }

    /** Anliegen, Weiterleitung und Vorgangsart zum Dokumenttyp */
    private void dokumentZiele(ObjectNode ki, String typ) {
        String anliegen = dokumente.anliegenZu(typ);
        String abteilung = Kontaktregeln.ZUSTAENDIGKEIT.getOrDefault(anliegen, "KUNDENBERATUNG");
        ki.put("anliegen", anliegen).put("anliegenText", Kontaktregeln.ANLIEGEN.getOrDefault(anliegen, anliegen))
                .put("weiterleitung", abteilung).put("weiterleitungText", Kontaktregeln.ABTEILUNGEN.get(abteilung))
                .put("vorgangsart", dokumente.vorgangsartZu(typ));
    }

    private ObjectNode dokumentOderFehler(ObjectNode c, String did) {
        return repo.dokument(did).filter(d -> t(c, "id").equals(t(d, "kontaktId")))
                .orElseThrow(() -> new ApiFehler(404, "Dieses Dokument gibt es an diesem Kontakt nicht.", null, "NICHT_GEFUNDEN"));
    }

    private static boolean dokumentGeschuetzt(JsonNode d, Benutzer b) {
        return d.path("leistungsbezug").asBoolean(false) && !Kundenregeln.leistungsbezug(b);
    }

    /** Ein Dokument in der Sicht der Rolle; ohne Leistungsbezug der Rolle bei Gesundheitsdokumenten nur Typ, Weiterleitung und Zuordnungsangaben */
    private ObjectNode dokumentAnsicht(ObjectNode d, ObjectNode c, Benutzer b) {
        ObjectNode o = d.deepCopy();
        o.remove("text");
        boolean geschuetzt = dokumentGeschuetzt(d, b);
        o.put("geschuetzt", geschuetzt).put("darfOeffnen", !geschuetzt).put("quelleText", DOKUMENTQUELLEN.getOrDefault(t(d, "quelle"), t(d, "quelle")));
        if (geschuetzt) o.put("name", "Dokument mit Leistungsbezug");
        if (o.path("ki") instanceof ObjectNode ki) {
            ki.put("statusText", KiProtokoll.STATUS.getOrDefault(t(ki, "status"), ""));
            if (geschuetzt) ki.putArray("merkmale");
            else if (ki.path("schutzregel").asBoolean(false) && ki.path("merkmale").size() > 0) {
                ArrayNode be = ki.putArray("begruendung");
                be.add("Schutzregel: Wort „" + ki.path("merkmale").get(0).asString() + "“");
                be.add("Weiterleitung an die Sachbearbeitung, keine weitere Auswertung des Inhalts");
            }
            for (JsonNode a : o.path("angaben")) ((ObjectNode) a).put("statusText", KiProtokoll.STATUS.getOrDefault(t(a, "status"), ""));
            // Vorbelegung für einen neuen Vorgang: Art aus dem (bestätigten) Typ, Text aus den übernommenen Angaben
            String typ = KiProtokoll.GEAENDERT.equals(t(ki, "status")) ? t(ki.path("entscheidung"), "typ") : t(ki, "typ");
            if (!KiProtokoll.ABGELEHNT.equals(t(ki, "status"))) {
                List<String> zeilen = new ArrayList<>();
                zeilen.add("Eingang: " + dokumente.typName(typ) + (geschuetzt || d.path("leistungsbezug").asBoolean(false) ? "" : " („" + t(d, "name") + "“)")
                        + ", Kontakt " + t(c, "id"));
                for (JsonNode a : d.path("angaben")) {
                    if (List.of(KiProtokoll.UEBERNOMMEN, KiProtokoll.GEAENDERT).contains(t(a, "status"))) {
                        zeilen.add(t(a, "name") + ": " + t(a.path("entscheidung"), "wert"));
                    }
                }
                o.putObject("vorgang").put("art", dokumente.vorgangsartZu(typ)).put("titel", "Eingang: " + dokumente.typName(typ)).put("text", String.join("\n", zeilen));
            }
        }
        return o;
    }

    /** Inhalt eines Dokuments; Dokumente mit Leistungsbezug nur für Rollen mit Leistungsbezug */
    public record Dokumentinhalt(String name, String mimeType, byte[] inhalt) {
    }

    public Dokumentinhalt dokumentInhalt(String id, String did, Benutzer b) {
        ObjectNode c = kontaktOderFehler(id);
        ObjectNode d = dokumentOderFehler(c, did);
        if (dokumentGeschuetzt(d, b)) throw new ApiFehler(403, "Dokumente mit Leistungsbezug öffnet nur die Kundenberatung.", null, "KEIN_LEISTUNGSBEZUG");
        return new Dokumentinhalt(t(d, "name"), t(d, "mimeType"), repo.dokumentInhalt(did).orElseThrow());
    }

    /** Über den vorgeschlagenen Dokumenttyp entscheiden: übernehmen, ändern (anderer Typ) oder ablehnen */
    @Transactional
    public ObjectNode dokumentTypEntscheiden(String id, String did, JsonNode eingabe, Benutzer b) {
        ObjectNode c = bearbeitbar(id, b);
        ObjectNode d = dokumentOderFehler(c, did);
        JsonNode e = eingabe == null ? json.createObjectNode() : eingabe;
        if (!(d.path("ki") instanceof ObjectNode ki)) throw new ApiFehler(404, "Zu diesem Dokument gibt es keinen KI-Vorschlag.", null, "NICHT_GEFUNDEN");
        if (!KiProtokoll.OFFEN.equals(t(ki, "status"))) throw new ApiFehler(409, "Über diesen KI-Vorschlag ist schon entschieden.", null, "SCHON_ENTSCHIEDEN");
        if (dokumentGeschuetzt(d, b)) throw new ApiFehler(403, "Dokumente mit Leistungsbezug ordnet nur die Kundenberatung ein.", null, "KEIN_LEISTUNGSBEZUG");
        String entscheidung = t(e, "entscheidung");
        String grund = text(e, "grund", 500, "Die Begründung");
        String typ = switch (entscheidung) {
            case KiProtokoll.UEBERNOMMEN -> t(ki, "typ");
            case KiProtokoll.ABGELEHNT -> "SONSTIGES";
            case KiProtokoll.GEAENDERT -> {
                String x = t(e, "typ");
                if (!dokumente.typen().containsKey(x)) throw new ApiFehler(400, "Bitte wählen Sie den zutreffenden Dokumenttyp.", "typ");
                if (x.equals(t(ki, "typ"))) throw new ApiFehler(400, "Das ist der Vorschlag – bitte übernehmen Sie ihn oder wählen Sie einen anderen Typ.", "typ");
                yield x;
            }
            default -> throw new ApiFehler(400, "Bitte übernehmen, ändern oder lehnen Sie den Vorschlag ab.", "entscheidung");
        };
        kiProtokoll.entscheiden(t(ki, "vorschlagId"), entscheidung, KiProtokoll.GEAENDERT.equals(entscheidung) ? json.createObjectNode().put("typ", typ) : null, grund, b);
        ki.put("status", entscheidung);
        ObjectNode ent = ki.putObject("entscheidung").put("am", zeit.jetztIso()).put("von", b.vollerName()).put("typ", typ).put("typName", dokumente.typName(typ));
        if (!grund.isEmpty()) ent.put("grund", grund);
        boolean schutz = ki.path("schutzregel").asBoolean(false);
        if (dokumente.typMitLeistungsbezug(typ) && !schutz) {
            d.put("leistungsbezug", true);
            c.put("dokumentLeistungsbezug", true);
        }
        // Lernen nur aus Korrekturen ohne Leistungsbezug (weder Schutzregel noch gewählter Typ)
        if (KiProtokoll.GEAENDERT.equals(entscheidung) && !schutz && !dokumente.typMitLeistungsbezug(typ)) {
            List<String> namen = new ArrayList<>(List.of(t(c.path("absender"), "name"), t(c, "kundenName")));
            for (JsonNode a : d.path("angaben")) if ("NAME".equals(t(a, "feld"))) namen.add(t(a, "wert"));
            kiModelle.korrekturVormerken(KiVerzeichnis.DOKUMENTTYP, t(d, "text"), typ, t(ki, "typ"), did, t(ki, "vorschlagId"), namen, b);
        }
        repo.dokumentSpeichern(d);
        verlauf(c, "KI-Vorschlag Dokumenttyp „" + t(ki, "typName") + "“ " + KiProtokoll.STATUS.get(entscheidung)
                + (KiProtokoll.GEAENDERT.equals(entscheidung) ? " in „" + dokumente.typName(typ) + "“" : ""), b);
        repo.kontaktSpeichern(c);
        protokoll(KONTAKT, id, "KI_DOKUMENT", b, "Dokumenttyp " + did + " " + KiProtokoll.STATUS.get(entscheidung) + ": " + typ);
        return detail(id, b);
    }

    /**
     * Über eine ausgelesene Angabe entscheiden: übernehmen, korrigiert übernehmen oder ablehnen. Übernommen wird sie am Kontakt
     * festgehalten (und fließt in die Vorbelegung eines Vorgangs); eine Versichertennummer ordnet den Kontakt der Person zu, eine
     * Vorgangsnummer verknüpft ihn mit dem offenen Vorgang der Person.
     */
    @Transactional
    public ObjectNode angabeEntscheiden(String id, String did, String feld, JsonNode eingabe, Benutzer b) {
        ObjectNode c = bearbeitbar(id, b);
        ObjectNode d = dokumentOderFehler(c, did);
        JsonNode e = eingabe == null ? json.createObjectNode() : eingabe;
        ObjectNode a = null;
        for (JsonNode x : d.path("angaben")) if (feld.equals(t(x, "feld"))) a = (ObjectNode) x;
        if (a == null) throw new ApiFehler(404, "Diese Angabe gibt es in dem Dokument nicht.", null, "NICHT_GEFUNDEN");
        if (!KiProtokoll.OFFEN.equals(t(a, "status"))) throw new ApiFehler(409, "Über diese Angabe ist schon entschieden.", null, "SCHON_ENTSCHIEDEN");
        String entscheidung = t(e, "entscheidung");
        String wert = switch (entscheidung) {
            case KiProtokoll.UEBERNOMMEN, KiProtokoll.ABGELEHNT -> t(a, "wert");
            case KiProtokoll.GEAENDERT -> {
                String w = text(e, "wert", 200, "Der Wert");
                if (w.isEmpty()) throw new ApiFehler(400, "Bitte geben Sie den richtigen Wert an.", "wert");
                if (w.equals(t(a, "wert"))) throw new ApiFehler(400, "Der Wert ist unverändert – bitte übernehmen Sie ihn.", "wert");
                yield w;
            }
            default -> throw new ApiFehler(400, "Bitte übernehmen, korrigieren oder lehnen Sie die Angabe ab.", "entscheidung");
        };
        String folge = "";
        if (!KiProtokoll.ABGELEHNT.equals(entscheidung)) {
            if ("IBAN".equals(feld) && !Dokumentanalyse.ibanGueltig(wert)) throw new ApiFehler(400, "Die IBAN ist ungültig (Prüfziffer).", "wert");
            if ("VERSICHERTENNUMMER".equals(feld)) folge = nachVersichertennummer(c, wert.toUpperCase(java.util.Locale.ROOT), b);
            if ("VORGANGSNUMMER".equals(feld)) folge = nachVorgangsnummer(c, wert.toUpperCase(java.util.Locale.ROOT), b);
        }
        kiProtokoll.entscheiden(t(a, "vorschlagId"), entscheidung, KiProtokoll.GEAENDERT.equals(entscheidung) ? json.createObjectNode().put("wert", "korrigiert") : null, null, b);
        a.put("status", entscheidung);
        a.putObject("entscheidung").put("am", zeit.jetztIso()).put("von", b.vollerName()).put("wert", wert);
        if (!folge.isEmpty()) ((ObjectNode) a.path("entscheidung")).put("folge", folge);
        if (!KiProtokoll.ABGELEHNT.equals(entscheidung)) {
            c.withArray("angaben").addObject().put("feld", feld).put("name", t(a, "name")).put("wert", wert).put("dokumentId", did)
                    .put("am", zeit.jetztIso()).put("von", b.vollerName());
        }
        repo.dokumentSpeichern(d);
        verlauf(c, "Angabe „" + t(a, "name") + "“ aus Dokument " + KiProtokoll.STATUS.get(entscheidung) + (folge.isEmpty() ? "" : " – " + folge), b);
        repo.kontaktSpeichern(c);
        protokoll(KONTAKT, id, "KI_ANGABE", b, "Angabe " + feld + " aus " + did + " " + KiProtokoll.STATUS.get(entscheidung));
        return detail(id, b);
    }

    private String nachVersichertennummer(ObjectNode c, String vnr, Benutzer b) {
        if (!Kundenregeln.istVersichertennummer(vnr)) throw new ApiFehler(400, "Bitte prüfen Sie die Versichertennummer (Buchstabe und neun Ziffern).", "wert");
        List<Map<String, Object>> k = uebersicht.kandidaten(null, null, List.of(vnr));
        if (k.isEmpty()) throw new ApiFehler(409, "Zu dieser Versichertennummer gibt es keine Person im Bestand. Bitte prüfen oder ablehnen.", "wert", "KEINE_PERSON");
        String kundenId = String.valueOf(k.get(0).get("kundenId"));
        if (kundenId.equals(t(c, "kundenId"))) return "passt zur zugeordneten Person";
        if (!t(c, "kundenId").isEmpty()) {
            throw new ApiFehler(409, "Der Kontakt ist einer anderen Person zugeordnet. Bitte prüfen Sie die Zuordnung zuerst.", "wert", "ANDERE_PERSON");
        }
        zuordnungSetzen(c, kundenId, "MANUELL", null, b);
        return "Kontakt " + t(c, "kundenName") + " zugeordnet";
    }

    private String nachVorgangsnummer(ObjectNode c, String nr, Benutzer b) {
        if (t(c, "kundenId").isEmpty()) return "Kontakt noch keiner Person zugeordnet – Vorgang nicht verknüpft";
        Optional<ObjectNode> v = vorgaenge.offenerVorgangZuNummer(t(c, "kundenId"), nr);
        if (v.isEmpty()) return "kein offener Vorgang der Person zu dieser Nummer";
        if (t(v.get(), "id").equals(t(c, "vorgangId"))) return "Vorgang schon verknüpft";
        vorgangSetzen(c, t(v.get(), "id"), b);
        return "mit Vorgang " + t(c, "vorgangNummer") + " verknüpft";
    }

    // ------------------------------------------------------------------ Bearbeiten

    private ObjectNode bearbeitbar(String id, Benutzer b) {
        ObjectNode c = kontaktOderFehler(id);
        if (c.path("versand").asBoolean(false)) throw new ApiFehler(409, "Versandte Nachrichten lassen sich nicht bearbeiten.", null, "VERSANDT");
        String st = t(c, "status");
        if (Kontaktregeln.WARTEND.equals(st)) throw new ApiFehler(409, "Der Anruf wartet noch in der Warteschlange.", null, "WARTEND");
        if (Kontaktregeln.IM_GESPRAECH.equals(st) && !b.id.equals(t(c, "bearbeiterId"))) {
            throw new ApiFehler(409, "Das Gespräch führt gerade eine andere Person.", null, "IM_GESPRAECH");
        }
        return c;
    }

    private void vorgangSetzen(ObjectNode c, String vorgangId, Benutzer b) {
        if (vorgangId.isEmpty()) {
            if (c.has("vorgangId")) verlauf(c, "Verknüpfung mit Vorgang " + t(c, "vorgangNummer") + " entfernt", b);
            c.remove(List.of("vorgangId", "vorgangNummer"));
            return;
        }
        if (t(c, "kundenId").isEmpty()) throw new ApiFehler(400, "Bitte ordnen Sie den Kontakt zuerst einer Person zu.", "vorgangId");
        if (vorgangId.equals(t(c, "vorgangId"))) return;
        ObjectNode v = crmVorgang(t(c, "kundenId"), vorgangId, "vorgangId");
        if (v.path("abschluss").isObject()) throw new ApiFehler(400, "Zuordnen lassen sich nur offene Vorgänge.", "vorgangId");
        if (v.path("leistungsbezug").asBoolean(false) && !Kundenregeln.leistungsbezug(b)) {
            throw new ApiFehler(403, "Vorgänge mit Leistungsbezug bearbeitet die Kundenberatung.", "vorgangId", "KEIN_LEISTUNGSBEZUG");
        }
        c.put("vorgangId", t(v, "id")).put("vorgangNummer", t(v, "nummer"));
        verlauf(c, "Mit Vorgang " + t(v, "nummer") + " verknüpft", b);
        doppelPruefen(c);
    }

    /** Kontakt einer Person und optional einem offenen Vorgang zuordnen (Abnahmekriterium 4.5). */
    @Transactional
    public ObjectNode zuordnen(String id, JsonNode eingabe, Benutzer b) {
        ObjectNode c = bearbeitbar(id, b);
        JsonNode d = eingabe == null ? json.createObjectNode() : eingabe;
        String kundenId = t(d, "kundenId");
        if (kundenId.isEmpty()) throw new ApiFehler(400, "Bitte wählen Sie die Person.", "kundenId");
        boolean identifiziert = "IDENTIFIZIERT".equals(t(c.path("zuordnung"), "art"));
        if (identifiziert && !kundenId.equals(t(c, "kundenId"))) {
            throw new ApiFehler(409, "Der Anruf gehört zu einer identifizierten Person; die Zuordnung lässt sich nicht ändern.", null, "IDENTIFIZIERT");
        }
        if (!kundenId.equals(t(c, "kundenId"))) zuordnungSetzen(c, kundenId, "MANUELL", null, b);
        if (d.has("vorgangId")) vorgangSetzen(c, t(d, "vorgangId"), b);
        repo.kontaktSpeichern(c);
        protokoll(KONTAKT, id, "ZUGEORDNET", b, "Kontakt " + id + " zugeordnet: " + t(c, "kundenId") + (t(c, "vorgangNummer").isEmpty() ? "" : ", Vorgang " + t(c, "vorgangNummer")));
        return detail(id, b);
    }

    @Transactional
    public ObjectNode anliegenAendern(String id, JsonNode eingabe, Benutzer b) {
        ObjectNode c = bearbeitbar(id, b);
        String anliegen = eingabe == null ? "" : t(eingabe, "anliegen");
        if (!Kontaktregeln.ANLIEGEN.containsKey(anliegen)) throw new ApiFehler(400, "Bitte wählen Sie das Anliegen.", "anliegen");
        if (Kontaktregeln.leistungsbezogen(c) && !Kundenregeln.leistungsbezug(b)) {
            throw new ApiFehler(403, "Anliegen mit Leistungsbezug ändert nur die Kundenberatung.", null, "KEIN_LEISTUNGSBEZUG");
        }
        if (anliegen.equals(t(c, "anliegen"))) return detail(id, b);
        if (kiOffen(c)) kiEntscheidungAnwenden(c, KiProtokoll.GEAENDERT, anliegen, null, b);
        c.put("anliegen", anliegen).put("anliegenErkannt", false);
        verlauf(c, "Anliegen geändert: " + Kontaktregeln.ANLIEGEN.get(anliegen), b);
        c.remove("doppelGeprueft");
        doppelPruefen(c);
        repo.kontaktSpeichern(c);
        protokoll(KONTAKT, id, "ANLIEGEN", b, "Anliegen geändert");
        return detail(id, b);
    }

    /** Gesprächsnotiz bzw. Bearbeitungsnotiz ergänzen. */
    @Transactional
    public ObjectNode notiz(String id, JsonNode eingabe, Benutzer b) {
        ObjectNode c = bearbeitbar(id, b);
        String s = text(eingabe == null ? json.createObjectNode() : eingabe, "text", Kontaktregeln.MAX_NOTIZ, "Die Notiz");
        if (s.isEmpty()) throw new ApiFehler(400, "Bitte geben Sie eine Notiz ein.", "text");
        notizAnhaengen(c, s, b);
        if (List.of(Kontaktregeln.NEU, Kontaktregeln.ZUGEORDNET).contains(t(c, "status")) && !t(c, "kundenId").isEmpty()) {
            c.put("status", Kontaktregeln.IN_BEARBEITUNG);
            verlauf(c, "In Bearbeitung", b);
        }
        repo.kontaktSpeichern(c);
        protokoll(KONTAKT, id, "NOTIZ", b, "Notiz ergänzt");
        return detail(id, b);
    }

    private void notizAnhaengen(ObjectNode c, String s, Benutzer b) {
        c.withArray("notizen").addObject().put("zeitpunkt", zeit.jetztIso()).put("von", b.vollerName()).put("text", s);
    }

    /**
     * Weiterleiten: an eine Abteilung (der Kontakt gilt dann als weitergeleitet) oder – bei einem laufenden Anruf – in eine andere
     * Warteschlange (Anrufweiterleitung).
     */
    @Transactional
    public ObjectNode weiterleiten(String id, JsonNode eingabe, Benutzer b) {
        ObjectNode c = bearbeitbar(id, b);
        JsonNode d = eingabe == null ? json.createObjectNode() : eingabe;
        String hinweis = text(d, "text", Kontaktregeln.MAX_NOTIZ, "Der Hinweis");
        boolean gespraech = Kontaktregeln.IM_GESPRAECH.equals(t(c, "status"));
        String ziel = t(d, "warteschlange");
        if (!ziel.isEmpty()) {
            if (!gespraech) throw new ApiFehler(400, "In eine Warteschlange lassen sich nur laufende Anrufe weiterleiten.", "warteschlange");
            if (!Kontaktregeln.WARTESCHLANGEN.containsKey(ziel)) throw new ApiFehler(400, "Unbekannte Warteschlange.", "warteschlange");
            ObjectNode a = (ObjectNode) c.path("anruf");
            a.withArray("weiterleitungen").addObject().put("zeitpunkt", zeit.jetztIso()).put("ziel", ziel).put("von", b.vollerName());
            a.put("warteschlange", ziel).put("eingereiht", zeit.jetztIso());
            if (!hinweis.isEmpty()) notizAnhaengen(c, hinweis, b);
            c.put("status", Kontaktregeln.WARTEND);
            c.remove(List.of("bearbeiterId", "bearbeiter"));
            verlauf(c, "Anruf weitergeleitet an Warteschlange „" + Kontaktregeln.WARTESCHLANGEN.get(ziel) + "“", b);
            repo.kontaktSpeichern(c);
            protokoll(KONTAKT, id, "WEITERGELEITET", b, "Anruf weitergeleitet an " + Kontaktregeln.WARTESCHLANGEN.get(ziel));
            return detail(id, b);
        }
        String abteilung = t(d, "abteilung");
        if (!Kontaktregeln.ABTEILUNGEN.containsKey(abteilung)) throw new ApiFehler(400, "Bitte wählen Sie die Abteilung.", "abteilung");
        if (t(c, "kundenId").isEmpty()) throw new ApiFehler(400, "Bitte ordnen Sie den Kontakt vor der Weiterleitung einer Person zu.", "kundenId");
        if (gespraech) gespraechEnde(c);
        if (!hinweis.isEmpty()) notizAnhaengen(c, hinweis, b);
        c.put("status", Kontaktregeln.WEITERGELEITET).put("abteilung", abteilung);
        if (c.path("ki") instanceof ObjectNode ki) ki.put("weiterleitungGefolgt", abteilung.equals(t(ki, "weiterleitung")));
        verlauf(c, "Weitergeleitet an " + Kontaktregeln.ABTEILUNGEN.get(abteilung), b);
        repo.kontaktSpeichern(c);
        protokoll(KONTAKT, id, "WEITERGELEITET", b, "Weitergeleitet an " + Kontaktregeln.ABTEILUNGEN.get(abteilung));
        boolean lb = Kontaktregeln.leistungsbezogen(c);
        ereignisse.publishEvent(new KontaktWeitergeleitet(id, t(c, "kundenId"), t(c, "kundenName"), abteilung, t(c, "kanal"), t(c, "eingang"),
                lb ? "" : t(c, "betreff"), lb ? "" : t(c, "inhalt"), lb, b.vollerName()));
        return detail(id, b);
    }

    /** Kommunikationsstatus setzen: in Bearbeitung (auch wieder öffnen) oder erledigt. */
    @Transactional
    public ObjectNode statusSetzen(String id, JsonNode eingabe, Benutzer b) {
        ObjectNode c = bearbeitbar(id, b);
        if (Kontaktregeln.IM_GESPRAECH.equals(t(c, "status"))) throw new ApiFehler(409, "Bitte beenden Sie zuerst das Gespräch.", null, "IM_GESPRAECH");
        JsonNode d = eingabe == null ? json.createObjectNode() : eingabe;
        String status = t(d, "status");
        if (!List.of(Kontaktregeln.IN_BEARBEITUNG, Kontaktregeln.ERLEDIGT).contains(status)) throw new ApiFehler(400, "Unbekannter Status.", "status");
        if (Kontaktregeln.IN_BEARBEITUNG.equals(status) && t(c, "kundenId").isEmpty()) {
            throw new ApiFehler(400, "Bitte ordnen Sie den Kontakt zuerst einer Person zu.", "kundenId");
        }
        String hinweis = text(d, "text", Kontaktregeln.MAX_NOTIZ, "Der Hinweis");
        if (Kontaktregeln.ERLEDIGT.equals(status) && t(c, "kundenId").isEmpty() && hinweis.isEmpty()) {
            throw new ApiFehler(400, "Bitte begründen Sie, warum der Kontakt ohne Zuordnung erledigt ist.", "text");
        }
        if (!hinweis.isEmpty()) notizAnhaengen(c, hinweis, b);
        boolean wieder = Kontaktregeln.ERLEDIGT.equals(t(c, "status")) && Kontaktregeln.IN_BEARBEITUNG.equals(status);
        c.put("status", status);
        verlauf(c, wieder ? "Wieder geöffnet" : Kontaktregeln.STATUS.get(status), b);
        repo.kontaktSpeichern(c);
        protokoll(KONTAKT, id, "STATUS", b, "Status: " + Kontaktregeln.STATUS.get(status));
        return detail(id, b);
    }

    /** Zwei Kontakte derselben Person verknüpfen (kanalübergreifend); optional diesen als Doppel abschließen. */
    @Transactional
    public ObjectNode verknuepfen(String id, JsonNode eingabe, Benutzer b) {
        ObjectNode c = bearbeitbar(id, b);
        JsonNode d = eingabe == null ? json.createObjectNode() : eingabe;
        String mitId = t(d, "mitId");
        if (mitId.equals(id)) throw new ApiFehler(400, "Ein Kontakt lässt sich nicht mit sich selbst verknüpfen.", "mitId");
        ObjectNode m = repo.kontakt(mitId).orElseThrow(() -> new ApiFehler(400, "Diesen Kontakt gibt es nicht.", "mitId"));
        if (t(c, "kundenId").isEmpty() || !t(c, "kundenId").equals(t(m, "kundenId"))) {
            throw new ApiFehler(409, "Verknüpfen lassen sich nur Kontakte derselben Person.", null, "ANDERE_PERSON");
        }
        if (!verknuepft(c, mitId)) c.withArray("verknuepftMit").add(mitId);
        if (!verknuepft(m, id)) m.withArray("verknuepftMit").add(id);
        List<String> rest = new ArrayList<>();
        for (JsonNode x : c.path("moeglicheDoppel")) if (!mitId.equals(x.asString())) rest.add(x.asString());
        c.set("moeglicheDoppel", json.valueToTree(rest));
        if (t(c, "vorgangId").isEmpty() && !t(m, "vorgangId").isEmpty()) {
            c.put("vorgangId", t(m, "vorgangId")).put("vorgangNummer", t(m, "vorgangNummer"));
            verlauf(c, "Vorgang " + t(m, "vorgangNummer") + " aus " + mitId + " übernommen", b);
        }
        doppelKiEntscheiden(c, KiProtokoll.UEBERNOMMEN, mitId, b);
        boolean doppel = d.path("alsDoppel").asBoolean(false);
        if (doppel) {
            if (Kontaktregeln.IM_GESPRAECH.equals(t(c, "status"))) gespraechEnde(c);
            c.put("status", Kontaktregeln.ERLEDIGT);
            // Abgeschlossen: weitere Hinweise auf Doppel sind gegenstandslos
            c.set("moeglicheDoppel", json.createArrayNode());
            c.put("doppelGeprueft", true);
            verlauf(c, "Als Doppel zu " + mitId + " abgeschlossen", b);
        } else {
            verlauf(c, "Verknüpft mit " + mitId, b);
        }
        verlauf(m, "Weiterer Kontakt " + id + " (" + kanalText(t(c, "kanal")) + ") verknüpft" + (doppel ? " – Doppel" : ""), b);
        repo.kontaktSpeichern(c);
        repo.kontaktSpeichern(m);
        protokoll(KONTAKT, id, "VERKNUEPFT", b, "Verknüpft mit " + mitId + (doppel ? " (Doppel)" : ""));
        return detail(id, b);
    }

    /** Hinweis auf mögliche Doppel verwerfen. */
    @Transactional
    public ObjectNode keinDoppel(String id, Benutzer b) {
        ObjectNode c = bearbeitbar(id, b);
        doppelKiEntscheiden(c, KiProtokoll.ABGELEHNT, null, b);
        c.set("moeglicheDoppel", json.createArrayNode());
        c.put("doppelGeprueft", true);
        verlauf(c, "Kein doppeltes Anliegen", b);
        repo.kontaktSpeichern(c);
        protokoll(KONTAKT, id, "VERKNUEPFT", b, "Hinweis auf Doppel verworfen");
        return detail(id, b);
    }

    // ------------------------------------------------------------------ Versand, Vorlagen, Eingangsbestätigung

    private static String ausfuellen(String vorlage, Map<String, String> werte) {
        String s = vorlage;
        for (Map.Entry<String, String> e : werte.entrySet()) s = s.replace("{" + e.getKey() + "}", e.getValue());
        return s;
    }

    private Map<String, String> platzhalter(String anrede, String vorgangNummer, String eingang, String abteilung, Benutzer b) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("anrede", anrede);
        m.put("vorgang", vorgangNummer == null || vorgangNummer.isEmpty() ? "" : " zu Ihrem Vorgang " + vorgangNummer);
        m.put("vorgangKurz", vorgangNummer == null || vorgangNummer.isEmpty() ? "" : " (" + vorgangNummer + ")");
        m.put("eingang", Datum.format((eingang == null || eingang.isEmpty() ? zeit.heute().toString() : eingang.substring(0, 10))));
        m.put("abteilung", abteilung == null || abteilung.isEmpty() ? "[Abteilung]" : abteilung);
        m.put("mitarbeiter", b.vollerName());
        return m;
    }

    /** Vorlage für eine Person ausgefüllt, optional mit Bezug auf einen Vorgang oder Kontakt. */
    public ObjectNode vorlage(String kundenId, String code, String vorgangId, String kontaktId, Benutzer b) {
        Kontaktregeln.Vorlage v = Kontaktregeln.vorlage(code);
        if (v == null) throw new ApiFehler(404, "Diese Vorlage gibt es nicht.", null, "NICHT_GEFUNDEN");
        Person p = uebersicht.person(kundenId);
        String nummer = null, eingang = null, abteilung = null;
        if (kontaktId != null && !kontaktId.isBlank()) {
            ObjectNode c = repo.kontakt(kontaktId).filter(x -> p.kundenId().equals(t(x, "kundenId"))).orElse(null);
            if (c != null) {
                eingang = t(c, "eingang");
                nummer = t(c, "vorgangNummer");
                abteilung = Kontaktregeln.ABTEILUNGEN.get(t(c, "abteilung"));
            }
        }
        if (vorgangId != null && !vorgangId.isBlank()) {
            nummer = repo.servicevorgang(vorgangId).filter(x -> p.kundenId().equals(t(x, "kundenId"))).map(x -> t(x, "nummer")).orElse(nummer);
        }
        Map<String, String> w = platzhalter(p.anrede(), nummer, eingang, abteilung, b);
        return json.createObjectNode().put("code", v.code()).put("titel", v.titel()).put("betreff", ausfuellen(v.betreff(), w)).put("text", ausfuellen(v.text(), w));
    }

    // ------------------------------------------------------------------ KI: Antwortvorschlag (Modul 8)

    /** Ab diesem Wert (Ähnlichkeit, plus Bonus bei passendem Anliegen) wird ein Antwortbaustein vorgeschlagen. */
    static final double BAUSTEIN_AB = 0.35;
    private static final double BONUS_ANLIEGEN = 0.3;
    private static final String ANTWORT_MODELL = "Bausteinauswahl Version 1";

    private static String pruefsumme(String betreff, String text) {
        try {
            byte[] h = java.security.MessageDigest.getInstance("SHA-256").digest((betreff + "\n" + text).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(h, 0, 16);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Rahmentexte für Antworten in weiteren Sprachen (Katalog, Demo-Übersetzungen). */
    private volatile JsonNode sprachrahmen;

    private JsonNode sprachrahmen() {
        JsonNode r = sprachrahmen;
        if (r == null) {
            try (java.io.InputStream in = new org.springframework.core.io.ClassPathResource("kataloge/ki-sprachrahmen.json").getInputStream()) {
                r = json.readTree(in);
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            sprachrahmen = r;
        }
        return r;
    }

    /** Brief in der Zielsprache aus Rahmen und geprüfter Fassung; darunter die maßgebliche deutsche Fassung. */
    private ObjectNode fremdsprachig(ObjectNode deutsch, String sprache, String inhalt, boolean weiterleitung, Person p, String nummer, String abteilung, Benutzer b) {
        JsonNode r = sprachrahmen().path("sprachen").path(sprache);
        String dank = nummer == null || nummer.isEmpty() ? t(r, "dank") : t(r, "dankVorgang").replace("{nummer}", nummer);
        String kern = weiterleitung ? t(r, "weiterleitung").replace("{abteilung}", abteilung == null ? "" : abteilung) : dank + "\n\n" + inhalt;
        String text = t(r, "anrede").replace("{name}", p.name()) + "\n\n" + kern + "\n\n" + t(r, "gruss") + "\n" + b.vollerName() + "\n" + t(r, "absender")
                + "\n\n" + t(r, "massgeblich") + "\n\n———\nDeutsche Fassung:\n\n" + t(deutsch, "text");
        String betreff = t(r, weiterleitung ? "betreffWeiterleitung" : "betreffAuskunft") + (nummer == null || nummer.isEmpty() ? "" : " (" + nummer + ")")
                + " / " + t(deutsch, "betreff");
        return deutsch.deepCopy().put("betreff", betreff).put("text", text);
    }

    /**
     * Antwortvorschlag zu einem schriftlichen Eingang: Versandvorlage mit dem passenden freigegebenen Antwortbaustein. Bei
     * Leistungs- oder Gesundheitsbezug nur die Weiterleitungsvorlage. Ist der Eingang in einer anderen Sprache geschrieben (oder wird
     * eine Sprache gewählt), kommt die vom Übersetzungsdienst geprüfte Fassung des Bausteins mit Rahmen in dieser Sprache und darunter
     * die deutsche Fassung; ohne geprüfte Fassung wird auf Deutsch geantwortet (Hinweis Dolmetscherdienst). Freie Texte werden nie
     * übersetzt. Versandt wird erst, wenn die Person den Text prüft und sendet.
     */
    @Transactional
    public ObjectNode antwortvorschlag(String id, JsonNode eingabe, Benutzer b) {
        ObjectNode c = kontaktOderFehler(id);
        if (!"EIN".equals(t(c, "richtung")) || Kontaktregeln.MUENDLICH.contains(t(c, "kanal")) || c.path("versand").asBoolean(false)) {
            throw new ApiFehler(409, "Antwortvorschläge gibt es nur für schriftliche Eingänge.", null, "NICHT_SCHRIFTLICH");
        }
        if (t(c, "kundenId").isEmpty()) throw new ApiFehler(409, "Bitte ordnen Sie den Kontakt zuerst einer Person zu.", null, "NICHT_ZUGEORDNET");
        String gewuenscht = eingabe == null ? "" : t(eingabe, "sprache");
        if (!gewuenscht.isEmpty() && !"de".equals(gewuenscht) && !Wissensregeln.BAUSTEINSPRACHEN.containsKey(gewuenscht)) {
            throw new ApiFehler(400, "Diese Sprache wird nicht unterstützt.", "sprache");
        }
        String kundenId = t(c, "kundenId");
        Person person = uebersicht.person(kundenId);
        String eingang = t(c, "betreff") + " " + t(c, "inhalt");
        Spracherkennung.Ergebnis erkannt = Spracherkennung.erkennen(eingang);
        boolean fremd = erkannt.sicher() && !"de".equals(erkannt.sprache());
        String ziel = !gewuenscht.isEmpty() ? gewuenscht : fremd ? erkannt.sprache() : "de";
        String zielName = Spracherkennung.SPRACHEN.get(ziel);
        List<String> begruendung = new ArrayList<>();
        ObjectNode vorschlag = json.createObjectNode();
        ObjectNode o = json.createObjectNode();
        ObjectNode v = null;
        String hinweis = "";
        String sprache = "de";
        boolean demo = false;
        if (fremd) begruendung.add("Sprache des Eingangs: " + erkannt.name() + (erkannt.merkmale().isEmpty() ? "" : " (" + String.join("; ", erkannt.merkmale()) + ")"));
        if (!gewuenscht.isEmpty()) begruendung.add("Antwortsprache gewählt: " + zielName);
        if (Kontaktregeln.leistungsbezogen(c)) {
            v = vorlage(kundenId, "WEITERGELEITET", null, id, b);
            String abt = Kontaktregeln.ABTEILUNGEN.get(Kontaktregeln.ZUSTAENDIGKEIT.getOrDefault(t(c, "anliegen"), "LEISTUNGEN"));
            if (t(v, "text").contains("[Abteilung]") && abt != null) v.put("text", t(v, "text").replace("[Abteilung]", abt));
            begruendung.add("Leistungs- oder Gesundheitsbezug: keine inhaltliche Antwort – nur die Vorlage „Weiterleitung an die Fachabteilung“; die Antwort gibt die Fachabteilung.");
            hinweis = "Nur Weiterleitung: Über Leistungen entscheidet und antwortet die Fachabteilung.";
            if (!"de".equals(ziel)) {
                String abtText = Kontaktregeln.ABTEILUNGEN.get(t(c, "abteilung"));
                v = fremdsprachig(v, ziel, null, true, person, t(c, "vorgangNummer"), abtText != null ? abtText : abt, b);
                sprache = ziel;
                demo = true;
                begruendung.add("Weiterleitungstext aus den Rahmentexten auf " + zielName + ", darunter die maßgebliche deutsche Fassung");
            }
            o.put("leistungsbezug", true);
        } else {
            String anliegen = t(c, "anliegen");
            List<ObjectNode> bausteine = wissen.antwortbausteine(b);
            ObjectNode best = null;
            double bestWert = 0;
            Aehnlichkeit.Ergebnis bestE = null;
            boolean bestAnliegen = false;
            if (!"de".equals(ziel)) {
                // geprüfte Fassungen in der Zielsprache: Vergleich über Wortstämme mit der Fassung und – für deutsche Eingänge mit
                // gewählter Antwortsprache – mit dem deutschen Baustein; Rang relativ zur jeweiligen Schwelle
                boolean ueberDeutsch = false;
                for (ObjectNode x : bausteine) {
                    JsonNode f = x.path("sprachen").path(ziel);
                    if (!f.isObject()) continue;
                    boolean passt = passtZumAnliegen(x, anliegen);
                    double bonus = passt ? BONUS_ANLIEGEN : 0;
                    Aehnlichkeit.Ergebnis st = Aehnlichkeit.vergleichenStaemme(eingang, t(f, "text"));
                    Aehnlichkeit.Ergebnis dt = Aehnlichkeit.vergleichen(eingang, t(x, "vergleich"));
                    double rangSt = (st.wert() + bonus) / Aehnlichkeit.STAEMME_AB, rangDe = (dt.wert() + bonus) / BAUSTEIN_AB;
                    double rang = Math.max(rangSt, rangDe);
                    if (rang > bestWert) {
                        bestWert = rang;
                        best = x;
                        ueberDeutsch = rangDe > rangSt;
                        bestE = ueberDeutsch ? dt : st;
                        bestAnliegen = passt;
                    }
                }
                if (best != null && bestWert >= 1) {
                    JsonNode f = best.path("sprachen").path(ziel);
                    v = vorlage(kundenId, "AUSKUNFT", null, id, b);
                    v.put("text", t(v, "text").replace("[Antwort ergänzen]", t(best, "baustein")));
                    v = fremdsprachig(v, ziel, t(f, "text"), false, person, t(c, "vorgangNummer"), null, b);
                    sprache = ziel;
                    demo = true;
                    o.putObject("baustein").put("artikelId", t(best, "id")).put("version", best.path("version").asInt()).put("titel", t(best, "titel"));
                    vorschlag.put("artikelId", t(best, "id")).put("version", best.path("version").asInt());
                    begruendung.add("Geprüfte " + Wissensregeln.sprachAdjektiv(ziel) + " Fassung des Antwortbausteins aus „" + t(best, "titel") + "“ ("
                            + t(best, "id") + ", Fassung " + best.path("version").asInt() + ")");
                    if (bestAnliegen) begruendung.add("Passt zum Anliegen „" + Kontaktregeln.ANLIEGEN.getOrDefault(anliegen, anliegen) + "“");
                    if (!bestE.gemeinsam().isEmpty()) {
                        begruendung.add((ueberDeutsch ? "Gemeinsame Wörter mit dem deutschen Baustein: " : "Gemeinsame Wortstämme: ") + String.join(", ", bestE.gemeinsam()));
                    }
                    begruendung.add("Rahmen (Anrede, Dank, Gruß) aus den Rahmentexten auf " + zielName + "; darunter die maßgebliche deutsche Fassung");
                    o.put("wert", Math.round(Math.min(1, bestE.wert() + (bestAnliegen ? BONUS_ANLIEGEN : 0)) * 100) / 100.0);
                    hinweis = "Bitte prüfen: Die Fassung ist allgemein formuliert. Ergänzungen bitte nur in Absprache mit dem Dolmetscherdienst – freie Texte werden nicht maschinell übersetzt.";
                } else {
                    best = null;
                    bestWert = 0;
                    begruendung.add("Keine geprüfte " + Wissensregeln.sprachAdjektiv(ziel) + " Fassung passt ausreichend (mindestens "
                            + Math.round(Aehnlichkeit.STAEMME_AB * 100) + " %) – Vorschlag auf Deutsch.");
                    o.put("ohneFassung", true);
                }
            }
            if ("de".equals(sprache)) {
                if (!"de".equals(ziel)) {
                    // Rückfall auf Deutsch: Auswahl nur über das Anliegen (der fremdsprachige Text lässt sich nicht mit deutschen Bausteinen vergleichen)
                    for (ObjectNode x : bausteine) {
                        if (passtZumAnliegen(x, anliegen)) {
                            best = x;
                            bestWert = BAUSTEIN_AB;
                            bestAnliegen = true;
                            bestE = new Aehnlichkeit.Ergebnis(0, List.of());
                            break;
                        }
                    }
                } else if (fremd) {
                    // Deutsch gewählt, Eingang in anderer Sprache: Artikel über dessen geprüfte Fassung in der Sprache des Eingangs finden
                    for (ObjectNode x : bausteine) {
                        JsonNode f = x.path("sprachen").path(erkannt.sprache());
                        boolean passt = passtZumAnliegen(x, anliegen);
                        Aehnlichkeit.Ergebnis e = f.isObject() ? Aehnlichkeit.vergleichenStaemme(eingang, t(f, "text")) : new Aehnlichkeit.Ergebnis(0, List.of());
                        double wert = (e.wert() + (passt ? BONUS_ANLIEGEN : 0)) / Aehnlichkeit.STAEMME_AB * BAUSTEIN_AB;
                        if (wert > bestWert) {
                            bestWert = wert;
                            best = x;
                            bestE = e;
                            bestAnliegen = passt;
                        }
                    }
                    if (best != null && bestWert >= BAUSTEIN_AB && !bestE.gemeinsam().isEmpty()) {
                        begruendung.add("Gefunden über die geprüfte " + Wissensregeln.sprachAdjektiv(erkannt.sprache()) + " Fassung (gemeinsame Wortstämme: "
                                + String.join(", ", bestE.gemeinsam()) + ")");
                        bestE = new Aehnlichkeit.Ergebnis(bestE.wert(), List.of());
                    }
                } else {
                    for (ObjectNode x : bausteine) {
                        Aehnlichkeit.Ergebnis e = Aehnlichkeit.vergleichen(eingang, t(x, "vergleich"));
                        boolean passt = passtZumAnliegen(x, anliegen);
                        double wert = e.wert() + (passt ? BONUS_ANLIEGEN : 0);
                        if (wert > bestWert) {
                            bestWert = wert;
                            best = x;
                            bestE = e;
                            bestAnliegen = passt;
                        }
                    }
                }
                v = vorlage(kundenId, "AUSKUNFT", null, id, b);
                if (best != null && bestWert >= BAUSTEIN_AB) {
                    v.put("text", t(v, "text").replace("[Antwort ergänzen]", t(best, "baustein")));
                    o.putObject("baustein").put("artikelId", t(best, "id")).put("version", best.path("version").asInt()).put("titel", t(best, "titel"));
                    vorschlag.put("artikelId", t(best, "id")).put("version", best.path("version").asInt());
                    begruendung.add("Antwortbaustein aus „" + t(best, "titel") + "“ (" + t(best, "id") + ", Fassung " + best.path("version").asInt() + ")");
                    if (bestAnliegen) begruendung.add("Passt zum Anliegen „" + Kontaktregeln.ANLIEGEN.getOrDefault(anliegen, anliegen) + "“");
                    if (!bestE.gemeinsam().isEmpty()) begruendung.add("Gemeinsame Wörter: " + String.join(", ", bestE.gemeinsam()));
                    o.put("wert", Math.round(Math.min(1, bestWert) * 100) / 100.0);
                    hinweis = "Bitte prüfen und an den Einzelfall anpassen – der Baustein ist allgemein formuliert.";
                } else {
                    begruendung.add("Kein freigegebener Antwortbaustein passt ausreichend (mindestens " + Math.round(BAUSTEIN_AB * 100) + " %).");
                    hinweis = "Kein passender Antwortbaustein – bitte formulieren Sie die Antwort selbst.";
                }
            }
            o.put("leistungsbezug", false);
        }
        if ((fremd || !"de".equals(ziel)) && "de".equals(sprache)) {
            o.put("dolmetscher", Kontaktregeln.DOLMETSCHER_HINWEIS);
        }
        if (demo) o.put("demoUebersetzung", Wissensregeln.DEMO_UEBERSETZUNG);
        vorschlag.put("vorlage", t(v, "code")).put("sprache", sprache).put("pruefsumme", pruefsumme(t(v, "betreff"), t(v, "text")));
        ObjectNode p = kiProtokoll.erfassen(KiVerzeichnis.ANTWORTVORSCHLAG, Posteingangsanalyse.OBJEKT, id, vorschlag, begruendung, ANTWORT_MODELL);
        o.put("kiId", t(p, "id")).put("code", t(v, "code")).put("titel", t(v, "titel")).put("betreff", t(v, "betreff")).put("text", t(v, "text"))
                .put("modell", ANTWORT_MODELL).put("hinweis", hinweis);
        o.putObject("sprache").put("code", sprache).put("name", Spracherkennung.SPRACHEN.get(sprache)).put("richtung", "ar".equals(sprache) ? "rtl" : "ltr");
        o.putObject("erkannt").put("code", erkannt.sprache()).put("name", erkannt.name()).put("sicher", erkannt.sicher());
        o.set("sprachen", json.valueToTree(Spracherkennung.SPRACHEN));
        o.set("begruendung", json.valueToTree(begruendung));
        return o;
    }

    private static boolean passtZumAnliegen(JsonNode baustein, String anliegen) {
        if (anliegen == null || anliegen.isEmpty()) return false;
        for (JsonNode a : baustein.path("anliegen")) if (anliegen.equals(a.asString(""))) return true;
        return false;
    }

    /** Antwortvorschlag verwerfen (nicht verwendet). */
    @Transactional
    public ObjectNode antwortVerwerfen(String id, String kiId, JsonNode d, Benutzer b) {
        ObjectNode v = antwortvorschlagZu(id, kiId);
        String grund = d == null ? null : t(d, "grund");
        return kiProtokoll.entscheiden(t(v, "id"), KiProtokoll.ABGELEHNT, null, grund, b);
    }

    private ObjectNode antwortvorschlagZu(String kontaktId, String kiId) {
        return kiProtokoll.lesen(kiId).filter(x -> KiVerzeichnis.ANTWORTVORSCHLAG.equals(t(x, "komponente")) && kontaktId.equals(t(x, "objektId")))
                .orElseThrow(() -> new ApiFehler(404, "Diesen Antwortvorschlag gibt es nicht (mehr).", null, "NICHT_GEFUNDEN"));
    }

    /** Zustellen über den gewählten Kanal; liefert die Empfangsangabe. */
    private String zustellen(String kanal, Person p, String an, String betreff, String text, String vorgangId) {
        Benutzer konto = p == null ? null : p.konto();
        switch (kanal) {
            case "POSTFACH" -> {
                if (konto == null) throw new ApiFehler(409, "Ohne Online-Konto gibt es kein Postfach. Bitte wählen Sie E-Mail oder Brief.", "kanal", "KEIN_KONTO");
                Postfach.Optionen o = Postfach.Optionen.von("KONTAKT", "Kundenservice VitaPlus");
                String fach = fachvorgangZu(vorgangId);
                postfach.nachricht(konto, betreff, text, fach == null ? o : o.zumVorgang(fach));
                return "Postfach";
            }
            case "EMAIL" -> {
                String ziel = an != null && !an.isEmpty() ? an : p == null ? null : p.email();
                if (ziel == null || ziel.isEmpty()) throw new ApiFehler(409, "Es ist keine E-Mail-Adresse bekannt.", "kanal", "KEIN_EMPFANGSWEG");
                versand.versenden(Versand.Kanal.EMAIL, ziel, betreff, text, null, konto == null ? null : konto.id, konto == null);
                return ziel;
            }
            case "BRIEF" -> {
                String ziel = an != null && !an.isEmpty() ? an : p == null ? null : p.anschrift();
                if (ziel == null || ziel.isEmpty()) throw new ApiFehler(409, "Es ist keine Anschrift bekannt.", "kanal", "KEIN_EMPFANGSWEG");
                versand.versenden(Versand.Kanal.BRIEF, ziel, betreff, text, null, konto == null ? null : konto.id, konto == null);
                return ziel;
            }
            case "SMS" -> {
                String ziel = p == null ? null : p.mobil();
                if (ziel == null || ziel.isEmpty()) throw new ApiFehler(409, "Es ist keine Mobilnummer bekannt.", "kanal", "KEIN_EMPFANGSWEG");
                if (text.length() > Kontaktregeln.MAX_SMS) throw new ApiFehler(400, "Eine SMS darf höchstens " + Kontaktregeln.MAX_SMS + " Zeichen lang sein.", "text");
                versand.versenden(Versand.Kanal.SMS, ziel, "", text, null, konto == null ? null : konto.id, konto == null);
                return ziel;
            }
            default -> throw new ApiFehler(400, "Bitte wählen Sie den Versandweg.", "kanal");
        }
    }

    private static String kontaktkanal(String versandkanal) {
        return switch (versandkanal) {
            case "POSTFACH" -> "APP";
            case "SMS" -> "SMS";
            default -> versandkanal;
        };
    }

    /** Gesendete Nachricht als ausgehenden Kontakt festhalten. */
    private ObjectNode versandFesthalten(String versandkanal, Person p, String betreff, String text, String anliegen, String vorgangId, String vorgangNummer, Benutzer b) {
        ObjectNode c = neu(kontaktkanal(versandkanal), "AUS", betreff, text, json.createObjectNode(), anliegen, b);
        c.put("versand", true);
        c.put("status", Kontaktregeln.ERLEDIGT);
        if (p != null) c.put("kundenId", p.kundenId()).put("kundenName", p.name());
        if (vorgangId != null && !vorgangId.isEmpty()) c.put("vorgangId", vorgangId).put("vorgangNummer", vorgangNummer);
        verlauf(c, "Versandt per " + Kontaktregeln.VERSANDKANAELE.get(versandkanal), b);
        repo.kontaktSpeichern(c);
        return c;
    }

    /** Nachricht an eine versicherte Person senden (Postfach, E-Mail, Brief oder SMS), frei oder aus einer Vorlage. */
    @Transactional
    public ObjectNode nachrichtSenden(String kundenId, JsonNode eingabe, Benutzer b) {
        Person p = uebersicht.person(kundenId);
        if ("INTERESSENT".equals(p.art())) {
            throw new ApiFehler(409, "Interessenten schreibt der Vertrieb an – dort ist die Einwilligung in die Ansprache dokumentiert.", null, "INTERESSENT");
        }
        JsonNode d = eingabe == null ? json.createObjectNode() : eingabe;
        String kanal = t(d, "kanal");
        if (!Kontaktregeln.VERSANDKANAELE.containsKey(kanal)) throw new ApiFehler(400, "Bitte wählen Sie den Versandweg.", "kanal");
        String betreff = text(d, "betreff", Kontaktregeln.MAX_BETREFF, "Der Betreff");
        if (betreff.isEmpty() && !"SMS".equals(kanal)) throw new ApiFehler(400, "Bitte geben Sie einen Betreff an.", "betreff");
        String inhalt = text(d, "text", Kontaktregeln.MAX_TEXT, "Der Text");
        if (inhalt.isEmpty()) throw new ApiFehler(400, "Bitte geben Sie den Text ein.", "text");
        if (inhalt.contains("[bitte ergänzen]") || inhalt.contains("[Antwort ergänzen]") || inhalt.contains("[Abteilung]")) {
            throw new ApiFehler(400, "Bitte ersetzen Sie die Platzhalter in eckigen Klammern.", "text");
        }
        String vorgangId = t(d, "vorgangId"), vorgangNummer = "";
        if (!vorgangId.isEmpty()) {
            vorgangNummer = t(crmVorgang(p.kundenId(), vorgangId, "vorgangId"), "nummer");
        }
        ObjectNode bezug = null;
        String kontaktId = t(d, "kontaktId");
        if (!kontaktId.isEmpty()) {
            bezug = repo.kontakt(kontaktId).filter(x -> p.kundenId().equals(t(x, "kundenId")))
                    .orElseThrow(() -> new ApiFehler(400, "Dieser Kontakt gehört nicht zu der Person.", "kontaktId"));
        }
        String kiId = t(d, "kiVorschlagId");
        ObjectNode kiVorschlag = null;
        if (!kiId.isEmpty()) {
            if (bezug == null) throw new ApiFehler(400, "Ein Antwortvorschlag gehört zu einem Kontakt.", "kiVorschlagId");
            kiVorschlag = antwortvorschlagZu(kontaktId, kiId);
        }
        String betreffText = betreff.isEmpty() ? "SMS" : betreff;
        String an = zustellen(kanal, p, null, betreffText, inhalt, vorgangId);
        ObjectNode c = versandFesthalten(kanal, p, betreffText, inhalt, bezug == null ? Kontaktregeln.anliegenErkennen(betreff, inhalt) : t(bezug, "anliegen"),
                vorgangId, vorgangNummer, b);
        if (bezug != null) {
            verlauf(bezug, "Antwort per " + Kontaktregeln.VERSANDKANAELE.get(kanal) + " gesendet (" + t(c, "id") + ")", b);
            if (List.of(Kontaktregeln.NEU, Kontaktregeln.ZUGEORDNET).contains(t(bezug, "status"))) {
                bezug.put("status", Kontaktregeln.IN_BEARBEITUNG);
                verlauf(bezug, "In Bearbeitung", b);
            }
            repo.kontaktSpeichern(bezug);
        }
        protokoll(KONTAKT, t(c, "id"), "VERSANDT", b, "Nachricht per " + Kontaktregeln.VERSANDKANAELE.get(kanal) + " an " + p.kundenId());
        if (kiVorschlag != null && KiProtokoll.OFFEN.equals(t(kiVorschlag, "status"))) {
            boolean unveraendert = pruefsumme(betreff, inhalt).equals(t(kiVorschlag.path("vorschlag"), "pruefsumme"));
            kiProtokoll.entscheiden(kiId, unveraendert ? KiProtokoll.UEBERNOMMEN : KiProtokoll.GEAENDERT,
                    unveraendert ? null : json.createObjectNode().put("geaendert", true), null, b);
        }
        return json.createObjectNode().put("id", t(c, "id")).put("kanal", kanal).put("an", "POSTFACH".equals(kanal) ? "Postfach" : an);
    }

    /** Eingangsbestätigung über den Kanal des Eingangs (E-Mail, Brief bzw. Postfach); einmal je Kontakt. */
    @Transactional
    public ObjectNode eingangsbestaetigung(String id, Benutzer b) {
        ObjectNode c = bearbeitbar(id, b);
        String kanal = t(c, "kanal");
        if (!"EIN".equals(t(c, "richtung")) || Kontaktregeln.MUENDLICH.contains(kanal)) {
            throw new ApiFehler(409, "Eingangsbestätigungen gibt es nur für schriftliche Eingänge.", null, "NICHT_SCHRIFTLICH");
        }
        if (c.has("eingangsbestaetigung")) throw new ApiFehler(409, "Der Eingang ist bereits bestätigt.", null, "BEREITS_BESTAETIGT");
        Person p = t(c, "kundenId").isEmpty() ? null : uebersicht.person(t(c, "kundenId"));
        String email = t(c.path("absender"), "email"), anschrift = t(c.path("absender"), "anschrift");
        String weg;
        if ("EMAIL".equals(kanal)) weg = "EMAIL";
        else if (List.of("BRIEF", "DIGITALER_POSTEINGANG").contains(kanal)) weg = "BRIEF";
        else weg = p != null && p.konto() != null ? "POSTFACH" : "EMAIL";
        String an = "EMAIL".equals(weg) ? email : "BRIEF".equals(weg) ? anschrift : null;
        if (p == null && (an == null || an.isEmpty())) {
            throw new ApiFehler(409, "Ohne Zuordnung und ohne Absenderangabe lässt sich der Eingang nicht bestätigen.", null, "KEIN_EMPFANGSWEG");
        }
        String name = t(c.path("absender"), "name");
        String anrede = p != null ? p.anrede() : name.isEmpty() ? "Guten Tag" : "Guten Tag " + name;
        Kontaktregeln.Vorlage v = Kontaktregeln.vorlage("EINGANGSBESTAETIGUNG");
        Map<String, String> w = platzhalter(anrede, t(c, "vorgangNummer"), t(c, "eingang"), null, b);
        String betreff = ausfuellen(v.betreff(), w), text = ausfuellen(v.text(), w);
        String ziel = zustellen(weg, p, an, betreff, text, t(c, "vorgangId"));
        ObjectNode aus = versandFesthalten(weg, p, betreff, text, t(c, "anliegen"), t(c, "vorgangId"), t(c, "vorgangNummer"), b);
        c.putObject("eingangsbestaetigung").put("am", zeit.jetztIso()).put("kanal", weg).put("an", ziel).put("kontaktId", t(aus, "id"));
        verlauf(c, "Eingangsbestätigung per " + Kontaktregeln.VERSANDKANAELE.get(weg) + " gesendet", b);
        repo.kontaktSpeichern(c);
        protokoll(KONTAKT, id, "BESTAETIGUNG", b, "Eingangsbestätigung per " + Kontaktregeln.VERSANDKANAELE.get(weg));
        return detail(id, b);
    }

    // ------------------------------------------------------------------ Telefonie (simuliert)

    private Optional<ObjectNode> aktivesGespraech(Benutzer b) {
        return repo.kontakte().stream().filter(c -> Kontaktregeln.IM_GESPRAECH.equals(t(c, "status")) && b.id.equals(t(c, "bearbeiterId"))).findFirst();
    }

    /** Warteschlangen mit wartenden Anrufen, das eigene Gespräch und die Kennzahlen des Tages. */
    public ObjectNode telefonie(Benutzer b) {
        ObjectNode o = json.createObjectNode();
        List<ObjectNode> wartend = repo.wartendeAnrufe();
        ArrayNode ws = o.putArray("warteschlangen");
        Kontaktregeln.WARTESCHLANGEN.forEach((code, txt) -> {
            List<ObjectNode> l = wartend.stream().filter(c -> code.equals(t(c.path("anruf"), "warteschlange"))).toList();
            ws.addObject().put("code", code).put("text", txt).put("wartend", l.size()).put("darf", Kontaktregeln.darfWarteschlange(code, b))
                    .put("laengsteWartezeitSek", l.stream().mapToLong(c -> sekundenSeit(t(c.path("anruf"), "eingereiht"))).max().orElse(0));
        });
        ArrayNode liste = o.putArray("anrufe");
        for (ObjectNode c : wartend) {
            ObjectNode a = ansicht(c, b);
            liste.addObject().put("id", t(a, "id")).put("rufnummer", t(a.path("anruf"), "rufnummer")).put("warteschlange", t(a.path("anruf"), "warteschlange"))
                    .put("warteschlangeText", t(a.path("anruf"), "warteschlangeText")).put("wartetSek", a.path("anruf").path("wartetSek").asLong(0))
                    .put("weitergeleitet", c.path("anruf").path("weiterleitungen").size() > 0);
        }
        aktivesGespraech(b).ifPresentOrElse(c -> o.set("gespraech", ansicht(c, b)), () -> o.putNull("gespraech"));
        o.set("heute", anrufkennzahlen(zeit.heute(), zeit.heute()));
        o.put("aufzeichnung", false);
        return o;
    }

    /** Demo: eingehenden Anruf in eine Warteschlange stellen (statt einer echten CTI-Schnittstelle). */
    @Transactional
    public ObjectNode anrufSimulieren(JsonNode eingabe, Benutzer b) {
        JsonNode d = eingabe == null ? json.createObjectNode() : eingabe;
        String rufnummer = t(d, "rufnummer");
        if (rufnummer.isEmpty() || !Kundenregeln.telefonGueltig(rufnummer) || Kundenregeln.telefonZiffern(rufnummer).length() < Kundenregeln.MIN_TELEFONZIFFERN) {
            throw new ApiFehler(400, "Bitte geben Sie eine gültige Rufnummer an.", "rufnummer");
        }
        String ws = t(d, "warteschlange").isEmpty() ? "ALLGEMEIN" : t(d, "warteschlange");
        if (!Kontaktregeln.WARTESCHLANGEN.containsKey(ws)) throw new ApiFehler(400, "Unbekannte Warteschlange.", "warteschlange");
        String anliegen = switch (ws) {
            case "LEISTUNGEN" -> "LEISTUNG";
            case "MITGLIEDSCHAFT" -> "MITGLIEDSCHAFT";
            default -> "SONSTIGES";
        };
        ObjectNode c = neu("TELEFON", "EIN", "Anruf: " + Kontaktregeln.WARTESCHLANGEN.get(ws), null, json.createObjectNode(), anliegen, null);
        c.put("status", Kontaktregeln.WARTEND);
        c.putObject("anruf").put("rufnummer", rufnummer).put("warteschlange", ws).put("eingereiht", t(c, "eingang"))
                .put("identifikationVersuche", 0).put("aufzeichnung", false);
        verlauf(c, "Eingehender Anruf von " + rufnummer + " (Demo)", null);
        repo.kontaktSpeichern(c);
        protokoll(KONTAKT, t(c, "id"), "ANRUF", b, "Eingehender Anruf simuliert (" + Kontaktregeln.WARTESCHLANGEN.get(ws) + ")");
        return telefonie(b);
    }

    /** Den am längsten wartenden Anruf einer Warteschlange annehmen. */
    @Transactional
    public ObjectNode annehmen(JsonNode eingabe, Benutzer b) {
        String ws = eingabe == null ? "" : t(eingabe, "warteschlange");
        if (!ws.isEmpty() && !Kontaktregeln.WARTESCHLANGEN.containsKey(ws)) throw new ApiFehler(400, "Unbekannte Warteschlange.", "warteschlange");
        if (!ws.isEmpty() && !Kontaktregeln.darfWarteschlange(ws, b)) {
            throw new ApiFehler(403, "Anrufe zu Leistungen nimmt die Kundenberatung an.", null, "KEIN_LEISTUNGSBEZUG");
        }
        if (aktivesGespraech(b).isPresent()) throw new ApiFehler(409, "Bitte beenden Sie zuerst das laufende Gespräch.", null, "GESPRAECH_LAEUFT");
        String anwesenheit = repo.mitarbeiterprofil(b.id).map(p -> t(p, "anwesenheit")).orElse("");
        if (!anwesenheit.isEmpty() && !Servicecenterregeln.NIMMT_ANRUFE.contains(anwesenheit)) {
            throw new ApiFehler(409, "Ihr Status ist „" + Servicecenterregeln.ANWESENHEIT.getOrDefault(anwesenheit, anwesenheit)
                    + "“. Bitte melden Sie sich zuerst verfügbar.", null, "NICHT_VERFUEGBAR");
        }
        ObjectNode c = repo.wartendeAnrufe().stream()
                .filter(x -> ws.isEmpty() ? Kontaktregeln.darfWarteschlange(t(x.path("anruf"), "warteschlange"), b) : ws.equals(t(x.path("anruf"), "warteschlange")))
                .min(Comparator.comparing((ObjectNode x) -> t(x.path("anruf"), "eingereiht")))
                .orElseThrow(() -> new ApiFehler(404, "In dieser Warteschlange wartet kein Anruf.", null, "KEIN_ANRUF"));
        ObjectNode a = (ObjectNode) c.path("anruf");
        long wartezeit = sekundenSeit(t(a, "eingereiht")) + a.path("wartezeitSek").asLong(0);
        a.put("wartezeitSek", wartezeit);
        if (!a.has("beginn")) a.put("beginn", zeit.jetztIso());
        c.put("status", Kontaktregeln.IM_GESPRAECH).put("bearbeiterId", b.id).put("bearbeiter", b.vollerName());
        verlauf(c, "Anruf angenommen nach " + wartezeit + " s Wartezeit", b);
        repo.kontaktSpeichern(c);
        protokoll(KONTAKT, t(c, "id"), "ANRUF", b, "Anruf angenommen (" + Kontaktregeln.WARTESCHLANGEN.get(t(a, "warteschlange")) + ")");
        return detail(t(c, "id"), b);
    }

    /**
     * Identifikation am Telefon: Geburtsdatum und Postleitzahl oder Versichertennummer müssen zum Bestand passen. Erst danach ist der
     * Anruf der Person zugeordnet und die Versichertenübersicht öffnet sich; nach {@value Kontaktregeln#MAX_IDENTIFIKATIONSVERSUCHE}
     * Fehlversuchen gibt es im Gespräch keine Auskunft zu Sozialdaten mehr.
     */
    @Transactional(noRollbackFor = ApiFehler.class)
    public ObjectNode identifizieren(String id, JsonNode eingabe, Benutzer b) {
        ObjectNode c = kontaktOderFehler(id);
        if (!Kontaktregeln.IM_GESPRAECH.equals(t(c, "status")) || !b.id.equals(t(c, "bearbeiterId"))) {
            throw new ApiFehler(409, "Identifizieren lässt sich nur im eigenen laufenden Gespräch.", null, "KEIN_GESPRAECH");
        }
        ObjectNode a = (ObjectNode) c.path("anruf");
        if (a.path("identifikationGesperrt").asBoolean(false)) {
            throw new ApiFehler(409, "Die Identifikation ist in diesem Gespräch dreimal gescheitert. Bitte keine Auskunft zu Sozialdaten geben.", null, "IDENTIFIKATION_GESPERRT");
        }
        if (!t(c, "kundenId").isEmpty()) throw new ApiFehler(409, "Der Anruf ist bereits einer Person zugeordnet.", null, "IDENTIFIZIERT");
        JsonNode d = eingabe == null ? json.createObjectNode() : eingabe;
        String kundenId = t(d, "kundenId");
        if (kundenId.isEmpty()) throw new ApiFehler(400, "Bitte wählen Sie die Person.", "kundenId");
        if (kundenId.startsWith(Kundenregeln.INTERESSENTEN)) {
            throw new ApiFehler(400, "Interessenten ordnen Sie über „Zuordnen“ zu – zu ihnen gibt es keine Sozialdaten.", "kundenId");
        }
        Person p = uebersicht.person(kundenId);
        String geb = t(d, "geburtsdatum"), plz = t(d, "plz"), vnr = t(d, "versichertennummer").toUpperCase(java.util.Locale.ROOT);
        if (geb.isEmpty()) throw new ApiFehler(400, "Bitte erfragen Sie das Geburtsdatum.", "geburtsdatum");
        if (plz.isEmpty() && vnr.isEmpty()) throw new ApiFehler(400, "Bitte erfragen Sie zusätzlich die Postleitzahl oder die Versichertennummer.", "plz");
        boolean passt = geb.equals(p.geburtsdatum()) && (plz.isEmpty() || plz.equals(p.plz())) && (vnr.isEmpty() || vnr.equals(p.versichertennummer()));
        if (!passt) {
            int versuche = a.path("identifikationVersuche").asInt(0) + 1;
            a.put("identifikationVersuche", versuche);
            boolean gesperrt = versuche >= Kontaktregeln.MAX_IDENTIFIKATIONSVERSUCHE;
            if (gesperrt) a.put("identifikationGesperrt", true);
            verlauf(c, gesperrt ? "Identifikation dreimal gescheitert – keine Auskunft zu Sozialdaten" : "Identifikation gescheitert (Versuch " + versuche + ")", b);
            repo.kontaktSpeichern(c);
            protokoll(KONTAKT, id, "IDENTIFIKATION", b, "Identifikation gescheitert (Versuch " + versuche + ")");
            throw new ApiFehler(422, gesperrt
                    ? "Die Angaben passen nicht. Die Identifikation ist für dieses Gespräch gesperrt – bitte keine Auskunft zu Sozialdaten geben."
                    : "Die Angaben passen nicht zu der gewählten Person. Noch " + (Kontaktregeln.MAX_IDENTIFIKATIONSVERSUCHE - versuche) + " Versuch(e).",
                    null, gesperrt ? "IDENTIFIKATION_GESPERRT" : "IDENTIFIKATION_FEHLGESCHLAGEN");
        }
        String merkmale = "Geburtsdatum" + (plz.isEmpty() ? "" : " und Postleitzahl") + (vnr.isEmpty() ? "" : " und Versichertennummer");
        a.putObject("identifiziert").put("am", zeit.jetztIso()).put("merkmale", merkmale);
        zuordnungSetzen(c, kundenId, "IDENTIFIZIERT", merkmale, b);
        repo.kontaktSpeichern(c);
        protokoll(KONTAKT, id, "IDENTIFIZIERT", b, "Anrufende Person identifiziert: " + p.kundenId() + " (" + merkmale + ")");
        return detail(id, b);
    }

    private void gespraechEnde(ObjectNode c) {
        ObjectNode a = (ObjectNode) c.path("anruf");
        if (!a.isObject() || a.has("ende")) return;
        a.put("ende", zeit.jetztIso());
        a.put("dauerSek", sekundenSeit(t(a, "beginn")));
    }

    /** Gespräch beenden: erledigt oder in Bearbeitung (ohne Zuordnung bleibt der Kontakt im Eingangskorb). */
    @Transactional
    public ObjectNode beenden(String id, JsonNode eingabe, Benutzer b) {
        ObjectNode c = kontaktOderFehler(id);
        if (!Kontaktregeln.IM_GESPRAECH.equals(t(c, "status")) || !b.id.equals(t(c, "bearbeiterId"))) {
            throw new ApiFehler(409, "Beenden lässt sich nur das eigene laufende Gespräch.", null, "KEIN_GESPRAECH");
        }
        JsonNode d = eingabe == null ? json.createObjectNode() : eingabe;
        String notiz = text(d, "notiz", Kontaktregeln.MAX_NOTIZ, "Die Notiz");
        String ergebnis = t(d, "ergebnis").isEmpty() ? Kontaktregeln.ERLEDIGT : t(d, "ergebnis");
        if (!List.of(Kontaktregeln.ERLEDIGT, Kontaktregeln.IN_BEARBEITUNG).contains(ergebnis)) throw new ApiFehler(400, "Unbekanntes Ergebnis.", "ergebnis");
        String loesung = t(d, "loesung");
        if (!loesung.isEmpty() && !Servicecenterregeln.LOESUNGEN.containsKey(loesung)) throw new ApiFehler(400, "Unbekannte Lösungsart.", "loesung");
        if ("ERSTLOESUNG".equals(loesung) && !Kontaktregeln.ERLEDIGT.equals(ergebnis)) {
            throw new ApiFehler(400, "Im Gespräch gelöst passt nur zum Ergebnis „Erledigt“.", "loesung");
        }
        ObjectNode leitfaden = d.path("leitfaden").isObject() ? leitfadenPruefen(d.path("leitfaden")) : null;
        if (!notiz.isEmpty()) notizAnhaengen(c, notiz, b);
        gespraechEnde(c);
        if (!loesung.isEmpty()) {
            c.put("loesung", loesung);
            c.put("loesungText", Servicecenterregeln.LOESUNGEN.get(loesung));
        }
        if (leitfaden != null) ((ObjectNode) c.path("anruf")).set("leitfaden", leitfaden);
        String status = t(c, "kundenId").isEmpty() && Kontaktregeln.IN_BEARBEITUNG.equals(ergebnis) ? Kontaktregeln.NEU : ergebnis;
        c.put("status", status);
        verlauf(c, "Gespräch beendet (" + c.path("anruf").path("dauerSek").asLong(0) + " s)", b);
        repo.kontaktSpeichern(c);
        protokoll(KONTAKT, id, "BEENDET", b, "Gespräch beendet: " + Kontaktregeln.STATUS.get(status));
        return detail(id, b);
    }

    /** Abgehakte Schritte eines Gesprächsleitfadens (Modul 4) prüfen: freigegebene Fassung eines Leitfadens, gültige Schrittnummern. */
    private ObjectNode leitfadenPruefen(JsonNode l) {
        String id = t(l, "artikelId");
        ObjectNode a = repo.wissensartikel(id).filter(x -> "LEITFADEN".equals(t(x, "art")))
                .orElseThrow(() -> new ApiFehler(400, "Diesen Gesprächsleitfaden gibt es nicht.", "leitfaden"));
        int nr = l.path("version").asInt(0);
        JsonNode fassung = null;
        for (JsonNode f : a.path("versionen")) if (f.path("nr").asInt() == nr && !"ENTWURF".equals(t(f, "status")) && !"IN_PRUEFUNG".equals(t(f, "status"))) fassung = f;
        if (fassung == null) throw new ApiFehler(400, "Diese Fassung des Leitfadens gibt es nicht.", "leitfaden");
        int schritte = fassung.path("abschnitte").size();
        java.util.TreeSet<Integer> erledigt = new java.util.TreeSet<>();
        for (JsonNode x : l.path("erledigt")) {
            if (!x.isIntegralNumber() || x.asInt() < 0 || x.asInt() >= schritte) throw new ApiFehler(400, "Ungültiger Schritt im Leitfaden.", "leitfaden");
            erledigt.add(x.asInt());
        }
        ObjectNode o = json.createObjectNode().put("artikelId", id).put("version", nr).put("titel", t(fassung, "titel")).put("schritte", schritte);
        ArrayNode e = o.putArray("erledigt");
        erledigt.forEach(e::add);
        return o;
    }

    // ------------------------------------------------------------------ Rückrufe

    private ObjectNode rueckrufAnsicht(ObjectNode r, Benutzer b) {
        ObjectNode o = r.deepCopy();
        boolean geschuetzt = Kontaktregeln.leistungsbezogen(r) && !Kundenregeln.leistungsbezug(b);
        o.put("geschuetzt", geschuetzt);
        if (geschuetzt) o.put("notiz", "");
        o.put("anliegenText", geschuetzt ? Kontaktregeln.GESCHUETZT : Kontaktregeln.ANLIEGEN.getOrDefault(t(r, "anliegen"), ""));
        LocalDateTime jetzt = zeit.jetztLokal();
        LocalDateTime ab = LocalDateTime.parse(t(r, "datum") + "T" + t(r, "von") + ":00");
        LocalDateTime bis = LocalDateTime.parse(t(r, "datum") + "T" + t(r, "bis") + ":00");
        boolean offen = Kontaktregeln.RUECKRUF_OFFEN.equals(t(r, "status"));
        o.put("faellig", offen && !jetzt.isBefore(ab));
        o.put("ueberfaellig", offen && jetzt.isAfter(bis));
        o.put("statusText", switch (t(r, "status")) {
            case Kontaktregeln.RUECKRUF_OFFEN -> "Offen";
            case Kontaktregeln.RUECKRUF_ERLEDIGT -> "Erreicht";
            default -> "Nicht erreicht";
        });
        return o;
    }

    private ObjectNode rueckrufOderFehler(String id) {
        return repo.rueckruf(id).orElseThrow(() -> new ApiFehler(404, "Diesen Rückruf gibt es nicht.", null, "NICHT_GEFUNDEN"));
    }

    /** Rückrufliste: offene Rückrufe (eigene und des Teams); Rückrufe zu Leistungen nur für die Kundenberatung. */
    public List<ObjectNode> rueckrufe(boolean alle, Benutzer b) {
        boolean leistung = Kundenregeln.leistungsbezug(b);
        return repo.rueckrufe().stream()
                .filter(r -> leistung || !Kontaktregeln.leistungsbezogen(r))
                .filter(r -> alle || Kontaktregeln.RUECKRUF_OFFEN.equals(t(r, "status")))
                .filter(r -> alle || t(r, "zustaendigId").isEmpty() || b.id.equals(t(r, "zustaendigId")))
                .map(r -> rueckrufAnsicht(r, b)).toList();
    }

    /** Rückruf vereinbaren: Nummer, Tag und Zeitfenster (Servicezeiten), Anliegen, optional zuständige Person. */
    @Transactional
    public ObjectNode rueckrufAnlegen(String kundenId, JsonNode eingabe, Benutzer b) {
        Person p = uebersicht.person(kundenId);
        JsonNode d = eingabe == null ? json.createObjectNode() : eingabe;
        String telefon = t(d, "telefon");
        if (telefon.isEmpty()) telefon = p.telefon() != null && !p.telefon().isEmpty() ? p.telefon() : p.mobil() == null ? "" : p.mobil();
        if (telefon.isEmpty()) throw new ApiFehler(400, "Bitte geben Sie die Rückrufnummer an.", "telefon");
        if (!Kundenregeln.telefonGueltig(telefon)) throw new ApiFehler(400, "Bitte geben Sie eine gültige Telefonnummer an.", "telefon");
        LocalDate datum = de.vitaplus.gemeinsam.Pruefregeln.datum(t(d, "datum")).orElseThrow(() -> new ApiFehler(400, "Bitte wählen Sie den Tag.", "datum"));
        if (datum.isBefore(zeit.heute())) throw new ApiFehler(400, "Der Tag darf nicht in der Vergangenheit liegen.", "datum");
        if (datum.isAfter(zeit.heute().plusDays(30))) throw new ApiFehler(400, "Rückrufe lassen sich höchstens 30 Tage im Voraus vereinbaren.", "datum");
        if (Datum.istWochenende(datum) || Datum.istFeiertag(datum)) throw new ApiFehler(400, "An Wochenenden und Feiertagen rufen wir nicht zurück.", "datum");
        String von = t(d, "von"), bis = t(d, "bis");
        if (!von.matches("\\d{2}:\\d{2}")) throw new ApiFehler(400, "Bitte geben Sie den Beginn des Zeitfensters an.", "von");
        if (!bis.matches("\\d{2}:\\d{2}")) throw new ApiFehler(400, "Bitte geben Sie das Ende des Zeitfensters an.", "bis");
        if (von.compareTo(Kontaktregeln.RUECKRUF_AB) < 0 || bis.compareTo(Kontaktregeln.RUECKRUF_BIS) > 0) {
            throw new ApiFehler(400, "Rückrufe sind zwischen " + Kontaktregeln.RUECKRUF_AB + " und " + Kontaktregeln.RUECKRUF_BIS + " Uhr möglich.", "von");
        }
        if (von.compareTo(bis) >= 0) throw new ApiFehler(400, "Das Ende muss nach dem Beginn liegen.", "bis");
        if (datum.equals(zeit.heute()) && bis.compareTo(zeit.jetztLokal().toLocalTime().toString().substring(0, 5)) <= 0) {
            throw new ApiFehler(400, "Dieses Zeitfenster ist heute schon vorbei.", "bis");
        }
        String anliegen = t(d, "anliegen").isEmpty() ? "SONSTIGES" : t(d, "anliegen");
        if (!Kontaktregeln.ANLIEGEN.containsKey(anliegen)) throw new ApiFehler(400, "Unbekanntes Anliegen.", "anliegen");
        String notiz = text(d, "notiz", 500, "Die Notiz");
        String zustaendigId = t(d, "zustaendigId"), zustaendig = "Team Kundenservice";
        if (!zustaendigId.isEmpty()) {
            Map<String, Object> m = uebersicht.mitarbeitende().stream().filter(x -> zustaendigId.equals(x.get("id"))).findFirst()
                    .orElseThrow(() -> new ApiFehler(400, "Bitte wählen Sie eine Person aus dem Kundenservice.", "zustaendigId"));
            if (Kontaktregeln.leistungsbezogenesAnliegen(anliegen) && !List.of(Benutzer.KUNDENBERATER, Benutzer.TEAMLEITER).contains(m.get("rolle"))) {
                throw new ApiFehler(400, "Rückrufe zu Leistungen übernimmt die Kundenberatung.", "zustaendigId");
            }
            zustaendig = String.valueOf(m.get("name"));
        }
        String kontaktId = t(d, "kontaktId");
        ObjectNode bezug = kontaktId.isEmpty() ? null : repo.kontakt(kontaktId).filter(x -> p.kundenId().equals(t(x, "kundenId"))).orElse(null);
        ObjectNode r = json.createObjectNode();
        r.put("id", repo.naechsteNummer("rueckruf", "RR-"));
        r.put("kundenId", p.kundenId()).put("kundenName", p.name()).put("telefon", telefon);
        r.put("datum", datum.toString()).put("von", von).put("bis", bis);
        r.put("anliegen", anliegen).put("notiz", notiz);
        if (!zustaendigId.isEmpty()) r.put("zustaendigId", zustaendigId);
        r.put("zustaendig", zustaendig);
        if (bezug != null) r.put("kontaktId", kontaktId);
        r.put("status", Kontaktregeln.RUECKRUF_OFFEN);
        r.put("erstellt", zeit.jetztIso()).put("erstelltVon", b.vollerName());
        r.putArray("versuche");
        repo.rueckrufSpeichern(r);
        if (bezug != null) {
            verlauf(bezug, "Rückruf " + t(r, "id") + " vereinbart für " + Datum.format(datum.toString()) + ", " + von + "–" + bis + " Uhr", b);
            repo.kontaktSpeichern(bezug);
        }
        protokoll(RUECKRUF, t(r, "id"), "ANGELEGT", b, "Rückruf vereinbart: " + p.kundenId() + ", " + datum + " " + von + "–" + bis);
        return rueckrufAnsicht(r, b);
    }

    /**
     * Rückrufversuch festhalten. Jeder Versuch steht als ausgehender Anruf im Kontaktverlauf. Nach dem dritten erfolglosen Versuch
     * endet der Rückruf; Personen mit Online-Konto erhalten dann eine Nachricht im Postfach.
     */
    @Transactional
    public ObjectNode rueckrufVersuch(String id, JsonNode eingabe, Benutzer b) {
        ObjectNode r = rueckrufOderFehler(id);
        if (Kontaktregeln.leistungsbezogen(r) && !Kundenregeln.leistungsbezug(b)) {
            throw new ApiFehler(403, "Rückrufe zu Leistungen übernimmt die Kundenberatung.", null, "KEIN_LEISTUNGSBEZUG");
        }
        if (!Kontaktregeln.RUECKRUF_OFFEN.equals(t(r, "status"))) throw new ApiFehler(409, "Dieser Rückruf ist bereits abgeschlossen.", null, "ABGESCHLOSSEN");
        JsonNode d = eingabe == null ? json.createObjectNode() : eingabe;
        String ergebnis = t(d, "ergebnis");
        if (!List.of("ERREICHT", "NICHT_ERREICHT").contains(ergebnis)) throw new ApiFehler(400, "Bitte wählen Sie das Ergebnis.", "ergebnis");
        String notiz = text(d, "notiz", Kontaktregeln.MAX_NOTIZ, "Die Notiz");
        if ("ERREICHT".equals(ergebnis) && notiz.isEmpty()) throw new ApiFehler(400, "Bitte halten Sie das Gespräch in einer Notiz fest.", "notiz");
        r.withArray("versuche").addObject().put("zeitpunkt", zeit.jetztIso()).put("ergebnis", ergebnis).put("notiz", notiz).put("von", b.vollerName());
        int versuche = r.path("versuche").size();
        Person p = uebersicht.person(t(r, "kundenId"));
        boolean erreicht = "ERREICHT".equals(ergebnis);
        ObjectNode c = neu("TELEFON", "AUS", "Rückruf " + id + ": " + (erreicht ? "erreicht" : "nicht erreicht (Versuch " + versuche + ")"),
                notiz, json.createObjectNode().put("telefon", t(r, "telefon")), t(r, "anliegen"), b);
        c.put("kundenId", p.kundenId()).put("kundenName", p.name()).put("status", Kontaktregeln.ERLEDIGT).put("rueckrufId", id);
        c.putObject("zuordnung").put("art", "RUECKRUF").put("am", zeit.jetztIso()).put("von", b.vollerName());
        verlauf(c, "Rückrufversuch festgehalten", b);
        repo.kontaktSpeichern(c);
        if (erreicht) {
            r.put("status", Kontaktregeln.RUECKRUF_ERLEDIGT);
        } else if (versuche >= Kontaktregeln.MAX_RUECKRUFVERSUCHE) {
            r.put("status", Kontaktregeln.RUECKRUF_NICHT_ERREICHT);
            if (p.konto() != null) {
                Kontaktregeln.Vorlage v = Kontaktregeln.vorlage("RUECKRUF_NICHT_ERREICHT");
                Map<String, String> w = platzhalter(p.anrede(), null, null, null, b);
                String betreff = ausfuellen(v.betreff(), w), text = ausfuellen(v.text(), w);
                zustellen("POSTFACH", p, null, betreff, text, null);
                versandFesthalten("POSTFACH", p, betreff, text, t(r, "anliegen"), null, null, b);
                r.put("benachrichtigt", true);
            }
        }
        repo.rueckrufSpeichern(r);
        protokoll(RUECKRUF, id, "VERSUCH", b, "Rückrufversuch: " + (erreicht ? "erreicht" : "nicht erreicht") + " (Versuch " + versuche + ")");
        return rueckrufAnsicht(r, b);
    }

    // ------------------------------------------------------------------ Termine

    public List<String> termintage() {
        return termine.tage();
    }

    public List<Map<String, Object>> terminslots(String datum, String kanal, String filiale) {
        return termine.slots(datum, kanal, filiale);
    }

    /** Beratungstermin (Telefon, Video oder Geschäftsstelle) für eine versicherte Person mit Online-Konto buchen. */
    @Transactional
    public ObjectNode terminBuchen(String kundenId, JsonNode eingabe, Benutzer b) {
        Person p = uebersicht.person(kundenId);
        if (p.konto() == null) {
            throw new ApiFehler(409, "Beratungstermine lassen sich hier nur für Versicherte mit Online-Konto buchen.", null, "KEIN_KONTO");
        }
        ObjectNode t = termine.buchen(p.konto(), eingabe, b.vollerName());
        String kontaktId = eingabe == null ? "" : t(eingabe, "kontaktId");
        if (!kontaktId.isEmpty()) {
            repo.kontakt(kontaktId).filter(x -> p.kundenId().equals(t(x, "kundenId"))).ifPresent(c -> {
                verlauf(c, "Beratungstermin vereinbart für " + Datum.format(t(t, "datum")) + ", " + t(t, "uhrzeit") + " Uhr", b);
                repo.kontaktSpeichern(c);
            });
        }
        protokoll(KONTAKT, p.kundenId(), "TERMIN", b, "Beratungstermin gebucht: " + t(t, "datum") + " " + t(t, "uhrzeit") + " (" + t(t, "kanal") + ")");
        return t;
    }

    // ------------------------------------------------------------------ Statistik

    private ObjectNode anrufkennzahlen(LocalDate von, LocalDate bis) {
        List<ObjectNode> anrufe = repo.kontakte().stream()
                .filter(c -> "TELEFON".equals(t(c, "kanal")) && "EIN".equals(t(c, "richtung")))
                .filter(c -> imZeitraum(c, von, bis)).toList();
        List<ObjectNode> angenommen = anrufe.stream().filter(c -> c.path("anruf").has("beginn")).toList();
        ObjectNode o = json.createObjectNode();
        o.put("eingegangen", anrufe.size());
        o.put("angenommen", angenommen.size());
        o.put("wartendJetzt", anrufe.stream().filter(c -> Kontaktregeln.WARTEND.equals(t(c, "status"))).count());
        o.put("wartezeitDurchschnittSek", Math.round(angenommen.stream().mapToLong(c -> c.path("anruf").path("wartezeitSek").asLong(0)).average().orElse(0)));
        List<ObjectNode> beendet = angenommen.stream().filter(c -> c.path("anruf").has("dauerSek")).toList();
        o.put("gespraechsdauerDurchschnittSek", Math.round(beendet.stream().mapToLong(c -> c.path("anruf").path("dauerSek").asLong(0)).average().orElse(0)));
        long imServicelevel = angenommen.stream().filter(c -> c.path("anruf").path("wartezeitSek").asLong(0) <= Kontaktregeln.SERVICELEVEL_SEKUNDEN).count();
        if (angenommen.isEmpty()) o.putNull("servicelevelProzent");
        else o.put("servicelevelProzent", Math.round(100.0 * imServicelevel / angenommen.size()));
        o.put("weitergeleitet", anrufe.stream().filter(c -> c.path("anruf").path("weiterleitungen").size() > 0 || Kontaktregeln.WEITERGELEITET.equals(t(c, "status"))).count());
        o.put("identifiziert", anrufe.stream().filter(c -> "IDENTIFIZIERT".equals(t(c.path("zuordnung"), "art"))).count());
        return o;
    }

    private static boolean imZeitraum(ObjectNode c, LocalDate von, LocalDate bis) {
        String tag = t(c, "eingang").length() >= 10 ? t(c, "eingang").substring(0, 10) : "";
        return tag.compareTo(von.toString()) >= 0 && tag.compareTo(bis.toString()) <= 0;
    }

    /** Statistische Auswertung der letzten {@code tage} Tage (einschließlich heute). */
    public ObjectNode statistik(int tage) {
        int n = Math.max(1, Math.min(tage, 90));
        LocalDate bis = zeit.heute(), von = bis.minusDays(n - 1L);
        List<ObjectNode> kontakte = repo.kontakte().stream().filter(c -> imZeitraum(c, von, bis)).toList();
        ObjectNode o = json.createObjectNode();
        o.put("von", von.toString()).put("bis", bis.toString()).put("tage", n);
        ObjectNode kanaele = o.putObject("eingehendNachKanal");
        Kontaktregeln.KANAELE.keySet().forEach(k -> kanaele.put(k, kontakte.stream().filter(c -> "EIN".equals(t(c, "richtung")) && k.equals(t(c, "kanal"))).count()));
        o.put("eingehend", kontakte.stream().filter(c -> "EIN".equals(t(c, "richtung"))).count());
        o.put("ausgehend", kontakte.stream().filter(c -> "AUS".equals(t(c, "richtung"))).count());
        ObjectNode z = o.putObject("zuordnung");
        List<ObjectNode> ein = kontakte.stream().filter(c -> "EIN".equals(t(c, "richtung"))).toList();
        for (String art : List.of("AUTOMATISCH", "IDENTIFIZIERT", "MANUELL")) z.put(art, ein.stream().filter(c -> art.equals(t(c.path("zuordnung"), "art"))).count());
        z.put("offen", ein.stream().filter(c -> t(c, "kundenId").isEmpty() && !Kontaktregeln.ERLEDIGT.equals(t(c, "status"))).count());
        ObjectNode st = o.putObject("status");
        Kontaktregeln.STATUS.keySet().forEach(s -> st.put(s, ein.stream().filter(c -> s.equals(t(c, "status"))).count()));
        ObjectNode ab = o.putObject("weiterleitungen");
        Kontaktregeln.ABTEILUNGEN.keySet().forEach(a -> ab.put(a, ein.stream().filter(c -> a.equals(t(c, "abteilung"))).count()));
        o.put("doppelErkannt", ein.stream().filter(c -> c.path("verknuepftMit").size() > 0 || c.path("moeglicheDoppel").size() > 0).count());
        o.put("eingangsbestaetigungen", ein.stream().filter(c -> c.has("eingangsbestaetigung")).count());
        o.set("anrufe", anrufkennzahlen(von, bis));
        List<ObjectNode> rr = repo.rueckrufe();
        LocalDateTime jetzt = zeit.jetztLokal();
        ObjectNode r = o.putObject("rueckrufe");
        r.put("offen", rr.stream().filter(x -> Kontaktregeln.RUECKRUF_OFFEN.equals(t(x, "status"))).count());
        r.put("ueberfaellig", rr.stream().filter(x -> Kontaktregeln.RUECKRUF_OFFEN.equals(t(x, "status"))
                && jetzt.isAfter(LocalDateTime.parse(t(x, "datum") + "T" + t(x, "bis") + ":00"))).count());
        r.put("erreicht", rr.stream().filter(x -> Kontaktregeln.RUECKRUF_ERLEDIGT.equals(t(x, "status"))).count());
        r.put("nichtErreicht", rr.stream().filter(x -> Kontaktregeln.RUECKRUF_NICHT_ERREICHT.equals(t(x, "status"))).count());
        return o;
    }

    // ------------------------------------------------------------------ Demo: Eingänge

    /** Beispiel-Eingang; mit Anlage (Scan oder E-Mail-Anhang). Gezielte Beispiele kommen nur, wenn sie ausdrücklich gewählt werden. */
    private record Beispiel(String kanal, String name, String email, String telefon, String anschrift, String betreff, String inhalt, String code, Anlage anlage,
                            boolean gezielt) {
        Beispiel(String kanal, String name, String email, String telefon, String anschrift, String betreff, String inhalt) {
            this(kanal, name, email, telefon, anschrift, betreff, inhalt, null, null, false);
        }
    }

    private record Anlage(String datei, String titel, List<String> zeilen) {
    }

    private static final List<Beispiel> BEISPIELE = List.of(
            new Beispiel("EMAIL", "Anna Schmidt", "anna.schmidt@example.de", null, null, "Noch einmal: Mitgliedsbescheinigung",
                    "Guten Tag, ich hatte letzte Woche schon geschrieben – mein neuer Arbeitgeber braucht die Mitgliedsbescheinigung bis Freitag. Können Sie sie mir schicken?"),
            new Beispiel("DIGITALER_POSTEINGANG", "Erika Weber", null, null, "Erika Weber, Lindwurmstraße 88, 80337 München", "Brief: Antrag auf Zuzahlungsbefreiung",
                    "Versichertennummer C246813579. Hiermit beantrage ich die Befreiung von den Zuzahlungen für das laufende Jahr. Quittungen liegen bei.",
                    "SCAN_ZUZAHLUNG", new Anlage("scan-zuzahlung.pdf", "Quittungen über Zuzahlungen", List.of(
                            "Antrag auf Befreiung von Zuzahlungen – Anlage Quittungen", "Versicherte Person: Erika Weber", "Versichertennummer C246813579",
                            "Quittungen der Apotheke über Zuzahlungen im laufenden Jahr, Belastungsgrenze erreicht.", "Datum: 03.12.2026")), false),
            new Beispiel("DIGITALER_POSTEINGANG", "Anna Schmidt", null, null, "Anna Schmidt, Hafenstraße 5, 20095 Hamburg", "Brief: Lastschriftmandat",
                    "Sehr geehrte Damen und Herren, anbei das ausgefüllte Lastschriftmandat für meine Beiträge. Mit freundlichen Grüßen",
                    "SCAN_SEPA", new Anlage("scan-lastschriftmandat.pdf", "SEPA-Lastschriftmandat", List.of(
                            "SEPA-Lastschriftmandat für die Beiträge zur Kranken- und Pflegeversicherung", "Versichertennummer A123456789",
                            "Ich ermächtige die Krankenkasse, Zahlungen von meinem Konto mittels Lastschrift einzuziehen.",
                            "Kontoinhaber: Anna Schmidt", "IBAN: DE89 3704 0044 0532 0130 00", "Kreditinstitut: Beispielbank Hamburg",
                            "Gläubiger-Identifikationsnummer DE98ZZZ09999999999", "Hamburg, den 01.12.2026")), false),
            new Beispiel("DIGITALER_POSTEINGANG", "Paul Weber", null, null, "Paul Weber, Lindwurmstraße 88, 80337 München", "Brief: Umzug nach Leipzig",
                    "Guten Tag, ich bin umgezogen. Die Meldebescheinigung lege ich bei. Bitte ändern Sie meine Anschrift.",
                    "SCAN_MELDUNG", new Anlage("scan-meldebescheinigung.pdf", "Meldebescheinigung", List.of(
                            "Stadt Leipzig, Bürgeramt – Meldebescheinigung (einfach)", "Paul Weber, geboren am 15.01.1990, ist seit dem 01.12.2026",
                            "wohnhaft in Lindenstraße 12, 04109 Leipzig. Hauptwohnung.", "Ausgestellt am 02.12.2026")), false),
            new Beispiel("DIGITALER_POSTEINGANG", "Paul Weber", null, null, "Paul Weber, Lindenstraße 12, 04109 Leipzig", "Brief: Bescheinigung vom Arzt",
                    "Anbei die Bescheinigung für die Krankenkasse.",
                    "SCAN_AU", new Anlage("scan-bescheinigung.pdf", "Arbeitsunfähigkeitsbescheinigung", List.of(
                            "Arbeitsunfähigkeitsbescheinigung – Ausfertigung zur Vorlage bei der Krankenkasse", "Versicherte Person: Paul Weber",
                            "Versichertennummer C246813580", "arbeitsunfähig seit 30.11.2026, voraussichtlich arbeitsunfähig bis 12.12.2026",
                            "Diagnose: Angabe nur auf der Ausfertigung für die Krankenkasse", "Datum: 01.12.2026")), false),
            new Beispiel("EMAIL", "Max Mustermann", "max.mustermann@example.de", null, null, "Studienbescheinigung für das Wintersemester",
                    "Hallo, anbei meine Immatrikulationsbescheinigung für das neue Semester. Viele Grüße",
                    "EMAIL_STUDIUM", new Anlage("immatrikulationsbescheinigung.pdf", "Immatrikulationsbescheinigung", List.of(
                            "Technische Hochschule Nord – Studierendensekretariat",
                            "Hiermit wird bescheinigt, dass Max Mustermann, geboren am 12.03.2001, im Wintersemester 2026/27 als ordentlich Studierender eingeschrieben ist.",
                            "Studiengang Informatik, Fachsemester 5. Beurlaubung: nein.", "Gültig bis 31.03.2027", "Ausgestellt am 01.10.2026")), true),
            new Beispiel("WEBSITE", "Sabine Krause", "s.krause@example.org", "0171 5550199", null, "Familienversicherung für meinen Mann",
                    "Mein Mann ist ab nächstem Monat nicht mehr beschäftigt. Kann er bei mir familienversichert werden? Bitte um Rückruf."),
            new Beispiel("LIVECHAT", "Max Mustermann", "max.mustermann@example.de", null, null, "Übergabe aus dem Live-Chat: Studienbescheinigung",
                    "Kunde fragt, ob die Studienbescheinigung für das Wintersemester schon eingegangen ist."),
            new Beispiel("CHATBOT", null, null, null, null, "Übergabe vom Chatbot: Familienfragebogen",
                    "Der digitale Assistent konnte die Frage nicht beantworten. Angaben im Chat: Versichertennummer A123456789, Vorgang VP-2026-001150. Frage: Welche Unterlagen fehlen noch?"),
            new Beispiel("APP", "Paul Weber", "paul.weber@example.de", null, null, "Umzug – neue Anschrift",
                    "Ich bin umgezogen und habe die neue Adresse in der App eingetragen. Muss ich noch etwas tun?"),
            new Beispiel("BRIEF", "Karl Weber", null, null, "Karl Weber, Am Markt 3, 04109 Leipzig", "Brief: Frage zur Beitragshöhe",
                    "Sehr geehrte Damen und Herren, mein Beitrag ist gestiegen. Bitte erklären Sie mir die Berechnung."),
            // Eingänge in weiteren Sprachen (Modul 8: mehrsprachige Antwortbausteine) – nur gezielt
            new Beispiel("EMAIL", "Erika Weber", "erika.weber@example.de", null, null, "Üyelik belgesi",
                    "Merhaba, gelecek ay yeni bir işe başlıyorum. İşverenim üyelik belgesi istiyor. Üyelik belgemi bana gönderebilir misiniz? Teşekkür ederim, Erika Weber",
                    "EMAIL_TUERKISCH", null, true),
            new Beispiel("EMAIL", "Jonas Klein", "jonas.klein@example.de", null, null, "New address",
                    "Hello, I have moved to a new flat and entered my new address in the app. Do I need to do anything else? Is my health insurance card still valid? Kind regards, Jonas Klein",
                    "EMAIL_ENGLISCH", null, true),
            new Beispiel("EMAIL", "Max Mustermann", "max.mustermann@example.de", null, null, "شهادة العضوية",
                    "مرحبًا، سأبدأ عملًا جديدًا الشهر القادم ويطلب صاحب العمل شهادة العضوية في التأمين الصحي. هل يمكنكم إرسال شهادة العضوية إلي؟ شكرًا، ماكس موسترمان",
                    "EMAIL_ARABISCH", null, true),
            new Beispiel("EMAIL", "Paul Weber", "paul.weber@example.de", null, null, "Сімейне страхування для дружини",
                    "Добрий день! Моя дружина з наступного місяця більше не працюватиме. Чи може вона бути застрахована разом зі мною в сімейному страхуванні? Дякую, Пауль Вебер",
                    "EMAIL_UKRAINISCH", null, true),
            new Beispiel("EMAIL", "Anna Schmidt", "anna.schmidt@example.de", null, null, "Zaświadczenie o członkostwie",
                    "Dzień dobry, od przyszłego miesiąca zaczynam nową pracę i pracodawca potrzebuje zaświadczenia o członkostwie w kasie chorych. Proszę o przesłanie zaświadczenia. Pozdrawiam, Anna Schmidt",
                    "EMAIL_POLNISCH", null, true));

    /** Demo: einen Beispiel-Eingang über einen Kanal erzeugen (statt echter E-Mail-, Post- oder Chat-Anbindung). */
    @Transactional
    public ObjectNode eingangSimulieren(JsonNode eingabe, Benutzer b) {
        String kanal = eingabe == null ? "" : t(eingabe, "kanal");
        String code = eingabe == null ? "" : t(eingabe, "beispiel");
        Beispiel x;
        if (!code.isEmpty()) {
            x = BEISPIELE.stream().filter(e -> code.equals(e.code())).findFirst()
                    .orElseThrow(() -> new ApiFehler(400, "Diesen Beispiel-Eingang gibt es nicht.", "beispiel"));
        } else {
            List<Beispiel> passend = BEISPIELE.stream().filter(e -> !e.gezielt() && (kanal.isEmpty() || e.kanal().equals(kanal))).toList();
            if (passend.isEmpty()) throw new ApiFehler(400, "Für diesen Kanal gibt es keinen Beispiel-Eingang. Telefonate bitte über „Anruf simulieren“.", "kanal");
            // Je Kanal der Reihe nach: der erste Demo-Eingang eines Kanals ist immer dessen erstes Beispiel
            long schon = repo.kontakte().stream().filter(c -> c.path("demo").asBoolean(false) && !c.path("demoGezielt").asBoolean(false)
                    && (kanal.isEmpty() || kanal.equals(t(c, "kanal")))).count();
            x = passend.get((int) (schon % passend.size()));
        }
        ObjectNode a = json.createObjectNode();
        if (x.name() != null) a.put("name", x.name());
        if (x.email() != null) a.put("email", x.email());
        if (x.telefon() != null) a.put("telefon", x.telefon());
        if (x.anschrift() != null) a.put("anschrift", x.anschrift());
        ObjectNode c = neu(x.kanal(), "EIN", x.betreff(), x.inhalt(), a, null, null);
        c.put("demo", true);
        if (!code.isEmpty()) c.put("demoGezielt", true);
        verlauf(c, "Eingang über " + kanalText(x.kanal()) + " (Demo)", null);
        if (x.anlage() != null) {
            byte[] pdf = de.vitaplus.gemeinsam.PdfSchreiber.erzeugen(x.anlage().titel(), x.anlage().zeilen());
            boolean scan = "DIGITALER_POSTEINGANG".equals(x.kanal());
            // Scan: Text kommt vom Scan-Dienstleister; E-Mail-Anhang: Textebene des PDFs wird gelesen
            dokumentAnlegen(c, x.anlage().datei(), "application/pdf", pdf, scan ? "SCAN" : "EMAIL",
                    scan ? x.anlage().titel() + "\n" + String.join("\n", x.anlage().zeilen()) : null, null);
        }
        automatischZuordnen(c);
        repo.kontaktSpeichern(c);
        protokoll(KONTAKT, t(c, "id"), "ERFASST", b, "Eingang simuliert: " + kanalText(x.kanal()));
        return detail(t(c, "id"), b);
    }

    /** Für die Versichertenübersicht: offener Anruf der Person, der gerade geführt wird. */
    public Optional<String> laufendesGespraech(String kundenId, Benutzer b) {
        return aktivesGespraech(b).filter(c -> Objects.equals(kundenId, t(c, "kundenId"))).map(c -> t(c, "id"));
    }
}
