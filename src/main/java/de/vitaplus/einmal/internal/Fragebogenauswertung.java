package de.vitaplus.einmal.internal;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import de.vitaplus.regelwerk.Fachwerte;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.familie.FamilieRepository;
import de.vitaplus.familie.Familienangaben;
import de.vitaplus.familie.Familienfristen;
import de.vitaplus.familie.Familienkontext;
import de.vitaplus.familie.Familienregeln;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.versicherung.FreiwilligeVersicherung;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Fachliche Auswertung der Fragebögen mit Brief-PIN: beim Absenden (Ergebnis, sofortige Wirkung, Antwortbrief) und bei
 * Fristablauf (Folge). Die Familienversicherung nutzt dieselbe Regelbasis und Jahrestabelle wie der Antrag
 * ({@link Familienregeln}, {@link Familienangaben}); die Einkommensanfrage die Beitragsfestsetzung freiwillig Versicherter.
 */
@Component
public class Fragebogenauswertung {

    /** Ergebnis: {@code status} gesetzt = sofort erledigt, {@code null} = Prüfung durch das Team */
    public record Auswertung(ObjectNode ergebnis, String status, String statusText, String brief) {
    }

    private final FamilieRepository familie;
    private final Familienkontext familienkontext;
    private final BenutzerRepository benutzer;
    private final ObjectProvider<FreiwilligeVersicherung> freiwillig;
    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;
    private final org.springframework.context.ApplicationEventPublisher ereignisse;

    public Fragebogenauswertung(FamilieRepository familie, Familienkontext familienkontext, BenutzerRepository benutzer,
                                ObjectProvider<FreiwilligeVersicherung> freiwillig, JdbcClient jdbc, JsonMapper json, Zeit zeit,
                                org.springframework.context.ApplicationEventPublisher ereignisse) {
        this.ereignisse = ereignisse;
        this.familie = familie;
        this.familienkontext = familienkontext;
        this.benutzer = benutzer;
        this.freiwillig = freiwillig;
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
    }

    private static String euro(double b) {
        return String.format(java.util.Locale.ROOT, "%.2f", b).replace('.', ',') + " €";
    }

    private static String s(JsonNode d, String feld) {
        return JsWerte.wahr(d.path(feld)) ? JsWerte.text(d.path(feld)) : "";
    }

    private LocalDate monatsende() {
        LocalDate h = zeit.heute();
        return h.withDayOfMonth(h.lengthOfMonth());
    }

    // ------------------------------------------------------------------ Absenden

    public Auswertung absenden(Benutzer b, String typ, ObjectNode daten, ObjectNode vorgang) {
        return switch (typ) {
            case "BESTANDSPRUEFUNG_FAMILIE" -> bestandspruefung(b, daten);
            case "UNFALLFRAGEBOGEN" -> unfall(daten);
            case "EINKOMMENSANFRAGE" -> einkommen(b, daten, vorgang);
            case "STATUSKLAERUNG" -> status(b, daten);
            default -> new Auswertung(json.createObjectNode(), null, null, "Ihre Angaben sind bei uns eingegangen. Wir melden uns, falls wir Fragen haben.");
        };
    }

    private Auswertung bestandspruefung(Benutzer b, ObjectNode daten) {
        LocalDate heute = zeit.heute();
        ObjectNode erg = json.createObjectNode();
        ArrayNode personen = erg.putArray("personen");
        int entfallen = 0, pruefen = 0;
        List<String> zeilen = new ArrayList<>();
        for (JsonNode eintrag : daten.path("angehoerige")) {
            String id = s(eintrag, "angehoeriger");
            ObjectNode f = familie.finden(id).filter(x -> b.id.equals(x.path("hauptversicherterId").asString()) && "AKTIV".equals(x.path("status").asString())).orElse(null);
            if (f == null) continue;
            Familienregeln.Ergebnis r = Familienregeln.pruefen(Familienangaben.ausFragebogen(f, eintrag, heute), familienkontext.regeln(b, id));
            String name = f.path("vorname").asString() + " " + f.path("nachname").asString();
            ObjectNode p = personen.addObject().put("id", id).put("name", name).put("einstufung", r.einstufung().name());
            ArrayNode gruende = p.putArray("gruende");
            r.gruende().stream().filter(g -> g.art() != Familienregeln.Einstufung.MOEGLICH).forEach(g -> gruende.add(g.text()));
            switch (r.einstufung()) {
                case NICHT_MOEGLICH -> {
                    entfallen++;
                    zeilen.add("- " + name + ": Die Voraussetzungen liegen nach Ihren Angaben möglicherweise nicht mehr vor (" + String.join("; ", r.gruende().stream()
                            .filter(g -> g.art() == Familienregeln.Einstufung.NICHT_MOEGLICH).map(Familienregeln.Grund::text).toList()) + ").");
                }
                case PRUEFUNG -> {
                    pruefen++;
                    zeilen.add("- " + name + ": Wir prüfen die Angaben noch.");
                }
                default -> {
                    // Angaben sind zugleich der Nachweis: Tätigkeit, Ausbildung und Einkommen übernehmen
                    Familienfristen.uebernehmen(f, eintrag, heute);
                    familie.speichern(f);
                    zeilen.add("- " + name + ": Die Familienversicherung besteht fort.");
                }
            }
        }
        erg.put("entfallen", entfallen).put("pruefen", pruefen);
        String text = "vielen Dank für Ihre Angaben zur Bestandsprüfung der Familienversicherung.\n\n" + String.join("\n", zeilen);
        if (entfallen + pruefen == 0) return new Auswertung(erg, "GENEHMIGT", "Familienversicherung besteht fort", text);
        return new Auswertung(erg, null, null, text + "\n\nWir prüfen die Angaben und melden uns mit einem Bescheid.");
    }

    /** Zuständigkeit nach dem Unfallhergang */
    static String unfallZustaendigkeit(JsonNode d) {
        String art = s(d, "unfallart");
        return switch (art) {
            case "ARBEIT", "SCHULE" -> "UNFALLVERSICHERUNG";
            case "BEHANDLUNG" -> "BEHANDLUNGSFEHLER";
            case "VERKEHR" -> List.of("ANDERE", "UNKLAR").contains(s(d, "verursacher")) ? "ERSATZANSPRUCH" : "KEIN_DRITTER";
            case "GEWALT" -> "ERSATZANSPRUCH";
            case "TIER" -> "JA".equals(s(d, "halterBekannt")) ? "ERSATZANSPRUCH" : "KEIN_DRITTER";
            case "SPORT", "HAUS" -> "JA".equals(s(d, "fremdbeteiligt")) ? "ERSATZANSPRUCH" : "KEIN_DRITTER";
            default -> "KEIN_DRITTER";
        };
    }

    private Auswertung unfall(ObjectNode d) {
        String z = unfallZustaendigkeit(d);
        ObjectNode erg = json.createObjectNode().put("zustaendigkeit", z);
        return switch (z) {
            case "UNFALLVERSICHERUNG" -> new Auswertung(erg, null, null, "vielen Dank für Ihre Angaben. Für "
                    + ("SCHULE".equals(s(d, "unfallart")) ? "Unfälle in Schule, Hochschule und Kita" : "Arbeits- und Wegeunfälle")
                    + " ist die gesetzliche Unfallversicherung zuständig. Wir klären die Kosten direkt mit ihr (§ 105 SGB X) – Sie müssen nichts weiter tun.");
            case "ERSATZANSPRUCH" -> new Auswertung(erg, null, null, "vielen Dank für Ihre Angaben. Wir prüfen, ob wir die Behandlungskosten bei der verantwortlichen "
                    + "Person oder deren Versicherung zurückfordern (§ 116 SGB X). Für Sie entstehen dadurch keine Nachteile; Ihre Leistungen sind gesichert.");
            case "BEHANDLUNGSFEHLER" -> new Auswertung(erg, null, null, "vielen Dank für Ihre Angaben. Wir unterstützen Sie bei der Klärung des möglichen "
                    + "Behandlungsfehlers (§ 66 SGB V) und melden uns, um das weitere Vorgehen zu besprechen.");
            default -> new Auswertung(erg, "GENEHMIGT", "Kein Ersatzanspruch – Fall abgeschlossen",
                    "vielen Dank für Ihre Angaben. Es ergeben sich keine Ansprüche gegen Dritte; für Sie ist nichts weiter zu tun.");
        };
    }

    private Auswertung einkommen(Benutzer b, ObjectNode d, ObjectNode vorgang) {
        double summe = 0;
        if ("JA".equals(s(d, "einnahmenVorhanden"))) for (JsonNode e : d.path("einnahmen")) summe += e.path("betrag").asDouble(0);
        boolean vorlaeufig = "ERKLAERUNG".equals(s(d, "nachweisart"));
        ObjectNode erg = json.createObjectNode().put("einnahmenMonat", Math.round(summe * 100) / 100.0).put("vorlaeufig", vorlaeufig);
        FreiwilligeVersicherung fv = freiwillig.getIfAvailable();
        if (fv == null || !FreiwilligeVersicherung.betroffen(b)) {
            return new Auswertung(erg, null, null, "vielen Dank für Ihre Angaben zu Ihren Einnahmen. Wir prüfen sie und melden uns.");
        }
        double neu = fv.festsetzenNachFragebogen(b, summe, vorlaeufig, vorgang);
        erg.put("beitragNeu", neu);
        return new Auswertung(erg, "GENEHMIGT", "Beitrag " + (vorlaeufig ? "vorläufig " : "") + "festgesetzt: " + euro(neu) + " monatlich",
                "vielen Dank für Ihre Angaben. Ihr monatlicher Beitrag beträgt ab dem nächsten Monat " + euro(neu)
                        + (vorlaeufig ? " (vorläufig, bis der Steuerbescheid vorliegt)" : "") + ". Den Beitragsbescheid schicken wir Ihnen gesondert.");
    }

    private Auswertung status(Benutzer b, ObjectNode d) {
        String folge = s(d, "folge");
        ObjectNode erg = json.createObjectNode().put("folge", folge);
        String ergebnis;
        String text;
        switch (folge) {
            case "BESCHAEFTIGUNG" -> {
                if ("JA".equals(s(d, "minijob"))) {
                    ergebnis = "ANSCHLUSSVERSICHERUNG";
                    text = "ein Minijob begründet keine eigene Pflichtversicherung.";
                } else {
                    ergebnis = "VORRANG";
                    text = "Sie sind mit der neuen Beschäftigung pflichtversichert (§ 5 Abs. 1 Nr. 1 SGB V); Ihr Arbeitgeber meldet Sie an. Eine Anschlussversicherung entsteht nicht.";
                }
            }
            case "LEISTUNG" -> {
                ergebnis = "VORRANG";
                text = "mit dem Bezug von " + ("BUERGERGELD".equals(s(d, "leistung")) ? "Bürgergeld" : "Arbeitslosengeld")
                        + " sind Sie pflichtversichert (§ 5 Abs. 1 Nr. 2 bzw. 2a SGB V); die Meldung übernimmt die Agentur für Arbeit bzw. das Jobcenter.";
            }
            case "STUDIUM" -> {
                ergebnis = "VORRANG";
                text = "als Studentin bzw. Student sind Sie in der studentischen Krankenversicherung pflichtversichert (§ 5 Abs. 1 Nr. 9 SGB V). "
                        + "Bitte lassen Sie uns die Immatrikulation über die Hochschule melden.";
            }
            case "RENTE" -> {
                ergebnis = "VORRANG";
                text = "mit dem Rentenantrag prüfen wir die Krankenversicherung der Rentner (§ 5 Abs. 1 Nr. 11 SGB V); bis zur Entscheidung bleiben Sie versichert.";
            }
            case "FAMILIE" -> {
                ObjectNode p = json.createObjectNode().put("beziehung", s(d, "beziehung")).put("vorname", b.vorname).put("nachname", b.nachname)
                        .put("geburtsdatum", b.geburtsdatum.toString()).put("wohnsitzDeutschland", true).put("vorversicherung", "KEINE");
                LocalDate ende = d.hasNonNull("endeDatum") ? Datum.parse(s(d, "endeDatum")) : zeit.heute();
                p.put("beginn", ende.plusDays(1).toString());
                String t = s(d, "taetigkeit");
                p.put("taetigkeit", "MINIJOB".equals(t) ? "NICHT_ERWERBSTAETIG" : t.isEmpty() ? "NICHT_ERWERBSTAETIG" : t);
                ObjectNode e = p.putObject("einkommen");
                if ("MINIJOB".equals(t)) e.put("minijob", d.path("einkommenMonat").asDouble(0));
                else e.put("arbeitsentgelt", d.path("einkommenMonat").asDouble(0));
                Familienregeln.Ergebnis r = Familienregeln.pruefen(p, new Familienregeln.Kontext(zeit.heute(), 0, false, false));
                erg.put("vorpruefung", r.einstufung().name());
                if (r.einstufung() == Familienregeln.Einstufung.NICHT_MOEGLICH) {
                    ergebnis = "ANSCHLUSSVERSICHERUNG";
                    text = "nach Ihren Angaben ist eine Familienversicherung nicht möglich: " + String.join("; ", r.gruende().stream()
                            .filter(g -> g.art() == Familienregeln.Einstufung.NICHT_MOEGLICH).map(Familienregeln.Grund::text).toList()) + ".";
                } else {
                    ergebnis = "FAMILIENVERSICHERUNG";
                    text = "nach unserer Vorprüfung ist eine Familienversicherung möglich (§ 10 SGB V). Sie geht der Anschlussversicherung vor "
                            + "(§ 188 Abs. 4 Satz 3 SGB V). Bitte lassen Sie sie über das Mitglied " + (s(d, "mitgliedKasse").isEmpty() ? "" : "bei der " + s(d, "mitgliedKasse") + " ")
                            + "beantragen und schicken Sie uns die Bestätigung.";
                }
            }
            case "AUSLAND" -> {
                if ("JA".equals(s(d, "dauerhaft"))) {
                    ergebnis = "ENDE_AUSLAND";
                    text = "mit dem dauerhaften Umzug nach " + s(d, "land") + " endet Ihre Mitgliedschaft (kein Wohnsitz in Deutschland). Wir prüfen das und schicken Ihnen eine Bestätigung.";
                } else {
                    ergebnis = "ANSCHLUSSVERSICHERUNG";
                    text = "ein vorübergehender Auslandsaufenthalt beendet die Versicherung nicht.";
                }
            }
            case "PRIVAT" -> {
                ergebnis = "AUSTRITT";
                text = "Sie haben eine private Krankenversicherung nachgewiesen. Wir prüfen den Nachweis; danach endet Ihre Mitgliedschaft mit dem Ende der bisherigen "
                        + "Versicherung (§ 188 Abs. 4 Satz 1 SGB V).";
            }
            default -> {
                ergebnis = "ANSCHLUSSVERSICHERUNG";
                text = "";
            }
        }
        erg.put("ergebnis", ergebnis);
        if ("ANSCHLUSSVERSICHERUNG".equals(ergebnis)) {
            anschlussversicherung(b);
            text = (text.isEmpty() ? "" : text + " ") + "Ihre Versicherung setzt sich deshalb als freiwillige Mitgliedschaft fort (obligatorische Anschlussversicherung, "
                    + "§ 188 Abs. 4 SGB V). Damit wir den Beitrag nach Ihren Einnahmen festsetzen können, schicken wir Ihnen eine Einkommensanfrage. "
                    + "Sind Sie anderweitig abgesichert, können Sie mit Nachweis austreten.";
            return new Auswertung(erg, "GENEHMIGT", "Freiwillige Mitgliedschaft (Anschlussversicherung)", text);
        }
        if (List.of("ENDE_AUSLAND", "AUSTRITT").contains(ergebnis)) return new Auswertung(erg, null, null, text);
        return new Auswertung(erg, "GENEHMIGT", "VORRANG".equals(ergebnis) ? "Vorrangige Versicherung – keine Anschlussversicherung" : "Familienversicherung möglich", text);
    }

    /** Freiwillige Mitgliedschaft (Anschlussversicherung) */
    void anschlussversicherung(Benutzer b) {
        if (!"FREIWILLIG".equals(b.profilText("versicherungsart"))) {
            b.profil.put("versicherungsart", "FREIWILLIG");
            b.profil.put("anschlussversicherungSeit", zeit.heute().withDayOfMonth(1).plusMonths(1).toString());
            benutzer.speichern(b);
        }
    }

    // ------------------------------------------------------------------ Fristablauf

    /** Folge bei Nichtbeantwortung; liefert den Text für den Folgebrief */
    public String folge(Benutzer b, String typ, ObjectNode vorgang) {
        ObjectNode daten = (ObjectNode) vorgang.path("daten");
        switch (typ) {
            case "BESTANDSPRUEFUNG_FAMILIE" -> {
                LocalDate ende = monatsende();
                List<String> namen = new ArrayList<>();
                for (ObjectNode f : familie.aktive(b.id)) {
                    f.put("status", "BEENDET");
                    f.put("abgemeldetAm", ende.toString());
                    f.put("endeGrund", "Ende mangels Nachweis (Bestandsprüfung nicht beantwortet)");
                    familie.speichern(f);
                    ereignisse.publishEvent(new de.vitaplus.familie.FamilienversicherungBeendet(f.path("id").asString(), ende.toString()));
                    namen.add(f.path("vorname").asString() + " " + f.path("nachname").asString());
                }
                daten.put("beendet", String.join(", ", namen));
                if (namen.isEmpty()) return "Es sind keine Angehörigen mehr familienversichert.";
                return "Ohne Ihre Angaben können wir die Voraussetzungen nicht feststellen. Die Familienversicherung von " + String.join(", ", namen) + " endet deshalb am "
                        + Datum.format(ende) + " (§ 10 SGB V). Die Gesundheitskarten sind ab dem Folgetag gesperrt.\n\nWie geht es weiter? Sind Ihre Angehörigen nicht "
                        + "anderweitig versichert, bieten wir ihnen eine eigene Versicherung an – als freiwillige Mitgliedschaft (§ 188 Abs. 4 SGB V) oder, bei Ausbildung "
                        + "oder Beschäftigung, als Pflichtversicherung. Reichen Sie die Angaben nach, prüfen wir die Familienversicherung erneut.";
            }
            case "EINKOMMENSANFRAGE" -> {
                FreiwilligeVersicherung fv = freiwillig.getIfAvailable();
                if (fv != null && FreiwilligeVersicherung.betroffen(b)) {
                    double neu = fv.hoechstbeitragFestsetzen(b, vorgang, "Uns liegt bis zum Fristablauf kein Einkommensnachweis vor.");
                    daten.put("beitragNeu", neu);
                    return "Wir setzen Ihren Beitrag deshalb nach der Beitragsbemessungsgrenze fest (Höchstbeitrag " + euro(neu) + " monatlich, § 240 Abs. 1 SGB V). "
                            + "Reichen Sie den Nachweis innerhalb von zwölf Monaten nach, setzen wir den Beitrag rückwirkend neu fest.";
                }
                return "Wir setzen Ihren Beitrag nach Aktenlage fest.";
            }
            case "STATUSKLAERUNG" -> {
                anschlussversicherung(b);
                FreiwilligeVersicherung fv = freiwillig.getIfAvailable();
                double neu = fv == null ? 0 : fv.hoechstbeitragFestsetzen(b, vorgang, "Uns liegen keine Angaben zu Ihrer weiteren Absicherung und Ihren Einnahmen vor.");
                daten.put("ergebnis", "ANSCHLUSSVERSICHERUNG");
                return "Ihre Versicherung setzt sich als freiwillige Mitgliedschaft fort (obligatorische Anschlussversicherung, § 188 Abs. 4 SGB V). Bis zum Nachweis "
                        + "Ihrer Einnahmen gilt der Höchstbeitrag" + (neu > 0 ? " von " + euro(neu) + " monatlich" : "") + ". Sind Sie anderweitig abgesichert "
                        + "(z. B. neue Beschäftigung, Familienversicherung, private Versicherung), können Sie mit Nachweis austreten bzw. wir beenden die Anschlussversicherung.";
            }
            default -> {
                return null;
            }
        }
    }

}
