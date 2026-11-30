package de.vitaplus.demo;

import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import de.vitaplus.antraege.Fachwerte;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.NachrichtController;
import de.vitaplus.kommunikation.Postfach;
import de.vitaplus.kommunikation.Protokoll;
import de.vitaplus.vorgaenge.Vorgaenge;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Vorbereitete Testfälle der Demo: offene Rückfrage, Ablehnung (widerspruchsfähig) und anstehende Auszahlung. */
@Service
public class DemoSzenarien {

    private final Vorgaenge vorgaenge;
    private final Postfach postfach;
    private final Protokoll protokoll;
    private final JsonMapper json;
    private final Zeit zeit;

    public DemoSzenarien(Vorgaenge vorgaenge, Postfach postfach, Protokoll protokoll, JsonMapper json, Zeit zeit) {
        this.vorgaenge = vorgaenge;
        this.postfach = postfach;
        this.protokoll = protokoll;
        this.json = json;
        this.zeit = zeit;
    }

    @Transactional
    public Map<String, Object> vorbereiten(Benutzer b, String code) {
        String ich = b.vorname + " " + b.nachname;
        ObjectNode v;
        switch (code) {
            case "RUECKFRAGE" -> {
                ObjectNode d = json.createObjectNode().put("hilfsmittel", "Kompressionsstrümpfe Klasse II")
                        .put("verordnungsdatum", zeit.heute().minusDays(5).toString());
                v = basis(b, "HILFSMITTEL", "Hilfsmittel: Kompressionsstrümpfe", d, null, ich);
                v.put("bearbeiterId", "s1");
                vorgaenge.statusSetzen(v, "IN_BEARBEITUNG", "Vorgang dem Team Leistungen zugewiesen", "Sabine Müller");
                v.put("rueckfrage", "Für die Prüfung benötigen wir noch die ärztliche Verordnung (Muster 16) und einen Kostenvoranschlag des Sanitätshauses. "
                        + "Bitte reichen Sie beides über Ihren Vorgang ein.");
                v.put("rueckfrageFrist", zeit.heute().plusDays(Fachwerte.RUECKFRAGE_FRIST_TAGE).toString());
                vorgaenge.statusSetzen(v, "RUECKFRAGE", "Rückfrage an Versicherten gestellt", "Sabine Müller");
                verarbeitung(v, "SACHBEARBEITUNG").put("rueckfrageGestellt", true);
                vorgaenge.eingangErfassen(v);
                postfach.nachricht(b, "Rückfrage zu Ihrem Antrag " + v.path("vorgangsnummer").asString(),
                        NachrichtController.anrede(b) + ",\n\n" + v.path("rueckfrage").asString() + "\n\nBitte antworten Sie bis zum "
                                + Datum.format(v.path("rueckfrageFrist").asString()) + ".\n\nMit freundlichen Grüßen\nSabine Müller\nTeam Leistungen",
                        Postfach.Optionen.von("LEISTUNG", "VitaPlus Leistungen").zumVorgang(v.path("id").asString()).alsWichtig());
            }
            case "ABLEHNUNG" -> {
                ObjectNode d = json.createObjectNode().put("leistung", "NATUR").put("rechnungsdatum", zeit.heute().minusDays(21).toString())
                        .put("rechnungsnummer", "HP-2026-311").put("leistungserbringer", "Naturheilpraxis Sonnenhof").put("voraussichtlich", 0);
                v = basis(b, "KOSTENERSTATTUNG", "Naturheilverfahren / Homöopathie", d, 145.0, ich);
                v.put("ablehnungsgrund", "Behandlungen durch Heilpraktikerinnen und Heilpraktiker gehören nicht zum Leistungsumfang der gesetzlichen "
                        + "Krankenversicherung. Eine Erstattung ist nur für ärztlich erbrachte Naturheilverfahren möglich.");
                v.put("bescheidAm", zeit.heute().toString());
                vorgaenge.statusSetzen(v, "ABGELEHNT", "Antrag abgelehnt", "Sabine Müller");
                verarbeitung(v, "SACHBEARBEITUNG").put("manuell", true);
                vorgaenge.eingangErfassen(v);
                ArrayNode bescheid = json.createArrayNode();
                bescheid.addObject().put("id", "bs" + v.path("id").asString()).put("name", "Bescheid_" + v.path("vorgangsnummer").asString() + ".pdf")
                        .put("groesseBytes", 52000).put("mimeType", "application/pdf").put("hochgeladenAm", zeit.jetztUtc());
                postfach.nachricht(b, "Bescheid zu " + v.path("vorgangsnummer").asString(),
                        NachrichtController.anrede(b) + ",\n\nleider können wir Ihrem Antrag „" + v.path("titel").asString() + "“ nicht entsprechen.\n\nBegründung: "
                                + v.path("ablehnungsgrund").asString() + "\n\nGegen diese Entscheidung können Sie innerhalb eines Monats nach Bekanntgabe Widerspruch "
                                + "einlegen – direkt online in Ihrem Vorgang.\n\nMit freundlichen Grüßen\nSabine Müller\nTeam Leistungen",
                        Postfach.Optionen.von("LEISTUNG", "VitaPlus Leistungen").zumVorgang(v.path("id").asString()).alsWichtig().mitAnhaengen(bescheid));
            }
            case "AUSZAHLUNG" -> {
                ObjectNode d = json.createObjectNode().put("leistung", "PZR").put("rechnungsdatum", zeit.heute().minusDays(10).toString())
                        .put("rechnungsnummer", "ZA-88412").put("leistungserbringer", "Zahnarztpraxis Dr. Lehmann").put("voraussichtlich", 76);
                v = basis(b, "KOSTENERSTATTUNG", "Professionelle Zahnreinigung", d, 95.0, ich);
                v.put("betragErstattet", 76);
                v.put("bescheidAm", zeit.heute().toString());
                vorgaenge.statusSetzen(v, "TEILWEISE_GENEHMIGT", "Teilweise genehmigt: " + JsWerte.euro(76) + " – Erstattung nach Tarif", "Automatische Prüfung");
                verarbeitung(v, "DUNKEL");
                vorgaenge.eingangErfassen(v);
            }
            default -> throw new ApiFehler(400, "Unbekanntes Szenario");
        }
        protokoll.eintragen(b.id, null, "TESTSZENARIO", "Testszenario vorbereitet: " + code + " (" + v.path("vorgangsnummer").asString() + ")", null,
                Protokoll.Stufe.INFO);
        return Map.of("ok", true, "vorgangId", v.path("id").asString(), "vorgangsnummer", v.path("vorgangsnummer").asString());
    }

    private ObjectNode basis(Benutzer b, String typ, String titel, ObjectNode daten, Double betrag, String von) {
        ObjectNode v = vorgaenge.neu(b, typ, titel, daten, null, betrag);
        v.put("zustaendig", "Leistungen");
        ((ArrayNode) v.path("historie")).addObject().put("zeitpunkt", zeit.jetztIso()).put("status", "EINGEREICHT").put("text", "Antrag online eingereicht")
                .put("von", von);
        return v;
    }

    private ObjectNode verarbeitung(ObjectNode v, String spur) {
        ObjectNode p = v.putObject("verarbeitung");
        p.put("eingang", zeit.jetzt().toEpochMilli());
        p.put("spur", spur);
        return p;
    }
}
