package de.vitaplus.kundenservice;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.benutzer.Stammdaten;
import de.vitaplus.familie.FamilieRepository;
import de.vitaplus.formulare.Formularkatalog;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.gesundheit.Gesundheitsangebote;
import de.vitaplus.kommunikation.NachrichtRepository;
import de.vitaplus.kommunikation.Postausgang;
import de.vitaplus.kommunikation.Postfach;
import de.vitaplus.konto.Aenderungshistorie;
import de.vitaplus.konto.Einwilligungen;
import de.vitaplus.kundenservice.internal.KundenRepository;
import de.vitaplus.regelwerk.Fachwerte;
import de.vitaplus.versicherung.Bestaende;
import de.vitaplus.versicherung.Dokumente;
import de.vitaplus.versicherung.Versicherungsstatus;
import de.vitaplus.vertrieb.Partnerverwaltung;
import de.vitaplus.vertrieb.Vertriebstrichter;
import de.vitaplus.vorgaenge.VorgangRepository;
import de.vitaplus.vorgaenge.Vorgaenge;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Versichertenübersicht (360°) für Kundenberatung und Servicecenter: Suche nach zulässigen Merkmalen, zentrale Übersicht aus den
 * Fachmodulen, Änderung von Kontaktdaten und Kommunikationswegen, Erfassen eines Widerrufs und interne Hinweise. Jeder Aufruf
 * und jede Änderung steht im Revisionsprotokoll von VitaSale.
 * <p>
 * Führend für Stammdaten und Versicherungsstatus ist der Bestand. Ist er nicht erreichbar (in der Demo umschaltbar), zeigt die
 * Übersicht den zuletzt abgeglichenen Stand und kennzeichnet ihn als nicht aktuell; Änderungen sind dann nicht möglich.
 */
@Service
public class Versichertenuebersicht {

    private static final String OBJEKT = "KUNDE";
    private static final String BESTAND = "bestand";

    private final BenutzerRepository benutzer;
    private final Stammdaten stammdaten;
    private final FamilieRepository familie;
    private final VorgangRepository vorgaenge;
    private final NachrichtRepository nachrichten;
    private final Postausgang postausgang;
    private final Postfach postfach;
    private final Einwilligungen einwilligungen;
    private final Aenderungshistorie aenderungen;
    private final Gesundheitsangebote angebote;
    private final Bestaende bestaende;
    private final Dokumente dokumente;
    private final Versicherungsstatus versicherungsstatus;
    private final Vertriebstrichter trichter;
    private final Partnerverwaltung revision;
    private final Formularkatalog formulare;
    private final KundenRepository repo;
    private final JsonMapper json;
    private final Zeit zeit;
    private final de.vitaplus.marketing.Marketing marketing;
    private final org.springframework.context.ApplicationEventPublisher ereignisse;
    private final org.springframework.beans.factory.ObjectProvider<de.vitaplus.gemeinsam.Schutzvermerke> schutz;

    public Versichertenuebersicht(BenutzerRepository benutzer, Stammdaten stammdaten, FamilieRepository familie, VorgangRepository vorgaenge,
                                  NachrichtRepository nachrichten, Postausgang postausgang, Postfach postfach, Einwilligungen einwilligungen,
                                  Aenderungshistorie aenderungen, Gesundheitsangebote angebote, Bestaende bestaende, Dokumente dokumente,
                                  Versicherungsstatus versicherungsstatus, Vertriebstrichter trichter, Partnerverwaltung revision,
                                  Formularkatalog formulare, KundenRepository repo, JsonMapper json, Zeit zeit,
                                  de.vitaplus.marketing.Marketing marketing, org.springframework.context.ApplicationEventPublisher ereignisse,
                                  org.springframework.beans.factory.ObjectProvider<de.vitaplus.gemeinsam.Schutzvermerke> schutz) {
        this.marketing = marketing;
        this.ereignisse = ereignisse;
        this.schutz = schutz;
        this.benutzer = benutzer;
        this.stammdaten = stammdaten;
        this.familie = familie;
        this.vorgaenge = vorgaenge;
        this.nachrichten = nachrichten;
        this.postausgang = postausgang;
        this.postfach = postfach;
        this.einwilligungen = einwilligungen;
        this.aenderungen = aenderungen;
        this.angebote = angebote;
        this.bestaende = bestaende;
        this.dokumente = dokumente;
        this.versicherungsstatus = versicherungsstatus;
        this.trichter = trichter;
        this.revision = revision;
        this.formulare = formulare;
        this.repo = repo;
        this.json = json;
        this.zeit = zeit;
    }

    // ------------------------------------------------------------------ Bestand (führendes System)

    public boolean bestandErreichbar() {
        return repo.einstellung(BESTAND).map(e -> e.path("erreichbar").asBoolean(true)).orElse(true);
    }

    /** Demo: Erreichbarkeit des Bestandssystems umschalten. */
    @Transactional
    public Map<String, Object> bestandSetzen(boolean erreichbar, Benutzer b) {
        repo.einstellungSetzen(BESTAND, json.createObjectNode().put("erreichbar", erreichbar).put("geaendertAm", zeit.jetztIso()).put("von", b.vollerName()));
        revision.revisionEintragen(OBJEKT, null, "BESTAND", b, erreichbar ? "Bestandssystem wieder erreichbar (Demo)" : "Bestandssystem nicht erreichbar (Demo)", null);
        return Map.of("erreichbar", erreichbar);
    }

    // ------------------------------------------------------------------ Suche

    /**
     * Suche nach zulässigen Merkmalen: Kunden-ID oder Versichertennummer, Name (ab drei Zeichen, optional mit Geburtsdatum),
     * E-Mail-Adresse oder Telefonnummer (ab sechs Ziffern). Die Treffer zeigen nur, was zur Unterscheidung nötig ist.
     */
    public Map<String, Object> suchen(String eingabe, String geburtsdatum) {
        String q = eingabe == null ? "" : eingabe.strip();
        LocalDate geb = geburtsdatum == null || geburtsdatum.isBlank() ? null : de.vitaplus.gemeinsam.Pruefregeln.datum(geburtsdatum.strip())
                .orElseThrow(() -> new ApiFehler(400, "Bitte geben Sie das Geburtsdatum als Datum an.", "geburtsdatum"));
        String gross = q.toUpperCase(java.util.Locale.ROOT);
        String merkmal;
        java.util.function.Predicate<Treffer> passt;
        if (gross.startsWith(Kundenregeln.INTERESSENTEN) && gross.length() > 2) {
            merkmal = "KUNDEN_ID";
            String id = q.substring(2).strip();
            passt = t -> t.kundenId.equals(Kundenregeln.interessentId(id));
        } else if (Kundenregeln.istVersichertennummer(gross) || (gross.startsWith(Kundenregeln.VERSICHERTE) && Kundenregeln.istVersichertennummer(gross.substring(2)))) {
            merkmal = "VERSICHERTENNUMMER";
            String vnr = gross.startsWith(Kundenregeln.VERSICHERTE) ? gross.substring(2) : gross;
            passt = t -> vnr.equals(t.versichertennummer);
        } else if (q.contains("@")) {
            merkmal = "EMAIL";
            passt = t -> t.email != null && t.email.equalsIgnoreCase(q);
        } else if (q.matches("^[+\\d][\\d\\s/()-]*$")) {
            merkmal = "TELEFON";
            String ziffern = Kundenregeln.telefonZiffern(q);
            if (ziffern.length() < Kundenregeln.MIN_TELEFONZIFFERN) {
                throw new ApiFehler(400, "Bitte geben Sie mindestens " + Kundenregeln.MIN_TELEFONZIFFERN + " Ziffern der Telefonnummer ein.", "q");
            }
            passt = t -> t.telefone.stream().anyMatch(x -> x.endsWith(ziffern) || ziffern.endsWith(x) && x.length() >= Kundenregeln.MIN_TELEFONZIFFERN);
        } else {
            merkmal = "NAME";
            if (Kundenregeln.namensform(q).replace(" ", "").length() < Kundenregeln.MIN_NAMENSLAENGE) {
                throw new ApiFehler(400, "Bitte geben Sie mindestens " + Kundenregeln.MIN_NAMENSLAENGE + " Zeichen des Namens, eine Versichertennummer, "
                        + "eine E-Mail-Adresse oder eine Telefonnummer ein.", "q");
            }
            passt = t -> Kundenregeln.namePasst(q, t.vorname, t.nachname);
        }
        List<Treffer> alle = bestandUndInteressenten().stream().filter(passt)
                .filter(t -> geb == null || geb.toString().equals(t.geburtsdatum)).toList();
        List<Map<String, Object>> treffer = alle.stream().limit(Kundenregeln.HOECHSTENS_TREFFER).map(Treffer::anzeige).toList();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("merkmal", merkmal);
        m.put("anzahl", alle.size());
        m.put("mehr", alle.size() > Kundenregeln.HOECHSTENS_TREFFER);
        m.put("treffer", treffer);
        return m;
    }

    /** Eintrag der Trefferliste. */
    private record Treffer(String kundenId, String art, String vorname, String nachname, String geburtsdatum, String ort, String versichertennummer,
                           String status, String email, List<String> telefone) {
        Map<String, Object> anzeige() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("kundenId", kundenId);
            m.put("art", art);
            m.put("name", vorname + " " + nachname);
            m.put("geburtsdatum", geburtsdatum);
            m.put("ort", ort);
            m.put("versichertennummer", versichertennummer);
            m.put("status", status);
            return m;
        }
    }

    private List<Treffer> bestandUndInteressenten() {
        List<Treffer> l = new ArrayList<>();
        java.util.Set<String> nummern = new java.util.HashSet<>();
        for (Benutzer b : benutzer.mitRolle(Benutzer.VERSICHERTER)) {
            if (b.versichertennummer == null || b.versichertennummer.isEmpty()) continue;
            nummern.add(b.versichertennummer);
            l.add(new Treffer(Kundenregeln.kundenId(b.versichertennummer), "VERSICHERT", b.vorname, b.nachname, String.valueOf(b.geburtsdatum),
                    ort(b.profil.path("adresse")), b.versichertennummer, "MITGLIED", b.email, telefone(b.profilText("telefon"), b.profilText("mobil"))));
        }
        for (Stammdaten.Mitgliedschaft s : stammdaten.ohneZugang()) {
            if (!nummern.add(s.versichertennummer())) continue;
            JsonNode d = s.daten();
            l.add(new Treffer(Kundenregeln.kundenId(s.versichertennummer()), "VERSICHERT", d.path("vorname").asString(""), d.path("nachname").asString(""),
                    d.path("geburtsdatum").asString(""), ort(d.path("adresse")), s.versichertennummer(), "MITGLIED", d.path("email").asString(null),
                    telefone(d.path("telefon").asString(null), null)));
        }
        for (ObjectNode f : familie.mitVersichertennummer()) {
            String vnr = f.path("versichertennummer").asString();
            if (!nummern.add(vnr)) continue;
            l.add(new Treffer(Kundenregeln.kundenId(vnr), "FAMILIENVERSICHERT", f.path("vorname").asString(""), f.path("nachname").asString(""),
                    f.path("geburtsdatum").asString(""), null, vnr, f.path("status").asString(""), null, List.of()));
        }
        for (ObjectNode ld : trichter.alleLeads()) {
            // Gewonnene Interessenten mit Mitgliedschaft erscheinen als Versicherte (mit Kampagnenhistorie), nicht doppelt
            if (nummern.contains(ld.path("versichertennummer").asString(""))) continue;
            l.add(new Treffer(Kundenregeln.interessentId(ld.path("id").asString()), "INTERESSENT", ld.path("vorname").asString(""), ld.path("nachname").asString(""),
                    ld.path("geburtsdatum").asString(null), ld.path("ort").asString(null), null, ld.path("status").asString(""), ld.path("email").asString(null),
                    telefone(ld.path("telefon").asString(null), null)));
        }
        return l;
    }

    private static List<String> telefone(String... nummern) {
        List<String> l = new ArrayList<>();
        for (String n : nummern) {
            String z = Kundenregeln.telefonZiffern(n);
            if (!z.isEmpty()) l.add(z);
        }
        return l;
    }

    private static String ort(JsonNode adresse) {
        if (!adresse.isObject()) return null;
        String plz = adresse.path("plz").asString(""), ort = adresse.path("ort").asString("");
        return (plz + " " + ort).strip();
    }

    // ------------------------------------------------------------------ Übersicht

    /** Die Person, zu der eine Kunden-ID gehört – oder 404, ohne zu verraten, ob es sie gibt. */
    private record Kunde(String kundenId, String art, Benutzer konto, ObjectNode stammsatz, ObjectNode familienmitglied, ObjectNode lead) {
        String versichertennummer() {
            return kundenId.startsWith(Kundenregeln.VERSICHERTE) ? kundenId.substring(2) : null;
        }
    }

    private Kunde kunde(String kundenId) {
        String id = kundenId == null ? "" : kundenId.strip();
        if (id.startsWith(Kundenregeln.INTERESSENTEN)) {
            Optional<ObjectNode> l = trichter.lead(id.substring(2));
            if (l.isPresent()) return new Kunde(id, "INTERESSENT", null, null, null, l.get());
        } else if (id.startsWith(Kundenregeln.VERSICHERTE) && Kundenregeln.istVersichertennummer(id.substring(2))) {
            String vnr = id.substring(2);
            Optional<Benutzer> b = benutzer.nachVersichertennummer(vnr).filter(Benutzer::istVersicherter);
            if (b.isPresent()) return new Kunde(id, "VERSICHERT", b.get(), null, null, null);
            Optional<ObjectNode> s = stammdaten.daten(vnr);
            if (s.isPresent()) return new Kunde(id, "VERSICHERT", null, s.get(), null, null);
            Optional<ObjectNode> f = familie.mitVersichertennummer().stream().filter(x -> vnr.equals(x.path("versichertennummer").asString())).findFirst();
            if (f.isPresent()) return new Kunde(id, "FAMILIENVERSICHERT", null, null, f.get(), null);
        }
        throw new ApiFehler(404, "Zu dieser Kunden-ID gibt es keinen Eintrag.", null, "NICHT_GEFUNDEN");
    }

    @Transactional
    public ObjectNode uebersicht(String kundenId, Benutzer b) {
        Kunde k = kunde(kundenId);
        boolean leistung = Kundenregeln.leistungsbezug(b);
        ObjectNode o = json.createObjectNode();
        o.put("kundenId", k.kundenId());
        o.put("art", k.art());
        o.putObject("rechte").put("leistungsbezug", leistung).put("kontaktAendern", k.konto() != null);
        bestandsteil(o, k);
        List<ObjectNode> vorgangsliste = k.konto() == null ? List.of() : vorgaenge.vonBenutzer(k.konto().id);
        o.set("vorgaenge", vorgangsuebersicht(vorgangsliste, leistung));
        o.set("beschwerden", json.valueToTree(vorgangsliste.stream().filter(v -> Kundenregeln.BESCHWERDEN.contains(v.path("typ").asString()))
                .map(v -> vorgang(v, leistung)).toList()));
        o.set("kontaktverlauf", kontaktverlauf(k, vorgangsliste, leistung));
        o.set("dokumente", dokumentliste(k, vorgangsliste, leistung));
        o.set("einwilligungen", k.konto() == null ? json.createArrayNode() : einwilligungsliste(k.konto().id));
        o.set("praeferenzen", praeferenzen(k));
        o.set("bonus", k.konto() == null ? json.nullNode() : bonus(k.konto(), leistung));
        o.set("kampagnen", kampagnen(k));
        o.set("ansprechpartner", ansprechpartner(k, vorgangsliste));
        List<ObjectNode> hinweise = repo.hinweise(k.kundenId()).stream().filter(h -> Kundenregeln.sichtbar(h, b)).toList();
        o.set("hinweise", json.valueToTree(hinweise));
        o.set("aufgaben", aufgaben(k, hinweise, b));
        o.set("aenderungen", k.konto() == null ? json.createArrayNode() : json.valueToTree(aenderungen.liste(k.konto().id).stream().limit(20).toList()));
        if (leistung && k.konto() != null) {
            ObjectNode l = o.putObject("leistung");
            bestaende.pflegeakte(k.konto().id).ifPresentOrElse(p -> l.put("pflegegrad", p.path("pflegegrad").asInt(0)), () -> l.putNull("pflegegrad"));
        }
        revision.revisionEintragen(OBJEKT, k.kundenId(), "ANGESEHEN", b, "Versichertenübersicht aufgerufen", null);
        de.vitaplus.gemeinsam.Schutzvermerke sv = schutz.getIfAvailable();
        if (sv != null) sv.vermerk(k.kundenId()).ifPresent(v -> o.put("schutzvermerk", v));
        ereignisse.publishEvent(new PersonAufgerufen(k.kundenId(), person(k.kundenId()).name(), k.art(), b.id, b.vollerName(), b.rolle, zeit.jetztIso(),
                anlass(k, b)));
        return o;
    }

    /**
     * Erkennbarer Anlass für den Aufruf (für die Zugriffsüberwachung): Interessent im Vertrieb, offener oder kürzlicher Kontakt,
     * Rückruf oder Vorgang (30 Tage), offene Wiedervorlage; {@code null}, wenn keiner erkennbar ist.
     */
    private String anlass(Kunde k, Benutzer b) {
        if ("INTERESSENT".equals(k.art())) return "Interessent im Vertrieb";
        String grenze = zeit.heute().minusDays(Kundenregeln.ANLASS_TAGE).toString();
        for (ObjectNode c : repo.kontakteVon(k.kundenId())) {
            String eingang = c.path("eingang").asString("");
            if (!"ERLEDIGT".equals(c.path("status").asString()) || eingang.compareTo(grenze) >= 0) return "Kontakt " + c.path("id").asString();
        }
        for (ObjectNode r : repo.rueckrufeVon(k.kundenId())) {
            if ("OFFEN".equals(r.path("status").asString()) || r.path("datum").asString("").compareTo(grenze) >= 0) return "Rückruf " + r.path("id").asString();
        }
        for (ObjectNode v : repo.servicevorgaengeVon(k.kundenId())) {
            if (!"ABGESCHLOSSEN".equals(v.path("status").asString()) || v.path("geaendert").asString("").compareTo(grenze) >= 0) {
                return "Vorgang " + v.path("nummer").asString(v.path("id").asString());
            }
        }
        for (ObjectNode h : repo.hinweise(k.kundenId())) {
            if (!h.path("wiedervorlage").asString("").isEmpty() && !h.path("erledigt").asBoolean(false)) return "Wiedervorlage";
        }
        return null;
    }

    /**
     * Verlaufsdaten einer Person in der Sicht der Rolle (für die KI-Zusammenfassung): Vorgänge im Fachsystem, Beschwerden und
     * Kontaktverlauf, ohne Revisionseintrag für eine Ansicht.
     */
    public ObjectNode verlaufsdaten(String kundenId, Benutzer b) {
        Kunde k = kunde(kundenId);
        boolean leistung = Kundenregeln.leistungsbezug(b);
        ObjectNode o = json.createObjectNode();
        o.put("kundenId", k.kundenId());
        o.putObject("rechte").put("leistungsbezug", leistung);
        List<ObjectNode> vorgangsliste = k.konto() == null ? List.of() : vorgaenge.vonBenutzer(k.konto().id);
        o.set("vorgaenge", vorgangsuebersicht(vorgangsliste, leistung));
        o.set("beschwerden", json.valueToTree(vorgangsliste.stream().filter(v -> Kundenregeln.BESCHWERDEN.contains(v.path("typ").asString()))
                .map(v -> vorgang(v, leistung)).toList()));
        o.set("kontaktverlauf", kontaktverlauf(k, vorgangsliste, leistung));
        return o;
    }

    /** Stammdaten, Versicherungsstatus und Familie aus dem Bestand – oder der letzte Abgleich, gekennzeichnet als nicht aktuell. */
    private void bestandsteil(ObjectNode o, Kunde k) {
        ObjectNode b = o.putObject("bestand");
        if (k.lead() != null) {
            // Interessenten stehen nicht im Bestand, sondern im Vertrieb (VitaSale) – immer aktuell
            b.put("quelle", "VERTRIEB").put("aktuell", true).put("stand", zeit.jetztIso());
            o.set("stammdaten", stammdatenInteressent(k.lead()));
            o.set("versicherung", json.createObjectNode().put("status", "INTERESSENT").put("statusText", "Interessent – noch kein Mitglied")
                    .put("leadNummer", k.lead().path("nummer").asString()).put("leadStatus", k.lead().path("status").asString()));
            o.set("familie", json.createArrayNode());
            return;
        }
        b.put("quelle", "BESTAND");
        if (bestandErreichbar()) {
            ObjectNode daten = json.createObjectNode();
            daten.set("stammdaten", stammdatenAusBestand(k));
            daten.set("versicherung", versicherungAusBestand(k));
            daten.set("familie", familienbeziehungen(k));
            String jetzt = zeit.jetztIso();
            repo.abgleichSpeichern(k.kundenId(), jetzt, daten);
            b.put("erreichbar", true).put("aktuell", true).put("stand", jetzt);
            o.setAll(daten);
            return;
        }
        b.put("erreichbar", false).put("aktuell", false);
        Optional<KundenRepository.Abgleich> a = repo.abgleich(k.kundenId());
        if (a.isPresent()) {
            b.put("stand", a.get().stand());
            o.setAll(a.get().daten());
        } else {
            b.putNull("stand");
            o.putNull("stammdaten");
            o.putNull("versicherung");
            o.set("familie", json.createArrayNode());
        }
    }

    private ObjectNode stammdatenAusBestand(Kunde k) {
        ObjectNode s = json.createObjectNode();
        if (k.konto() != null) {
            Benutzer x = k.konto();
            s.put("anrede", x.profilText("anrede")).put("vorname", x.vorname).put("nachname", x.nachname).put("geburtsdatum", String.valueOf(x.geburtsdatum));
            s.set("adresse", x.profil.path("adresse").isObject() ? x.profil.path("adresse") : json.nullNode());
            s.put("telefon", x.profilText("telefon")).put("mobil", x.profilText("mobil")).put("email", x.email);
            s.put("sprache", x.profil.path("sprache").asString("de"));
            s.set("kanaele", kanaele(x.profil.path("kommunikation")));
            s.put("onlineKonto", true).put("kontoStatus", x.gesperrt ? "GESPERRT" : x.konto);
        } else if (k.stammsatz() != null) {
            JsonNode d = k.stammsatz();
            s.put("anrede", d.path("anrede").asString(null)).put("vorname", d.path("vorname").asString("")).put("nachname", d.path("nachname").asString(""))
                    .put("geburtsdatum", d.path("geburtsdatum").asString(""));
            s.set("adresse", d.path("adresse").isObject() ? d.path("adresse") : json.nullNode());
            s.put("telefon", d.path("telefon").asString(null)).putNull("mobil").put("email", d.path("email").asString(null)).put("sprache", "de");
            s.set("kanaele", kanaele(json.createObjectNode().put("post", true)));
            s.put("onlineKonto", false).putNull("kontoStatus");
        } else {
            JsonNode f = k.familienmitglied();
            s.putNull("anrede").put("vorname", f.path("vorname").asString("")).put("nachname", f.path("nachname").asString(""))
                    .put("geburtsdatum", f.path("geburtsdatum").asString(""));
            Optional<Benutzer> haupt = benutzer.nachId(f.path("hauptversicherterId").asString());
            s.set("adresse", haupt.map(h -> h.profil.path("adresse")).filter(JsonNode::isObject).orElse(json.nullNode()));
            s.putNull("telefon").putNull("mobil").putNull("email").put("sprache", "de");
            s.set("kanaele", kanaele(json.createObjectNode().put("post", true)));
            s.put("onlineKonto", false).putNull("kontoStatus");
            s.put("hinweis", "Familienversicherte erhalten Post über die Anschrift der bzw. des Hauptversicherten.");
        }
        return s;
    }

    private ObjectNode kanaele(JsonNode kommunikation) {
        return json.createObjectNode().put("email", kommunikation.path("email").asBoolean(false)).put("post", kommunikation.path("post").asBoolean(false))
                .put("sms", kommunikation.path("sms").asBoolean(false));
    }

    private ObjectNode stammdatenInteressent(JsonNode l) {
        ObjectNode s = json.createObjectNode();
        s.putNull("anrede").put("vorname", l.path("vorname").asString("")).put("nachname", l.path("nachname").asString(""))
                .put("geburtsdatum", l.path("geburtsdatum").asString(null));
        ObjectNode a = json.createObjectNode().put("plz", l.path("plz").asString("")).put("ort", l.path("ort").asString(""));
        s.set("adresse", a);
        s.put("telefon", l.path("telefon").asString(null)).putNull("mobil").put("email", l.path("email").asString(null)).put("sprache", "de");
        s.set("kanaele", json.createObjectNode().put("email", !l.path("email").asString("").isEmpty()).put("post", false).put("sms", false));
        s.put("onlineKonto", false).putNull("kontoStatus");
        return s;
    }

    private ObjectNode versicherungAusBestand(Kunde k) {
        ObjectNode v = json.createObjectNode();
        v.put("versichertennummer", k.versichertennummer());
        if (k.konto() != null) {
            ObjectNode st = versicherungsstatus.fuer(k.konto());
            v.put("status", st.path("status").asString());
            v.set("mitgliedSeit", st.path("mitgliedSeit"));
            v.set("mitgliedBis", st.path("mitgliedBis"));
            String art = k.konto().profilText("versicherungsart");
            v.put("versicherungsart", art == null ? "PFLICHT" : art);
            v.put("versicherungsartText", Versicherungsstatus.VERSICHERUNGSARTEN.getOrDefault(art == null ? "PFLICHT" : art, art));
            v.set("tarifName", st.path("tarifName"));
            v.set("beschaeftigung", st.path("beschaeftigung"));
            v.put("organisationseinheit", organisationseinheit(k.konto().profil.path("adresse").path("plz").asString("")));
            v.set("kuendigungVorgang", st.path("kuendigungVorgang"));
        } else if (k.stammsatz() != null) {
            JsonNode d = k.stammsatz();
            v.put("status", "AKTIV");
            v.put("mitgliedSeit", d.path("mitgliedSeit").asString(null)).putNull("mitgliedBis");
            String art = d.path("versicherungsart").asString("PFLICHT");
            v.put("versicherungsart", art).put("versicherungsartText", Versicherungsstatus.VERSICHERUNGSARTEN.getOrDefault(art, art));
            v.put("tarifName", Versicherungsstatus.TARIFE.getOrDefault(d.path("tarif").asString("BASIS"), Versicherungsstatus.TARIFE.get("BASIS"))[0]);
            v.put("beschaeftigung", d.path("beschaeftigung").asString(null));
            v.put("organisationseinheit", organisationseinheit(d.path("adresse").path("plz").asString("")));
            v.put("hinweis", "Kein Online-Konto: Mitgliedschaft nur im Bestand.");
        } else {
            JsonNode f = k.familienmitglied();
            v.put("status", f.path("status").asString(""));
            v.put("mitgliedSeit", f.path("beginn").asString(f.path("beantragtAm").asString(null)));
            v.put("mitgliedBis", f.path("ende").asString(null));
            v.put("versicherungsart", "FAMILIE").put("versicherungsartText", "Familienversicherung (§ 10 SGB V)");
            Optional<Benutzer> haupt = benutzer.nachId(f.path("hauptversicherterId").asString());
            haupt.ifPresent(h -> {
                v.putObject("hauptversichert").put("name", h.vollerName()).put("kundenId", Kundenregeln.kundenId(h.versichertennummer));
                v.put("organisationseinheit", organisationseinheit(h.profil.path("adresse").path("plz").asString("")));
            });
        }
        return v;
    }

    /** Zuständige Geschäftsstelle nach der Postleitzahl (Vereinfachung: Leitregion der PLZ). */
    static String organisationseinheit(String plz) {
        if (plz == null || plz.isEmpty()) return "Geschäftsstelle Berlin (Zentrale)";
        return switch (plz.charAt(0)) {
            case '0', '1' -> "Geschäftsstelle Berlin";
            case '2' -> "Geschäftsstelle Hamburg";
            case '3' -> "Geschäftsstelle Hannover";
            case '4', '5' -> "Geschäftsstelle Köln";
            case '6' -> "Geschäftsstelle Frankfurt am Main";
            case '7' -> "Geschäftsstelle Stuttgart";
            case '8', '9' -> "Geschäftsstelle München";
            default -> "Geschäftsstelle Berlin (Zentrale)";
        };
    }

    private ArrayNode familienbeziehungen(Kunde k) {
        ArrayNode a = json.createArrayNode();
        if (k.konto() != null) {
            for (ObjectNode f : familie.alle(k.konto().id)) {
                ObjectNode e = a.addObject().put("name", f.path("vorname").asString("") + " " + f.path("nachname").asString(""))
                        .put("beziehung", f.path("beziehung").asString("")).put("status", f.path("status").asString(""))
                        .put("geburtsdatum", f.path("geburtsdatum").asString(""));
                String vnr = f.path("versichertennummer").asString("");
                if (!vnr.isEmpty()) e.put("versichertennummer", vnr).put("kundenId", Kundenregeln.kundenId(vnr));
            }
        } else if (k.familienmitglied() != null) {
            benutzer.nachId(k.familienmitglied().path("hauptversicherterId").asString()).ifPresent(h -> a.addObject().put("name", h.vollerName())
                    .put("beziehung", "HAUPTVERSICHERT").put("status", "AKTIV").put("geburtsdatum", String.valueOf(h.geburtsdatum))
                    .put("versichertennummer", h.versichertennummer).put("kundenId", Kundenregeln.kundenId(h.versichertennummer)));
        }
        return a;
    }

    // ------------------------------------------------------------------ Vorgänge und Kontakte

    private String typText(String typ) {
        String t = Fachwerte.VORGANG_TYP_TEXT.get(typ);
        if (t != null) return t;
        return formulare.formular(typ).map(f -> f.path("kurz").asString(f.path("titel").asString(typ))).orElse(typ);
    }

    private ObjectNode vorgang(JsonNode v, boolean leistung) {
        String typ = v.path("typ").asString();
        boolean geschuetzt = Kundenregeln.leistungsbezogen(typ) && !leistung;
        ObjectNode o = json.createObjectNode();
        o.put("id", v.path("id").asString()).put("nummer", v.path("vorgangsnummer").asString(""));
        o.put("typ", geschuetzt ? "LEISTUNG" : typ).put("typText", geschuetzt ? "Leistungsvorgang" : typText(typ));
        if (geschuetzt) o.putNull("titel");
        else o.put("titel", v.path("titel").asString(""));
        o.put("status", v.path("status").asString()).put("statusText", Vorgaenge.statusText(v.path("status").asString()));
        o.put("offen", Vorgaenge.offen(v)).put("geschuetzt", geschuetzt);
        o.put("erstelltAm", v.path("erstelltAm").asString("")).put("geaendertAm", v.path("geaendertAm").asString(""));
        String frist = v.path("rueckfrageFrist").asString(v.path("fristBis").asString(""));
        if (!frist.isEmpty() && Vorgaenge.offen(v)) o.put("frist", frist);
        if (v.hasNonNull("bearbeiterId")) benutzer.nachId(v.path("bearbeiterId").asString()).ifPresent(x -> o.put("bearbeiter", x.vollerName()));
        if (!v.path("zustaendig").asString("").isEmpty()) o.put("team", v.path("zustaendig").asString());
        return o;
    }

    private ObjectNode vorgangsuebersicht(List<ObjectNode> liste, boolean leistung) {
        ObjectNode o = json.createObjectNode();
        List<ObjectNode> sortiert = liste.stream().filter(v -> !"ENTWURF".equals(v.path("status").asString()))
                .sorted(Comparator.comparing((ObjectNode v) -> v.path("geaendertAm").asString(v.path("erstelltAm").asString(""))).reversed()).toList();
        o.set("offen", json.valueToTree(sortiert.stream().filter(Vorgaenge::offen).map(v -> vorgang(v, leistung)).toList()));
        o.set("abgeschlossen", json.valueToTree(sortiert.stream().filter(v -> !Vorgaenge.offen(v)).map(v -> vorgang(v, leistung)).toList()));
        return o;
    }

    /** Kontaktchronologie über alle Kanäle, neueste zuerst. Inhalte mit Leistungsbezug nur für die Kundenberatung. */
    private ArrayNode kontaktverlauf(Kunde k, List<ObjectNode> vorgangsliste, boolean leistung) {
        List<ObjectNode> l = new ArrayList<>();
        if (k.konto() != null) {
            String id = k.konto().id;
            for (ObjectNode n : nachrichten.ohnePapierkorb(id)) {
                boolean geschuetzt = Kundenregeln.nachrichtLeistungsbezogen(n) && !leistung;
                boolean vomKunden = "GESENDET".equals(n.path("ordner").asString());
                ObjectNode e = kontakt(n.path("datum").asString(""), "APP", vomKunden ? "EIN" : "AUS",
                        geschuetzt ? "Nachricht zu Leistungen" : n.path("betreff").asString(""), "Postfach");
                if (leistung) e.put("text", n.path("text").asString(""));
                if (!n.path("vorgangId").asString("").isEmpty()) e.put("vorgangId", n.path("vorgangId").asString());
                e.put("geschuetzt", geschuetzt);
                l.add(e);
            }
            for (Postausgang.AusgehendeNachricht a : postausgang.an(id, 200)) {
                ObjectNode e = kontakt(a.zeitpunkt(), a.kanal(), "AUS", a.betreff() == null || a.betreff().isEmpty() ? "SMS" : a.betreff(), "Versand");
                if (leistung) e.put("text", a.text());
                l.add(e);
            }
            for (ObjectNode t : angebote.termine(id)) {
                String kanal = "FILIALE".equals(t.path("kanal").asString()) ? "FILIALE" : "TELEFON";
                String status = t.path("status").asString("");
                ObjectNode e = kontakt(t.path("datum").asString("") + "T" + t.path("uhrzeit").asString("00:00") + ":00", kanal, "BERATUNG",
                        (leistung ? "Beratung: " + t.path("thema").asString("") : "Beratungstermin") + " (" + terminstatus(status) + ")", "Terminbuchung");
                e.put("terminStatus", status);
                l.add(e);
            }
            for (ObjectNode v : vorgangsliste) {
                if ("ENTWURF".equals(v.path("status").asString())) continue;
                ObjectNode d = vorgang(v, leistung);
                l.add(kontakt(v.path("erstelltAm").asString(""), "ONLINE", "EIN", "Eingang: " + d.path("typText").asString()
                        + (d.path("titel").isNull() || d.path("titel").asString("").isEmpty() ? "" : " – " + d.path("titel").asString())
                        + " (" + d.path("nummer").asString() + ")", "Vorgang").put("vorgangId", v.path("id").asString()));
            }
        }
        if (k.lead() != null) {
            for (JsonNode h : trichter.historie(k.lead().path("id").asString())) {
                String art = h.path("art").asString("");
                if (!List.of("KONTAKT", "ANGELEGT", "EINLADUNG", "STATUS").contains(art)) continue;
                l.add(kontakt(h.path("zeitpunkt").asString(""), h.path("kanal").asString("KONTAKT".equals(art) ? "TELEFON" : "VERTRIEB"),
                        "KONTAKT".equals(art) ? "KONTAKT" : "INTERN", h.path("text").asString(art), "Vertrieb"));
            }
        }
        for (ObjectNode c : repo.kontakteVon(k.kundenId())) {
            // Versand an Personen mit Online-Konto steht schon über Postfach bzw. Postausgang im Verlauf
            if (c.path("versand").asBoolean(false) && k.konto() != null) continue;
            if (Kontaktregeln.WARTEND.equals(c.path("status").asString())) continue;
            boolean geschuetzt = Kontaktregeln.leistungsbezogen(c) && !leistung;
            ObjectNode e = kontakt(c.path("eingang").asString(""), c.path("kanal").asString(""), c.path("richtung").asString("EIN"),
                    geschuetzt ? Kontaktregeln.GESCHUETZT : c.path("betreff").asString(""), "Kontaktcenter");
            e.put("kontaktId", c.path("id").asString());
            e.put("status", c.path("status").asString(""));
            if (!c.path("vorgangNummer").asString("").isEmpty()) e.put("vorgangNummer", c.path("vorgangNummer").asString());
            if (leistung && !c.path("inhalt").asString("").isEmpty()) e.put("text", c.path("inhalt").asString());
            e.put("geschuetzt", geschuetzt);
            l.add(e);
        }
        l.sort(Comparator.comparing((ObjectNode e) -> e.path("zeitpunkt").asString("")).reversed());
        return json.valueToTree(l);
    }

    private static String terminstatus(String s) {
        return switch (s) {
            case "GEBUCHT" -> "gebucht";
            case "DURCHGEFUEHRT" -> "durchgeführt";
            case "STORNIERT" -> "storniert";
            default -> s.toLowerCase(java.util.Locale.ROOT);
        };
    }

    private ObjectNode kontakt(String zeitpunkt, String kanal, String richtung, String betreff, String quelle) {
        return json.createObjectNode().put("zeitpunkt", zeitpunkt).put("kanal", kanal).put("richtung", richtung).put("betreff", betreff).put("quelle", quelle);
    }

    /** Relevante Dokumente (nur Angaben, keine Inhalte): Bescheinigungen, Anhänge der Vorgänge und des Postfachs. */
    private ArrayNode dokumentliste(Kunde k, List<ObjectNode> vorgangsliste, boolean leistung) {
        List<ObjectNode> l = new ArrayList<>();
        if (k.konto() == null) return json.createArrayNode();
        for (ObjectNode d : dokumente.vonBenutzer(k.konto().id)) {
            l.add(json.createObjectNode().put("ref", "dok:" + d.path("id").asString("")).put("name", d.path("bezeichnung").asString(d.path("dateiname").asString("Dokument")))
                    .put("datum", d.path("angefordertAm").asString(d.path("erstelltAm").asString(""))).put("herkunft", "Bescheinigung"));
        }
        for (ObjectNode v : vorgangsliste) {
            boolean geschuetzt = Kundenregeln.leistungsbezogen(v.path("typ").asString()) && !leistung;
            if (geschuetzt) continue;
            int i = 0;
            for (JsonNode a : v.path("anhaenge")) {
                l.add(json.createObjectNode().put("ref", "vor:" + v.path("id").asString("") + ":" + i++).put("name", a.path("name").asString("")).put("datum", a.path("hochgeladenAm").asString(v.path("erstelltAm").asString("")))
                        .put("herkunft", "Vorgang " + v.path("vorgangsnummer").asString("")));
            }
        }
        for (ObjectNode n : nachrichten.ohnePapierkorb(k.konto().id)) {
            if (Kundenregeln.nachrichtLeistungsbezogen(n) && !leistung) continue;
            int i = 0;
            for (JsonNode a : n.path("anhaenge")) {
                l.add(json.createObjectNode().put("ref", "msg:" + n.path("id").asString("") + ":" + i++).put("name", a.path("name").asString("")).put("datum", n.path("datum").asString(""))
                        .put("herkunft", "Postfach: " + n.path("betreff").asString("")));
            }
        }
        l.sort(Comparator.comparing((ObjectNode e) -> e.path("datum").asString("")).reversed());
        return json.valueToTree(l);
    }

    private ArrayNode einwilligungsliste(String benutzerId) {
        ArrayNode a = json.createArrayNode();
        for (Map<String, Object> e : einwilligungen.uebersicht(benutzerId)) {
            ObjectNode o = a.addObject();
            o.put("code", (String) e.get("code")).put("titel", (String) e.get("titel")).put("erteilt", (Boolean) e.get("erteilt"));
            o.set("zeitpunkt", json.valueToTree(e.get("zeitpunkt")));
            o.put("widerrufErfassbar", Boolean.TRUE.equals(e.get("erteilt")) && Einwilligungen.WERBLICH.contains((String) e.get("code")));
            JsonNode historie = json.valueToTree(e.get("historie"));
            o.set("letzteAenderung", historie.isArray() && !historie.isEmpty() ? historie.get(historie.size() - 1) : json.nullNode());
        }
        return a;
    }

    private ObjectNode praeferenzen(Kunde k) {
        ObjectNode p = json.createObjectNode();
        if (k.konto() != null) {
            JsonNode kom = k.konto().profil.path("kommunikation");
            p.put("newsletter", kom.path("newsletter").asBoolean(false)).put("erinnerungVorsorge", kom.path("erinnerungVorsorge").asBoolean(false));
            JsonNode ben = k.konto().profil.path("benachrichtigungen");
            p.put("benachrichtigungEmail", ben.path("email").asBoolean(true)).put("benachrichtigungSms", ben.path("sms").asBoolean(false));
        } else if (k.lead() != null) {
            p.put("kontaktErlaubt", "JA".equals(k.lead().path("einwilligung").asString()));
            p.put("einwilligungNachweis", k.lead().path("einwilligungNachweis").asString(null));
        }
        if (k.kundenId().startsWith(Kundenregeln.VERSICHERTE) && !"FAMILIENVERSICHERT".equals(k.art())) {
            // Widerspruch gegen allgemeine Informationen (Marketing, Modul 5); Werbung nur mit Einwilligung (siehe Einwilligungen)
            p.put("informationswiderspruch", marketing.widerspruch(k.kundenId()));
        }
        return p;
    }

    /** Bonusprogramm: Teilnahme für alle; Punkte nur für die Kundenberatung und nur mit Einwilligung in die Datenverarbeitung. */
    private ObjectNode bonus(Benutzer x, boolean leistung) {
        ObjectNode o = json.createObjectNode();
        String seit = x.profilText("bonusTeilnahmeSeit");
        o.put("teilnahme", seit != null && !seit.isEmpty());
        o.put("seit", seit);
        if (leistung && seit != null && einwilligungen.erteilt(x.id, "BONUS_DATEN")) o.put("punkteJahr", angebote.bonuspunkte(x.id, zeit.jetztLokal().getYear()));
        return o;
    }

    /** Zugeordnete Kampagnen: Herkunft aus dem Vertrieb (Lead) bis zur Mitgliedschaft und die Kampagnenhistorie des Marketings. */
    private ArrayNode kampagnen(Kunde k) {
        ArrayNode a = json.createArrayNode();
        List<ObjectNode> leads = k.lead() != null ? List.of(k.lead())
                : k.versichertennummer() == null ? List.of()
                : trichter.alleLeads().stream().filter(l -> k.versichertennummer().equals(l.path("versichertennummer").asString(""))).toList();
        for (ObjectNode l : leads) {
            ObjectNode o = a.addObject();
            o.put("art", "VERTRIEB").put("bezeichnung", "Lead " + l.path("nummer").asString("")).put("quelle", l.path("quelle").asString(""))
                    .put("kanal", l.path("kanal").asString("")).put("herkunft", l.path("herkunft").asString("")).put("status", l.path("status").asString(""))
                    .put("seit", l.path("erstelltAm").asString(""));
        }
        List<String> ids = new java.util.ArrayList<>(List.of(k.kundenId()));
        for (ObjectNode l : leads) ids.add(Kundenregeln.interessentId(l.path("id").asString()));
        for (String id : new java.util.LinkedHashSet<>(ids)) {
            for (ObjectNode m : marketing.historie(id)) {
                ObjectNode o = a.addObject();
                o.put("art", "MARKETING");
                o.setAll(m);
            }
        }
        return a;
    }

    private ArrayNode ansprechpartner(Kunde k, List<ObjectNode> vorgangsliste) {
        ArrayNode a = json.createArrayNode();
        java.util.Set<String> schon = new java.util.HashSet<>();
        if (k.konto() != null) {
            String id = k.konto().profilText("kundenberaterId");
            if (id != null) benutzer.nachId(id).ifPresent(x -> {
                schon.add(x.id);
                a.addObject().put("rolle", "Persönliche Ansprechperson").put("name", x.vollerName()).put("team", x.profilText("team"));
            });
        }
        for (ObjectNode v : vorgangsliste) {
            if (!Vorgaenge.offen(v) || !v.hasNonNull("bearbeiterId")) continue;
            benutzer.nachId(v.path("bearbeiterId").asString()).filter(x -> schon.add(x.id)).ifPresent(x ->
                    a.addObject().put("rolle", "Bearbeitung offener Vorgänge").put("name", x.vollerName()).put("team", x.profilText("team")));
        }
        ObjectNode lead = k.lead();
        if (lead == null && k.versichertennummer() != null) {
            lead = trichter.alleLeads().stream().filter(l -> k.versichertennummer().equals(l.path("versichertennummer").asString(""))).findFirst().orElse(null);
        }
        if (lead != null && !lead.path("zustaendigId").asString("").isEmpty()) {
            benutzer.nachId(lead.path("zustaendigId").asString()).ifPresent(x ->
                    a.addObject().put("rolle", "Vertrieb").put("name", x.vollerName()).put("team", "VitaSale"));
        }
        return a;
    }

    /** Zugeordnete Aufgaben: offene Wiedervorlagen aus Hinweisen und anstehende Beratungstermine. */
    private ArrayNode aufgaben(Kunde k, List<ObjectNode> hinweise, Benutzer aktuell) {
        List<ObjectNode> l = new ArrayList<>();
        String heute = zeit.jetztLokal().toLocalDate().toString();
        for (ObjectNode h : hinweise) {
            if (h.path("wiedervorlage").asString("").isEmpty() || JsWerte.wahr(h.path("erledigt"))) continue;
            l.add(json.createObjectNode().put("art", "WIEDERVORLAGE").put("datum", h.path("wiedervorlage").asString()).put("text", h.path("text").asString())
                    .put("zustaendig", h.path("zustaendig").asString("")).put("hinweisId", h.path("id").asString())
                    .put("ueberfaellig", h.path("wiedervorlage").asString().compareTo(heute) < 0));
        }
        if (k.konto() != null) {
            for (ObjectNode t : angebote.termine(k.konto().id)) {
                if (!"GEBUCHT".equals(t.path("status").asString()) || t.path("datum").asString("").compareTo(heute) < 0) continue;
                l.add(json.createObjectNode().put("art", "TERMIN").put("datum", t.path("datum").asString()).put("text", "Beratungstermin "
                        + ("FILIALE".equals(t.path("kanal").asString()) ? "in der Geschäftsstelle" : "am Telefon") + " um " + t.path("uhrzeit").asString(""))
                        .put("zustaendig", "Kundenberatung").put("ueberfaellig", false));
            }
        }
        boolean leistung = Kundenregeln.leistungsbezug(aktuell);
        for (ObjectNode r : repo.rueckrufeVon(k.kundenId())) {
            if (!Kontaktregeln.RUECKRUF_OFFEN.equals(r.path("status").asString())) continue;
            boolean geschuetzt = Kontaktregeln.leistungsbezogen(r) && !leistung;
            l.add(json.createObjectNode().put("art", "RUECKRUF").put("datum", r.path("datum").asString())
                    .put("text", "Rückruf " + r.path("von").asString("") + "–" + r.path("bis").asString("") + " Uhr unter " + r.path("telefon").asString("")
                            + (geschuetzt ? "" : r.path("notiz").asString("").isEmpty() ? "" : ": " + r.path("notiz").asString()))
                    .put("zustaendig", r.path("zustaendig").asString("")).put("rueckrufId", r.path("id").asString())
                    .put("ueberfaellig", r.path("datum").asString().compareTo(heute) < 0));
        }
        l.sort(Comparator.comparing((ObjectNode e) -> e.path("datum").asString("")));
        return json.valueToTree(l);
    }

    // ------------------------------------------------------------------ Für das Kontaktcenter

    /** Angaben zur Person hinter einer Kunden-ID, soweit das Kontaktcenter sie für Zuordnung, Identifikation und Versand braucht. */
    record Person(String kundenId, String art, String name, Benutzer konto, String email, String telefon, String mobil, String geburtsdatum,
                  String plz, String anschrift, String versichertennummer, String anrede) {
    }

    /** Die Person zu einer Kunden-ID – oder 404. */
    Person person(String kundenId) {
        Kunde k = kunde(kundenId);
        if (k.konto() != null) {
            Benutzer x = k.konto();
            JsonNode a = x.profil.path("adresse");
            return new Person(k.kundenId(), k.art(), x.vorname + " " + x.nachname, x, x.email, x.profilText("telefon"), x.profilText("mobil"),
                    String.valueOf(x.geburtsdatum), a.path("plz").asString(null), anschrift(x.vorname + " " + x.nachname, a), x.versichertennummer, Postfach.anrede(x));
        }
        if (k.stammsatz() != null) {
            ObjectNode d = k.stammsatz();
            String name = d.path("vorname").asString("") + " " + d.path("nachname").asString("");
            String an = d.path("anrede").asString("");
            String anrede = "FRAU".equals(an) ? "Sehr geehrte Frau " + d.path("nachname").asString("") : "HERR".equals(an) ? "Sehr geehrter Herr " + d.path("nachname").asString("") : "Guten Tag " + name;
            return new Person(k.kundenId(), k.art(), name, null, d.path("email").asString(null), d.path("telefon").asString(null), d.path("mobil").asString(null),
                    d.path("geburtsdatum").asString(null), d.path("adresse").path("plz").asString(null), anschrift(name, d.path("adresse")), k.versichertennummer(), anrede);
        }
        if (k.familienmitglied() != null) {
            ObjectNode f = k.familienmitglied();
            String name = f.path("vorname").asString("") + " " + f.path("nachname").asString("");
            return new Person(k.kundenId(), k.art(), name, null, null, null, null, f.path("geburtsdatum").asString(null), null, null, k.versichertennummer(), "Guten Tag " + name);
        }
        ObjectNode ld = k.lead();
        String name = ld.path("vorname").asString("") + " " + ld.path("nachname").asString("");
        return new Person(k.kundenId(), k.art(), name, null, ld.path("email").asString(null), ld.path("telefon").asString(null), null,
                ld.path("geburtsdatum").asString(null), ld.path("plz").asString(null), null, null, "Guten Tag " + name);
    }

    private static String anschrift(String name, JsonNode a) {
        if (!a.isObject() || a.path("plz").asString("").isEmpty()) return null;
        return name + ", " + (a.path("strasse").asString("") + " " + a.path("hausnummer").asString("")).strip() + ", " + a.path("plz").asString("") + " " + a.path("ort").asString("");
    }

    /**
     * Mögliche Personen zu einem eingehenden Kontakt: gleiche E-Mail-Adresse, gleiche Telefonnummer (alle Ziffern) oder
     * Versichertennummer. Jeder Treffer nennt das passende Merkmal.
     */
    List<Map<String, Object>> kandidaten(String email, String telefon, List<String> versichertennummern) {
        String z = Kundenregeln.telefonZiffern(telefon);
        String mail = email == null ? "" : email.strip();
        Map<String, Map<String, Object>> m = new LinkedHashMap<>();
        for (Treffer t : bestandUndInteressenten()) {
            String merkmal = null;
            if (t.versichertennummer() != null && versichertennummern.contains(t.versichertennummer())) merkmal = "VERSICHERTENNUMMER";
            else if (!mail.isEmpty() && t.email() != null && t.email().equalsIgnoreCase(mail)) merkmal = "EMAIL";
            else if (z.length() >= Kundenregeln.MIN_TELEFONZIFFERN && t.telefone().contains(z)) merkmal = "TELEFON";
            if (merkmal == null || m.containsKey(t.kundenId())) continue;
            Map<String, Object> a = t.anzeige();
            a.put("merkmal", merkmal);
            m.put(t.kundenId(), a);
        }
        return new ArrayList<>(m.values());
    }

    /** Dokumente der Person in der Sicht der Rolle, je mit Referenz (für die Zuordnung zu CRM-Vorgängen). */
    List<ObjectNode> dokumenteVon(String kundenId, boolean leistung) {
        Kunde k = kunde(kundenId);
        List<ObjectNode> l = new ArrayList<>();
        dokumentliste(k, k.konto() == null ? List.of() : vorgaenge.vonBenutzer(k.konto().id), leistung).forEach(d -> l.add((ObjectNode) d));
        return l;
    }

    /** Portal-Anträge der Person (ohne Entwürfe) in der Sicht der Rolle – für CRM-Vorgänge die „Fachvorgänge“. */
    List<ObjectNode> vorgaengeVon(String kundenId, boolean leistung) {
        Kunde k = kunde(kundenId);
        if (k.konto() == null) return List.of();
        return vorgaenge.vonBenutzer(k.konto().id).stream().filter(v -> !"ENTWURF".equals(v.path("status").asString())).map(v -> vorgang(v, leistung)).toList();
    }

    // ------------------------------------------------------------------ Änderungen

    private Benutzer konto(Kunde k) {
        if (k.konto() == null) {
            throw new ApiFehler(409, "Ohne Online-Konto werden Kontaktdaten direkt im Bestand gepflegt.", null, "KEIN_KONTO");
        }
        if (!bestandErreichbar()) {
            throw new ApiFehler(503, "Das Bestandssystem ist derzeit nicht erreichbar. Änderungen sind erst danach möglich.", null, "BESTAND_NICHT_ERREICHBAR");
        }
        return k.konto();
    }

    private static String anzeigeRolle(Benutzer b) {
        return Benutzer.SERVICECENTER.equals(b.rolle) ? "Servicecenter VitaPlus" : Benutzer.TEAMLEITER.equals(b.rolle) ? "Kundenservice VitaPlus" : "Kundenberatung VitaPlus";
    }

    private static String anlass(JsonNode d) {
        String a = d.path("anlass").isString() ? d.path("anlass").asString().strip() : "";
        if (a.isEmpty()) throw new ApiFehler(400, "Bitte geben Sie an, wie die Änderung mitgeteilt wurde.", "anlass");
        if (a.length() > 200) throw new ApiFehler(400, "Der Anlass darf höchstens 200 Zeichen lang sein.", "anlass");
        return a;
    }

    /**
     * Kontaktdaten und Kommunikationswege ändern (Telefon, Mobil, Sprache, Kanäle). Jede Änderung steht in der Änderungshistorie der
     * versicherten Person und im Revisionsprotokoll; bei geänderten Telefonnummern erhält sie zusätzlich eine Nachricht.
     */
    @Transactional
    public ObjectNode kontaktAendern(String kundenId, JsonNode eingabe, Benutzer b) {
        Kunde k = kunde(kundenId);
        Benutzer x = konto(k);
        JsonNode d = eingabe == null ? json.createObjectNode() : eingabe;
        String anlass = anlass(d);
        List<String[]> geaendert = new ArrayList<>();
        for (String feld : List.of("telefon", "mobil")) {
            if (!d.has(feld)) continue;
            String neu = d.path(feld).isNull() ? "" : JsWerte.text(d.path(feld)).strip();
            if (!Kundenregeln.telefonGueltig(neu)) throw new ApiFehler(400, "Bitte prüfen Sie die " + ("telefon".equals(feld) ? "Telefonnummer." : "Mobilnummer."), feld);
            String alt = Objects.toString(x.profilText(feld), "");
            if (alt.equals(neu)) continue;
            if (neu.isEmpty()) x.profil.remove(feld);
            else x.profil.put(feld, neu);
            geaendert.add(new String[]{"telefon".equals(feld) ? "Telefon" : "Mobilnummer", alt.isEmpty() ? "–" : alt, neu.isEmpty() ? "–" : neu, feld});
        }
        if (d.has("sprache")) {
            String neu = JsWerte.text(d.path("sprache"));
            if (!List.of("de", "en").contains(neu)) throw new ApiFehler(400, "Sprache wird nicht unterstützt.", "sprache");
            String alt = x.profil.path("sprache").asString("de");
            if (!alt.equals(neu)) {
                x.profil.put("sprache", neu);
                geaendert.add(new String[]{"Sprache", sprache(alt), sprache(neu), "sprache"});
            }
        }
        if (d.path("kanaele").isObject()) {
            ObjectNode kom = x.profil.path("kommunikation").isObject() ? (ObjectNode) x.profil.path("kommunikation") : x.profil.putObject("kommunikation");
            for (String kanal : List.of("email", "post", "sms")) {
                if (!d.path("kanaele").has(kanal)) continue;
                boolean neu = JsWerte.wahr(d.path("kanaele").path(kanal));
                boolean alt = kom.path(kanal).asBoolean(false);
                if (alt == neu) continue;
                if (neu && "sms".equals(kanal) && x.profilText("mobil") == null) {
                    throw new ApiFehler(400, "Für SMS braucht es eine Mobilnummer.", "sms");
                }
                kom.put(kanal, neu);
                geaendert.add(new String[]{"Kontaktweg " + kanalText(kanal), alt ? "ja" : "nein", neu ? "ja" : "nein", "kanal-" + kanal});
            }
            if (!kom.path("email").asBoolean(false) && !kom.path("post").asBoolean(false) && !kom.path("sms").asBoolean(false)) {
                throw new ApiFehler(400, "Mindestens ein Kontaktweg muss erhalten bleiben.", "kanaele");
            }
        }
        if (geaendert.isEmpty()) throw new ApiFehler(400, "Es wurde nichts geändert.", null, "KEINE_AENDERUNG");
        benutzer.speichern(x);
        ArrayNode felder = json.createArrayNode();
        for (String[] g : geaendert) {
            aenderungen.eintragen(x.id, g[0], g[1], g[2], anzeigeRolle(b));
            felder.addObject().put("feld", g[3]).put("alt", g[1]).put("neu", g[2]);
        }
        ObjectNode zusatz = json.createObjectNode().put("anlass", anlass);
        zusatz.set("felder", felder);
        revision.revisionEintragen(OBJEKT, k.kundenId(), "GEAENDERT", b, "Kontaktdaten geändert: " + String.join(", ", geaendert.stream().map(g -> g[0]).toList()), zusatz);
        if (geaendert.stream().anyMatch(g -> List.of("telefon", "mobil").contains(g[3]))) {
            postfach.nachricht(x, "Ihre Kontaktdaten wurden geändert", Postfach.anrede(x) + ",\n\nauf Ihren Wunsch (" + anlass + ") hat unser "
                            + ("Servicecenter VitaPlus".equals(anzeigeRolle(b)) ? "Servicecenter" : "Kundenservice") + " Ihre Telefonnummern aktualisiert. "
                            + "Die Änderung sehen Sie in Ihrem Profil unter „Änderungshistorie“. War das nicht in Ihrem Sinne, melden Sie sich bitte bei uns.\n\nIhre VitaPlus",
                    "SYSTEM", "VitaPlus Kundenservice", false);
        }
        return uebersicht(kundenId, b);
    }

    private static String sprache(String s) {
        return "en".equals(s) ? "Englisch" : "Deutsch";
    }

    private static String kanalText(String k) {
        return switch (k) {
            case "email" -> "E-Mail";
            case "post" -> "Post";
            default -> "SMS";
        };
    }

    /** Widerruf einer Einwilligung zu Werbung oder Befragungen erfassen (Art. 7 Abs. 3 DSGVO: so einfach wie die Erteilung). */
    @Transactional
    public ObjectNode widerrufErfassen(String kundenId, String code, JsonNode eingabe, Benutzer b) {
        Kunde k = kunde(kundenId);
        if (k.konto() == null) throw new ApiFehler(409, "Für diese Person sind keine Einwilligungen hinterlegt.", null, "KEIN_KONTO");
        Einwilligungen.Art art = Einwilligungen.ARTEN.stream().filter(a -> a.code().equals(code)).findFirst()
                .orElseThrow(() -> new ApiFehler(404, "Unbekannte Einwilligung"));
        if (!Einwilligungen.WERBLICH.contains(code)) {
            throw new ApiFehler(409, "Diese Einwilligung kann die versicherte Person nur selbst ändern (Online-Konto oder schriftlich).", null, "NICHT_ERFASSBAR");
        }
        if (!einwilligungen.erteilt(k.konto().id, code)) throw new ApiFehler(409, "Die Einwilligung ist bereits widerrufen bzw. nicht erteilt.", null, "NICHT_ERTEILT");
        String anlass = anlass(eingabe == null ? json.createObjectNode() : eingabe);
        einwilligungen.setzen(k.konto().id, code, false, "Kundenservice (" + anlass + ")");
        revision.revisionEintragen(OBJEKT, k.kundenId(), "WIDERRUF", b, "Widerruf erfasst: " + art.titel(), json.createObjectNode().put("anlass", anlass).put("code", code));
        return uebersicht(kundenId, b);
    }

    // ------------------------------------------------------------------ Interne Hinweise

    @Transactional
    public ObjectNode hinweisAnlegen(String kundenId, JsonNode eingabe, Benutzer b) {
        Kunde k = kunde(kundenId);
        JsonNode d = eingabe == null ? json.createObjectNode() : eingabe;
        String text = d.path("text").isString() ? d.path("text").asString().strip() : "";
        if (text.isEmpty()) throw new ApiFehler(400, "Bitte geben Sie einen Hinweis ein.", "text");
        if (text.length() > Kundenregeln.MAX_HINWEIS) throw new ApiFehler(400, "Der Hinweis darf höchstens " + Kundenregeln.MAX_HINWEIS + " Zeichen lang sein.", "text");
        String sichtbarkeit = d.path("sichtbarkeit").asString("SERVICE");
        if (!Kundenregeln.SICHTBARKEITEN.contains(sichtbarkeit)) throw new ApiFehler(400, "Ungültige Sichtbarkeit", "sichtbarkeit");
        if ("LEISTUNG".equals(sichtbarkeit) && !Kundenregeln.leistungsbezug(b)) {
            throw new ApiFehler(403, "Hinweise mit Leistungsbezug kann nur die Kundenberatung anlegen.", "sichtbarkeit");
        }
        ObjectNode h = json.createObjectNode();
        h.put("id", Ids.neu("kh")).put("kundenId", k.kundenId()).put("sichtbarkeit", sichtbarkeit).put("erstellt", zeit.jetztIso()).put("text", text)
                .put("vonId", b.id).put("von", b.vollerName()).put("rolle", b.rolle);
        String wv = d.path("wiedervorlage").asString("");
        if (!wv.isEmpty()) {
            LocalDate datum = de.vitaplus.gemeinsam.Pruefregeln.datum(wv).orElseThrow(() -> new ApiFehler(400, "Bitte geben Sie ein gültiges Datum an.", "wiedervorlage"));
            if (datum.isBefore(zeit.jetztLokal().toLocalDate())) throw new ApiFehler(400, "Die Wiedervorlage darf nicht in der Vergangenheit liegen.", "wiedervorlage");
            String zid = d.path("zustaendigId").asString(b.id);
            Benutzer z = benutzer.nachId(zid).filter(x -> Benutzer.KUNDENSERVICEROLLEN.contains(x.rolle) && !x.gesperrt)
                    .orElseThrow(() -> new ApiFehler(400, "Bitte wählen Sie eine Person aus Kundenberatung oder Servicecenter.", "zustaendigId"));
            if ("LEISTUNG".equals(sichtbarkeit) && !Kundenregeln.leistungsbezug(z)) {
                throw new ApiFehler(400, "Hinweise mit Leistungsbezug können nur der Kundenberatung zugeordnet werden.", "zustaendigId");
            }
            h.put("wiedervorlage", datum.toString()).put("zustaendigId", z.id).put("zustaendig", z.vollerName());
        }
        h.put("erledigt", false);
        repo.hinweisAnlegen(h);
        revision.revisionEintragen(OBJEKT, k.kundenId(), "HINWEIS", b, "Interner Hinweis angelegt (" + ("LEISTUNG".equals(sichtbarkeit) ? "mit Leistungsbezug" : "Service") + ")"
                + (wv.isEmpty() ? "" : ", Wiedervorlage " + Datum.format(h.path("wiedervorlage").asString())), json.createObjectNode().put("hinweisId", h.path("id").asString()));
        return uebersicht(kundenId, b);
    }

    @Transactional
    public ObjectNode hinweisErledigen(String kundenId, String hinweisId, Benutzer b) {
        Kunde k = kunde(kundenId);
        ObjectNode h = repo.hinweis(hinweisId).filter(x -> x.path("kundenId").asString().equals(k.kundenId())).filter(x -> Kundenregeln.sichtbar(x, b))
                .orElseThrow(() -> new ApiFehler(404, "Hinweis nicht gefunden.", null, "NICHT_GEFUNDEN"));
        if (h.path("wiedervorlage").asString("").isEmpty()) throw new ApiFehler(409, "Der Hinweis hat keine Wiedervorlage.", null, "KEINE_WIEDERVORLAGE");
        if (JsWerte.wahr(h.path("erledigt"))) throw new ApiFehler(409, "Die Wiedervorlage ist bereits erledigt.", null, "ERLEDIGT");
        h.put("erledigt", true).put("erledigtAm", zeit.jetztIso()).put("erledigtVon", b.vollerName());
        repo.hinweisSpeichern(h);
        revision.revisionEintragen(OBJEKT, k.kundenId(), "HINWEIS", b, "Wiedervorlage erledigt", json.createObjectNode().put("hinweisId", hinweisId));
        return uebersicht(kundenId, b);
    }

    /** Meine offenen Wiedervorlagen über alle Kunden (nur mit Namen und Datum, ohne den Kunden aufzurufen). */
    public List<ObjectNode> meineWiedervorlagen(Benutzer b) {
        String heute = zeit.jetztLokal().toLocalDate().toString();
        List<ObjectNode> l = new ArrayList<>();
        for (ObjectNode h : repo.offeneWiedervorlagen(b.id)) {
            if (!Kundenregeln.sichtbar(h, b)) continue;
            ObjectNode o = json.createObjectNode().put("hinweisId", h.path("id").asString()).put("kundenId", h.path("kundenId").asString())
                    .put("datum", h.path("wiedervorlage").asString()).put("text", h.path("text").asString())
                    .put("ueberfaellig", h.path("wiedervorlage").asString().compareTo(heute) < 0);
            try {
                Kunde k = kunde(h.path("kundenId").asString());
                JsonNode s = k.konto() != null ? json.createObjectNode().put("n", k.konto().vollerName())
                        : json.createObjectNode().put("n", name(k));
                o.put("name", s.path("n").asString());
            } catch (ApiFehler e) {
                o.put("name", "–");
            }
            l.add(o);
        }
        return l;
    }

    private static String name(Kunde k) {
        JsonNode d = k.stammsatz() != null ? k.stammsatz() : k.familienmitglied() != null ? k.familienmitglied() : k.lead();
        return d.path("vorname").asString("") + " " + d.path("nachname").asString("");
    }

    /** Personen, denen eine Wiedervorlage zugeordnet werden kann. */
    public List<Map<String, Object>> mitarbeitende() {
        List<Map<String, Object>> l = new ArrayList<>();
        for (String r : Benutzer.KUNDENSERVICEROLLEN) {
            for (Benutzer x : benutzer.mitRolle(r)) {
                if (x.gesperrt) continue;
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", x.id);
                m.put("name", x.vollerName());
                m.put("rolle", x.rolle);
                m.put("team", x.profilText("team"));
                l.add(m);
            }
        }
        return l;
    }
}
