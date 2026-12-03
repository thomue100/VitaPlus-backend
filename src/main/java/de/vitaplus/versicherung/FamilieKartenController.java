package de.vitaplus.versicherung;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.antraege.Fachwerte;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.familie.FamilieRepository;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.JsWerte;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.kommunikation.NachrichtController;
import de.vitaplus.kommunikation.Postfach;
import de.vitaplus.vorgaenge.VorgangRepository;
import de.vitaplus.vorgaenge.Vorgaenge;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.NurRolle;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Familienversicherung und Gesundheitskarten – wie {@code handler-familie-karten.ts} und die Karten-Erweiterungen in {@code handler-versicherung.ts}. */
@RestController
@RequestMapping("/api")
public class FamilieKartenController {

    private static final List<String> KIND_BEZIEHUNGEN = List.of("KIND", "STIEFKIND", "ENKELKIND");
    private static final List<String> PARTNER = List.of("EHEPARTNER", "LEBENSPARTNER");

    private final FamilieRepository familie;
    private final VorgangRepository vorgaengeRepo;
    private final Vorgaenge vorgaenge;
    private final Postfach postfach;
    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;
    private final de.vitaplus.familie.Familienfristen fristen;

    public FamilieKartenController(FamilieRepository familie, VorgangRepository vorgaengeRepo, Vorgaenge vorgaenge, Postfach postfach, JdbcClient jdbc,
                                   JsonMapper json, Zeit zeit, de.vitaplus.familie.Familienfristen fristen) {
        this.fristen = fristen;
        this.familie = familie;
        this.vorgaengeRepo = vorgaengeRepo;
        this.vorgaenge = vorgaenge;
        this.postfach = postfach;
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
    }

    private static void pflicht(JsonNode d, String f) {
        JsonNode n = d.path(f);
        if (n.isMissingNode() || n.isNull() || (n.isString() && n.stringValue().isBlank())) throw new ApiFehler(400, "Pflichtfeld", f, "PFLICHTFELD");
    }

    private static JsonNode rumpf(JsonNode body) {
        return body == null || !body.isObject() ? tools.jackson.databind.node.JsonNodeFactory.instance.objectNode() : body;
    }

    // ------------------------------------------------------------------ Familie

    @NurRolle("VERSICHERTER")
    @GetMapping("/familie")
    public List<ObjectNode> familie(Anfragekontext k) {
        // Fälliges nachholen: Nachweis-Anfragen, Ende ohne Nachweis, Bestandsprüfung
        fristen.nachholen(k.angemeldet());
        LocalDate heute = zeit.heute();
        List<ObjectNode> l = new ArrayList<>();
        for (ObjectNode f : familie.alle(k.angemeldet().id)) {
            ObjectNode o = f.deepCopy();
            o.put("alter", Datum.alterAm(f.path("geburtsdatum").asString(), heute));
            String ende = voraussichtlichesEnde(f);
            if (ende == null) o.putNull("endetAm");
            else o.put("endetAm", ende);
            l.add(o);
        }
        return l;
    }

    private static String voraussichtlichesEnde(JsonNode f) {
        if (!"AKTIV".equals(f.path("status").asString())) return null;
        return de.vitaplus.familie.Familienfristen.ende(f).map(e -> e.datum().toString()).orElse(null);
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/familie")
    @Transactional
    public Map<String, Object> anmelden(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        JsonNode d = rumpf(body);
        for (String f : List.of("vorname", "nachname", "geburtsdatum", "beziehung", "geschlecht")) pflicht(d, f);
        String geburtsdatum = JsWerte.text(d.path("geburtsdatum"));
        if (Datum.parse(geburtsdatum).isAfter(zeit.heute())) throw new ApiFehler(400, "Das Geburtsdatum darf nicht in der Zukunft liegen.", "geburtsdatum");
        int alter = Datum.alterAm(geburtsdatum, zeit.heute());
        String beziehung = JsWerte.text(d.path("beziehung"));
        String vorname = JsWerte.text(d.path("vorname")).strip();
        List<ObjectNode> eigene = familie.alle(b.id).stream().filter(f -> !List.of("ABGELEHNT", "BEENDET").contains(f.path("status").asString())).toList();
        if (eigene.stream().anyMatch(f -> f.path("vorname").asString("").strip().equalsIgnoreCase(vorname) && f.path("geburtsdatum").asString("").equals(geburtsdatum))) {
            throw new ApiFehler(409, "Diese Person ist bereits bei Ihnen familienversichert oder angemeldet.");
        }
        boolean behinderung = JsWerte.wahr(d.path("behinderung")), ausbildung = JsWerte.wahr(d.path("inAusbildung"));
        if (PARTNER.contains(beziehung)) {
            if (eigene.stream().anyMatch(f -> PARTNER.contains(f.path("beziehung").asString()))) {
                throw new ApiFehler(409, "Es ist bereits ein Ehe- bzw. Lebenspartner familienversichert.", "beziehung");
            }
            if (alter < 18) throw new ApiFehler(400, "Bitte prüfen Sie das Geburtsdatum.", "geburtsdatum");
        }
        if (KIND_BEZIEHUNGEN.contains(beziehung)) {
            if (alter >= 25 && !behinderung) {
                throw new ApiFehler(422, "Kinder können nur bis zur Vollendung des 25. Lebensjahres familienversichert werden.", "geburtsdatum", "ALTERSGRENZE");
            }
            if (alter >= 18 && !ausbildung && !behinderung) {
                throw new ApiFehler(422, "Kinder ab 18 Jahren können nur während einer Schul- oder Berufsausbildung oder eines Studiums familienversichert werden.",
                        "inAusbildung", "ALTERSGRENZE");
            }
            if ("ENKELKIND".equals(beziehung) && !JsWerte.wahr(d.path("ueberwiegendUnterhalten"))) {
                throw new ApiFehler(422, "Enkelkinder können nur familienversichert werden, wenn Sie sie überwiegend unterhalten.", "ueberwiegendUnterhalten");
            }
            if ("STIEFKIND".equals(beziehung) && !JsWerte.wahr(d.path("imHaushalt"))) {
                throw new ApiFehler(422, "Stiefkinder müssen in Ihrem Haushalt leben.", "imHaushalt");
            }
        }
        if (JsWerte.wahr(d.path("anderweitigVersichert"))) {
            throw new ApiFehler(422, "Wer selbst gesetzlich oder privat versichert ist, kann nicht familienversichert werden.", "anderweitigVersichert");
        }
        if (JsWerte.wahr(d.path("hauptberuflichSelbststaendig"))) {
            throw new ApiFehler(422, "Eine hauptberufliche Selbstständigkeit schließt die Familienversicherung aus.", "hauptberuflichSelbststaendig");
        }
        double e = JsWerte.zahl(d.path("einkommenMonat"));
        double einkommen = Double.isNaN(e) ? 0 : e;
        boolean minijob = JsWerte.wahr(d.path("minijob"));
        double grenze = minijob ? de.vitaplus.familie.Grenzwerte.fuer(zeit.heute()).minijob() : de.vitaplus.familie.Grenzwerte.fuer(zeit.heute()).gesamteinkommen();
        if (einkommen > grenze) {
            throw new ApiFehler(422, "Das regelmäßige monatliche Gesamteinkommen darf " + JsWerte.zahlText(grenze) + " € nicht überschreiten.", "einkommenMonat", "EINKOMMEN");
        }
        ArrayNode anhaenge = alter >= 15 ? vorgaenge.anhaengePruefen(d.path("anhaenge"), false, 2)
                : d.path("anhaenge").isArray() ? (ArrayNode) d.path("anhaenge").deepCopy() : json.createArrayNode();

        ObjectNode f = json.createObjectNode();
        f.put("id", Ids.neu("f"));
        f.put("hauptversicherterId", b.id);
        f.put("vorname", vorname);
        f.put("nachname", JsWerte.text(d.path("nachname")).strip());
        f.put("geburtsdatum", geburtsdatum);
        f.set("geschlecht", d.path("geschlecht"));
        f.put("beziehung", beziehung);
        f.put("status", "BEANTRAGT");
        f.put("einkommenMonat", einkommen);
        f.put("inAusbildung", ausbildung);
        f.put("anderweitigVersichert", false);
        f.put("beantragtAm", zeit.heute().toString());

        ObjectNode daten = json.createObjectNode();
        daten.put("familienmitgliedId", f.path("id").asString());
        daten.put("beziehung", beziehung);
        daten.put("geburtsdatum", geburtsdatum);
        daten.put("einkommenMonat", einkommen);
        daten.put("minijob", minijob);
        daten.put("inAusbildung", ausbildung);
        for (String feld : List.of("ausbildungsende", "vorversicherung")) {
            if (JsWerte.wahr(d.path(feld))) daten.set(feld, d.path(feld));
            else daten.putNull(feld);
        }
        daten.put("beginn", JsWerte.wahr(d.path("beginn")) ? JsWerte.text(d.path("beginn")) : zeit.heute().toString());
        ObjectNode v = vorgaenge.neu(b, "FAMILIENVERSICHERUNG", "Familienversicherung für " + vorname + " " + f.path("nachname").asString(), daten, anhaenge, null);
        vorgaenge.statusSetzen(v, "EINGEREICHT", "Anmeldung zur Familienversicherung eingereicht", b.vollerName());
        f.put("vorgangId", v.path("id").asString());
        familie.anlegen(f);
        vorgaenge.eingangErfassen(v);
        return Map.of("familienmitglied", f, "vorgang", v);
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/familie/{id}/abmelden")
    @Transactional
    public ObjectNode abmelden(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        ObjectNode f = familie.finden(id).filter(x -> b.id.equals(x.path("hauptversicherterId").asString()))
                .orElseThrow(() -> new ApiFehler(404, "Familienangehörige/r nicht gefunden."));
        if (!"AKTIV".equals(f.path("status").asString())) throw new ApiFehler(409, "Nur aktive Familienversicherungen können beendet werden.");
        JsonNode d = rumpf(body);
        pflicht(d, "zum");
        pflicht(d, "grund");
        String zum = JsWerte.text(d.path("zum"));
        LocalDate datum = Datum.parse(zum);
        if (datum.isBefore(zeit.heute())) throw new ApiFehler(400, "Eine rückwirkende Abmeldung ist online nicht möglich.", "zum");
        if (datum.getDayOfMonth() != datum.lengthOfMonth()) throw new ApiFehler(400, "Die Familienversicherung kann nur zum Monatsende beendet werden.", "zum");
        f.put("status", "BEENDET");
        f.put("abgemeldetAm", zum);
        familie.speichern(f);
        for (ObjectNode karte : karten(b.id)) {
            if (id.equals(karte.path("familienmitgliedId").asString(null)) && "AKTIV".equals(karte.path("status").asString())) {
                karte.put("status", "GESPERRT");
                karte.put("gesperrtAm", zum);
                karteSpeichern(karte);
            }
        }
        postfach.nachricht(b, "Ende der Familienversicherung für " + f.path("vorname").asString(), NachrichtController.anrede(b) + ",\n\ndie Familienversicherung für "
                        + f.path("vorname").asString() + " " + f.path("nachname").asString() + " endet am " + datum.getDayOfMonth() + "." + datum.getMonthValue() + "."
                        + datum.getYear() + ". " + ("EIGENE_VERSICHERUNG".equals(JsWerte.text(d.path("grund")))
                        ? "Bitte senden Sie uns die Mitgliedsbescheinigung der neuen Krankenkasse." : "")
                        + "\n\nDie Gesundheitskarte ist ab diesem Tag nicht mehr gültig.\n\nIhre VitaPlus",
                Postfach.Optionen.von("MITGLIEDSCHAFT", null));
        return f;
    }

    // ------------------------------------------------------------------ Karten

    private List<ObjectNode> karten(String benutzerId) {
        return jdbc.sql("select daten from gesundheitskarte where benutzer_id = ? order by nr").param(benutzerId)
                .query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).list();
    }

    private ObjectNode eigeneKarte(String id, Benutzer b) {
        return jdbc.sql("select daten from gesundheitskarte where id = ? and benutzer_id = ?").params(id, b.id)
                .query((rs, n) -> (ObjectNode) json.readTree(rs.getString(1))).optional().orElseThrow(() -> new ApiFehler(404, "Karte nicht gefunden."));
    }

    private void karteSpeichern(ObjectNode k) {
        jdbc.sql("""
                        insert into gesundheitskarte (id, benutzer_id, familienmitglied_id, daten) values (?, ?, ?, cast(? as jsonb))
                        on conflict (id) do update set daten = excluded.daten""")
                .params(k.path("id").asString(), k.path("benutzerId").asString(), k.hasNonNull("familienmitgliedId") ? k.path("familienmitgliedId").asString() : null,
                        json.writeValueAsString(k))
                .update();
    }

    private static String neueKartennummer() {
        return "80276 %05d %05d %d".formatted(Ids.zahl(0, 100000), Ids.zahl(0, 100000), Ids.zahl(0, 10));
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/karten")
    public List<ObjectNode> karten(Anfragekontext k) {
        return karten(k.angemeldet().id);
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/karten/{id}/sperren")
    @Transactional
    public ObjectNode sperren(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        ObjectNode karte = eigeneKarte(id, b);
        JsonNode d = rumpf(body);
        String grund = d.path("grund").asString("");
        if (!List.of("VERLUST", "DIEBSTAHL", "DEFEKT").contains(grund)) throw new ApiFehler(400, "Bitte wählen Sie einen Grund.", "grund");
        if (!"AKTIV".equals(karte.path("status").asString())) throw new ApiFehler(409, "Diese Karte ist nicht aktiv und kann nicht gesperrt werden.");
        karte.put("status", "GESPERRT");
        karte.put("sperrgrund", grund);
        karte.put("gesperrtAm", zeit.heute().toString());
        karteSpeichern(karte);
        if ("DIEBSTAHL".equals(grund) && !JsWerte.wahr(d.path("polizeilichGemeldet"))) {
            postfach.nachricht(b, "Ihre Gesundheitskarte wurde gesperrt", NachrichtController.anrede(b) + ",\n\nwir haben die Karte " + karte.path("kartennummer").asString()
                            + " gesperrt. Bitte erstatten Sie bei einem Diebstahl zusätzlich Anzeige bei der Polizei, um Missbrauch vorzubeugen.\n\nIhre VitaPlus",
                    Postfach.Optionen.von("MITGLIEDSCHAFT", null).alsWichtig());
        }
        return karte;
    }

    private Optional<ObjectNode> familienmitglied(JsonNode karte) {
        return karte.hasNonNull("familienmitgliedId") ? familie.finden(karte.path("familienmitgliedId").asString()) : Optional.empty();
    }

    private ObjectNode fotoPruefen(JsonNode foto) {
        ArrayNode l = json.createArrayNode();
        l.add(foto.deepCopy());
        ObjectNode geprueft = (ObjectNode) vorgaenge.anhaengePruefen(l, true, 1).get(0);
        if ("application/pdf".equals(geprueft.path("mimeType").asString())) throw new ApiFehler(415, "Das Lichtbild muss als JPG oder PNG hochgeladen werden.", "foto");
        return geprueft;
    }

    /**
     * Bindet einen hochgeladenen, bisher herrenlosen Anhang an das Mitgliedskonto.
     * Bereits einem anderen Konto zugeordnete Dateien dürfen nicht als Kartenfoto verwendet werden.
     */
    private String fotoDateiBinden(ObjectNode foto, Benutzer b) {
        String dateiId = foto.path("id").asString("");
        int aktualisiert = jdbc.sql("update datei set benutzer_id = ? where id = ? and (benutzer_id is null or benutzer_id = ?)")
                .params(b.id, dateiId, b.id).update();
        if (aktualisiert != 1) throw new ApiFehler(404, "Das hochgeladene Foto ist nicht verfügbar. Bitte laden Sie es erneut hoch.", "foto", "DATEI_UNBEKANNT");
        return dateiId;
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/karten/{id}/ersatz")
    @Transactional
    public ObjectNode ersatz(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        ObjectNode karte = eigeneKarte(id, b);
        JsonNode d = rumpf(body);
        String status = karte.path("status").asString();
        if ("AKTIV".equals(status)) throw new ApiFehler(409, "Bitte sperren Sie die aktuelle Karte, bevor Sie eine Ersatzkarte bestellen.");
        if (!"GESPERRT".equals(status) && !"ABGELAUFEN".equals(status)) throw new ApiFehler(409, "Für diese Karte kann keine Ersatzkarte bestellt werden.");
        Optional<ObjectNode> fm = familienmitglied(karte);
        if (karte.hasNonNull("familienmitgliedId") && !fm.map(f -> "AKTIV".equals(f.path("status").asString())).orElse(false)) {
            throw new ApiFehler(409, "Die Familienversicherung dieser Person ist beendet.");
        }
        boolean offen = vorgaengeRepo.vonBenutzerUndTyp(b.id, "ERSATZKARTE").stream()
                .anyMatch(v -> id.equals(v.path("daten").path("karteId").asString()) && !List.of("ABGELEHNT", "STORNIERT").contains(v.path("status").asString()));
        if (offen) throw new ApiFehler(409, "Für diese Karte wurde bereits eine Ersatzkarte bestellt.");
        String geburt = karte.hasNonNull("familienmitgliedId") ? fm.map(f -> f.path("geburtsdatum").asString()).orElse(null) : b.geburtsdatum.toString();
        JsonNode fotoRoh = d.path("foto");
        boolean mitFoto = JsWerte.wahr(fotoRoh);
        boolean fotoNoetig = !karte.path("fotoVorhanden").asBoolean(false) && geburt != null && Datum.alterAm(geburt, zeit.heute()) >= 15;
        if (fotoNoetig && !mitFoto) throw new ApiFehler(400, "Für Versicherte ab 15 Jahren benötigen wir ein aktuelles Lichtbild.", "foto", "FOTO_FEHLT");
        ObjectNode foto = mitFoto ? fotoPruefen(fotoRoh) : null;
        String fotoDateiId = foto == null ? karte.path("fotoDateiId").asString(null) : fotoDateiBinden(foto, b);
        boolean abweichend = JsWerte.wahr(d.path("abweichendeAdresse"));
        if (abweichend) for (String f : List.of("strasse", "plz", "ort")) pflicht(d.path("lieferadresse"), f);
        String jahr = String.valueOf(zeit.heute().getYear());
        long bisher = vorgaengeRepo.vonBenutzerUndTyp(b.id, "ERSATZKARTE").stream()
                .filter(v -> v.path("erstelltAm").asString().startsWith(jahr) && karte.path("inhaber").asString().equals(v.path("daten").path("karteInhaber").asString())
                        && "VERLUST".equals(v.path("daten").path("grund").asString()) && !"STORNIERT".equals(v.path("status").asString()))
                .count();
        int gebuehr = "VERLUST".equals(karte.path("sperrgrund").asString("")) && bisher >= 1 ? 5 : 0;

        ObjectNode daten = json.createObjectNode();
        daten.put("karteId", id);
        daten.put("karteInhaber", karte.path("inhaber").asString());
        daten.put("grund", karte.hasNonNull("sperrgrund") ? karte.path("sperrgrund").asString() : "ABGELAUFEN");
        daten.put("gebuehr", gebuehr);
        daten.set("lieferadresse", abweichend ? d.path("lieferadresse") : b.profil.path("adresse"));
        daten.put("fotoNeu", mitFoto);
        ArrayNode anhaenge = json.createArrayNode();
        if (foto != null) anhaenge.add(foto);
        ObjectNode v = vorgaenge.neu(b, "ERSATZKARTE", "Ersatzkarte für " + karte.path("inhaber").asString(), daten, anhaenge, gebuehr > 0 ? (double) gebuehr : null);
        vorgaenge.statusSetzen(v, "EINGEREICHT", "Ersatzkarte bestellt", b.vollerName());
        ObjectNode neu = json.createObjectNode();
        neu.put("id", Ids.neu("k"));
        neu.put("benutzerId", b.id);
        if (karte.hasNonNull("familienmitgliedId")) neu.set("familienmitgliedId", karte.path("familienmitgliedId"));
        neu.put("inhaber", karte.path("inhaber").asString());
        neu.put("kartennummer", neueKartennummer());
        neu.put("gueltigBis", Datum.plusMonate(zeit.heute(), 60).toString());
        neu.put("status", "IN_PRODUKTION");
        neu.put("fotoVorhanden", karte.path("fotoVorhanden").asBoolean(false) || mitFoto);
        if (fotoDateiId != null) neu.put("fotoDateiId", fotoDateiId);
        daten.put("neueKarteId", neu.path("id").asString());
        karteSpeichern(neu);
        vorgaenge.eingangErfassen(v);
        if (gebuehr > 0) {
            postfach.nachricht(b, "Gebühr für Ersatzkarte", NachrichtController.anrede(b) + ",\n\nda dies bereits die zweite Ersatzkarte wegen Verlust in diesem Jahr ist, "
                            + "berechnen wir eine Gebühr von " + gebuehr + ",00 €.\n\nIhre VitaPlus",
                    Postfach.Optionen.von("MITGLIEDSCHAFT", null).zumVorgang(v.path("id").asString()));
        }
        return v;
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/karten/{id}/aktivieren")
    @Transactional
    public ObjectNode aktivieren(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        ObjectNode karte = eigeneKarte(id, k.angemeldet());
        if (!"VERSENDET".equals(karte.path("status").asString())) throw new ApiFehler(409, "Diese Karte kann nicht aktiviert werden.");
        String ziffern = body == null || body.path("letzteZiffern").isMissingNode() || body.path("letzteZiffern").isNull() ? "" : JsWerte.text(body.path("letzteZiffern"));
        String nummer = karte.path("kartennummer").asString().replaceAll("\\D", "");
        if (!ziffern.equals(nummer.substring(Math.max(0, nummer.length() - 4)))) {
            throw new ApiFehler(400, "Die Ziffern stimmen nicht mit der Kartennummer überein.", "letzteZiffern");
        }
        karte.put("status", "AKTIV");
        karteSpeichern(karte);
        return karte;
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/karten/{id}/foto")
    @Transactional
    public ObjectNode foto(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        ObjectNode karte = eigeneKarte(id, b);
        JsonNode d = rumpf(body);
        if (!JsWerte.wahr(d.path("foto"))) throw new ApiFehler(400, "Bitte laden Sie ein Foto hoch.", "foto");
        ObjectNode foto = fotoPruefen(d.path("foto"));
        if (foto.path("groesseBytes").asLong() < 20000) throw new ApiFehler(400, "Das Foto hat eine zu geringe Auflösung.", "foto");
        karte.put("fotoVorhanden", true);
        karte.put("fotoDateiId", fotoDateiBinden(foto, b));
        if (JsWerte.wahr(d.path("neueKarte"))) {
            karte.put("status", "GESPERRT");
            karte.remove("sperrgrund");
            karteSpeichern(karte);
            ObjectNode neu = karte.deepCopy();
            neu.put("id", Ids.neu("k"));
            neu.put("status", "IN_PRODUKTION");
            String nummer = karte.path("kartennummer").asString();
            neu.put("kartennummer", nummer.substring(0, Math.min(18, nummer.length())) + Ids.zahl(0, 10));
            karteSpeichern(neu);
            return neu;
        }
        karteSpeichern(karte);
        return karte;
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/karten/{id}/pin")
    @Transactional
    public ObjectNode pin(@PathVariable String id, @RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        ObjectNode karte = eigeneKarte(id, b);
        if (!"AKTIV".equals(karte.path("status").asString())) throw new ApiFehler(409, "Eine PIN kann nur für aktive Karten angefordert werden.");
        String verfahren = rumpf(body).path("verfahren").asString("");
        if (!List.of("POSTIDENT", "EID", "FILIALE").contains(verfahren)) throw new ApiFehler(400, "Bitte wählen Sie ein Identifizierungsverfahren.", "verfahren");
        ObjectNode v = vorgaenge.neu(b, "EGK_PIN", "PIN-Brief für Karte " + karte.path("kartennummer").asString(),
                json.createObjectNode().put("karteId", id).put("verfahren", verfahren), null, null);
        v.put("zustaendig", "Mitgliedschaft & Beiträge");
        vorgaenge.statusSetzen(v, "EINGEREICHT", "PIN angefordert", b.vollerName());
        if ("EID".equals(verfahren)) vorgaenge.statusSetzen(v, "VERSENDET", "Identität per Online-Ausweis bestätigt, PIN-Brief versendet", "System");
        vorgaenge.eingangErfassen(v);
        return v;
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/karten/ersatzbescheinigung")
    @Transactional
    public ObjectNode ersatzbescheinigung(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        JsonNode d = rumpf(body);
        String karteId = JsWerte.text(d.path("karteId"));
        ObjectNode karte = karten(b.id).stream().filter(x -> x.path("id").asString().equals(karteId)).findFirst()
                .orElseThrow(() -> new ApiFehler(400, "Bitte wählen Sie die Person.", "karteId"));
        pflicht(d, "praxis");
        pflicht(d, "behandlungsdatum");
        LocalDate heute = zeit.heute();
        LocalDate datum = Datum.parse(JsWerte.text(d.path("behandlungsdatum")));
        LocalDate quartalsbeginn = LocalDate.of(heute.getYear(), ((heute.getMonthValue() - 1) / 3) * 3 + 1, 1);
        if (datum.isBefore(quartalsbeginn) || datum.isAfter(heute.plusDays(14))) {
            throw new ApiFehler(400, "Die Ersatzbescheinigung gilt nur für Behandlungen im laufenden Quartal.", "behandlungsdatum");
        }
        LocalDate quartalsende = quartalsbeginn.plusMonths(3).minusDays(1);
        String praxis = JsWerte.text(d.path("praxis"));
        ObjectNode doc = json.createObjectNode();
        doc.put("id", Ids.neu("d"));
        doc.put("benutzerId", b.id);
        doc.put("typ", "EEB");
        doc.put("bezeichnung", "Elektronische Ersatzbescheinigung – " + karte.path("inhaber").asString());
        doc.put("angefordertAm", zeit.jetztIso());
        doc.put("dateiname", "Ersatzbescheinigung_" + heute + ".pdf");
        ObjectNode parameter = doc.putObject("parameter");
        parameter.set("praxis", d.path("praxis"));
        parameter.set("behandlungsdatum", d.path("behandlungsdatum"));
        parameter.put("gueltigBis", quartalsende.toString());
        parameter.put("inhaber", karte.path("inhaber").asString());
        jdbc.sql("insert into dokument (id, benutzer_id, daten) values (?, ?, cast(? as jsonb))").params(doc.path("id").asString(), b.id, json.writeValueAsString(doc)).update();
        ObjectNode antwort = doc.deepCopy();
        antwort.put("uebermittelt", true);
        antwort.put("hinweis", "Die Bescheinigung wurde elektronisch an „" + praxis + "“ übermittelt und gilt bis " + Datum.format(quartalsende) + ".");
        return antwort;
    }

    @NurRolle("VERSICHERTER")
    @PostMapping("/karten/erstbestellung")
    @Transactional
    public ObjectNode erstbestellung(@RequestBody(required = false) JsonNode body, Anfragekontext k) {
        Benutzer b = k.angemeldet();
        JsonNode d = rumpf(body);
        String fid = JsWerte.text(d.path("familienmitgliedId"));
        ObjectNode f = familie.finden(fid).filter(x -> b.id.equals(x.path("hauptversicherterId").asString()) && "AKTIV".equals(x.path("status").asString()))
                .orElseThrow(() -> new ApiFehler(400, "Bitte wählen Sie eine familienversicherte Person.", "familienmitgliedId"));
        boolean vorhanden = karten(b.id).stream().anyMatch(x -> fid.equals(x.path("familienmitgliedId").asString(null))
                && List.of("AKTIV", "IN_PRODUKTION", "VERSENDET").contains(x.path("status").asString()));
        if (vorhanden) throw new ApiFehler(409, "Für diese Person existiert bereits eine Karte.");
        boolean mitFoto = JsWerte.wahr(d.path("foto"));
        if (Datum.alterAm(f.path("geburtsdatum").asString(), zeit.heute()) >= 15 && !mitFoto) {
            throw new ApiFehler(400, "Für Versicherte ab 15 Jahren benötigen wir ein Lichtbild.", "foto", "FOTO_FEHLT");
        }
        ObjectNode foto = mitFoto ? fotoPruefen(d.path("foto")) : null;
        String fotoDateiId = foto == null ? null : fotoDateiBinden(foto, b);
        ObjectNode karte = json.createObjectNode();
        karte.put("id", Ids.neu("k"));
        karte.put("benutzerId", b.id);
        karte.put("familienmitgliedId", fid);
        karte.put("inhaber", f.path("vorname").asString() + " " + f.path("nachname").asString());
        karte.put("kartennummer", "80276 %05d %05d 1".formatted(Ids.zahl(0, 99999), Ids.zahl(0, 99999)));
        karte.put("gueltigBis", Datum.plusMonate(zeit.heute(), 60).toString());
        karte.put("status", "IN_PRODUKTION");
        karte.put("fotoVorhanden", mitFoto);
        if (fotoDateiId != null) karte.put("fotoDateiId", fotoDateiId);
        karteSpeichern(karte);
        return karte;
    }

    @NurRolle("VERSICHERTER")
    @GetMapping("/karten/{id}/versand")
    public ObjectNode versand(@PathVariable String id, Anfragekontext k) {
        ObjectNode karte = eigeneKarte(id, k.angemeldet());
        String status = karte.path("status").asString();
        if (!List.of("IN_PRODUKTION", "VERSENDET").contains(status)) throw new ApiFehler(404, "Für diese Karte gibt es keinen Versand.");
        boolean versendet = "VERSENDET".equals(status);
        ObjectNode o = json.createObjectNode();
        o.put("kartennummer", karte.path("kartennummer").asString());
        o.put("status", status);
        if (versendet) {
            String kennung = (karte.path("id").asString().toUpperCase(Locale.ROOT) + "000000000").substring(0, 9);
            o.put("sendungsnummer", "RR" + kennung + "DE");
        } else {
            o.putNull("sendungsnummer");
        }
        ArrayNode schritte = o.putArray("schritte");
        schritte.addObject().put("text", "Auftrag an Kartenhersteller übermittelt").put("erledigt", true);
        schritte.addObject().put("text", "Karte produziert").put("erledigt", versendet);
        schritte.addObject().put("text", "An Deutsche Post übergeben").put("erledigt", versendet);
        schritte.addObject().put("text", "Zugestellt").put("erledigt", false);
        return o;
    }
}
