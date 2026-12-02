package de.vitaplus.familie;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.Postfach;
import de.vitaplus.kommunikation.Versand;
import de.vitaplus.vorgaenge.VorgangRepository;
import de.vitaplus.vorgaenge.Vorgaenge;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Fristen der Familienversicherung ohne Zeitsteuerung: Bei Anfragen des Mitglieds (Anmeldung, Familienübersicht,
 * Demo-Zeit) wird nachgeholt, was fällig ist – Anfrage nach Nachweisen vor Altersgrenze oder Ausbildungsende,
 * Ende ohne Nachweis mit Brief, jährlicher Fragebogen zur Bestandsprüfung.
 */
@Component
public class Familienfristen {

    /** So früh vor dem Ende fragen wir nach Nachweisen */
    static final int VORLAUF_TAGE = 56;
    /** Mindestfrist für die Antwort */
    static final int ANTWORT_TAGE = 28;

    private final FamilieRepository familie;
    private final VorgangRepository vorgaengeRepo;
    private final Vorgaenge vorgaenge;
    private final Postfach postfach;
    private final Versand versand;
    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;
    private final org.springframework.beans.factory.ObjectProvider<de.vitaplus.einmal.Einmalformulare> einmal;

    public Familienfristen(FamilieRepository familie, VorgangRepository vorgaengeRepo, Vorgaenge vorgaenge, Postfach postfach, Versand versand,
                           JdbcClient jdbc, JsonMapper json, Zeit zeit, org.springframework.beans.factory.ObjectProvider<de.vitaplus.einmal.Einmalformulare> einmal) {
        this.einmal = einmal;
        this.familie = familie;
        this.vorgaengeRepo = vorgaengeRepo;
        this.vorgaenge = vorgaenge;
        this.postfach = postfach;
        this.versand = versand;
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
    }

    /** Voraussichtliches Ende und sein Anlass; leer, wenn keine Altersgrenze gilt (Partner, Behinderung). */
    public record Ende(LocalDate datum, String grund) {
    }

    public static Optional<Ende> ende(JsonNode f) {
        String beziehung = f.path("beziehung").asString("");
        if (Familienregeln.PARTNER.contains(beziehung) || f.path("behinderung").asBoolean(false)) return Optional.empty();
        String geb = f.path("geburtsdatum").asString("");
        if (geb.length() < 10) return Optional.empty();
        LocalDate g = Datum.parse(geb);
        LocalDate b18 = Familienregeln.vollendung(g, 18), b23 = Familienregeln.vollendung(g, 23);
        LocalDate b25 = Familienregeln.vollendung(g, 25).plusDays(Math.min(f.path("dienstTage").asLong(0), Familienregeln.VERLAENGERUNG_MAX_TAGE));
        if (f.path("inAusbildung").asBoolean(false)) {
            String a = f.path("ausbildungEnde").asString("");
            LocalDate e = a.length() >= 10 && Datum.parse(a).isBefore(b25) ? Datum.parse(a) : b25;
            if (e.isBefore(b18)) return Optional.of(new Ende(b18, "des 18. Geburtstags"));
            return Optional.of(new Ende(e, e.equals(b25) ? "der Altersgrenze von 25 Jahren" : "des Endes der Schul- oder Berufsausbildung bzw. des Studiums"));
        }
        if ("NICHT_ERWERBSTAETIG".equals(f.path("taetigkeit").asString(""))) return Optional.of(new Ende(b23, "des 23. Geburtstags"));
        return Optional.of(new Ende(b18, "des 18. Geburtstags"));
    }

    /** Holt Fälliges für die Angehörigen eines Mitglieds nach. */
    public void nachholen(Benutzer b) {
        if (b == null || !b.istVersicherter()) return;
        String land = de.vitaplus.gemeinsam.Kalender.bundesland(b);
        LocalDate heute = zeit.heute();
        for (ObjectNode f : familie.alle(b.id)) {
            if (!"AKTIV".equals(f.path("status").asString())) continue;
            Optional<Ende> ende = ende(f);
            JsonNode anfrage = f.path("nachweisAnfrage");
            if (ende.isPresent()) {
                LocalDate e = ende.get().datum();
                boolean gefragt = e.toString().equals(anfrage.path("fuer").asString(""));
                if (gefragt && heute.isAfter(e) && !heute.isBefore(Datum.parse(anfrage.path("frist").asString(e.toString())))) {
                    beenden(b, f, e, ende.get().grund(), anfrage.path("vorgangId").asString(""));
                    continue;
                }
                if (!gefragt && ChronoUnit.DAYS.between(heute, e) <= VORLAUF_TAGE) {
                    // Fristende nach § 26 SGB X auf den nächsten Arbeitstag im Bundesland verschoben
                    LocalDate frist = de.vitaplus.gemeinsam.Kalender.fristende(e.isAfter(heute.plusDays(ANTWORT_TAGE)) ? e : heute.plusDays(ANTWORT_TAGE), land);
                    ObjectNode v = anfragen(b, f, "ENDE", frist, "die Familienversicherung von " + f.path("vorname").asString() + " endet voraussichtlich am "
                            + Datum.format(e) + " wegen " + ende.get().grund() + ". Besteht weiterhin Anspruch – etwa wegen Schule, Ausbildung, Studium, "
                            + "Freiwilligendienst oder einer Behinderung –, beantworten Sie bitte bis " + Datum.format(frist)
                            + " den Fragebogen und reichen Sie einen Nachweis ein. Ohne Nachweis endet die Familienversicherung.");
                    f.putObject("nachweisAnfrage").put("fuer", e.toString()).put("frist", frist.toString()).put("vorgangId", v.path("id").asString());
                    familie.speichern(f);
                    continue;
                }
            }
            // Ohne bisherige Prüfung beginnt die Jahresfrist mit dem ersten Abruf
            if (!f.hasNonNull("letzteBestandspruefung")) {
                f.put("letzteBestandspruefung", heute.toString());
                familie.speichern(f);
                continue;
            }
            String letzte = f.path("letzteBestandspruefung").asString();
            if (letzte.length() >= 10 && !Datum.parse(letzte).plusYears(1).isAfter(heute) && !offeneAnfrage(b, f) && !"AKTIV".equals(b.konto)) {
                // Ohne Online-Konto erreicht die Person das Postfach nicht: ein Fragebogen mit Brief-PIN für alle Angehörigen
                einmal.ifAvailable(e -> {
                    try {
                        e.anstossen(b, "BESTANDSPRUEFUNG_FAMILIE", "Jährliche Bestandsprüfung der Familienversicherung", "Mitgliedschaft & Beiträge");
                    } catch (de.vitaplus.gemeinsam.ApiFehler bereitsOffen) {
                        // ein Fragebogen ist schon unterwegs
                    }
                });
                f.put("letzteBestandspruefung", heute.toString());
                familie.speichern(f);
            } else if (letzte.length() >= 10 && !Datum.parse(letzte).plusYears(1).isAfter(heute) && !offeneAnfrage(b, f)) {
                LocalDate frist = de.vitaplus.gemeinsam.Kalender.frist(heute, (int) ANTWORT_TAGE, land);
                anfragen(b, f, "BESTANDSPRUEFUNG", frist, "einmal im Jahr prüfen wir, ob die Voraussetzungen der Familienversicherung "
                        + "weiter vorliegen. Bitte beantworten Sie bis " + Datum.format(frist) + " den Fragebogen für "
                        + f.path("vorname").asString() + " " + f.path("nachname").asString() + " (Einkommen, Ausbildung, eigene Versicherung, Wohnsitz).");
                f.put("letzteBestandspruefung", heute.toString());
                familie.speichern(f);
            }
        }
    }

    private boolean offeneAnfrage(Benutzer b, JsonNode f) {
        return vorgaengeRepo.vonBenutzerUndTyp(b.id, "FAMILIE_FRAGEBOGEN").stream().anyMatch(v -> "RUECKFRAGE".equals(v.path("status").asString())
                && f.path("id").asString().equals(v.path("daten").path("familienmitgliedId").asString()));
    }

    private ObjectNode anfragen(Benutzer b, JsonNode f, String anlass, LocalDate frist, String text) {
        ObjectNode daten = json.createObjectNode().put("familienmitgliedId", f.path("id").asString()).put("anlass", anlass);
        String name = f.path("vorname").asString() + " " + f.path("nachname").asString();
        ObjectNode v = vorgaenge.neu(b, "FAMILIE_FRAGEBOGEN", ("ENDE".equals(anlass) ? "Nachweis zur Familienversicherung – " : "Bestandsprüfung Familienversicherung – ") + name,
                daten, null, null);
        v.put("zustaendig", "Mitgliedschaft & Beiträge");
        String rueckfrage = text.substring(0, 1).toUpperCase() + text.substring(1);
        v.put("rueckfrage", rueckfrage);
        v.put("rueckfrageFrist", frist.toString());
        vorgaenge.statusSetzen(v, "RUECKFRAGE", "ENDE".equals(anlass) ? "Nachweis angefordert" : "Fragebogen zur Bestandsprüfung angefordert", "Mitgliedschaft & Beiträge");
        vorgaengeRepo.anlegen(v);
        postfach.nachricht(b, "ENDE".equals(anlass) ? "Nachweis für die Familienversicherung von " + f.path("vorname").asString() : "Fragebogen zur Familienversicherung",
                anrede(b) + ",\n\n" + text + "\n\nDen Fragebogen finden Sie unter Anträge → „Fragebogen zur Familienversicherung“.\n\nIhre VitaPlus",
                new Postfach.Optionen("MITGLIEDSCHAFT", "Mitgliedschaft & Beiträge", v.path("id").asString(), true, null, null, null));
        return v;
    }

    private void beenden(Benutzer b, ObjectNode f, LocalDate ende, String grund, String vorgangId) {
        f.put("status", "BEENDET");
        f.put("abgemeldetAm", ende.toString());
        f.put("endeGrund", "Ende wegen " + grund);
        familie.speichern(f);
        kartenSperren(jdbc, f.path("id").asString(), ende.toString());
        vorgaengeRepo.finden(vorgangId).filter(v -> "RUECKFRAGE".equals(v.path("status").asString())).ifPresent(v -> {
            vorgaenge.statusSetzen(v, "ABGELEHNT", "Kein Nachweis eingegangen – Familienversicherung beendet", "Mitgliedschaft & Beiträge");
            v.put("bescheidAm", zeit.heute().toString());
            vorgaengeRepo.speichern(v);
        });
        String name = f.path("vorname").asString() + " " + f.path("nachname").asString();
        String text = anrede(b) + ",\n\ndie Familienversicherung von " + name + " endet am " + Datum.format(ende) + " wegen " + grund
                + " (§ 10 SGB V). Ein Nachweis über einen weiteren Anspruch liegt uns nicht vor. Die Gesundheitskarte ist ab dem Folgetag gesperrt; "
                + "die Pflegeversicherung endet zum selben Tag.\n\nWie geht es weiter?\n- Ist " + f.path("vorname").asString()
                + " nicht anderweitig versichert, setzt sich der Schutz als freiwillige Mitgliedschaft fort (obligatorische Anschlussversicherung, "
                + "§ 188 Abs. 4 SGB V). Die Beiträge richten sich nach dem Einkommen.\n- Mit Beginn einer Ausbildung oder Beschäftigung besteht eine eigene "
                + "Pflichtversicherung, für Studierende die studentische Krankenversicherung.\n- Besteht doch ein weiterer Anspruch, reichen Sie den Nachweis bitte nach.\n\n"
                + "Rechtsbehelfsbelehrung: Gegen diesen Bescheid kann innerhalb eines Monats nach Bekanntgabe Widerspruch erhoben werden – "
                + "schriftlich, zur Niederschrift oder online über Ihren Vorgang bei der VitaPlus.\n\nIhre VitaPlus";
        postfach.nachricht(b, "Ende der Familienversicherung von " + f.path("vorname").asString(), text,
                new Postfach.Optionen("MITGLIEDSCHAFT", "Mitgliedschaft & Beiträge", vorgangId.isEmpty() ? null : vorgangId, true, null, null, null));
        JsonNode adr = b.profil.path("adresse");
        versand.versenden(Versand.Kanal.BRIEF, b.vollerName() + ", " + adr.path("strasse").asString("") + " " + adr.path("hausnummer").asString("") + ", "
                + adr.path("plz").asString("") + " " + adr.path("ort").asString(""), "Ende der Familienversicherung von " + name, text, null, b.id, false);
    }

    private static String anrede(Benutzer b) {
        return de.vitaplus.kommunikation.NachrichtController.anrede(b);
    }

    /** Karten einer Person sperren, deren Familienversicherung endet (keine Ersatzkarte). */
    public static void kartenSperren(JdbcClient jdbc, String familienmitgliedId, String gesperrtAm) {
        jdbc.sql("""
                update gesundheitskarte set daten = daten || jsonb_build_object('status', 'GESPERRT', 'gesperrtAm', ?::text, 'sperrgrund', 'VERSICHERUNGSENDE')
                where familienmitglied_id = ? and daten->>'status' <> 'GESPERRT'""").params(gesperrtAm, familienmitgliedId).update();
    }

    /** Vom Mitglied gemeldete Angaben (Fragebogen) in die gespeicherte Person übernehmen. */
    public static void uebernehmen(ObjectNode f, JsonNode antwort, LocalDate heute) {
        String status = antwort.path("status").asString("");
        f.put("inAusbildung", "AUSBILDUNG".equals(status));
        if ("AUSBILDUNG".equals(status) && antwort.path("ausbildungEnde").asString("").length() >= 10) f.put("ausbildungEnde", antwort.path("ausbildungEnde").asString());
        f.put("taetigkeit", switch (status) {
            case "AUSBILDUNG" -> "AUSBILDUNG";
            case "BESCHAEFTIGT", "SELBSTSTAENDIG" -> "ERWERBSTAETIG";
            default -> "NICHT_ERWERBSTAETIG";
        });
        double e = antwort.path("einkommen").asDouble(0);
        f.put("einkommenMonat", e);
        f.put("letzteBestandspruefung", heute.toString());
    }

}
