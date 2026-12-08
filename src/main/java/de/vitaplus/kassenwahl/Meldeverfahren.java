package de.vitaplus.kassenwahl;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.Postfach;
import de.vitaplus.kommunikation.Versand;
import de.vitaplus.regelwerk.Kassenwahlfristen;
import de.vitaplus.regelwerk.Kassenwahlfristen.Zusatzbeitrag;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Elektronisches Meldeverfahren beim Kassenwechsel (§ 175 Abs. 2 SGB V) mit einer simulierten anderen Krankenkasse.
 * <p>
 * ZUGANG – Wechsel zur VitaPlus: Die VitaPlus meldet die neue Mitgliedschaft an die bisherige Kasse; deren Rückmeldung
 * bestätigt das Ende dort. ABGANG – Wechsel weg: Die neue Kasse meldet die Aufnahme; die VitaPlus bestätigt das Ende der
 * Mitgliedschaft zum Termin. Status: GEMELDET → BESTAETIGT → WIRKSAM oder ABGELEHNT.
 * <p>
 * Antwortet die andere Kasse nicht, antwortet sie nach Ablauf der Rückmeldefrist von selbst; wirksam wird der Wechsel
 * zum Termin. Beides wird bei Anfragen nachgeholt, es gibt keinen Zeitgeber.
 */
@Service
public class Meldeverfahren {

    public static final String DEMO = " (Demo)";
    /** Erhöhung des Zusatzbeitrags durch das Demo-Werkzeug, in Prozentpunkten */
    public static final double DEMO_ERHOEHUNG = 0.3;

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;
    private final Kassenwahlkontext kontext;
    private final BenutzerRepository benutzer;
    private final Postfach postfach;
    private final Versand versand;

    public Meldeverfahren(JdbcClient jdbc, JsonMapper json, Zeit zeit, Kassenwahlkontext kontext, BenutzerRepository benutzer, Postfach postfach,
                          Versand versand) {
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
        this.kontext = kontext;
        this.benutzer = benutzer;
        this.postfach = postfach;
        this.versand = versand;
    }

    // ------------------------------------------------------------------ Lesen

    public List<ObjectNode> fuer(String benutzerId) {
        nachholen();
        return jdbc.sql("select daten from kassenwahlmeldung where benutzer_id = ? order by erstellt desc").param(benutzerId)
                .query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).list();
    }

    public List<ObjectNode> zumVorgang(String vorgangId) {
        nachholen();
        return jdbc.sql("select daten from kassenwahlmeldung where vorgang_id = ? order by erstellt desc").param(vorgangId)
                .query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).list();
    }

    /** Alle Meldungen des Bestands, neueste zuerst (Demo-Werkzeuge der anderen Kasse) */
    public List<ObjectNode> alle() {
        nachholen();
        return alleOhneNachholen();
    }

    private List<ObjectNode> alleOhneNachholen() {
        return jdbc.sql("select daten from kassenwahlmeldung order by erstellt desc").query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).list();
    }

    private Optional<ObjectNode> finden(String id) {
        return jdbc.sql("select daten from kassenwahlmeldung where id = ?").param(id).query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).optional();
    }

    // ------------------------------------------------------------------ Anlegen

    /**
     * Wechsel eines Mitglieds weg von der VitaPlus: Termine nach den Kassenwahlregeln, Eingang der Wahlerklärung heute.
     * Nur der Wechsel zu einer anderen gesetzlichen Kasse läuft über das Meldeverfahren.
     */
    @Transactional
    public ObjectNode abgang(Benutzer b, JsonNode angaben) {
        return abgang(b, angaben, null);
    }

    /** Wie {@link #abgang(Benutzer, JsonNode)}, aus einem Antrag heraus: die Meldung verweist auf den Vorgang */
    @Transactional
    public ObjectNode abgang(Benutzer b, JsonNode angaben, String vorgangId) {
        if (laufenderWechsel(b.id)) throw new ApiFehler(409, "Es läuft bereits ein Kassenwechsel. Warten Sie die Antwort der anderen Krankenkasse ab.", "neueKasse");
        ObjectNode a = angaben != null && angaben.isObject() ? ((ObjectNode) angaben).deepCopy() : json.createObjectNode();
        a.put("wahlerklaerungAm", zeit.heute().toString());
        Kassenwahlregeln.Ergebnis e = Kassenwahlregeln.kuendigung(a, kontext.mitglied(b));
        if (e.einstufung() == Kassenwahlregeln.Einstufung.NICHT_MOEGLICH || e.einstufung() == Kassenwahlregeln.Einstufung.PRUEFUNG) {
            Kassenwahlregeln.Grund g = e.gruende().stream().filter(x -> x.art() == e.einstufung()).findFirst()
                    .orElse(new Kassenwahlregeln.Grund(e.einstufung(), e.ergebnisText(), null));
            throw new ApiFehler(400, g.text(), g.feld());
        }
        if (!e.meldung() || e.endeBisher() == null || e.beginnNeu() == null) {
            throw new ApiFehler(400, "Ohne Wechsel zu einer anderen gesetzlichen Krankenkasse gibt es kein Meldeverfahren. Bitte nutzen Sie dafür die Kündigung.", "grund");
        }
        String kasse = JsWerte.text(a.path("neueKasse"));
        ObjectNode m = neu("ABGANG", e, kasse);
        m.put("benutzerId", b.id);
        if (vorgangId != null) m.put("vorgangId", vorgangId);
        m.put("name", b.vollerName());
        m.put("grund", JsWerte.text(a.path("grund")));
        schritt(m, null, b.vollerName(), "Wechsel zur " + kasse + DEMO + " gewählt (Wahlerklärung vom " + Datum.format(e.eingang()) + ").");
        schritt(m, "GEMELDET", "VitaPlus", "Wechsel erfasst – " + e.ergebnisText() + " Sobald die " + kasse + DEMO
                + " die Aufnahme meldet, bestätigt die VitaPlus das Ende der Mitgliedschaft zum " + Datum.format(e.endeBisher()) + ".");
        speichern(m, true);
        return m;
    }

    /** Wechsel zur VitaPlus: Meldung an die bisherige Kasse (Mitgliedsantrag über die Website) */
    @Transactional
    public ObjectNode zugang(String vorgangId, String name, String email, String bisherigeKasse, LocalDate beginn) {
        LocalDate heute = zeit.heute();
        ObjectNode m = json.createObjectNode();
        m.put("id", Ids.neu("kw"));
        m.put("richtung", "ZUGANG");
        m.put("status", "GEMELDET");
        m.put("art", "ORDENTLICH");
        m.put("andereKasse", bisherigeKasse);
        m.put("demo", true);
        m.put("vorgangId", vorgangId);
        m.put("name", name);
        if (email != null) m.put("email", email);
        m.put("eingang", heute.toString());
        m.put("rueckmeldungBis", heute.plusDays(Kassenwahlfristen.RUECKMELDUNG_TAGE).toString());
        m.put("endeBisher", beginn.minusDays(1).toString());
        m.put("beginnNeu", beginn.toString());
        m.putArray("verlauf");
        schritt(m, "GEMELDET", "VitaPlus", "Mitgliedschaft ab " + Datum.format(beginn) + " elektronisch an die " + bisherigeKasse + DEMO
                + " gemeldet. Die Rückmeldung ist bis " + Datum.format(heute.plusDays(Kassenwahlfristen.RUECKMELDUNG_TAGE)) + " fällig.");
        speichern(m, true);
        return m;
    }

    private ObjectNode neu(String richtung, Kassenwahlregeln.Ergebnis e, String kasse) {
        ObjectNode m = json.createObjectNode();
        m.put("id", Ids.neu("kw"));
        m.put("richtung", richtung);
        m.put("status", "GEMELDET");
        m.put("art", e.art().name());
        m.put("andereKasse", kasse);
        m.put("demo", true);
        m.put("eingang", e.eingang().toString());
        m.put("rueckmeldungBis", (e.rueckmeldungBis() != null ? e.rueckmeldungBis() : e.eingang().plusDays(Kassenwahlfristen.RUECKMELDUNG_TAGE)).toString());
        m.put("endeBisher", e.endeBisher().toString());
        m.put("beginnNeu", e.beginnNeu().toString());
        m.put("ergebnisText", e.ergebnisText());
        m.putArray("verlauf");
        return m;
    }

    /** Läuft für das Mitglied schon ein Wechsel (gemeldet oder bestätigt)? */
    public boolean laufenderWechsel(String benutzerId) {
        return jdbc.sql("select count(*) from kassenwahlmeldung where benutzer_id = ? and status in ('GEMELDET', 'BESTAETIGT')").param(benutzerId)
                .query(Long.class).single() > 0;
    }

    // ------------------------------------------------------------------ Antwort der anderen Kasse

    /** Die andere Kasse (Demo) antwortet: bestätigt oder lehnt ab. */
    @Transactional
    public ObjectNode antwort(String id, boolean bestaetigen) {
        ObjectNode m = finden(id).orElseThrow(() -> new ApiFehler(404, "Diese Meldung gibt es nicht.", "id"));
        if (!"GEMELDET".equals(m.path("status").asString())) {
            throw new ApiFehler(409, "Die " + m.path("andereKasse").asString() + DEMO + " hat bereits geantwortet.", "id");
        }
        if (bestaetigen) bestaetigt(m, false);
        else abgelehnt(m);
        speichern(m, false);
        return m;
    }

    private void bestaetigt(ObjectNode m, boolean automatisch) {
        String kasse = m.path("andereKasse").asString();
        String von = kasse + DEMO + (automatisch ? ", automatisch nach Ablauf der Rückmeldefrist" : "");
        String ende = Datum.format(m.path("endeBisher").asString()), beginn = Datum.format(m.path("beginnNeu").asString());
        if ("ZUGANG".equals(m.path("richtung").asString())) {
            schritt(m, null, von, "Kündigungsbestätigung: Die Mitgliedschaft bei der " + kasse + " endet am " + ende + ".");
            schritt(m, "BESTAETIGT", "VitaPlus", "Wechsel bestätigt – die Mitgliedschaft bei der VitaPlus beginnt am " + beginn
                    + ". Der Arbeitgeber ruft die Mitgliedsbescheinigung elektronisch ab.");
            String email = m.path("email").asString("");
            if (!email.isEmpty()) {
                versand.versenden(Versand.Kanal.EMAIL, email, "Ihr Wechsel zur VitaPlus ist bestätigt",
                        "Guten Tag " + m.path("name").asString() + ",\n\nIhre bisherige Krankenkasse (" + kasse + DEMO + ") hat das Ende Ihrer Mitgliedschaft zum "
                                + ende + " bestätigt. Ihre Mitgliedschaft bei der VitaPlus beginnt am " + beginn + ".\n\n"
                                + "Sie müssen nichts weiter tun: Ihr Arbeitgeber ruft die Mitgliedsbescheinigung elektronisch bei uns ab.\n\nIhre VitaPlus",
                        null, null, false);
            }
            return;
        }
        schritt(m, null, von, "Aufnahme zum " + beginn + " bestätigt.");
        schritt(m, "BESTAETIGT", "VitaPlus", "Ende der Mitgliedschaft zum " + ende + " an die " + kasse + DEMO + " zurückgemeldet.");
        benutzer.nachId(m.path("benutzerId").asString()).ifPresent(b -> {
            b.profil.put("mitgliedBis", m.path("endeBisher").asString());
            benutzer.speichern(b);
            String text = Postfach.anrede(b) + ",\n\nIhre neue Krankenkasse, die " + kasse + DEMO + ", hat Ihre Aufnahme zum " + beginn
                    + " gemeldet. Wir bestätigen das Ende Ihrer Mitgliedschaft bei der VitaPlus zum " + ende + ".\n\n"
                    + "Ihr Arbeitgeber ruft die Mitgliedsbescheinigung Ihrer neuen Kasse elektronisch ab. Ihre Gesundheitskarte der VitaPlus gilt bis zum " + ende
                    + ".\n\nMit freundlichen Grüßen\nIhre VitaPlus";
            postfach.nachricht(b, "Kündigungsbestätigung zum " + ende, text, Postfach.Optionen.von("MITGLIEDSCHAFT", "VitaPlus Mitgliedschaft"));
            versand.versenden(Versand.Kanal.BRIEF, anschrift(b), "Kündigungsbestätigung zum " + ende, text, null, b.id, false);
        });
    }

    private void abgelehnt(ObjectNode m) {
        String kasse = m.path("andereKasse").asString();
        if ("ZUGANG".equals(m.path("richtung").asString())) {
            m.put("ablehnungsgrund", "Bei der " + kasse + " ist unter diesen Angaben keine Mitgliedschaft bekannt.");
            schritt(m, "ABGELEHNT", kasse + DEMO, m.path("ablehnungsgrund").asString() + " Die VitaPlus klärt die Angaben zur bisherigen Versicherung.");
            return;
        }
        m.put("ablehnungsgrund", "Die " + kasse + " konnte die Aufnahme nicht bestätigen.");
        schritt(m, "ABGELEHNT", kasse + DEMO, m.path("ablehnungsgrund").asString() + " Die Mitgliedschaft bei der VitaPlus besteht fort.");
        benutzer.nachId(m.path("benutzerId").asString()).ifPresent(b -> postfach.nachricht(b, "Ihr Kassenwechsel kam nicht zustande",
                Postfach.anrede(b) + ",\n\ndie " + kasse + DEMO + " konnte Ihre Aufnahme nicht bestätigen. Ihre Mitgliedschaft bei der VitaPlus besteht unverändert fort. "
                        + "Bitte wenden Sie sich an die " + kasse + ".\n\nMit freundlichen Grüßen\nIhre VitaPlus",
                Postfach.Optionen.von("MITGLIEDSCHAFT", "VitaPlus Mitgliedschaft")));
    }

    // ------------------------------------------------------------------ Nachholen

    /** Fälliges nachholen: Antwort nach Ablauf der Rückmeldefrist, Wirksamkeit zum Termin */
    @Transactional
    public void nachholen() {
        LocalDate heute = zeit.heute();
        for (ObjectNode m : alleOhneNachholen()) {
            String status = m.path("status").asString();
            boolean geaendert = false;
            if ("GEMELDET".equals(status) && heute.isAfter(LocalDate.parse(m.path("rueckmeldungBis").asString()))) {
                bestaetigt(m, true);
                geaendert = true;
            }
            if ("BESTAETIGT".equals(m.path("status").asString()) && !heute.isBefore(LocalDate.parse(m.path("beginnNeu").asString()))) {
                String kasse = m.path("andereKasse").asString();
                schritt(m, "WIRKSAM", "VitaPlus", "ZUGANG".equals(m.path("richtung").asString())
                        ? "Wechsel wirksam: Mitglied der VitaPlus seit " + Datum.format(m.path("beginnNeu").asString()) + "."
                        : "Wechsel wirksam: Mitglied der " + kasse + DEMO + " seit " + Datum.format(m.path("beginnNeu").asString()) + ".");
                geaendert = true;
            }
            if (geaendert) speichern(m, false);
        }
    }

    // ------------------------------------------------------------------ Zusatzbeitrag (Demo)

    /**
     * Demo: Die VitaPlus erhöht den Zusatzbeitrag zum nächsten Monatsersten. Alle Mitglieder erhalten einen Hinweisbrief
     * auf das Sonderkündigungsrecht bis zum Ende des Monats der Erhöhung (§ 175 Abs. 4 Satz 6 SGB V).
     */
    @Transactional
    public ObjectNode zusatzbeitragErhoehen() {
        LocalDate heute = zeit.heute();
        LocalDate ab = heute.withDayOfMonth(1).plusMonths(1);
        for (Zusatzbeitrag z : kontext.aenderungen()) {
            if (!z.ab().isBefore(ab)) throw new ApiFehler(409, "Zum " + Datum.format(z.ab()) + " ist bereits eine Erhöhung angekündigt.", null);
        }
        double alt = Kassenwahlfristen.zusatzbeitrag(kontext.verlauf(), ab);
        double neu = Math.round((alt + DEMO_ERHOEHUNG) * 100) / 100.0;
        jdbc.sql("insert into zusatzbeitragsaenderung (ab, satz, bekanntgabe) values (?, ?, ?)").params(ab, neu, heute).update();
        LocalDate fensterEnde = ab.withDayOfMonth(ab.lengthOfMonth());
        int briefe = 0;
        for (Benutzer b : benutzer.mitRolle("VERSICHERTER")) {
            if (!mitglied(b, heute)) continue;
            String text = Postfach.anrede(b) + ",\n\nzum " + Datum.format(ab) + " erhöht die VitaPlus ihren Zusatzbeitrag von " + prozent(alt) + " auf "
                    + prozent(neu) + " (Demo, simuliert).\n\n"
                    + "Sie haben ein Sonderkündigungsrecht: Bis zum " + Datum.format(fensterEnde) + " können Sie zu einer anderen gesetzlichen Krankenkasse wechseln – "
                    + "auch wenn Sie noch keine zwölf Monate bei uns versichert sind. Die Kündigungsfrist von zwei Monaten zum Monatsende gilt weiter; "
                    + "bis zum Wechsel zahlen Sie den erhöhten Zusatzbeitrag.\n\n"
                    + "Wenn Sie bleiben möchten, müssen Sie nichts tun.\n\nMit freundlichen Grüßen\nIhre VitaPlus";
            postfach.nachricht(b, "Ihr Zusatzbeitrag ab " + Datum.format(ab), text, Postfach.Optionen.von("MITGLIEDSCHAFT", "VitaPlus Mitgliedschaft"));
            versand.versenden(Versand.Kanal.BRIEF, anschrift(b), "Ihr Zusatzbeitrag ab " + Datum.format(ab), text, null, b.id, false);
            briefe++;
        }
        ObjectNode o = json.createObjectNode();
        o.put("ab", ab.toString()).put("satzAlt", alt).put("satzNeu", neu).put("bekanntgabe", heute.toString())
                .put("sonderkuendigungBis", fensterEnde.toString()).put("briefe", briefe);
        return o;
    }

    /** Eigenes Mitglied am Stichtag: nicht familienversichert, Mitgliedschaft nicht beendet */
    private static boolean mitglied(Benutzer b, LocalDate heute) {
        if ("FAMILIENVERSICHERT".equals(b.profilText("versicherungsart"))) return false;
        String bis = b.profilText("mitgliedBis");
        return bis == null || bis.isEmpty() || !LocalDate.parse(bis.substring(0, 10)).isBefore(heute);
    }

    // ------------------------------------------------------------------ Hilfen

    private void schritt(ObjectNode m, String status, String von, String text) {
        if (status != null) m.put("status", status);
        ObjectNode s = m.withArray("verlauf").addObject();
        s.put("datum", zeit.heute().toString());
        s.put("status", status == null ? m.path("status").asString() : status);
        s.put("von", von);
        s.put("text", text);
    }

    private void speichern(ObjectNode m, boolean neu) {
        String daten = json.writeValueAsString(m);
        if (neu) {
            jdbc.sql("insert into kassenwahlmeldung (id, benutzer_id, vorgang_id, status, daten, erstellt) values (?, ?, ?, ?, cast(? as jsonb), now())")
                    .params(m.path("id").asString(), m.path("benutzerId").asString(null), m.path("vorgangId").asString(null), m.path("status").asString(), daten)
                    .update();
        } else {
            jdbc.sql("update kassenwahlmeldung set status = ?, daten = cast(? as jsonb) where id = ?").params(m.path("status").asString(), daten, m.path("id").asString())
                    .update();
        }
    }

    private static String prozent(double satz) {
        return JsWerte.deutschFormat(satz, 2, 2) + " %";
    }

    static String anschrift(Benutzer b) {
        JsonNode adr = b.profil == null ? null : b.profil.path("adresse");
        if (adr == null || adr.isMissingNode()) return b.vollerName();
        return b.vollerName() + ", " + adr.path("strasse").asString("") + " " + adr.path("hausnummer").asString("") + ", " + adr.path("plz").asString("") + " "
                + adr.path("ort").asString("");
    }

    /** Für Listen: offene Meldungen zuerst */
    public static List<ObjectNode> offeneZuerst(List<ObjectNode> liste) {
        List<ObjectNode> r = new ArrayList<>(liste);
        r.sort(java.util.Comparator.comparingInt(m -> List.of("GEMELDET", "BESTAETIGT").contains(m.path("status").asString()) ? 0 : 1));
        return r;
    }
}
