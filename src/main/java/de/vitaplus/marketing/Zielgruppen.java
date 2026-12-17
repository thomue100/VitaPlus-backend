package de.vitaplus.marketing;

import java.time.LocalDate;
import java.time.Period;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.stereotype.Service;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.benutzer.Stammdaten;
import de.vitaplus.familie.FamilieRepository;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Kalender;
import de.vitaplus.kommunikation.Postfach;
import de.vitaplus.konto.Einwilligungen;
import de.vitaplus.marketing.internal.MarketingRepository;
import de.vitaplus.vertrieb.Vertriebstrichter;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Zielgruppen aus zulässigen Stammdaten (nie Gesundheits- oder Leistungsdaten) und die Prüfung, ob eine Person für Zweck und Kanal
 * erreichbar ist: Einwilligung (Werbung, Befragung), Widerspruch (Information), Kontaktdaten, Mitteilungen, Kontaktgrenze.
 * Personenkreis Versicherte = Mitglieder mit Online-Konto und Mitglieder nur im Bestand; Familienversicherte werden nicht direkt
 * angeschrieben. Interessenten nur mit Werbeeinwilligung.
 */
@Service
public class Zielgruppen {

    public static final String VERSICHERTE = "K-";
    public static final String INTERESSENTEN = "I-";

    /** Eine Person mit den für Marketing zulässigen Angaben. */
    public record Person(String kundenId, String art, Benutzer konto, String leadId, String vorname, String nachname, String anrede, String email,
                         String anschrift, LocalDate geburtsdatum, String plz, String beschaeftigung, LocalDate mitgliedSeit, boolean kinder,
                         boolean bonus, LocalDate bonusSeit, boolean mitteilungen, String leadEinwilligung, LocalDate leadSeit) {
        boolean interessent() {
            return leadId != null;
        }
    }

    private final BenutzerRepository benutzer;
    private final Stammdaten stammdaten;
    private final FamilieRepository familie;
    private final Vertriebstrichter trichter;
    private final Einwilligungen einwilligungen;
    private final MarketingRepository repo;
    private final JsonMapper json;

    public Zielgruppen(BenutzerRepository benutzer, Stammdaten stammdaten, FamilieRepository familie, Vertriebstrichter trichter, Einwilligungen einwilligungen,
                       MarketingRepository repo, JsonMapper json) {
        this.benutzer = benutzer;
        this.stammdaten = stammdaten;
        this.familie = familie;
        this.trichter = trichter;
        this.einwilligungen = einwilligungen;
        this.repo = repo;
        this.json = json;
    }

    private static String t(JsonNode n, String f) {
        JsonNode x = n.path(f);
        return x.isString() ? x.asString().strip() : "";
    }

    private static LocalDate datum(String s) {
        if (s == null || s.length() < 10) return null;
        try {
            return LocalDate.parse(s.substring(0, 10));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String anschrift(String name, JsonNode a) {
        if (!a.isObject() || t(a, "plz").isEmpty() || t(a, "strasse").isEmpty()) return null;
        return name + ", " + (t(a, "strasse") + " " + t(a, "hausnummer")).strip() + ", " + t(a, "plz") + " " + t(a, "ort");
    }

    // ------------------------------------------------------------------ Personen

    /** Alle Personen des Personenkreises (ohne Prüfung der Kriterien). */
    public List<Person> personen(String personenkreis) {
        List<Person> l = new ArrayList<>();
        Set<String> nummern = new HashSet<>();
        for (Benutzer b : benutzer.mitRolle(Benutzer.VERSICHERTER)) {
            if (b.versichertennummer != null && !b.versichertennummer.isEmpty()) nummern.add(b.versichertennummer);
        }
        if ("VERSICHERTE".equals(personenkreis)) {
            for (Benutzer b : benutzer.mitRolle(Benutzer.VERSICHERTER)) {
                if (b.versichertennummer == null || b.versichertennummer.isEmpty()) continue;
                l.add(person(b));
            }
            for (Stammdaten.Mitgliedschaft s : stammdaten.ohneZugang()) {
                if (nummern.contains(s.versichertennummer())) continue;
                JsonNode d = s.daten();
                String name = t(d, "vorname") + " " + t(d, "nachname");
                String an = t(d, "anrede");
                String anrede = "FRAU".equals(an) ? "Sehr geehrte Frau " + t(d, "nachname") : "HERR".equals(an) ? "Sehr geehrter Herr " + t(d, "nachname") : "Guten Tag " + name;
                l.add(new Person(VERSICHERTE + s.versichertennummer(), "VERSICHERT", null, null, t(d, "vorname"), t(d, "nachname"), anrede,
                        t(d, "email").isEmpty() ? null : t(d, "email"), anschrift(name, d.path("adresse")), datum(t(d, "geburtsdatum")),
                        t(d.path("adresse"), "plz"), t(d, "beschaeftigung"), datum(t(d, "mitgliedSeit")), d.path("kinderAnzahl").asInt(0) > 0,
                        !t(d, "bonusTeilnahmeSeit").isEmpty(), datum(t(d, "bonusTeilnahmeSeit")), false, null, null));
            }
        } else {
            for (ObjectNode ld : trichter.alleLeads()) {
                if ("GEWONNEN".equals(t(ld, "status")) || nummern.contains(t(ld, "versichertennummer"))) continue;
                l.add(interessent(ld));
            }
        }
        return l;
    }

    Person person(Benutzer b) {
        JsonNode p = b.profil;
        boolean kinder = p.path("kinderAnzahl").asInt(0) > 0 || !familie.aktive(b.id).isEmpty();
        String bonusSeit = b.profilText("bonusTeilnahmeSeit");
        return new Person(VERSICHERTE + b.versichertennummer, "VERSICHERT", b, null, b.vorname, b.nachname, Postfach.anrede(b),
                b.email == null || b.email.isBlank() ? null : b.email, anschrift(b.vorname + " " + b.nachname, p.path("adresse")), b.geburtsdatum,
                t(p.path("adresse"), "plz"), t(p, "beschaeftigung"), datum(t(p, "mitgliedSeit")), kinder, bonusSeit != null && !bonusSeit.isEmpty(),
                datum(bonusSeit), p.path("benachrichtigungen").path("push").asBoolean(false), null, null);
    }

    Person interessent(ObjectNode ld) {
        String name = t(ld, "vorname") + " " + t(ld, "nachname");
        return new Person(INTERESSENTEN + t(ld, "id"), "INTERESSENT", null, t(ld, "id"), t(ld, "vorname"), t(ld, "nachname"), "Guten Tag " + name,
                t(ld, "email").isEmpty() ? null : t(ld, "email"), null, datum(t(ld, "geburtsdatum")), t(ld, "plz"), null, null, false, false, null, false,
                t(ld, "einwilligung"), datum(t(ld, "erstelltAm")));
    }

    /** Die Person zu einer Kunden-ID (Versicherte mit Konto, im Bestand oder Interessent). */
    public Optional<Person> person(String kundenId) {
        if (kundenId == null) return Optional.empty();
        if (kundenId.startsWith(INTERESSENTEN)) return trichter.lead(kundenId.substring(2)).map(this::interessent);
        if (kundenId.startsWith(VERSICHERTE)) {
            String vnr = kundenId.substring(2);
            Optional<Benutzer> b = benutzer.nachVersichertennummer(vnr).filter(Benutzer::istVersicherter);
            if (b.isPresent()) return Optional.of(person(b.get()));
            return personen("VERSICHERTE").stream().filter(p -> p.kundenId().equals(kundenId)).findFirst();
        }
        return Optional.empty();
    }

    // ------------------------------------------------------------------ Kriterien

    /** Prüft die Zielgruppe: nur zulässige Kriterien mit gültigen Werten; liefert eine bereinigte Kopie. */
    public ObjectNode pruefen(JsonNode z) {
        if (z == null || !z.isObject()) throw new ApiFehler(400, "Bitte legen Sie die Zielgruppe fest.", "zielgruppe");
        ObjectNode o = json.createObjectNode();
        for (Map.Entry<String, JsonNode> e : z.properties()) {
            String k = e.getKey();
            if (!Marketingregeln.KRITERIEN.contains(k)) {
                boolean gesundheit = Marketingregeln.GESUNDHEIT.matcher(k).matches();
                throw new ApiFehler(400, gesundheit ? "Gesundheits- und Leistungsdaten sind als Zielgruppenkriterium gesperrt („" + k + "“)."
                        : "Das Kriterium „" + k + "“ ist nicht zulässig. Zulässig sind: Alter, Mitglied seit, Kinder, Beschäftigung, Bundesland, Bonusprogramm.",
                        "zielgruppe", "KRITERIUM_UNZULAESSIG");
            }
            JsonNode w = e.getValue();
            if (w == null || w.isNull() || (w.isString() && w.asString().isBlank()) || (w.isArray() && w.isEmpty())) continue;
            o.set(k, w);
        }
        String kreis = t(o, "personenkreis");
        if (!Marketingregeln.PERSONENKREISE.containsKey(kreis)) throw new ApiFehler(400, "Bitte wählen Sie den Personenkreis.", "zielgruppe");
        if ("INTERESSENTEN".equals(kreis)) {
            for (String k : Marketingregeln.NUR_VERSICHERTE) {
                if (o.has(k)) throw new ApiFehler(400, "Dieses Kriterium gibt es nur für Versicherte.", "zielgruppe", "KRITERIUM_UNZULAESSIG");
            }
        }
        Integer von = zahl(o, "alterVon", 0, 120), bis = zahl(o, "alterBis", 0, 120);
        if (von != null && bis != null && von > bis) throw new ApiFehler(400, "Das Mindestalter ist größer als das Höchstalter.", "zielgruppe");
        zahl(o, "neuMitgliedMonate", 1, 60);
        if (o.has("mitKindern") && !o.get("mitKindern").isBoolean()) throw new ApiFehler(400, "Ungültige Angabe zu Kindern.", "zielgruppe");
        if (o.has("mitKindern") && !o.get("mitKindern").asBoolean()) o.remove("mitKindern");
        liste(o, "beschaeftigung", Marketingregeln.BESCHAEFTIGUNG.keySet());
        liste(o, "bundeslaender", Kalender.LAENDER.keySet());
        if (o.has("bonus") && !Marketingregeln.BONUS.containsKey(t(o, "bonus"))) throw new ApiFehler(400, "Ungültige Angabe zum Bonusprogramm.", "zielgruppe");
        return o;
    }

    private static Integer zahl(ObjectNode o, String f, int min, int max) {
        if (!o.has(f)) return null;
        JsonNode w = o.get(f);
        if (!w.isIntegralNumber() || w.asInt() < min || w.asInt() > max) throw new ApiFehler(400, "Ungültiger Wert für „" + f + "“.", "zielgruppe");
        return w.asInt();
    }

    private static void liste(ObjectNode o, String f, Set<String> erlaubt) {
        if (!o.has(f)) return;
        JsonNode w = o.get(f);
        if (!w.isArray()) throw new ApiFehler(400, "Ungültiger Wert für „" + f + "“.", "zielgruppe");
        for (JsonNode x : w) if (!erlaubt.contains(x.asString(""))) throw new ApiFehler(400, "Ungültiger Wert für „" + f + "“.", "zielgruppe");
    }

    /** Erfüllt die Person die (geprüften) Kriterien? */
    public static boolean passt(Person p, JsonNode z, LocalDate heute) {
        if (z.has("alterVon") || z.has("alterBis")) {
            if (p.geburtsdatum() == null) return false;
            int alter = Period.between(p.geburtsdatum(), heute).getYears();
            if (z.has("alterVon") && alter < z.path("alterVon").asInt()) return false;
            if (z.has("alterBis") && alter > z.path("alterBis").asInt()) return false;
        }
        if (z.has("neuMitgliedMonate") && (p.mitgliedSeit() == null || p.mitgliedSeit().isBefore(heute.minusMonths(z.path("neuMitgliedMonate").asInt())))) return false;
        if (z.path("mitKindern").asBoolean(false) && !p.kinder()) return false;
        if (z.has("beschaeftigung")) {
            boolean treffer = false;
            for (JsonNode x : z.path("beschaeftigung")) if (x.asString("").equals(p.beschaeftigung())) treffer = true;
            if (!treffer) return false;
        }
        if (z.has("bundeslaender")) {
            String land = Kalender.ausPlz(p.plz()).orElse("");
            boolean treffer = false;
            for (JsonNode x : z.path("bundeslaender")) if (x.asString("").equals(land)) treffer = true;
            if (!treffer) return false;
        }
        if (z.has("bonus")) {
            boolean teil = "TEILNEHMER".equals(z.path("bonus").asString());
            if (p.bonus() != teil) return false;
        }
        return true;
    }

    public List<Person> treffer(JsonNode z, LocalDate heute) {
        return personen(t(z, "personenkreis")).stream().filter(p -> passt(p, z, heute)).toList();
    }

    // ------------------------------------------------------------------ Erreichbarkeit

    /**
     * Grund, aus dem die Person für Zweck und Kanal nicht angeschrieben wird – leer, wenn sie erreichbar ist.
     *
     * @param kontakteSeit Marketingsendungen an die Person in den letzten {@link Marketingregeln#KONTAKT_TAGE} Tagen
     */
    public Optional<String> ausschluss(Person p, String zweck, String kanal, long kontakteSeit) {
        if (p.interessent()) {
            if (!"JA".equals(p.leadEinwilligung())) return Optional.of("KEINE_EINWILLIGUNG");
        } else if ("WERBUNG".equals(zweck)) {
            if (p.konto() == null || !einwilligungen.erteilt(p.konto().id, Marketingregeln.WERBEEINWILLIGUNG.get(kanal))) return Optional.of("KEINE_EINWILLIGUNG");
        } else if ("BEFRAGUNG".equals(zweck)) {
            if (p.konto() == null || !einwilligungen.erteilt(p.konto().id, Marketingregeln.BEFRAGUNGSEINWILLIGUNG)) return Optional.of("KEINE_EINWILLIGUNG");
        } else if (repo.widerspruch(p.kundenId()).map(w -> w.path("aktiv").asBoolean(false)).orElse(false)) {
            return Optional.of("WIDERSPRUCH");
        }
        switch (kanal) {
            case "EMAIL" -> {
                if (p.email() == null) return Optional.of("KEINE_ANSCHRIFT");
            }
            case "BRIEF" -> {
                if (p.anschrift() == null) return Optional.of("KEINE_ANSCHRIFT");
            }
            default -> {
                if (p.konto() == null || !p.mitteilungen()) return Optional.of("MITTEILUNGEN_AUS");
            }
        }
        if (kontakteSeit >= Marketingregeln.MAX_KONTAKTE) return Optional.of("KONTAKTGRENZE");
        return Optional.empty();
    }

    /** Leere Zählung der Ausschlussgründe (feste Reihenfolge) */
    public static Map<String, Integer> gruende() {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (String g : Marketingregeln.AUSSCHLUSSGRUENDE.keySet()) m.put(g, 0);
        return m;
    }
}
