package de.vitaplus.antraege.internal;

import static de.vitaplus.gemeinsam.JsWerte.euro;
import static de.vitaplus.gemeinsam.JsWerte.r2;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import de.vitaplus.versicherung.Bestaende;
import de.vitaplus.regelwerk.Berechnungen;
import de.vitaplus.regelwerk.Fachwerte;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.familie.FamilieRepository;
import de.vitaplus.familie.Familienangaben;
import de.vitaplus.familie.Familienantrag;
import de.vitaplus.familie.Familienkontext;
import de.vitaplus.familie.Familienregeln;
import de.vitaplus.gemeinsam.Kalender;
import de.vitaplus.regelwerk.Grenzwerte;
import de.vitaplus.formulare.Formularkatalog;
import de.vitaplus.formulare.Formularpruefung;
import de.vitaplus.formulare.Formularpruefung.FeldFehler;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.Postfach;
import de.vitaplus.kommunikation.Protokoll;
import de.vitaplus.kommunikation.Versand;
import de.vitaplus.vorgaenge.VorgangRepository;
import de.vitaplus.vorgaenge.Vorgaenge;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.node.StringNode;
import static de.vitaplus.gemeinsam.JsWerte.pflicht;

/**
 * Online-Anträge nach dem Formularkatalog: formale Prüfung, fachliche Sonderregeln je Formular, Anlegen des Vorgangs
 * und die Folgen des Einreichens.
 */
@Service
public class AntragService {

    /** Ergebnis der fachlichen Prüfung; {@code null} heißt „nicht gesetzt“. */
    public static final class Ergebnis {
        public String titel;
        public ObjectNode daten;
        public Double betrag;
        public String folgeStatus;
        public String folgeText;
        public List<String> hinweise = new ArrayList<>();
    }

    /** Antragsarten mit eigener, älterer Prüfung (vor dem Formularkatalog). */
    static final List<String> ANTRAG_TYPEN = List.of("HAUSHALTSHILFE", "ZAHNERSATZ", "MUTTERSCHAFTSGELD", "KINDERKRANKENGELD", "HILFSMITTEL");
    private static final List<String> KIND_BEZIEHUNGEN = List.of("KIND", "STIEFKIND", "ENKELKIND");
    private static final List<String> NICHT_GEZAEHLT = List.of("ABGELEHNT", "STORNIERT", "ENTWURF");

    private final Formularkatalog katalog;
    private final VorgangRepository repo;
    private final Vorgaenge vorgaenge;
    private final FamilieRepository familie;
    private final BenutzerRepository benutzer;
    private final Bestaende bestaende;
    private final de.vitaplus.konto.Vollmachten vollmachten;
    private final de.vitaplus.versicherung.Dokumente dokumente;
    private final Postfach postfach;
    private final Protokoll protokoll;
    private final Versand versand;
    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;
    private final Familienkontext familienkontext;
    private final de.vitaplus.kassenwahl.Meldeverfahren meldeverfahren;
    private final de.vitaplus.kassenwahl.Kassenwahlkontext kassenwahlkontext;

    private final org.springframework.context.ApplicationEventPublisher ereignisse;

    public AntragService(Formularkatalog katalog, VorgangRepository repo, Vorgaenge vorgaenge, FamilieRepository familie, BenutzerRepository benutzer,
                         Bestaende bestaende, Postfach postfach, Protokoll protokoll, Versand versand, JdbcClient jdbc, JsonMapper json, Zeit zeit,
                         Familienkontext familienkontext, de.vitaplus.konto.Vollmachten vollmachten, de.vitaplus.versicherung.Dokumente dokumente,
                         de.vitaplus.kassenwahl.Meldeverfahren meldeverfahren, de.vitaplus.kassenwahl.Kassenwahlkontext kassenwahlkontext,
                         org.springframework.context.ApplicationEventPublisher ereignisse) {
        this.ereignisse = ereignisse;
        this.meldeverfahren = meldeverfahren;
        this.kassenwahlkontext = kassenwahlkontext;
        this.vollmachten = vollmachten;
        this.dokumente = dokumente;
        this.familienkontext = familienkontext;
        this.katalog = katalog;
        this.repo = repo;
        this.vorgaenge = vorgaenge;
        this.familie = familie;
        this.benutzer = benutzer;
        this.bestaende = bestaende;
        this.postfach = postfach;
        this.protokoll = protokoll;
        this.versand = versand;
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
    }

    // ------------------------------------------------------------------ Kontext

    /** Daten eines Antrags samt Konto und Familie, mit Hilfen zum Lesen der ungetypten Formulardaten. */
    final class Kontext {
        final Benutzer b;
        final ObjectNode d;
        final JsonNode def;
        final List<ObjectNode> familie;
        final boolean trocken;
        final LocalDate heute = zeit.heute();

        Kontext(Benutzer b, ObjectNode d, JsonNode def, List<ObjectNode> familie, boolean trocken) {
            this.b = b;
            this.d = d;
            this.def = def;
            this.familie = familie;
            this.trocken = trocken;
        }

        JsonNode w(String feld) {
            return d.path(feld);
        }

        String s(String feld) {
            return JsWerte.text(d.path(feld));
        }

        double n(String feld) {
            return JsWerte.zahl(d.path(feld));
        }

        boolean wahr(String feld) {
            return JsWerte.wahr(d.path(feld));
        }

        boolean ist(String feld, String wert) {
            return JsWerte.gleich(d.path(feld), StringNode.valueOf(wert));
        }

        LocalDate datum(String feld) {
            return Datum.parse(s(feld));
        }

        String p(String feld) {
            return b.profilText(feld);
        }

        String beschaeftigung() {
            return p("beschaeftigung");
        }

        int alter() {
            return Datum.alterAm(b.geburtsdatum.toString(), heute);
        }

        int personAlter(String feld) {
            JsonNode id = w(feld);
            if (!JsWerte.wahr(id) || "SELBST".equals(id.asString())) return alter();
            return angehoeriger(id.asString()).map(f -> Datum.alterAm(f.path("geburtsdatum").asString(), heute)).orElse(alter());
        }

        String personName(String feld) {
            JsonNode id = w(feld);
            if (!JsWerte.wahr(id) || "SELBST".equals(id.asString())) return b.vorname + " " + b.nachname;
            return angehoeriger(id.asString()).map(f -> f.path("vorname").asString() + " " + f.path("nachname").asString()).orElse("");
        }

        Optional<ObjectNode> angehoeriger(String id) {
            return familie.stream().filter(f -> f.path("id").asString().equals(id)).findFirst();
        }

        Optional<ObjectNode> offenerVorgang(String typ, Predicate<JsonNode> extra) {
            return repo.vonBenutzerUndTyp(b.id, typ).stream().filter(Vorgaenge::offen).filter(extra).findFirst();
        }

        Optional<ObjectNode> offenerVorgang(String typ) {
            return offenerVorgang(typ, v -> true);
        }

        long zeitraum(String von, String bis) {
            if (wahr(von) && wahr(bis) && datum(bis).isBefore(datum(von))) throw fehler("Das Ende darf nicht vor dem Beginn liegen.", bis, 400);
            return wahr(von) && wahr(bis) ? Datum.tageZwischen(datum(von), datum(bis)) + 1 : 0;
        }

        long zeitraum() {
            return zeitraum("von", "bis");
        }

        JsonNode pflegegradMindestens(int grad) {
            Optional<JsonNode> akte = bestaende.pflegeakte(b.id);
            if (akte.isEmpty() || akte.get().path("pflegegrad").asInt() < grad) {
                throw fehler(grad == 1 ? "Diese Leistung setzt einen anerkannten Pflegegrad voraus." : "Diese Leistung setzt mindestens Pflegegrad " + grad + " voraus.");
            }
            return akte.get();
        }
    }

    static ApiFehler fehler(String meldung) {
        return new ApiFehler(422, meldung);
    }

    static ApiFehler fehler(String meldung, String feld) {
        return new ApiFehler(422, meldung, feld);
    }

    static ApiFehler fehler(String meldung, String feld, int status) {
        return new ApiFehler(status, meldung, feld);
    }

    private Ergebnis ergebnis() {
        return new Ergebnis();
    }

    private ObjectNode objekt() {
        return json.createObjectNode();
    }

    // ------------------------------------------------------------------ Verarbeitung

    public JsonNode formular(String code) {
        return katalog.formular(code).orElseThrow(() -> new ApiFehler(400, "Unbekannte Antragsart", "typ"));
    }

    /**
     * Prüft einen Antrag formal und fachlich und liefert Titel, Daten und Betrag. Im Probelauf ({@code trocken})
     * bleibt der Bestand unverändert.
     */
    public Ergebnis verarbeiten(Benutzer b, String code, JsonNode roh, ArrayNode anhaenge, boolean entwurf, boolean trocken) {
        JsonNode def = formular(code);
        JsonNode nurFuer = def.path("nurFuer");
        if (nurFuer.isArray() && !Formularkatalog.enthaelt(nurFuer, String.valueOf(b.profilText("beschaeftigung")))) {
            throw fehler("Dieser Antrag steht für Ihre Versicherungsart nicht zur Verfügung.", null, 403);
        }
        ObjectNode rohDaten = roh != null && roh.isObject() ? (ObjectNode) roh : objekt();
        if (entwurf) {
            if (!def.path("entwurfErlaubt").asBoolean(false)) throw fehler("Für diesen Antrag ist kein Zwischenspeichern möglich.", null, 400);
            Ergebnis e = ergebnis();
            e.titel = def.path("kurz").asString() + " (Entwurf)";
            e.daten = rohDaten;
            return e;
        }
        ObjectNode mitDateien = dateienJeFeld(def, rohDaten, anhaenge);
        JsonNode formularKontext = familienkontext.formular(b);
        List<FeldFehler> feldFehler = Formularpruefung.pruefeFormular(def, mitDateien, null, zeit.heute(), formularKontext);
        if (!feldFehler.isEmpty()) throw new ApiFehler(400, feldFehler.getFirst().meldung(), feldFehler.getFirst().feld(), "VALIDIERUNG", feldFehler);
        if (def.hasNonNull("einwilligung") && !JsWerte.wahr(rohDaten.path("einwilligung"))) {
            throw new ApiFehler(400, "Bitte bestätigen Sie die Erklärung.", "einwilligung");
        }
        int maxDateien = Formularkatalog.alleFelder(def).stream().filter(f -> "datei".equals(f.path("typ").asString()))
                .mapToInt(f -> f.path("maxDateien").asInt(5)).sum();
        ArrayNode geprueft = vorgaenge.anhaengePruefen(anhaenge, false, Math.max(maxDateien, 5));
        anhaenge.removeAll();
        anhaenge.addAll(geprueft);
        Kontext k = new Kontext(b, Formularpruefung.bereinige(def, rohDaten, objekt(), zeit.heute(), formularKontext), def, familie.aktive(b.id), trocken);
        referenzenPruefen(k);
        if (ANTRAG_TYPEN.contains(code)) return antragValidieren(k, code);

        Ergebnis r = sonderregel(code, k);
        boolean mitPerson = Formularkatalog.alleFelder(def).stream().anyMatch(f -> "person".equals(f.path("typ").asString()));
        String person = mitPerson ? k.personName("person") : null;
        if (r.titel == null) {
            r.titel = person != null && !person.isEmpty() && !k.ist("person", "SELBST") ? def.path("kurz").asString() + " für " + person : def.path("kurz").asString();
        }
        ObjectNode daten = k.d.deepCopy();
        if (person != null && !person.isEmpty()) daten.put("personName", person);
        if (r.daten != null) daten.setAll(r.daten);
        r.daten = daten;
        return r;
    }

    private void referenzenPruefen(Kontext k) {
        for (JsonNode feld : Formularkatalog.alleFelder(k.def)) {
            String name = feld.path("name").asString();
            JsonNode w = k.w(name);
            if (!JsWerte.wahr(w)) continue;
            String wert = JsWerte.text(w);
            switch (feld.path("typ").asString()) {
                case "person" -> {
                    if (!"SELBST".equals(wert) && k.angehoeriger(wert).isEmpty()) throw fehler("Die ausgewählte Person ist bei Ihnen nicht mitversichert.", name, 400);
                }
                case "kind" -> {
                    if (k.angehoeriger(wert).isEmpty()) throw fehler("Bitte wählen Sie eine mitversicherte Person.", name, 400);
                }
                case "vorgang" -> {
                    if (repo.eigener(wert, k.b.id).isEmpty()) throw fehler("Der Vorgang wurde nicht gefunden.", name, 400);
                }
                default -> {
                }
            }
        }
    }

    // ------------------------------------------------------------------ Ältere Antragsarten

    private Ergebnis antragValidieren(Kontext k, String typ) {
        ObjectNode d = k.d;
        Ergebnis e = ergebnis();
        switch (typ) {
            case "HAUSHALTSHILFE" -> {
                pflicht(d.path("von"), "von");
                pflicht(d.path("bis"), "bis");
                pflicht(d.path("grund"), "grund");
                if (k.datum("bis").isBefore(k.datum("von"))) throw fehler("Das Ende darf nicht vor dem Beginn liegen.", "bis", 400);
                long kinderUnter12 = k.familie.stream().filter(f -> KIND_BEZIEHUNGEN.contains(f.path("beziehung").asString())
                        && Datum.alterAm(f.path("geburtsdatum").asString(), k.heute) < 12).count();
                if (kinderUnter12 == 0 && !k.wahr("pflegebeduerftigesKind")) {
                    throw new ApiFehler(422, "Haushaltshilfe setzt voraus, dass ein Kind unter 12 Jahren oder ein pflegebedürftiges Kind im Haushalt lebt.", null, "VORAUSSETZUNG");
                }
                if (!k.wahr("keineAnderePerson")) {
                    throw fehler("Bitte bestätigen Sie, dass keine im Haushalt lebende Person den Haushalt weiterführen kann.", "keineAnderePerson", 400);
                }
                long tage = Datum.tageZwischen(k.datum("von"), k.datum("bis")) + 1;
                if (tage > 26 * 7 && !"PREMIUM".equals(k.p("tarif"))) throw fehler("Haushaltshilfe kann höchstens 26 Wochen gewährt werden.", "bis");
                double stunden = k.n("stundenProTag");
                e.titel = "Haushaltshilfe " + Datum.format(k.s("von")) + "–" + Datum.format(k.s("bis"));
                e.daten = d.deepCopy();
                e.daten.put("tage", tage);
                e.daten.put("stundenProTag", Math.min(Double.isNaN(stunden) || stunden == 0 ? 4 : stunden, 8));
            }
            case "ZAHNERSATZ" -> {
                pflicht(d.path("zahnarzt"), "zahnarzt");
                pflicht(d.path("regelversorgung"), "regelversorgung");
                double kosten = k.n("regelversorgung");
                if (!(kosten > 0)) throw fehler("Bitte geben Sie die Kosten der Regelversorgung laut Heil- und Kostenplan an.", "regelversorgung", 400);
                double jahre = Double.isNaN(k.n("bonusheftJahre")) ? 0 : k.n("bonusheftJahre");
                if (jahre > 0 && !k.wahr("bonusheftHochgeladen")) throw fehler("Bitte laden Sie Ihr Bonusheft als Nachweis hoch.", "bonusheftHochgeladen", 400);
                int prozent = Berechnungen.festzuschussProzent(jahre, k.wahr("haertefall"));
                if (k.wahr("geplanterBeginn") && k.datum("geplanterBeginn").isBefore(k.heute)) {
                    throw fehler("Der Heil- und Kostenplan muss vor Behandlungsbeginn genehmigt werden.", "geplanterBeginn");
                }
                e.titel = "Zahnersatz – Heil- und Kostenplan";
                e.daten = d.deepCopy();
                e.daten.put("festzuschussProzent", prozent);
                e.daten.put("festzuschuss", Math.floor(kosten * prozent + 0.5) / 100);
                e.betrag = kosten;
            }
            case "MUTTERSCHAFTSGELD" -> {
                pflicht(d.path("entbindungstermin"), "entbindungstermin");
                LocalDate et = k.datum("entbindungstermin");
                if (et.isBefore(k.heute.minusDays(56))) throw fehler("Der Antrag ist spätestens 8 Wochen nach der Entbindung zu stellen.", "entbindungstermin");
                if (et.isAfter(Datum.plusMonate(k.heute, 9))) throw fehler("Bitte prüfen Sie den voraussichtlichen Entbindungstermin.", "entbindungstermin", 400);
                if ("STUDENT".equals(k.beschaeftigung()) || "RENTNER".equals(k.beschaeftigung())) {
                    throw new ApiFehler(422, "Mutterschaftsgeld erhalten nur Mitglieder mit Anspruch auf Krankengeld.", null, "VORAUSSETZUNG");
                }
                boolean mehrlinge = k.wahr("mehrlinge") || k.wahr("fruehgeburt");
                e.titel = "Mutterschaftsgeld";
                e.daten = d.deepCopy();
                e.daten.put("schutzfristBeginn", et.minusDays(42).toString());
                e.daten.put("schutzfristEnde", et.plusDays(mehrlinge ? 84 : 56).toString());
            }
            case "KINDERKRANKENGELD" -> {
                pflicht(d.path("kindId"), "kindId");
                pflicht(d.path("von"), "von");
                pflicht(d.path("bis"), "bis");
                ObjectNode kind = k.angehoeriger(k.s("kindId")).filter(f -> KIND_BEZIEHUNGEN.contains(f.path("beziehung").asString()))
                        .orElseThrow(() -> fehler("Bitte wählen Sie ein mitversichertes Kind aus.", "kindId", 400));
                LocalDate von = k.datum("von"), bis = k.datum("bis");
                // Maßgeblich ist das Alter am ersten Tag der Freistellung (§ 45 Abs. 1: Kind unter 12 oder behindert und auf Hilfe angewiesen)
                if (Datum.alterAm(kind.path("geburtsdatum").asString(), von) >= Fachwerte.KINDERKRANKENGELD_ALTERSGRENZE && !k.wahr("behinderung")) {
                    throw fehler("Kinderkrankengeld gibt es für Kinder unter " + Fachwerte.KINDERKRANKENGELD_ALTERSGRENZE
                            + " Jahren und für Kinder mit Behinderung, die auf Hilfe angewiesen sind.", "kindId");
                }
                if (!"ANGESTELLT".equals(k.beschaeftigung())) {
                    throw new ApiFehler(422, "Kinderkrankengeld setzt eine Beschäftigung mit Krankengeldanspruch voraus.", null, "VORAUSSETZUNG");
                }
                if (bis.isBefore(von)) throw fehler("Das Ende darf nicht vor dem Beginn liegen.", "bis", 400);
                if (bis.getYear() != von.getYear()) throw fehler("Bitte beantragen Sie Tage in verschiedenen Kalenderjahren getrennt.", "bis", 400);
                // Gezählt werden Arbeitstage (§ 45 Abs. 2 SGB V): Montag bis Freitag ohne Feiertage im Bundesland der versicherten Person
                String land = Kalender.bundesland(k.b);
                long tage = arbeitstage(von, bis, land);
                if (tage < 1) throw fehler("Im gewählten Zeitraum liegt kein Arbeitstag. Kinderkrankengeld gibt es nur für Arbeitstage.", "von", 400);
                int jahr = von.getYear();
                boolean alleinerziehend = k.wahr("alleinerziehend");
                Grenzwerte.Kinderkrankengeld anspruch = Grenzwerte.fuer(von).kinderkrankengeld();
                String kindId = kind.path("id").asString(), vorname = kind.path("vorname").asString();
                List<ObjectNode> imJahr = repo.vonBenutzerUndTyp(k.b.id, "KINDERKRANKENGELD").stream()
                        .filter(v -> v.path("daten").path("von").asString().startsWith(jahr + "-") && !NICHT_GEZAEHLT.contains(v.path("status").asString())).toList();
                // Genutzte Tage aus dem Zeitraum der bisherigen Anträge (auch für ältere Anträge, die noch Kalendertage speicherten)
                java.util.function.ToDoubleFunction<ObjectNode> genutzt = v -> arbeitstage(Datum.parse(v.path("daten").path("von").asString()),
                        Datum.parse(v.path("daten").path("bis").asString(v.path("daten").path("von").asString())), land);
                double bisherKind = imJahr.stream().filter(v -> kindId.equals(v.path("daten").path("kindId").asString())).mapToDouble(genutzt).sum();
                double bisherGesamt = imJahr.stream().mapToDouble(genutzt).sum();
                double restKind = Math.max(0, anspruch.jeKind(alleinerziehend) - bisherKind);
                double restGesamt = Math.max(0, anspruch.gesamt(alleinerziehend) - bisherGesamt);
                // Beide Grenzen gelten zugleich: je Kind und für alle Kinder zusammen (§ 45 Abs. 2 Satz 1 und 3 bzw. Abs. 2a)
                if (tage > restKind || tage > restGesamt) {
                    String grund = restGesamt < restKind
                            ? "Für alle Kinder zusammen stehen Ihnen " + jahr + " höchstens " + anspruch.gesamt(alleinerziehend) + " Arbeitstage Kinderkrankengeld zu. Davon haben Sie "
                            + JsWerte.zahlText(bisherGesamt) + " genutzt; es verbleiben " + JsWerte.zahlText(restGesamt) + "."
                            : "Für " + vorname + " stehen Ihnen " + jahr + " höchstens " + anspruch.jeKind(alleinerziehend) + " Arbeitstage Kinderkrankengeld zu. Davon haben Sie "
                            + JsWerte.zahlText(bisherKind) + " genutzt; es verbleiben " + JsWerte.zahlText(restKind) + ".";
                    throw fehler(grund + (tage == 1 ? " Beantragt ist 1 Arbeitstag." : " Beantragt sind " + tage + " Arbeitstage."), "bis");
                }
                e.hinweise.add((tage == 1 ? "Beantragt ist 1 Arbeitstag." : "Beantragt sind " + tage + " Arbeitstage.") + " Danach verbleiben Ihnen " + jahr + " für " + vorname + " noch " + JsWerte.zahlText(restKind - tage)
                        + " und für alle Kinder zusammen noch " + JsWerte.zahlText(restGesamt - tage) + (restGesamt - tage == 1 ? " Arbeitstag" : " Arbeitstage") + " Kinderkrankengeld.");
                // Höhe (§ 45 Abs. 2): Anteil des ausgefallenen Nettoarbeitsentgelts, gedeckelt aus der Beitragsbemessungsgrenze (Fachwerte, Jahrestabelle)
                Berechnungen.Kinderkrankengeld kkg = Berechnungen.kinderkrankengeld(k.n("nettoAusfall"), tage, k.wahr("einmalzahlung"), von);
                e.hinweise.add("Voraussichtliches Kinderkrankengeld: " + euro(kkg.betrag()) + " (" + tage + (tage == 1 ? " Arbeitstag × " : " Arbeitstage × ") + euro(kkg.tagessatz())
                        + (kkg.gedeckelt() ? ", Höchstbetrag je Tag" : ", " + kkg.prozent() + " % von " + euro(kkg.nettoJeTag()) + " Nettoarbeitsentgelt je Tag") + ").");
                e.betrag = kkg.betrag();
                e.titel = "Kinderkrankengeld für " + vorname;
                e.daten = d.deepCopy();
                e.daten.put("tage", tage);
                e.daten.put("kinderkrankengeld", kkg.betrag());
                e.daten.putObject("berechnung").put("nettoJeTag", kkg.nettoJeTag()).put("prozent", kkg.prozent()).put("hoechstbetragTag", kkg.hoechstbetragTag())
                        .put("tagessatz", kkg.tagessatz()).put("gedeckelt", kkg.gedeckelt());
                e.daten.put("kindName", kind.path("vorname").asString() + " " + kind.path("nachname").asString());
            }
            case "HILFSMITTEL" -> {
                pflicht(d.path("hilfsmittel"), "hilfsmittel");
                pflicht(d.path("verordnungsdatum"), "verordnungsdatum");
                if (Datum.tageZwischen(k.datum("verordnungsdatum"), k.heute) > 28) {
                    throw fehler("Die Verordnung ist älter als 28 Tage und nicht mehr gültig.", "verordnungsdatum");
                }
                e.titel = "Hilfsmittel: " + k.s("hilfsmittel");
                e.daten = d;
            }
            default -> throw new ApiFehler(400, "Unbekannte Antragsart");
        }
        return e;
    }

    // ------------------------------------------------------------------ Sonderregeln je Formular

    private long arbeitstageZwischen(String von, LocalDate bis) {
        long n = 0;
        for (LocalDate d = Datum.parse(von).plusDays(1); !d.isAfter(bis); d = d.plusDays(1)) {
            if (!Datum.istWochenende(d) && !Datum.istFeiertag(d)) n++;
        }
        return n;
    }

    private Ergebnis sonderregel(String code, Kontext k) {
        Ergebnis r = ergebnis();
        switch (code) {
            case "HAUSHALTSHILFE_SCHWANGERSCHAFT" -> {
                k.zeitraum();
                LocalDate et = k.datum("entbindungstermin");
                if (et.isBefore(k.heute.minusDays(56)) || et.isAfter(Datum.plusMonate(k.heute, 9))) {
                    throw fehler("Bitte prüfen Sie den Entbindungstermin.", "entbindungstermin", 400);
                }
            }
            case "HAEUSLICHE_KRANKENPFLEGE" -> {
                long tage = k.zeitraum();
                if (tage > 28 && !k.datum("von").isAfter(k.heute)) {
                    throw fehler("Eine Erstverordnung umfasst höchstens 4 Wochen. Bitte reichen Sie eine Folgeverordnung ein.", "bis");
                }
                boolean verspaetet = arbeitstageZwischen(k.s("verordnungsdatum"), k.heute) > 3;
                r.daten = objekt().put("verspaetet", verspaetet);
                if (verspaetet) {
                    r.hinweise.add("Die Verordnung wurde später als 3 Arbeitstage nach Ausstellung eingereicht. Kosten bis zum Eingang können ggf. nicht übernommen werden.");
                }
            }
            case "REHA" -> {
                if (k.wahr("letzteReha") && Datum.tageZwischen(k.datum("letzteReha"), k.heute) < 4 * 365 && !k.ist("art", "MUTTER_KIND")) {
                    throw fehler("Eine erneute Reha ist in der Regel frühestens 4 Jahre nach der letzten Maßnahme möglich. Bitte fügen Sie eine ärztliche Begründung für die vorzeitige Reha bei.", "letzteReha");
                }
                if (k.offenerVorgang("REHA").isPresent()) throw fehler("Es liegt bereits ein Reha-Antrag zur Bearbeitung vor.", null, 409);
                boolean erwerbstaetig = List.of("ANGESTELLT", "SELBSTSTAENDIG").contains(k.beschaeftigung()) && k.ist("person", "SELBST");
                if (erwerbstaetig && k.alter() < 63 && !k.ist("art", "MUTTER_KIND")) {
                    r.daten = objekt().put("weitergeleitetAn", "Deutsche Rentenversicherung");
                    r.folgeStatus = "IN_BEARBEITUNG";
                    r.folgeText = "Zuständigkeit geprüft: Antrag an die Deutsche Rentenversicherung weitergeleitet (§ 14 SGB IX)";
                    r.hinweise.add("Für Erwerbstätige ist in der Regel die Rentenversicherung zuständig. Wir haben Ihren Antrag dorthin weitergeleitet.");
                }
            }
            case "ANSCHLUSSREHA" -> {
                k.zeitraum("aufnahme", "entlassung");
                if (Datum.tageZwischen(k.datum("entlassung"), k.heute) > 14) {
                    throw fehler("Eine Anschlussreha muss innerhalb von 14 Tagen nach der Entlassung beginnen.", "entlassung");
                }
                r.folgeStatus = "GENEHMIGT";
                r.folgeText = "Anschlussrehabilitation im Direktverfahren genehmigt";
            }
            case "FAHRKOSTEN" -> {
                if (k.ist("anlass", "SONSTIGES") && !k.wahr("genehmigungVorhanden")) {
                    throw fehler("Fahrten zu sonstigen ambulanten Behandlungen müssen vorab genehmigt werden. Bitte stellen Sie zuerst einen Antrag auf Genehmigung.", "genehmigungVorhanden");
                }
                double kosten = k.ist("verkehrsmittel", "PKW") ? r2(k.n("kilometer") * 0.3) : k.n("kosten");
                double zuzahlung = r2(Math.min(kosten, Math.max(5, Math.min(10, kosten * 0.1))));
                r.daten = objekt().put("kostenBerechnet", kosten).put("zuzahlung", zuzahlung).put("erstattung", r2(Math.max(0, kosten - zuzahlung)));
                r.betrag = kosten;
            }
            case "KIEFERORTHOPAEDIE" -> {
                if (k.n("kig") < 3) throw fehler("Kieferorthopädische Behandlungen werden ab KIG-Grad 3 übernommen.", "kig");
                if (k.personAlter("person") >= 18 && !k.wahr("kieferchirurgisch")) {
                    throw fehler("Bei Erwachsenen übernehmen wir die Kosten nur bei schweren Kieferanomalien mit kombiniert kieferchirurgischer Behandlung.", "kieferchirurgisch");
                }
                double kosten = k.n("kosten");
                r.betrag = kosten;
                r.daten = objekt().put("kassenanteil", r2(kosten * 0.8)).put("eigenanteilVorlaeufig", r2(kosten * 0.2));
                r.hinweise.add("Ihren Eigenanteil von 20 % erstatten wir nach erfolgreichem Abschluss der Behandlung.");
            }
            case "KUENSTLICHE_BEFRUCHTUNG" -> {
                if (!k.ist("verheiratet", "JA")) throw fehler("Die Krankenkasse darf Kosten nur für verheiratete Paare übernehmen.", "verheiratet");
                int alter = k.alter();
                int alterPartner = Datum.alterAm(k.s("geburtsdatumPartner"), k.heute);
                boolean herr = "HERR".equals(k.p("anrede"));
                int eigeneMax = herr ? 50 : 40, partnerMax = herr ? 40 : 50;
                if (alter < 25 || alterPartner < 25) throw fehler("Beide Partner müssen mindestens 25 Jahre alt sein.");
                if (alter > eigeneMax || alterPartner > partnerMax) throw fehler("Die Altersgrenze für eine Kostenbeteiligung ist überschritten.");
                int maxVersuche = k.ist("methode", "IUI") ? 8 : 3;
                if (k.n("versuch") > maxVersuche) throw fehler("Für diese Methode übernehmen wir höchstens " + maxVersuche + " Versuche.", "versuch");
                int quote = "PREMIUM".equals(k.p("tarif")) ? 75 : 50;
                r.betrag = k.n("kosten");
                r.daten = objekt().put("zuschussProzent", quote).put("zuschuss", r2(k.n("kosten") * quote / 100));
            }
            case "PSYCHOTHERAPIE" -> {
                if (k.n("absagen") < 5) {
                    throw fehler("Bitte weisen Sie mindestens 5 Absagen von Praxen mit Kassenzulassung nach oder nutzen Sie die Terminservicestelle (116117).", "absagen");
                }
            }
            case "DIGA" -> {
                Fachwerte.Diga diga = Fachwerte.DIGA_LISTE.stream().filter(x -> x.id().equals(k.s("diga"))).findFirst()
                        .orElseThrow(() -> fehler("Bitte wählen Sie eine gültige Option.", "diga", 400));
                repo.vonBenutzerUndTyp(k.b.id, "DIGA").stream()
                        .filter(v -> diga.id().equals(v.path("daten").path("diga").asString())
                                && List.of("EINGEREICHT", "IN_BEARBEITUNG", "GENEHMIGT").contains(v.path("status").asString())
                                && Datum.tageZwischen(Datum.parse(v.path("erstelltAm").asString()), k.heute) < diga.dauerTage())
                        .findFirst().ifPresent(v -> {
                            throw fehler("Für „" + diga.name() + "“ besteht bereits eine laufende Verordnung (" + v.path("vorgangsnummer").asString() + ").", "diga", 409);
                        });
                r.daten = objekt().put("digaName", diga.name()).put("preis", diga.preis()).put("laufzeitTage", diga.dauerTage());
                r.betrag = diga.preis();
                if (k.ist("weg", "REZEPT")) {
                    r.daten.put("freischaltcode", "VP" + Ids.zufall(6).toUpperCase(Locale.ROOT)
                            + Long.toString(zeit.jetzt().toEpochMilli(), 36).toUpperCase(Locale.ROOT).substring(2));
                    r.folgeStatus = "GENEHMIGT";
                    r.folgeText = "Rezept geprüft, Freischaltcode erzeugt";
                }
            }
            case "DMP" -> {
                boolean bereits = repo.vonBenutzerUndTyp(k.b.id, "DMP").stream().anyMatch(v -> JsWerte.gleich(v.path("daten").path("programm"), k.w("programm"))
                        && !List.of("ABGELEHNT", "STORNIERT").contains(v.path("status").asString()));
                if (bereits) throw fehler("Sie sind bereits in dieses Programm eingeschrieben oder die Einschreibung wird geprüft.", "programm", 409);
                r.titel = "DMP: " + Fachwerte.DMP_PROGRAMME.getOrDefault(k.s("programm"), "undefined");
            }
            case "ZUZAHLUNGSBEFREIUNG" -> zuzahlungsbefreiung(k, r);
            case "PFLEGEGRAD" -> pflegegrad(k, r);
            case "VERHINDERUNGSPFLEGE" -> {
                JsonNode akte = k.pflegegradMindestens(2);
                long tage = k.zeitraum();
                if (tage > Fachwerte.VERHINDERUNGSPFLEGE_MAX_TAGE) {
                    throw fehler("Verhinderungspflege ist bis zu " + Fachwerte.VERHINDERUNGSPFLEGE_MAX_TAGE / 7 + " Wochen pro Jahr möglich.", "bis");
                }
                double rest = Bestaende.gemeinsamesBudgetRest(akte, k.s("von").substring(0, 4));
                double max = rest;
                if (k.ist("ersatzpflege", "VERWANDT")) max = Math.min(max, Fachwerte.PFLEGEGELD[akte.path("pflegegrad").asInt()] * 2);
                double erstattbar = r2(Math.min(k.n("kosten"), max));
                if (erstattbar <= 0) throw fehler("Ihr Jahresbudget für Verhinderungs- und Kurzzeitpflege ist ausgeschöpft.");
                r.betrag = k.n("kosten");
                r.daten = objekt().put("erstattbar", erstattbar).put("budgetRest", rest).put("tage", tage);
                if (erstattbar < k.n("kosten")) r.hinweise.add("Voraussichtlich erstattungsfähig: " + euro(erstattbar) + ".");
            }
            case "KURZZEITPFLEGE" -> {
                JsonNode akte = k.pflegegradMindestens(2);
                long tage = k.zeitraum();
                if (tage > Fachwerte.KURZZEITPFLEGE_MAX_TAGE) {
                    throw fehler("Kurzzeitpflege ist bis zu " + Fachwerte.KURZZEITPFLEGE_MAX_TAGE / 7 + " Wochen pro Jahr möglich.", "bis");
                }
                double rest = Bestaende.gemeinsamesBudgetRest(akte, k.s("von").substring(0, 4));
                r.betrag = k.n("kosten");
                r.daten = objekt().put("erstattbar", r2(Math.min(k.n("kosten"), rest))).put("budgetRest", rest).put("tage", tage);
            }
            case "PFLEGEHILFSMITTEL" -> {
                k.pflegegradMindestens(1);
                if (k.ist("art", "VERBRAUCH")) {
                    boolean laufend = repo.vonBenutzerUndTyp(k.b.id, "PFLEGEHILFSMITTEL").stream()
                            .anyMatch(v -> "VERBRAUCH".equals(v.path("daten").path("art").asString()) && "GENEHMIGT".equals(v.path("status").asString()));
                    if (laufend) {
                        throw fehler("Sie erhalten bereits regelmäßig Pflegehilfsmittel zum Verbrauch. Änderungen teilen Sie bitte Ihrem Lieferanten mit.", "art", 409);
                    }
                    r.daten = objekt().put("monatsbudget", Fachwerte.PFLEGEHILFSMITTEL_MONAT);
                    r.folgeStatus = "GENEHMIGT";
                    r.folgeText = "Monatliche Versorgung bis " + euro(Fachwerte.PFLEGEHILFSMITTEL_MONAT) + " genehmigt";
                }
            }
            case "WOHNUMFELD" -> {
                k.pflegegradMindestens(1);
                if (k.ist("eigentum", "MIETE") && !k.wahr("zustimmungVermieter")) {
                    throw fehler("Bitte holen Sie vor dem Umbau die Zustimmung Ihres Vermieters ein.", "zustimmungVermieter", 400);
                }
                double kosten = k.n("kosten");
                r.betrag = kosten;
                r.daten = objekt().put("zuschuss", Math.min(kosten, Fachwerte.WOHNUMFELD_MAX));
                if (kosten > Fachwerte.WOHNUMFELD_MAX) r.hinweise.add("Der Zuschuss ist auf " + euro(Fachwerte.WOHNUMFELD_MAX) + " je Maßnahme begrenzt.");
            }
            case "ENTLASTUNGSBETRAG" -> {
                JsonNode akte = k.pflegegradMindestens(1);
                String monat = k.s("leistungsmonat").substring(0, 7);
                double verfuegbar = Bestaende.entlastungVerfuegbar(akte, k.datum("leistungsmonat"));
                double betrag = k.n("betrag");
                if (verfuegbar <= 0) throw fehler("Ihr Entlastungsbetrag für diesen Zeitraum ist bereits ausgeschöpft.");
                r.betrag = betrag;
                r.titel = "Entlastungsbetrag " + monat.substring(5) + "/" + monat.substring(0, 4);
                r.daten = objekt().put("monat", monat).put("erstattbar", r2(Math.min(betrag, verfuegbar))).put("verfuegbar", verfuegbar);
            }
            case "PFLEGEPERSON" -> {
                boolean rv = k.n("stunden") >= Fachwerte.PFLEGEPERSON_MINDEST_STUNDEN && k.n("tage") >= 2 && k.n("erwerbsstunden") <= 30;
                r.daten = objekt().put("rentenversicherungspflichtig", rv);
                r.hinweise.add(rv ? "Wir zahlen für die Pflegeperson Beiträge zur Rentenversicherung."
                        : "Die Voraussetzungen für Rentenversicherungsbeiträge sind nicht erfüllt (mind. 10 Stunden an 2 Tagen, höchstens 30 Stunden Erwerbstätigkeit).");
            }
            case "ARBEITGEBERWECHSEL" -> {
                if (k.datum("beginn").isBefore(k.heute.minusDays(42))) {
                    throw fehler("Der Beginn liegt mehr als 6 Wochen zurück. Bitte wenden Sie sich an Ihren Arbeitgeber, der uns die Anmeldung übermittelt.", "beginn");
                }
                if (k.n("brutto") * 12 > Grenzwerte.fuer(zeit.heute()).jahresarbeitsentgeltgrenze()) {
                    r.hinweise.add("Ihr Entgelt liegt über der Versicherungspflichtgrenze. Sie werden freiwilliges Mitglied – wir beraten Sie gern.");
                }
                if (k.ist("art", "MINIJOB")) {
                    r.hinweise.add("Bei einem Minijob besteht keine eigene Versicherungspflicht. Bitte prüfen Sie, ob eine Familienversicherung möglich ist.");
                }
                r.titel = "Neuer Arbeitgeber: " + k.s("arbeitgeber");
            }
            case "BESCHAEFTIGUNGSENDE" -> {
                if (!"ANGESTELLT".equals(k.beschaeftigung())) throw fehler("Diese Meldung ist nur für Beschäftigte vorgesehen.");
                if (k.ist("anschluss", "KEINE")) {
                    r.hinweise.add("Ohne Anschlussversicherung führen wir Ihre Versicherung als freiwillige Mitgliedschaft fort (obligatorische Anschlussversicherung). Bitte reichen Sie Ihre Einkommensnachweise ein.");
                }
            }
            case "SELBSTSTAENDIGKEIT" -> {
                boolean selbst = "SELBSTSTAENDIG".equals(k.beschaeftigung());
                if (k.ist("ereignis", "ENDE") && !selbst) throw fehler("Für Sie ist keine Selbstständigkeit gespeichert.", "ereignis");
                if (k.ist("ereignis", "BEGINN") && selbst) throw fehler("Sie sind bereits als selbstständig gespeichert.", "ereignis");
                if (k.ist("ereignis", "BEGINN") && k.ist("hauptberuflich", "JA")) {
                    double beitrag = Berechnungen.beitrag("SELBSTSTAENDIG", k.n("einkommen"), kinderAnzahl(k), k.alter(), k.ist("krankengeld", "JA"), zeit.heute()).summeVersicherter();
                    r.daten = objekt().put("voraussichtlicherBeitrag", beitrag);
                    r.hinweise.add("Ihr voraussichtlicher Monatsbeitrag: " + euro(beitrag) + ".");
                }
            }
            case "STUDIUM" -> {
                if (k.alter() >= 30) r.hinweise.add("Ab dem 30. Lebensjahr ist eine studentische Versicherung nur in Ausnahmefällen möglich. Wir prüfen Ihren Fall.");
            }
            case "AUSBILDUNG" -> {
                k.zeitraum("beginn", "ende");
                if (k.n("verguetung") <= 325) r.hinweise.add("Bei einer Vergütung bis 325 € trägt Ihr Ausbildungsbetrieb die Beiträge allein.");
            }
            case "RENTE" -> {
                double jahre = Datum.tageZwischen(Datum.parse(k.p("mitgliedSeit")), k.heute) / 365.0;
                r.daten = objekt().put("kvdrVoraussichtlich", jahre >= 25);
                r.hinweise.add(jahre >= 25 ? "Sie erfüllen voraussichtlich die Vorversicherungszeit für die Krankenversicherung der Rentner."
                        : "Wir prüfen, ob Sie die Vorversicherungszeit für die Krankenversicherung der Rentner erfüllen.");
            }
            case "AUSLAND" -> {
                k.zeitraum();
                if (k.ist("eu", "NEIN")) {
                    r.hinweise.add("Außerhalb von EU/EWR/Schweiz besteht kein gesetzlicher Versicherungsschutz. Wir empfehlen eine private Auslandsreise-Krankenversicherung.");
                }
                if (k.ist("art", "WOHNSITZ")) {
                    r.hinweise.add("Mit der Verlegung des Wohnsitzes kann Ihre Mitgliedschaft enden. Eine Beraterin bzw. ein Berater meldet sich bei Ihnen.");
                }
            }
            case "KUENDIGUNG" -> kuendigung(k, r);
            case "EINKOMMEN" -> {
                double neu = Berechnungen.beitrag(k.beschaeftigung(), k.n("einkommen"), kinderAnzahl(k), k.alter(), true, zeit.heute()).summeVersicherter();
                double alt = Berechnungen.beitrag(k.beschaeftigung(), bruttoMonat(k), kinderAnzahl(k), k.alter(), true, zeit.heute()).summeVersicherter();
                r.daten = objekt().put("beitragAlt", alt).put("beitragNeu", neu);
                r.hinweise.add("Ihr Beitrag ändert sich voraussichtlich von " + euro(alt) + " auf " + euro(neu) + " monatlich.");
            }
            case "STEUERBESCHEID" -> {
                boolean doppelt = repo.vonBenutzerUndTyp(k.b.id, "STEUERBESCHEID").stream()
                        .anyMatch(v -> JsWerte.gleich(v.path("daten").path("jahr"), k.w("jahr")) && !"STORNIERT".equals(v.path("status").asString()));
                if (doppelt) throw fehler("Der Bescheid für " + k.s("jahr") + " liegt uns bereits vor.", "jahr", 409);
                r.titel = "Einkommensteuerbescheid " + k.s("jahr");
            }
            case "RATENZAHLUNG" -> {
                double offen = bestaende.offenerBeitrag(k.b.id);
                if (offen <= 0) throw fehler("Für Sie bestehen keine offenen Beitragsforderungen.");
                if (k.offenerVorgang("RATENZAHLUNG").isPresent() || k.offenerVorgang("STUNDUNG").isPresent()) {
                    throw fehler("Es liegt bereits ein Antrag auf Ratenzahlung oder Stundung vor.", null, 409);
                }
                double anzahl = k.n("anzahlRaten");
                double rate = r2(offen / anzahl);
                if (rate < 50) throw fehler("Eine Rate muss mindestens 50 € betragen. Bitte wählen Sie weniger Raten.", "anzahlRaten");
                ArrayNode raten = json.createArrayNode();
                for (int i = 0; i < (int) anzahl; i++) {
                    raten.addObject().put("faellig", Datum.plusMonate(k.datum("ersteRate"), i).toString()).put("betrag", rate);
                }
                r.betrag = offen;
                r.daten = objekt().put("offen", offen).put("rate", rate);
                r.daten.set("raten", raten);
            }
            case "STUNDUNG" -> {
                double offen = bestaende.offenerBeitrag(k.b.id);
                if (offen <= 0) throw fehler("Für Sie bestehen keine offenen Beitragsforderungen.");
                if (k.datum("bis").isAfter(Datum.plusMonate(k.heute, 6))) throw fehler("Eine Stundung ist höchstens für 6 Monate möglich.", "bis");
                if (!k.datum("bis").isAfter(k.heute)) throw fehler("Das Datum muss in der Zukunft liegen.", "bis", 400);
                if (k.offenerVorgang("RATENZAHLUNG").isPresent() || k.offenerVorgang("STUNDUNG").isPresent()) {
                    throw fehler("Es liegt bereits ein Antrag auf Ratenzahlung oder Stundung vor.", null, 409);
                }
                r.betrag = offen;
                r.daten = objekt().put("offen", offen).put("stundungszinsProzent", 0.5);
            }
            case "GEBURT" -> {
                if (Datum.tageZwischen(k.datum("geburtsdatum"), k.heute) > 365) {
                    throw fehler("Für Kinder, die älter als ein Jahr sind, nutzen Sie bitte die Anmeldung zur Familienversicherung.", "geburtsdatum");
                }
                String vorname = k.s("vorname").strip().toLowerCase(Locale.ROOT);
                if (k.familie.stream().anyMatch(f -> f.path("vorname").asString().toLowerCase(Locale.ROOT).equals(vorname)
                        && JsWerte.gleich(f.path("geburtsdatum"), k.w("geburtsdatum")))) {
                    throw fehler("Dieses Kind ist bereits angemeldet.", "vorname", 409);
                }
                // Dieselben Regeln wie bei der Anmeldung zur Familienversicherung (Einkommen des anderen Elternteils, Wahlrecht)
                Familienregeln.Kontext rk = familienkontext.regeln(k.b, null);
                double eigenes = bruttoMonat(k) > 0 ? bruttoMonat(k) : k.n("eigenesEinkommen");
                Familienregeln.Ergebnis e = Familienregeln.pruefen(Familienangaben.ausGeburt(k.d),
                        new Familienregeln.Kontext(rk.heute(), Double.isNaN(eigenes) ? 0 : eigenes, rk.mitgliedFamilienversichert(), rk.partnerVorhanden()));
                Optional<Familienregeln.Grund> nicht = e.gruende().stream().filter(g -> g.art() == Familienregeln.Einstufung.NICHT_MOEGLICH).findFirst();
                if (nicht.isPresent()) throw fehler(nicht.get().text(), Familienangaben.geburtFeld(nicht.get()));
                e.gruende().forEach(g -> r.hinweise.add(g.text()));
                r.titel = "Geburt von " + k.s("vorname") + " " + k.s("nachname");
            }
            case "ELTERNZEIT" -> {
                long tage = k.zeitraum();
                if (tage > 3 * 366) throw fehler("Elternzeit kann höchstens 3 Jahre je Kind betragen.", "bis");
                Optional<ObjectNode> kind = k.angehoeriger(k.s("kind"));
                if (kind.isPresent() && Datum.alterAm(kind.get().path("geburtsdatum").asString(), k.datum("bis")) >= 8) {
                    throw fehler("Elternzeit ist bis zum 8. Geburtstag des Kindes möglich.", "bis");
                }
                if (!k.ist("teilzeit", "JA")) r.hinweise.add("Während der Elternzeit sind Sie beitragsfrei versichert, solange Sie Elterngeld beziehen oder Elternzeit nehmen.");
            }
            case "FAMILIENSTAND" -> {
                if (k.ist("familienstand", String.valueOf(k.p("familienstand")))) throw fehler("Dieser Familienstand ist bereits gespeichert.", "familienstand", 400);
                if (k.ist("familienstand", "VERHEIRATET") || k.ist("familienstand", "LEBENSPARTNERSCHAFT")) {
                    r.hinweise.add("Ist Ihr Partner bzw. Ihre Partnerin nicht selbst versichert? Dann prüfen Sie die kostenlose Familienversicherung.");
                }
                if (k.wahr("namensaenderung")) r.hinweise.add("Bitte beantragen Sie die Namensänderung zusätzlich unter „Persönliche Daten“.");
                r.folgeStatus = "GENEHMIGT";
                r.folgeText = "Familienstand gespeichert";
            }
            case "FAMILIENVERSICHERUNG" -> {
                Familienantrag.Pruefung p = Familienantrag.pruefen(k.d, familienkontext.regeln(k.b, null), familienkontext.laufend(k.b, null));
                // Beim Absenden sind Verstöße Fehler mit Feldbezug; in der Vorabprüfung erscheinen sie als Hinweis in der Übersicht
                if (!p.fehler().isEmpty() && !k.trocken) {
                    throw new ApiFehler(422, p.fehler().getFirst().meldung(), p.fehler().getFirst().feld(), "FAMILIENVERSICHERUNG", p.fehler());
                }
                p.fehler().forEach(x -> r.hinweise.add(x.meldung()));
                r.hinweise.addAll(p.hinweise());
                r.titel = "Familienversicherung für " + String.join(", ", p.personen().stream().map(Familienantrag.PersonErgebnis::vorname).filter(x -> !x.isEmpty()).toList());
                r.daten = objekt();
                r.daten.set("vorpruefung", Familienantrag.vorpruefung(p));
            }
            case "FAMILIE_FRAGEBOGEN" -> {
                ObjectNode f = k.angehoeriger(k.s("angehoeriger")).orElseThrow(() -> fehler("Bitte wählen Sie eine familienversicherte Person.", "angehoeriger", 400));
                Familienregeln.Ergebnis pruefung = Familienregeln.pruefen(Familienangaben.ausFragebogen(f, k.d, k.heute),
                        familienkontext.regeln(k.b, f.path("id").asString()));
                boolean ende = pruefung.einstufung() == Familienregeln.Einstufung.NICHT_MOEGLICH;
                if (!k.trocken) {
                    repo.vonBenutzerUndTyp(k.b.id, "FAMILIE_FRAGEBOGEN").stream().filter(v -> "RUECKFRAGE".equals(v.path("status").asString())
                                    && f.path("id").asString().equals(v.path("daten").path("familienmitgliedId").asString(f.path("id").asString()))).findFirst()
                            .ifPresent(offen -> {
                                vorgaenge.statusSetzen(offen, "IN_BEARBEITUNG", "Fragebogen für " + f.path("vorname").asString() + " beantwortet", k.b.vollerName());
                                repo.speichern(offen);
                            });
                }
                // Angaben sind zugleich der Nachweis: Ausbildung, Tätigkeit und Einkommen werden übernommen (Ende neu berechnet)
                if (!k.trocken && !ende) {
                    de.vitaplus.familie.Familienfristen.uebernehmen(f, k.d, k.heute);
                    familie.speichern(f);
                }
                r.titel = "Fragebogen Familienversicherung – " + f.path("vorname").asString() + " " + f.path("nachname").asString();
                r.daten = objekt().put("familienmitgliedId", f.path("id").asString()).put("voraussetzungEntfallen", ende);
                if (ende) {
                    r.hinweise.add("Nach Ihren Angaben sind die Voraussetzungen der Familienversicherung möglicherweise entfallen. Wir prüfen das und melden uns.");
                    pruefung.gruende().stream().filter(g -> g.art() == Familienregeln.Einstufung.NICHT_MOEGLICH).forEach(g -> r.hinweise.add(g.text()));
                }
            }
            case "TODESFALL" -> {
                Optional<Benutzer> v = k.wahr("versichertennummer") ? benutzer.nachVersichertennummer(k.s("versichertennummer")) : Optional.empty();
                r.daten = objekt();
                if (v.isPresent()) r.daten.put("verstorbenerBenutzerId", v.get().id);
                else r.daten.putNull("verstorbenerBenutzerId");
            }
            case "STAMMDATEN_KORREKTUR" -> {
                if (k.ist("feld", "GEBURTSDATUM") && !k.s("richtig").matches("^\\d{2}\\.\\d{2}\\.\\d{4}$")) {
                    throw fehler("Bitte geben Sie das Datum im Format TT.MM.JJJJ an.", "richtig", 400);
                }
            }
            case "STAATSANGEHOERIGKEIT" -> {
                String bisher = k.p("staatsangehoerigkeit") == null ? "" : k.p("staatsangehoerigkeit");
                if (k.s("staatsangehoerigkeit").strip().equalsIgnoreCase(bisher)) {
                    throw fehler("Diese Staatsangehörigkeit ist bereits gespeichert.", "staatsangehoerigkeit", 400);
                }
            }
            case "WIDERSPRUCH" -> widerspruch(k, r);
            case "DATENSCHUTZANFRAGE" -> {
                if (k.ist("recht", "AUSKUNFT") || k.ist("recht", "UEBERTRAGBARKEIT")) {
                    r.hinweise.add("Wir stellen Ihre Daten zusammen. Sie erhalten die Auskunft nach der Bearbeitung als PDF und als JSON-Datei in Ihrem Postfach "
                            + "(gesetzliche Frist: ein Monat).");
                } else if (k.ist("recht", "LOESCHUNG")) {
                    r.hinweise.add("Bitte beachten Sie: Sozialdaten unterliegen gesetzlichen Aufbewahrungsfristen und können erst danach gelöscht werden.");
                }
            }
            case "LEISTUNGSAUSKUNFT" -> {
                k.zeitraum();
                r.folgeStatus = "GENEHMIGT";
                r.folgeText = "Patientenquittung erstellt";
                r.hinweise.add("Ihre Leistungsauskunft finden Sie unter „Dokumente“.");
            }
            case "RUECKRUF" -> {
                LocalDate d = k.datum("datum");
                String land = de.vitaplus.gemeinsam.Kalender.bundesland(k.b);
                if (!de.vitaplus.gemeinsam.Kalender.istArbeitstag(d, land)) {
                    String grund = de.vitaplus.gemeinsam.Kalender.feiertag(d, land).map(f -> "Am " + Datum.format(d) + " ist " + f + ". ")
                            .orElse("Rückrufe sind montags bis freitags von 8 bis 20 Uhr möglich. ");
                    throw fehler(grund + "Nächster möglicher Tag: " + de.vitaplus.gemeinsam.Kalender.text(de.vitaplus.gemeinsam.Kalender.naechsterArbeitstag(d, land)) + ".", "datum", 400);
                }
                String[] fenster = k.s("zeitfenster").split("-");
                double beginn = JsWerte.zahl(fenster[0]), ende = fenster.length > 1 ? JsWerte.zahl(fenster[1]) : Double.NaN;
                if (!(beginn >= 8 && ende <= 20)) throw fehler("Rückrufe sind zwischen 8 und 20 Uhr möglich.", "zeitfenster", 400);
                if (k.s("datum").equals(k.heute.toString()) && zeit.jetztLokal().getHour() + 1 > ende) {
                    java.time.LocalDateTime n = de.vitaplus.gemeinsam.Kalender.naechsteServicezeit(zeit.jetztLokal().plusHours(1), land);
                    int h = n.getHour() % 2 == 0 ? n.getHour() : n.getHour() + 1;
                    String vorschlag = h >= 20 ? de.vitaplus.gemeinsam.Kalender.text(de.vitaplus.gemeinsam.Kalender.plusArbeitstage(n.toLocalDate(), 1, land)) + ", 08:00–10:00 Uhr"
                            : de.vitaplus.gemeinsam.Kalender.text(n.toLocalDate()) + ", %02d:00–%02d:00 Uhr".formatted(h, h + 2);
                    throw fehler("Dieses Zeitfenster ist heute nicht mehr verfügbar. Vorschlag: " + vorschlag + ".", "zeitfenster", 400);
                }
                if (k.offenerVorgang("RUECKRUF").isPresent()) throw fehler("Sie haben bereits einen Rückruf vereinbart.", null, 409);
                r.titel = "Rückruf am " + Datum.format(k.s("datum")) + ", " + fenster[0] + "–" + (fenster.length > 1 ? fenster[1] : "undefined") + " Uhr";
            }
            case "BESCHWERDE" -> r.hinweise.add("Sie erhalten innerhalb von 2 Werktagen eine persönliche Rückmeldung von unserem Beschwerdemanagement.");
            default -> {
                // Formulare ohne Sonderregel (z. B. Heilmittel, Krankentransport, Akteneinsicht)
            }
        }
        return r;
    }

    private static int kinderAnzahl(Kontext k) {
        return k.b.profil.path("kinderAnzahl").asInt(0);
    }

    /** Arbeitstage von {@code von} bis {@code bis} (beide eingeschlossen): Montag bis Freitag ohne gesetzliche Feiertage im Bundesland */
    static long arbeitstage(LocalDate von, LocalDate bis, String land) {
        long n = 0;
        for (LocalDate d = von; !d.isAfter(bis); d = d.plusDays(1)) if (Kalender.istArbeitstag(d, land)) n++;
        return n;
    }

    private static double bruttoMonat(Kontext k) {
        return k.b.profil.path("bruttoMonat").asDouble(0);
    }

    private void zuzahlungsbefreiung(Kontext k, Ergebnis r) {
        String jahr = k.s("jahr");
        repo.vonBenutzerUndTyp(k.b.id, "ZUZAHLUNGSBEFREIUNG").stream()
                .filter(v -> JsWerte.gleich(v.path("daten").path("jahr"), StringNode.valueOf(jahr)) && !List.of("ABGELEHNT", "STORNIERT").contains(v.path("status").asString()))
                .findFirst().ifPresent(v -> {
                    throw fehler("Für " + jahr + " liegt bereits ein Antrag vor (" + v.path("vorgangsnummer").asString() + ").", "jahr", 409);
                });
        Berechnungen.Belastungsgrenze g = Berechnungen.belastungsgrenze(k.n("bruttoeinnahmen"), k.n("angehoerige"), k.n("kinder"), k.wahr("chronisch"));
        double erfasst = bestaende.zuzahlungenSumme(k.b.id, jahr);
        ObjectNode daten = objekt().put("grundlage", g.grundlage()).put("prozent", g.prozent()).put("grenze", g.grenze())
                .put("freibetraege", g.freibetraege()).put("erfasst", erfasst);
        if (k.ist("art", "ERSTATTUNG")) {
            double geleistet = k.n("geleistet");
            if (geleistet <= g.grenze()) {
                throw fehler("Ihre Belastungsgrenze von " + euro(g.grenze()) + " ist mit " + euro(geleistet) + " noch nicht erreicht.", "geleistet");
            }
            r.betrag = r2(geleistet - g.grenze());
            r.titel = "Zuzahlungsbefreiung " + jahr;
            r.daten = daten.put("erstattung", r2(geleistet - g.grenze())).put("plausibel", Math.abs(erfasst - geleistet) < 50);
            return;
        }
        r.betrag = g.grenze();
        r.titel = "Zuzahlungsbefreiung " + jahr + " (Vorauszahlung)";
        r.daten = daten.put("vorauszahlung", g.grenze());
        r.hinweise.add("Nach Zahlung von " + euro(g.grenze()) + " erhalten Sie Ihren Befreiungsausweis.");
    }

    private void pflegegrad(Kontext k, Ergebnis r) {
        if (k.offenerVorgang("PFLEGEGRAD").isPresent()) throw fehler("Es liegt bereits ein Antrag auf einen Pflegegrad vor.", null, 409);
        if (!k.ist("fuer", "SELBST")) {
            Optional<Benutzer> angehoeriger = k.wahr("versichertennummerAngehoeriger")
                    ? benutzer.nachVersichertennummer(k.s("versichertennummerAngehoeriger")) : Optional.empty();
            if (angehoeriger.isEmpty()) throw fehler("Zu dieser Versichertennummer ist keine Person bei der VitaPlus versichert.", "versichertennummerAngehoeriger");
            String name = (k.b.vorname + " " + k.b.nachname).toLowerCase(Locale.ROOT);
            if (!vollmachten.fuerPflege(angehoeriger.get().id, name)) {
                r.hinweise.add("Bitte reichen Sie eine Vollmacht der pflegebedürftigen Person nach.");
                r.daten = objekt().put("vollmachtFehlt", true);
            }
            return;
        }
        Optional<JsonNode> akte = bestaende.pflegeakte(k.b.id);
        int grad = akte.map(a -> a.path("pflegegrad").asInt()).orElse(0);
        if (k.ist("antragsart", "ERST") && akte.isPresent() && grad > 0) {
            throw fehler("Sie haben bereits Pflegegrad " + grad + ". Bitte beantragen Sie eine Höherstufung.", "antragsart", 409);
        }
        if (k.ist("antragsart", "HOEHER") && akte.isEmpty()) throw fehler("Eine Höherstufung setzt einen bestehenden Pflegegrad voraus.", "antragsart");
        if (k.ist("antragsart", "HOEHER") && grad == 5) throw fehler("Sie haben bereits den höchsten Pflegegrad.", "antragsart");
        if (k.ist("begutachtung", "TELEFON") && !k.ist("antragsart", "HOEHER")) {
            throw fehler("Ein Telefoninterview ist nur bei Höherstufungen möglich.", "begutachtung", 400);
        }
        JsonNode bereiche = k.w("bereiche");
        if (!bereiche.isArray() || bereiche.isEmpty()) throw fehler("Bitte wählen Sie mindestens einen Bereich.", "bereiche", 400);
        r.titel = k.ist("antragsart", "HOEHER") ? "Höherstufung Pflegegrad" : "Antrag auf Pflegegrad";
    }

    /**
     * Kündigung bzw. Wechsel weg nach den Kassenwahlregeln (Eingang der Erklärung heute). Ein Wechsel zu einer anderen
     * gesetzlichen Kasse läuft über das Meldeverfahren (nach dem Einreichen); sonst endet die Mitgliedschaft zum Termin,
     * wirksam erst mit Nachweis der Anschlussversicherung.
     */
    private void kuendigung(Kontext k, Ergebnis r) {
        ObjectNode angaben = k.d.deepCopy();
        angaben.put("wahlerklaerungAm", k.heute.toString());
        de.vitaplus.kassenwahl.Kassenwahlregeln.Ergebnis e = de.vitaplus.kassenwahl.Kassenwahlregeln.kuendigung(angaben, kassenwahlkontext.mitglied(k.b));
        java.util.Optional<de.vitaplus.kassenwahl.Kassenwahlregeln.Grund> nicht = e.ausschluss();
        if (nicht.isPresent()) throw fehler(nicht.get().text(), formularFeld(k, nicht.get().feld(), "grund"));
        // Meldeverfahren sofort nur bei eindeutigem Ergebnis; Fälle zur persönlichen Prüfung entscheidet die Sachbearbeitung
        boolean meldung = e.meldung() && e.einstufung() != de.vitaplus.kassenwahl.Kassenwahlregeln.Einstufung.PRUEFUNG;
        if (meldung && meldeverfahren.laufenderWechsel(k.b.id)) {
            throw fehler("Es läuft bereits ein Kassenwechsel. Warten Sie die Antwort der anderen Krankenkasse ab.", "grund", 409);
        }
        double offen = bestaende.offenerBeitrag(k.b.id);
        r.hinweise.addAll(e.klartext());
        if (offen > 0) r.hinweise.add("Bitte begleichen Sie offene Beiträge in Höhe von " + euro(offen) + ".");
        r.titel = e.meldung() ? "Wechsel zur " + k.s("neueKasse") : "Kündigung der Mitgliedschaft";
        r.daten = objekt().put("art", e.art() == null ? null : e.art().name()).put("einstufung", e.einstufung().name()).put("meldung", meldung)
                .put("endeZum", e.endeBisher() == null ? null : e.endeBisher().toString())
                .put("beginnNeu", e.beginnNeu() == null ? null : e.beginnNeu().toString())
                .put("nachweisBis", e.nachweisBis() == null ? null : e.nachweisBis().toString())
                .put("offeneBeitraege", offen);
    }

    /** Feld eines Regelgrunds, wenn das Formular es hat – sonst das Ersatzfeld (der Grund steht dann über dem Formular) */
    private static String formularFeld(Kontext k, String feld, String ersatz) {
        if (feld == null) return ersatz;
        return Formularkatalog.alleFelder(k.def).stream().anyMatch(f -> feld.equals(f.path("name").asString())) ? feld : ersatz;
    }

    private void widerspruch(Kontext k, Ergebnis r) {
        ObjectNode bezug = repo.eigener(k.s("bezugVorgangId"), k.b.id).filter(Vorgaenge::widerspruchsfaehig)
                .orElseThrow(() -> fehler("Gegen diesen Vorgang ist kein Widerspruch möglich.", "bezugVorgangId", 400));
        String bescheid = bezug.hasNonNull("bescheidAm") && !bezug.path("bescheidAm").asString().isEmpty()
                ? bezug.path("bescheidAm").asString() : bezug.path("geaendertAm").asString().substring(0, 10);
        // Bekanntgabe gilt am vierten Tag nach Versand als erfolgt (§ 37 Abs. 2 SGB X); fällt das Fristende auf einen Samstag,
        // Sonntag oder Feiertag, endet die Frist am nächsten Arbeitstag (§ 26 Abs. 3 SGB X)
        LocalDate fristEnde = de.vitaplus.gemeinsam.Kalender.fristende(Datum.plusMonate(Datum.parse(bescheid).plusDays(4), 1), de.vitaplus.gemeinsam.Kalender.bundesland(k.b));
        if (k.heute.isAfter(fristEnde)) throw fehler("Die Widerspruchsfrist ist am " + Datum.format(fristEnde) + " abgelaufen.", "bezugVorgangId");
        boolean bereits = repo.widerspruchGegen(bezug.path("id").asString());
        if (bereits) throw fehler("Gegen diese Entscheidung haben Sie bereits Widerspruch eingelegt.", "bezugVorgangId", 409);
        r.titel = "Widerspruch gegen " + bezug.path("vorgangsnummer").asString();
        r.daten = objekt().put("bezugVorgangsnummer", bezug.path("vorgangsnummer").asString()).put("fristEnde", fristEnde.toString())
                .put("widerspruchsfristTage", Fachwerte.WIDERSPRUCHSFRIST_TAGE);
    }

    /**
     * Formulardaten mit den Dateien je Dateifeld: Anhänge tragen das Feld, zu dem sie hochgeladen wurden; Anhänge ohne
     * Zuordnung gehören zum ersten Dateifeld (bisher immer „anhaenge“).
     */
    private ObjectNode dateienJeFeld(JsonNode def, ObjectNode daten, ArrayNode anhaenge) {
        ObjectNode mitDateien = daten.deepCopy();
        List<String> felder = Formularkatalog.alleFelder(def).stream().filter(f -> "datei".equals(f.path("typ").asString())).map(f -> f.path("name").asString()).toList();
        String erstes = felder.isEmpty() ? "anhaenge" : felder.getFirst();
        for (String feld : felder.isEmpty() ? List.of("anhaenge") : felder) {
            ArrayNode liste = mitDateien.putArray(feld);
            for (JsonNode a : anhaenge) if (a.path("feld").asString(erstes).equals(feld)) liste.add(a);
        }
        return mitDateien;
    }

    // ------------------------------------------------------------------ Einreichen

    private void nachEinreichen(Benutzer b, ObjectNode v, JsonNode def, Ergebnis e) {
        if (e.folgeStatus != null) vorgaenge.statusSetzen(v, e.folgeStatus, e.folgeText == null ? "Automatisch bearbeitet" : e.folgeText, "System");
        // Bearbeitungszeit in Arbeitstagen (ohne Wochenenden und Feiertage im Bundesland der versicherten Person)
        v.put("fristBis", de.vitaplus.gemeinsam.Kalender.plusArbeitstage(zeit.heute(), def.path("bearbeitungTage").asInt(), de.vitaplus.gemeinsam.Kalender.bundesland(b)).toString());
        ObjectNode daten = (ObjectNode) v.path("daten");
        String typ = v.path("typ").asString();
        if ("KUENDIGUNG".equals(typ) && JsWerte.wahr(daten.path("meldung"))) {
            // Wechsel zu einer anderen gesetzlichen Kasse: Meldeverfahren mit der (simulierten) neuen Kasse
            ObjectNode m = meldeverfahren.abgang(b, daten, v.path("id").asString());
            daten.put("meldungId", m.path("id").asString());
            vorgaenge.statusSetzen(v, "EINGEREICHT", "Wechsel an die " + daten.path("neueKasse").asString() + " (Demo) übermittelt – deren Aufnahmebestätigung steht aus",
                    "System");
        }
        if ("GEBURT".equals(typ)) {
            ObjectNode f = objekt();
            f.put("id", Ids.neu("f"));
            f.put("hauptversicherterId", b.id);
            f.set("vorname", daten.path("vorname"));
            f.set("nachname", daten.path("nachname"));
            f.set("geburtsdatum", daten.path("geburtsdatum"));
            if (daten.has("geschlecht")) f.set("geschlecht", daten.path("geschlecht"));
            f.put("beziehung", "KIND");
            f.put("status", "BEANTRAGT");
            f.put("einkommenMonat", 0);
            f.put("inAusbildung", false);
            f.put("anderweitigVersichert", false);
            f.put("beantragtAm", zeit.heute().toString());
            f.put("vorgangId", v.path("id").asString());
            familie.anlegen(f);
            daten.put("familienmitgliedId", f.path("id").asString());
        }
        if ("FAMILIENVERSICHERUNG".equals(typ) && daten.path("personen").isArray()) {
            for (int i = 0; i < daten.path("personen").size(); i++) {
                ObjectNode p = (ObjectNode) daten.path("personen").get(i);
                ObjectNode f = Familienantrag.mitglied(p, daten.path("vorpruefung").path(i));
                f.put("id", Ids.neu("f"));
                f.put("hauptversicherterId", b.id);
                f.put("status", "BEANTRAGT");
                f.put("beantragtAm", zeit.heute().toString());
                f.put("vorgangId", v.path("id").asString());
                familie.anlegen(f);
                p.put("familienmitgliedId", f.path("id").asString());
            }
        }
        if ("FAMILIENSTAND".equals(typ)) {
            b.profil.set("familienstand", daten.path("familienstand"));
            benutzer.speichern(b);
        }
        if ("DIGA".equals(typ) && "GENEHMIGT".equals(v.path("status").asString())) {
            postfach.nachricht(b, "Ihr Freischaltcode für " + daten.path("digaName").asString(),
                    anrede(b) + ",\n\nIhr Freischaltcode lautet: " + daten.path("freischaltcode").asString()
                            + "\n\nGeben Sie den Code in der App ein. Die Nutzung ist für " + daten.path("laufzeitTage").asInt() + " Tage freigeschaltet.\n\nIhre VitaPlus",
                    Postfach.Optionen.von("LEISTUNG", null).zumVorgang(v.path("id").asString()).alsWichtig());
        }
        if ("LEISTUNGSAUSKUNFT".equals(typ)) {
            ObjectNode dok = objekt();
            dok.put("id", Ids.neu("d"));
            dok.put("benutzerId", b.id);
            dok.put("typ", "PATIENTENQUITTUNG");
            dok.put("bezeichnung", "Leistungsauskunft " + Datum.format(daten.path("von").asString()) + "–" + Datum.format(daten.path("bis").asString()));
            dok.put("angefordertAm", zeit.jetztIso());
            dok.put("dateiname", "Leistungsauskunft_" + daten.path("von").asString() + "_" + daten.path("bis").asString() + ".pdf");
            ObjectNode parameter = dok.putObject("parameter");
            parameter.set("von", daten.path("von"));
            parameter.set("bis", daten.path("bis"));
            List<String> bereiche = new ArrayList<>();
            daten.path("bereiche").forEach(x -> bereiche.add(JsWerte.text(x)));
            parameter.put("bereiche", String.join(",", bereiche));
            dokumente.anlegen(dok);
        }
        if ("DATENSCHUTZANFRAGE".equals(typ) && "GENEHMIGT".equals(v.path("status").asString())) {
            protokoll.eintragen(b.id, b.id, "DATENAUSKUNFT", "Datenauskunft (" + JsWerte.text(daten.path("recht")) + ") bereitgestellt", null, Protokoll.Stufe.INFO);
        }
        if ("BESCHWERDE".equals(typ)) v.put("zustaendig", "Beschwerdemanagement");
        if (!"GENEHMIGT".equals(e.folgeStatus)) {
            String kat = def.path("kategorie").asString();
            String kategorie = switch (kat) {
                case "BEITRAG" -> "BEITRAG";
                case "MITGLIEDSCHAFT" -> "MITGLIEDSCHAFT";
                default -> "LEISTUNG";
            };
            postfach.nachricht(b, "Eingangsbestätigung " + v.path("vorgangsnummer").asString(),
                    anrede(b) + ",\n\nwir haben Ihren Antrag „" + v.path("titel").asString() + "“ erhalten. Zuständig ist unser Team " + v.path("zustaendig").asString() + ". "
                            + "Die Bearbeitung dauert in der Regel bis zu " + def.path("bearbeitungTage").asInt() + " Arbeitstage."
                            + (e.hinweise.isEmpty() ? "" : "\n\nHinweise:\n- " + String.join("\n- ", e.hinweise)) + "\n\nIhre VitaPlus",
                    Postfach.Optionen.von(kategorie, null).zumVorgang(v.path("id").asString()));
        }
    }

    /** {@code POST /api/antraege}: neuer Antrag oder Entwurf. */
    public ObjectNode anlegen(Benutzer b, JsonNode body) {
        String typ = body == null ? null : JsWerte.wahr(body.path("typ")) ? JsWerte.text(body.path("typ")) : null;
        JsonNode def = katalog.formular(typ).orElseThrow(() -> new ApiFehler(400, "Unbekannte Antragsart", "typ"));
        boolean entwurf = body != null && JsWerte.wahr(body.path("entwurf"));
        if (entwurf && repo.vonBenutzer(b.id).stream().filter(v -> "ENTWURF".equals(v.path("status").asString())).count() >= 5) {
            throw new ApiFehler(409, "Sie können höchstens 5 Entwürfe speichern. Bitte löschen Sie nicht mehr benötigte Entwürfe.");
        }
        ArrayNode anhaenge = liste(body == null ? null : body.path("anhaenge"));
        Ergebnis e = verarbeiten(b, typ, body.path("daten"), anhaenge, entwurf, false);
        ObjectNode v = vorgaenge.neu(b, typ, e.titel, e.daten == null ? objekt() : e.daten, anhaenge, e.betrag);
        v.put("zustaendig", def.path("zustaendig").asString());
        if (e.daten != null && JsWerte.wahr(e.daten.path("bezugVorgangId"))) v.set("bezugVorgangId", e.daten.path("bezugVorgangId"));
        if (entwurf) {
            v.put("status", "ENTWURF");
            ((ArrayNode) v.path("historie")).addObject().put("zeitpunkt", zeit.jetztIso()).put("status", "ENTWURF").put("text", "Entwurf gespeichert")
                    .put("von", b.vollerName());
        } else {
            vorgaenge.statusSetzen(v, "EINGEREICHT", "Antrag online eingereicht", b.vollerName());
        }
        vorgaenge.eingangErfassen(v);
        if (!entwurf) {
            nachEinreichen(b, v, def, e);
            repo.speichern(v);
        }
        return mitHinweisen(v, e);
    }

    /** {@code PUT /api/antraege/{id}}: Entwurf speichern oder einreichen. */
    public ObjectNode entwurfAktualisieren(Benutzer b, String id, JsonNode body) {
        ObjectNode v = vorgaenge.eigener(id, b);
        if (!"ENTWURF".equals(v.path("status").asString())) throw new ApiFehler(409, "Nur Entwürfe können bearbeitet werden.");
        JsonNode def = formular(v.path("typ").asString());
        JsonNode daten = body == null ? null : body.get("daten");
        ArrayNode anhaenge = liste(body == null ? null : body.path("anhaenge"));
        if (body == null || !JsWerte.wahr(body.path("einreichen"))) {
            v.set("daten", daten != null && !daten.isNull() ? daten : objekt());
            v.set("anhaenge", anhaenge);
            v.put("geaendertAm", zeit.jetztIso());
            repo.speichern(v);
            return v;
        }
        Ergebnis e = verarbeiten(b, v.path("typ").asString(), daten, anhaenge, false, false);
        v.put("titel", e.titel);
        v.set("daten", e.daten == null ? objekt() : e.daten);
        if (e.betrag != null) v.put("betragBeantragt", e.betrag);
        else v.remove("betragBeantragt");
        v.set("anhaenge", anhaenge);
        v.put("erstelltAm", zeit.jetztIso());
        v.put("zustaendig", def.path("zustaendig").asString());
        vorgaenge.statusSetzen(v, "EINGEREICHT", "Antrag online eingereicht", b.vollerName());
        nachEinreichen(b, v, def, e);
        vorgaenge.verarbeitungStarten(v);
        repo.speichern(v);
        return mitHinweisen(v, e);
    }

    private ObjectNode mitHinweisen(ObjectNode v, Ergebnis e) {
        ObjectNode antwort = v.deepCopy();
        ArrayNode h = antwort.putArray("hinweise");
        e.hinweise.forEach(h::add);
        return antwort;
    }

    private ArrayNode liste(JsonNode n) {
        return n != null && n.isArray() ? (ArrayNode) n.deepCopy() : json.createArrayNode();
    }

    static String anrede(Benutzer b) {
        return de.vitaplus.kommunikation.Postfach.anrede(b);
    }

    // ------------------------------------------------------------------ Website (ohne Konto)

    /** Ergebnis der fachlichen Prüfung des Mitgliedsantrags: Hinweise in Klartext und die Termine der Kassenwahlregeln */
    public record Mitgliedsantragpruefung(List<String> hinweise, ObjectNode termine) {
    }

    /** Fachliche Prüfung des Mitgliedsantrags (Hinweise oder Fehler mit Feldbezug) */
    public List<String> mitgliedsantragPruefen(JsonNode roh) {
        return mitgliedsantragBewerten(roh).hinweise();
    }

    /**
     * Fachliche Prüfung des Mitgliedsantrags nach den Kassenwahlregeln (Beitritt) und den Regeln der Familienversicherung.
     * Ausgeblendete Angaben zählen nicht. Liefert Hinweise und Termine oder wirft Fehler mit Feldbezug.
     */
    public Mitgliedsantragpruefung mitgliedsantragBewerten(JsonNode roh) {
        List<String> hinweise = new ArrayList<>();
        LocalDate heute = zeit.heute();
        JsonNode def = formular("MITGLIEDSANTRAG");
        ObjectNode d = Formularpruefung.bereinige(def, roh, objekt(), heute, null);
        Kontextlos k = new Kontextlos(d);
        de.vitaplus.kassenwahl.Kassenwahlregeln.Ergebnis e = de.vitaplus.kassenwahl.Kassenwahlregeln.beitritt(
                de.vitaplus.kassenwahl.Kassenwahlangaben.ausMitgliedsantrag(d), kassenwahlkontext.beitritt(List.of()));
        java.util.Optional<de.vitaplus.kassenwahl.Kassenwahlregeln.Grund> nicht = e.ausschluss();
        if (nicht.isPresent()) {
            String feld = de.vitaplus.kassenwahl.Kassenwahlangaben.mitgliedsantragFeld(nicht.get().feld());
            boolean imFormular = feld != null && Formularkatalog.alleFelder(def).stream().anyMatch(f -> feld.equals(f.path("name").asString()));
            throw fehler(nicht.get().text(), imFormular ? feld : "statusBisher");
        }
        hinweise.addAll(e.klartext());
        ObjectNode termine = objekt().put("einstufung", e.einstufung().name()).put("art", e.art() == null ? null : e.art().name())
                .put("beginn", e.beginnNeu() == null ? null : e.beginnNeu().toString())
                .put("endeBisher", e.endeBisher() == null ? null : e.endeBisher().toString())
                // Meldung an die bisherige Kasse sofort nur bei eindeutigem Ergebnis
                .put("meldung", e.meldung() && e.einstufung() != de.vitaplus.kassenwahl.Kassenwahlregeln.Einstufung.PRUEFUNG);
        String beginn = e.beginnNeu() == null ? (k.wahr("beginn") ? k.s("beginn") : null) : e.beginnNeu().toString();
        if (k.ist("status", "ARBEITSLOS")) hinweise.add("Bitte teilen Sie der Agentur für Arbeit bzw. dem Jobcenter mit, dass Sie zur VitaPlus wechseln.");
        if (k.wahr("email") && benutzer.emailVergeben(k.s("email"))) {
            throw fehler("Zu dieser E-Mail-Adresse besteht bereits eine Mitgliedschaft. Bitte melden Sie sich an.", "email", 409);
        }
        JsonNode fam = d.path("familie");
        if (k.wahr("familieMitversichern") && fam.isArray()) {
            long partner = 0;
            for (JsonNode f : fam) if (List.of("EHEPARTNER", "LEBENSPARTNER").contains(f.path("beziehung").asString(""))) partner++;
            if (partner > 1) throw fehler("Es kann nur ein Ehe- oder Lebenspartner mitversichert werden.", "familie");
            // Jede Person nach den Regeln der Familienversicherung, Alter zum Beginn der Mitgliedschaft
            double brutto = k.n("brutto");
            Familienregeln.Kontext rk = new Familienregeln.Kontext(heute, Double.isNaN(brutto) ? 0 : brutto, false, false);
            List<FeldFehler> details = new ArrayList<>();
            for (int i = 0; i < fam.size(); i++) {
                JsonNode f = fam.get(i);
                if (!JsWerte.wahr(f.path("geburtsdatum")) || !JsWerte.wahr(f.path("beziehung"))) continue;
                String vorname = JsWerte.text(f.path("vorname"));
                Familienregeln.Ergebnis fe = Familienregeln.pruefen(Familienangaben.ausMitgliedsantrag(f, beginn, heute), rk);
                for (Familienregeln.Grund g : fe.gruende()) {
                    if (g.art() == Familienregeln.Einstufung.NICHT_MOEGLICH) details.add(new FeldFehler("familie[" + i + "]." + Familienangaben.mitgliedsantragFeld(g), vorname + ": " + g.text()));
                    else hinweise.add(vorname + ": " + g.text());
                }
                if (fe.einstufung() != Familienregeln.Einstufung.NICHT_MOEGLICH && fe.nachweise().contains("SCHULBESCHEINIGUNG")) {
                    hinweise.add("Für " + vorname + " benötigen wir eine Schul- oder Ausbildungsbescheinigung. Wir melden uns dazu.");
                }
            }
            if (!details.isEmpty()) throw new ApiFehler(422, details.getFirst().meldung(), details.getFirst().feld(), "FAMILIENVERSICHERUNG", details);
        }
        if (k.wahr("iban") && !k.wahr("kontoinhaber")) throw fehler("Bitte geben Sie den Kontoinhaber an.", "kontoinhaber");
        return new Mitgliedsantragpruefung(hinweise, termine);
    }

    /** Zugriff auf Formulardaten ohne Konto (Website). */
    private record Kontextlos(JsonNode d) {
        boolean wahr(String f) {
            return JsWerte.wahr(d.path(f));
        }

        String s(String f) {
            return JsWerte.text(d.path(f));
        }

        double n(String f) {
            return JsWerte.zahl(d.path(f));
        }

        boolean ist(String f, String w) {
            return JsWerte.gleich(d.path(f), StringNode.valueOf(w));
        }
    }

    /** {@code POST /api/oeffentlich/formulare/{code}}: Mitgliedsantrag oder Todesfallmeldung über die Website. */
    public Map<String, Object> oeffentlichEinreichen(String code, JsonNode body) {
        JsonNode def = katalog.formular(code).filter(f -> f.path("oeffentlich").asBoolean(false))
                .orElseThrow(() -> new ApiFehler(404, "Formular nicht gefunden."));
        JsonNode roh = body == null ? null : body.get("daten");
        ObjectNode d = roh != null && roh.isObject() ? (ObjectNode) roh : objekt();
        ArrayNode anhaenge = liste(body == null ? null : body.path("anhaenge"));
        ObjectNode mitDateien = d.deepCopy();
        mitDateien.set("anhaenge", anhaenge);
        List<FeldFehler> feldFehler = Formularpruefung.pruefeFormular(def, mitDateien, null, zeit.heute());
        if (!feldFehler.isEmpty()) throw new ApiFehler(400, feldFehler.getFirst().meldung(), feldFehler.getFirst().feld(), "VALIDIERUNG", feldFehler);
        if (def.hasNonNull("einwilligung") && !JsWerte.wahr(d.path("einwilligung"))) throw new ApiFehler(400, "Bitte bestätigen Sie die Erklärung.", "einwilligung");
        ArrayNode geprueft = vorgaenge.anhaengePruefen(anhaenge, false, 5);
        List<String> hinweise = new ArrayList<>();
        ObjectNode daten = Formularpruefung.bereinige(def, d, objekt(), zeit.heute(), null);
        Kontextlos k = new Kontextlos(d);
        String titel = def.path("kurz").asString();
        if ("MITGLIEDSANTRAG".equals(code)) {
            Mitgliedsantragpruefung p = mitgliedsantragBewerten(daten);
            hinweise.addAll(p.hinweise());
            if (JsWerte.wahr(p.termine().path("beginn"))) daten.set("beginn", p.termine().path("beginn"));
            daten.set("kassenwahl", p.termine());
            titel = "Mitgliedsantrag " + k.s("vorname") + " " + k.s("nachname");
        }
        if ("TODESFALL".equals(code)) titel = "Todesfallmeldung " + k.s("name");
        String name = "TODESFALL".equals(code) ? k.s("melder") : k.s("vorname") + " " + k.s("nachname");
        String email = k.wahr("email") ? k.s("email") : k.wahr("kontaktEmail") ? k.s("kontaktEmail") : null;

        ObjectNode v = objekt();
        String jetzt = zeit.jetztIso();
        v.put("id", Ids.neu("v"));
        v.put("vorgangsnummer", repo.neueNummer());
        v.put("benutzerId", "extern");
        v.put("typ", code);
        v.put("titel", titel);
        v.put("status", "EINGEREICHT");
        v.put("erstelltAm", jetzt);
        v.put("geaendertAm", jetzt);
        v.set("daten", daten);
        v.set("anhaenge", geprueft);
        v.put("zustaendig", def.path("zustaendig").asString());
        ObjectNode kontakt = v.putObject("externKontakt");
        kontakt.put("name", name);
        if (email != null) kontakt.put("email", email);
        v.put("fristBis", de.vitaplus.gemeinsam.Kalender.plusArbeitstage(zeit.heute(), def.path("bearbeitungTage").asInt(),
                de.vitaplus.gemeinsam.Kalender.ausPlz(daten.path("plz").asString("")).orElse(de.vitaplus.gemeinsam.Kalender.STANDARD)).toString());
        ((ArrayNode) v.putArray("historie")).addObject().put("zeitpunkt", jetzt).put("status", "EINGEREICHT").put("text", "Über die Website eingereicht").put("von", name);
        vorgaenge.eingangErfassen(v);
        // Wechsel aus einer anderen gesetzlichen Kasse: Meldung an die bisherige Kasse im Meldeverfahren
        if ("MITGLIEDSANTRAG".equals(code) && daten.path("kassenwahl").path("meldung").asBoolean(false) && JsWerte.wahr(daten.path("bisherigeKasse"))) {
            meldeverfahren.zugang(v.path("id").asString(), name, email, JsWerte.text(daten.path("bisherigeKasse")), Datum.parse(JsWerte.text(daten.path("beginn"))));
        }
        if ("MITGLIEDSANTRAG".equals(code)) {
            String einladung = body == null ? null : body.path("einladung").asString(null);
            ereignisse.publishEvent(new de.vitaplus.antraege.MitgliedsantragEingegangen(v.path("id").asString(), v.path("vorgangsnummer").asString(),
                    daten.deepCopy(), einladung == null || einladung.isBlank() ? null : einladung));
        }
        if (email != null) {
            versand.versenden(Versand.Kanal.EMAIL, email, "Eingangsbestätigung " + v.path("vorgangsnummer").asString(),
                    "Guten Tag " + name + ",\n\nvielen Dank – wir haben Ihre Angaben „" + def.path("titel").asString() + "“ erhalten. Ihre Vorgangsnummer lautet "
                            + v.path("vorgangsnummer").asString() + ".\n\n"
                            + ("MITGLIEDSANTRAG".equals(code)
                            ? "Wir prüfen Ihren Antrag und senden Ihnen Ihre Mitgliedsbestätigung mit Ihrer Versichertennummer per E-Mail. Danach können Sie sich in der Online-Geschäftsstelle registrieren."
                            : "Wir melden uns, sobald wir Ihr Anliegen bearbeitet haben.")
                            + (hinweise.isEmpty() ? "" : "\n\nBitte beachten Sie:\n- " + String.join("\n- ", hinweise)) + "\n\nIhre VitaPlus",
                    null, null, false);
        }
        var antwort = new java.util.LinkedHashMap<String, Object>();
        antwort.put("vorgangsnummer", v.path("vorgangsnummer").asString());
        antwort.put("status", "EINGEREICHT");
        antwort.put("hinweise", hinweise);
        if (email != null) antwort.put("kontakt", email);
        return antwort;
    }
}
