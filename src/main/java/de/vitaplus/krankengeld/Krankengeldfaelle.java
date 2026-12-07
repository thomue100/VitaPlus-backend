package de.vitaplus.krankengeld;

import static de.vitaplus.gemeinsam.JsWerte.euro;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import de.vitaplus.krankengeld.internal.Krankengeldrechner;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.Postfach;
import de.vitaplus.vorgaenge.VorgangRepository;
import de.vitaplus.vorgaenge.Vorgaenge;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Krankengeldfälle: Je Kette von Arbeitsunfähigkeiten ein Vorgang KRANKENGELD ab dem 43. Tag. Bis die Entgeltbescheinigung
 * des Arbeitgebers vorliegt, steht er in Rückfrage; danach wird alle 14 Tage nachträglich gezahlt (mit Zahlungsavis), bis
 * die Arbeitsunfähigkeit endet. Ohne Zeitgeber: Fälliges wird bei Abruf, Anmeldung und Demo-Datum nachgeholt.
 */
@Service
public class Krankengeldfaelle {

    public static final String TYP = "KRANKENGELD";
    private static final String TEAM = "VitaPlus Krankengeld-Team";

    private final VorgangRepository repo;
    private final Vorgaenge vorgaenge;
    private final Postfach postfach;
    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;

    public Krankengeldfaelle(VorgangRepository repo, Vorgaenge vorgaenge, Postfach postfach, JdbcClient jdbc, JsonMapper json, Zeit zeit) {
        this.repo = repo;
        this.vorgaenge = vorgaenge;
        this.postfach = postfach;
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
    }

    /** Anspruch auf Krankengeld: Beschäftigte und Selbstständige (mit Wahlerklärung, vereinfacht: alle Selbstständigen) */
    public static boolean anspruch(Benutzer b) {
        return List.of("ANGESTELLT", "SELBSTSTAENDIG").contains(String.valueOf(b.profilText("beschaeftigung")));
    }

    private List<ObjectNode> arbeitsunfaehigkeiten(String benutzerId) {
        return repo.vonBenutzerUndTyp(benutzerId, Arbeitsunfaehigkeiten.TYP).stream().filter(v -> !"STORNIERT".equals(v.path("status").asString())).toList();
    }

    /** Erste Bescheinigung der Kette */
    static String wurzel(ObjectNode v, Map<String, ObjectNode> jeId) {
        ObjectNode x = v;
        for (int i = 0; i < 100; i++) {
            String vor = x.path("daten").path("vorgaengerId").asString("");
            if (vor.isEmpty() || "null".equals(vor) || !jeId.containsKey(vor)) return x.path("id").asString();
            x = jeId.get(vor);
        }
        return x.path("id").asString();
    }

    record Kette(LocalDate beginn, LocalDate gedecktBis) {
    }

    private Kette kette(String benutzerId, String wurzelId) {
        List<ObjectNode> alle = arbeitsunfaehigkeiten(benutzerId);
        Map<String, ObjectNode> jeId = new HashMap<>();
        for (ObjectNode v : alle) jeId.put(v.path("id").asString(), v);
        LocalDate beginn = null, bis = null;
        for (ObjectNode v : alle) {
            if (!wurzelId.equals(wurzel(v, jeId))) continue;
            LocalDate von = Datum.parse(v.path("daten").path("von").asString()), b = Datum.parse(v.path("daten").path("bis").asString());
            if (beginn == null || von.isBefore(beginn)) beginn = von;
            if (bis == null || b.isAfter(bis)) bis = b;
        }
        return beginn == null ? null : new Kette(beginn, bis);
    }

    public List<ObjectNode> faelle(String benutzerId) {
        return repo.vonBenutzerUndTyp(benutzerId, TYP);
    }

    private Optional<ObjectNode> fall(String benutzerId, String wurzelId) {
        return faelle(benutzerId).stream().filter(f -> wurzelId.equals(f.path("daten").path("ketteId").asString())).findFirst();
    }

    /** Nach einer Arbeitsunfähigkeit mit mehr als 42 Tagen: Fall anlegen bzw. Zahlungen nachholen */
    public void nachAu(Benutzer b, ObjectNode au) {
        if (!anspruch(b)) return;
        List<ObjectNode> alle = arbeitsunfaehigkeiten(b.id);
        Map<String, ObjectNode> jeId = new HashMap<>();
        for (ObjectNode v : alle) jeId.put(v.path("id").asString(), v);
        jeId.put(au.path("id").asString(), au);
        String wurzelId = wurzel(au, jeId);
        if (fall(b.id, wurzelId).isEmpty()) anlegen(b, wurzelId);
        nachholen(b);
    }

    private void anlegen(Benutzer b, String wurzelId) {
        Kette k = kette(b.id, wurzelId);
        if (k == null) return;
        LocalDate beginn = k.beginn().plusDays(Krankengeldrechner.ENTGELTFORTZAHLUNG_TAGE);
        ObjectNode daten = json.createObjectNode().put("ketteId", wurzelId).put("arbeitsunfaehigSeit", k.beginn().toString()).put("beginn", beginn.toString());
        String arbeitgeber = b.profilText("arbeitgeber");
        if (arbeitgeber != null && !arbeitgeber.isBlank()) daten.put("arbeitgeber", arbeitgeber);
        ObjectNode v = vorgaenge.neu(b, TYP, "Krankengeld ab " + Datum.format(beginn.toString()), daten, null, null);
        v.put("zustaendig", "Leistungen");
        String vid = v.path("id").asString();
        if ("SELBSTSTAENDIG".equals(b.profilText("beschaeftigung"))) {
            double einkommen = b.profil.path("bruttoMonat").asDouble(0);
            vorgaenge.statusSetzen(v, "IN_BEARBEITUNG", "Krankengeldfall angelegt", TEAM);
            repo.anlegen(v);
            bewilligen(b, v, einkommen, einkommen, "Arbeitseinkommen laut letztem Einkommensnachweis");
            return;
        }
        String text = "Ihre Arbeitsunfähigkeit dauert länger als sechs Wochen. Ab dem " + Datum.format(beginn.toString())
                + " zahlen wir Ihnen Krankengeld. Für die Berechnung benötigen wir die Entgeltbescheinigung Ihres Arbeitgebers"
                + (arbeitgeber != null && !arbeitgeber.isBlank() ? " (" + arbeitgeber + ")" : "") + ". Wir haben sie dort elektronisch angefordert – "
                + "Sie müssen nichts tun. Meldet Ihr Arbeitgeber nicht elektronisch, laden Sie die Bescheinigung bitte hier hoch.";
        v.put("rueckfrage", text);
        v.put("rueckfrageFrist", vorgaenge.rueckfrageFrist(v));
        vorgaenge.statusSetzen(v, "RUECKFRAGE", "Entgeltbescheinigung beim Arbeitgeber angefordert", TEAM);
        repo.anlegen(v);
        postfach.nachricht(b, "Ihr Anspruch auf Krankengeld", de.vitaplus.kommunikation.Postfach.anrede(b) + ",\n\n" + text + "\n\nGute Besserung wünscht\nIhre VitaPlus",
                Postfach.Optionen.von("LEISTUNG", TEAM).zumVorgang(vid).alsWichtig());
    }

    /** Offener Fall in Rückfrage bzw. Bearbeitung (wartet auf die Entgeltbescheinigung) */
    public Optional<ObjectNode> offenerFall(String benutzerId) {
        return faelle(benutzerId).stream().filter(f -> List.of("RUECKFRAGE", "IN_BEARBEITUNG", "EINGEREICHT").contains(f.path("status").asString())).findFirst();
    }

    /** Entgeltbescheinigung liegt vor: Krankengeld berechnen, Bescheid senden, Zahlungen nachholen */
    public void bewilligen(Benutzer b, ObjectNode v, double bruttoMonat, double nettoMonat, String quelle) {
        String bescheid = berechnungSetzen(b, v, bruttoMonat, nettoMonat, quelle);
        v.put("bescheidAm", zeit.heute().toString());
        vorgaenge.statusSetzen(v, "GENEHMIGT", "Krankengeld bewilligt: " + euro(v.path("daten").path("berechnung").path("auszahlungTag").asDouble())
                + " je Kalendertag (nach Abzügen)", TEAM);
        repo.speichern(v);
        postfach.nachricht(b, "Bescheid über Ihr Krankengeld", de.vitaplus.kommunikation.Postfach.anrede(b) + ",\n\n" + bescheid + "\n\nIhre VitaPlus",
                Postfach.Optionen.von("LEISTUNG", TEAM).zumVorgang(v.path("id").asString()).alsWichtig());
        nachholen(b);
    }

    /** Berechnung in den Fall schreiben (ohne Status); liefert den Bescheidtext ohne Anrede und Gruß. */
    public String berechnungSetzen(Benutzer b, ObjectNode v, double bruttoMonat, double nettoMonat, String quelle) {
        if (!(bruttoMonat > 0) || !(nettoMonat > 0) || nettoMonat > bruttoMonat) {
            throw new ApiFehler(400, "Bitte geben Sie Brutto- und Nettoentgelt laut Entgeltbescheinigung an (netto höchstens brutto).", "brutto");
        }
        ObjectNode d = (ObjectNode) v.path("daten");
        LocalDate beginn = Datum.parse(d.path("beginn").asString());
        int kinder = b.profil.path("kinderAnzahl").asInt(0);
        int alter = b.geburtsdatum == null ? 30 : java.time.Period.between(b.geburtsdatum, beginn).getYears();
        Krankengeldrechner.Berechnung r = Krankengeldrechner.berechnen(bruttoMonat, nettoMonat, kinder, alter);
        d.putObject("entgelt").put("brutto", bruttoMonat).put("netto", nettoMonat).put("quelle", quelle);
        d.putObject("berechnung").put("regelentgeltTag", r.regelentgeltTag()).put("nettoentgeltTag", r.nettoentgeltTag()).put("bruttoTag", r.bruttoTag())
                .put("begrenzung", r.begrenzung()).put("rentenversicherungTag", r.rentenversicherungTag()).put("arbeitslosenversicherungTag", r.arbeitslosenversicherungTag())
                .put("pflegeversicherungTag", r.pflegeversicherungTag()).put("pflegeSatz", r.pflegeSatz()).put("abzuegeTag", r.abzuegeTag())
                .put("auszahlungTag", r.auszahlungTag());
        d.put("bezahltBis", beginn.minusDays(1).toString());
        v.remove("rueckfrage");
        v.remove("rueckfrageFrist");
        return "Ab dem " + Datum.format(beginn.toString()) + " erhalten Sie Krankengeld für jeden Kalendertag Ihrer Arbeitsunfähigkeit.\n\n"
                + "So haben wir es berechnet (§ 47 SGB V):\n"
                + "- Regelentgelt: " + euro(r.regelentgeltTag()) + " je Kalendertag (" + euro(Math.min(bruttoMonat, de.vitaplus.regelwerk.Fachwerte.BEMESSUNGSGRENZE_MONAT)) + " ÷ 30)\n"
                + "- Krankengeld brutto: " + euro(r.bruttoTag()) + " (" + r.begrenzung() + ")\n"
                + "- abzüglich Rentenversicherung " + euro(r.rentenversicherungTag()) + ", Arbeitslosenversicherung " + euro(r.arbeitslosenversicherungTag())
                + ", Pflegeversicherung " + euro(r.pflegeversicherungTag()) + " (Ihr Anteil, berechnet aus 80 % des Regelentgelts)\n"
                + "- Auszahlung: " + euro(r.auszahlungTag()) + " je Kalendertag\n\n"
                + "Wir zahlen alle 14 Tage nachträglich und schicken Ihnen zu jeder Zahlung ein Zahlungsavis. Krankengeld ist steuerfrei, unterliegt aber dem Progressionsvorbehalt. "
                + "Legen Sie bitte jede Folgebescheinigung rechtzeitig vor; Ihre Praxis übermittelt sie in der Regel elektronisch. "
                + "Längstens zahlen wir " + Krankengeldrechner.HOECHSTDAUER_WOCHEN + " Wochen innerhalb von drei Jahren wegen derselben Krankheit.\n\n"
                + "Rechtsbehelfsbelehrung: Gegen diesen Bescheid kann innerhalb eines Monats nach Bekanntgabe Widerspruch erhoben werden – schriftlich, zur Niederschrift "
                + "oder online über Ihren Vorgang bei der VitaPlus.";
    }

    /** Bei der Anmeldung (Modul anmeldung): fällige Krankengeldzahlungen nachholen */
    @org.springframework.context.event.EventListener
    @org.springframework.core.annotation.Order(2)
    public void angemeldet(de.vitaplus.anmeldung.Angemeldet ereignis) {
        nachholen(ereignis.benutzer());
    }

    /** Fällige Zahlungen (alle 14 Tage nachträglich) und das Ende bei Arbeitsfähigkeit nachholen */
    public void nachholen(Benutzer b) {
        if (b == null || !b.istVersicherter()) return;
        LocalDate heute = zeit.heute();
        String land = de.vitaplus.gemeinsam.Kalender.bundesland(b);
        for (ObjectNode v : faelle(b.id)) {
            if (!"GENEHMIGT".equals(v.path("status").asString())) continue;
            ObjectNode d = (ObjectNode) v.path("daten");
            Kette k = kette(b.id, d.path("ketteId").asString());
            if (k == null) continue;
            LocalDate hoechstens = k.beginn().plusWeeks(Krankengeldrechner.HOECHSTDAUER_WOCHEN).minusDays(1);
            LocalDate gedeckt = k.gedecktBis().isAfter(hoechstens) ? hoechstens : k.gedecktBis();
            LocalDate bezahlt = Datum.parse(d.path("bezahltBis").asString());
            boolean geaendert = false;
            while (bezahlt.isBefore(gedeckt)) {
                LocalDate ende = bezahlt.plusDays(Krankengeldrechner.ZAHLUNG_ALLE_TAGE);
                if (ende.isAfter(gedeckt)) ende = gedeckt;
                // Zahllauf am nächsten Arbeitstag nach dem Zeitraum (Feiertage des Bundeslands)
                LocalDate zahltag = de.vitaplus.gemeinsam.Kalender.naechsterArbeitstag(ende.plusDays(1), land);
                if (heute.isBefore(zahltag)) break;
                zahlen(b, v, bezahlt.plusDays(1), ende, zahltag);
                bezahlt = ende;
                d.put("bezahltBis", bezahlt.toString());
                geaendert = true;
            }
            // Arbeitsfähig: keine Folgebescheinigung bis drei Tage nach dem letzten bescheinigten Tag
            if (!bezahlt.isBefore(gedeckt) && heute.isAfter(gedeckt.plusDays(3))) {
                boolean ausgesteuert = !gedeckt.isBefore(hoechstens);
                d.put("endeAm", gedeckt.toString());
                vorgaenge.statusSetzen(v, "AUSGEZAHLT", ausgesteuert ? "Höchstdauer erreicht – Krankengeld beendet" : "Arbeitsfähig – Krankengeld beendet", TEAM);
                postfach.nachricht(b, "Ende Ihres Krankengeldes", de.vitaplus.kommunikation.Postfach.anrede(b) + ",\n\n" + (ausgesteuert
                                ? "Sie haben Krankengeld für die Höchstdauer von " + Krankengeldrechner.HOECHSTDAUER_WOCHEN + " Wochen erhalten. Der Anspruch endet am "
                                + Datum.format(gedeckt.toString()) + ". Wir beraten Sie gern zu den nächsten Schritten (z. B. Arbeitslosengeld bei Arbeitsunfähigkeit)."
                                : "Ihre Arbeitsunfähigkeit endete am " + Datum.format(gedeckt.toString()) + ". Damit endet auch Ihr Krankengeld. "
                                + "Alle Zahlungen sind erfolgt; die Übersicht und Bescheinigungen für das Finanzamt finden Sie unter „Krankengeld“.")
                                + "\n\nWir wünschen Ihnen alles Gute!\nIhre VitaPlus",
                        Postfach.Optionen.von("LEISTUNG", TEAM).zumVorgang(v.path("id").asString()));
                geaendert = true;
            }
            if (geaendert) repo.speichern(v);
        }
    }

    private void zahlen(Benutzer b, ObjectNode v, LocalDate von, LocalDate bis, LocalDate zahltag) {
        JsonNode r = v.path("daten").path("berechnung");
        long tage = Datum.tageZwischen(von, bis) + 1;
        double brutto = Krankengeldrechner.runden(tage * r.path("bruttoTag").asDouble());
        double abzuege = Krankengeldrechner.runden(tage * r.path("abzuegeTag").asDouble());
        double netto = Krankengeldrechner.runden(brutto - abzuege);
        LocalDate am = zahltag;
        String id = Ids.neu("kg");
        ObjectNode z = json.createObjectNode().put("id", id).put("benutzerId", b.id).put("vorgangId", v.path("id").asString())
                .put("zeitraumVon", von.toString()).put("zeitraumBis", bis.toString()).put("tage", tage)
                .put("brutto", brutto).put("abzuege", abzuege).put("netto", netto).put("ausgezahltAm", am.toString());
        jdbc.sql("insert into krankengeldzahlung (id, benutzer_id, daten) values (?, ?, cast(? as jsonb))").params(id, b.id, json.writeValueAsString(z)).update();
        String iban = b.profil.path("bank").path("iban").asString("");
        String konto = iban.length() > 8 ? iban.substring(0, 4) + " **** **** " + iban.substring(iban.length() - 4) : "";
        postfach.nachricht(b, "Zahlungsavis Krankengeld " + Datum.format(von.toString()) + " – " + Datum.format(bis.toString()),
                de.vitaplus.kommunikation.Postfach.anrede(b) + ",\n\nwir überweisen Ihnen Krankengeld für " + tage + " Kalendertage (" + Datum.format(von.toString()) + " bis "
                        + Datum.format(bis.toString()) + "):\n\n- brutto: " + euro(brutto) + "\n- abzüglich Ihrer Beiträge zur Renten-, Arbeitslosen- und Pflegeversicherung: "
                        + euro(abzuege) + "\n- Auszahlung: " + euro(netto) + "\n\n"
                        + (konto.isEmpty() ? "Bitte hinterlegen Sie Ihre Bankverbindung unter „Persönliche Daten“, damit wir überweisen können."
                        : "Der Betrag geht am " + Datum.format(am.toString()) + " auf Ihr Konto " + konto + ".") + "\n\nIhre VitaPlus",
                Postfach.Optionen.von("LEISTUNG", TEAM).zumVorgang(v.path("id").asString()));
    }
}
