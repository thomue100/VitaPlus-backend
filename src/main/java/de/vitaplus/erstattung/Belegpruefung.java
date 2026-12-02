package de.vitaplus.erstattung;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.vorgaenge.VorgangRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Belege von Erstattungsanträgen: automatisch lesen (Vorschlag für die Angaben), Duplikate erkennen (gleiche Datei über
 * die Prüfsumme; gleicher Rechnungssteller, gleiches Datum und gleicher Betrag) und unleserliche oder unvollständige Belege
 * erkennen, die eine Rückfrage auslösen.
 */
@Service
public class Belegpruefung {

    /** Fotos unter dieser Größe sind für die Prüfung zu klein bzw. zu unscharf */
    static final long MIN_BILD_BYTES = 15 * 1024;

    private final JdbcClient jdbc;
    private final VorgangRepository repo;

    public Belegpruefung(JdbcClient jdbc, VorgangRepository repo) {
        this.jdbc = jdbc;
        this.repo = repo;
    }

    public record Beleg(String id, String name, String mimeType, long groesse, String pruefsumme, byte[] inhalt) {
    }

    public Optional<Beleg> beleg(String dateiId, String benutzerId) {
        return jdbc.sql("select id, name, mime_type, groesse_bytes, pruefsumme, inhalt from datei where id = ? and benutzer_id = ?").params(dateiId, benutzerId)
                .query((rs, i) -> {
                    byte[] inhalt = rs.getBytes("inhalt");
                    String summe = rs.getString("pruefsumme");
                    if (summe == null) {
                        summe = Belegleser.pruefsumme(inhalt);
                        jdbc.sql("update datei set pruefsumme = ? where id = ?").params(summe, dateiId).update();
                    }
                    return new Beleg(rs.getString("id"), rs.getString("name"), rs.getString("mime_type"), rs.getLong("groesse_bytes"), summe, inhalt);
                }).optional();
    }

    private List<ObjectNode> erstattungen(String benutzerId) {
        return repo.vonBenutzerUndTyp(benutzerId, "KOSTENERSTATTUNG").stream().filter(v -> !"STORNIERT".equals(v.path("status").asString())).toList();
    }

    /** Dieselbe Datei (Prüfsumme) liegt schon einem anderen Erstattungsantrag bei → Vorgangsnummer */
    public Optional<String> duplikatDatei(String benutzerId, Beleg b) {
        List<String> gleiche = jdbc.sql("select id from datei where benutzer_id = ? and pruefsumme = ? and id <> ?").params(benutzerId, b.pruefsumme(), b.id())
                .query(String.class).list();
        for (ObjectNode v : erstattungen(benutzerId)) {
            for (JsonNode a : v.path("anhaenge")) {
                String id = a.path("id").asString();
                if (gleiche.contains(id) || id.equals(b.id())) return Optional.of(v.path("vorgangsnummer").asString());
            }
        }
        return Optional.empty();
    }

    static String schluessel(String erbringer) {
        return erbringer == null ? "" : erbringer.toLowerCase(Locale.GERMAN).replaceAll("[^\\p{L}\\p{N}]", "");
    }

    /** Gleicher Rechnungssteller, gleiches Datum und gleicher Betrag → Vorgangsnummer */
    public Optional<String> duplikatAngaben(String benutzerId, String erbringer, String datum, double betrag) {
        String s = schluessel(erbringer);
        if (s.isEmpty() || datum == null) return Optional.empty();
        return erstattungen(benutzerId).stream()
                .filter(v -> schluessel(v.path("daten").path("leistungserbringer").asString("")).equals(s)
                        && datum.equals(v.path("daten").path("rechnungsdatum").asString("").substring(0, Math.min(10, v.path("daten").path("rechnungsdatum").asString("").length())))
                        && Math.abs(v.path("betragBeantragt").asDouble(-1) - betrag) < 0.005)
                .map(v -> v.path("vorgangsnummer").asString()).findFirst();
    }

    /** Vorschlag und Prüfergebnis für einen hochgeladenen Beleg (Antwort an die Oberfläche) */
    public Map<String, Object> vorschlag(String dateiId, String benutzerId) {
        Beleg b = beleg(dateiId, benutzerId).orElseThrow(() -> new ApiFehler(404, "Datei nicht gefunden.", "dateiId"));
        Belegleser.Ergebnis r = Belegleser.lesen(b.inhalt(), b.mimeType());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("lesbar", r.lesbar());
        m.put("vollstaendig", r.vollstaendig());
        m.put("fehlend", r.lesbar() ? r.fehlend() : List.of());
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("betrag", r.betrag());
        v.put("rechnungsdatum", r.rechnungsdatum());
        v.put("rechnungsnummer", r.rechnungsnummer());
        v.put("leistungserbringer", r.leistungserbringer());
        m.put("vorschlag", v);
        String hinweis = r.hinweis();
        if (r.bild() && b.groesse() < MIN_BILD_BYTES) hinweis = "Das Foto ist sehr klein und vermutlich nicht lesbar. Bitte fotografieren Sie die Rechnung vollständig und scharf.";
        m.put("hinweis", hinweis);
        Optional<String> dup = duplikatDatei(benutzerId, b);
        if (dup.isEmpty() && r.betrag() != null) dup = duplikatAngaben(benutzerId, r.leistungserbringer(), r.rechnungsdatum(), r.betrag());
        m.put("duplikat", dup.map(n -> "Diese Rechnung haben Sie bereits mit Vorgang " + n + " eingereicht.").orElse(null));
        return m;
    }

    /** Ergebnis der Prüfung aller Belege eines Antrags */
    public record Pruefung(boolean maschinellLesbar, List<String> rueckfrageGruende, ObjectNode protokoll) {
    }

    /**
     * Prüft die Belege beim Einreichen: Duplikate (409), Lesbarkeit und Vollständigkeit; Abweichungen zu den Angaben.
     * Unleserliche oder unvollständige Belege führen zur Rückfrage.
     */
    public Pruefung pruefen(String benutzerId, List<String> dateiIds, String erbringer, String datum, double betrag, ObjectNode protokoll) {
        List<String> gruende = new ArrayList<>();
        boolean lesbar = false;
        for (String id : dateiIds) {
            Optional<Beleg> b = beleg(id, benutzerId);
            if (b.isEmpty()) continue;
            duplikatDatei(benutzerId, b.get()).ifPresent(n -> {
                throw new ApiFehler(409, "Diesen Beleg („" + b.get().name() + "“) haben Sie bereits mit Vorgang " + n + " eingereicht.", "anhaenge", "DUPLIKAT");
            });
            Belegleser.Ergebnis r = Belegleser.lesen(b.get().inhalt(), b.get().mimeType());
            ObjectNode e = protokoll.putObject(id);
            e.put("lesbar", r.lesbar());
            if (r.bild() && b.get().groesse() < MIN_BILD_BYTES) {
                e.put("unleserlich", true);
                gruende.add("Der Beleg „" + b.get().name() + "“ ist zu klein bzw. unscharf und nicht lesbar.");
            }
            if (!r.lesbar()) continue;
            lesbar = true;
            e.put("vollstaendig", r.vollstaendig());
            if (!r.vollstaendig()) gruende.add("Auf dem Beleg „" + b.get().name() + "“ fehlen: " + String.join(", ", r.fehlend()) + ".");
            if (r.betrag() != null && Math.abs(r.betrag() - betrag) > 0.005) e.put("abweichungBetrag", r.betrag());
            if (r.rechnungsdatum() != null && datum != null && !r.rechnungsdatum().equals(datum)) e.put("abweichungDatum", r.rechnungsdatum());
        }
        duplikatAngaben(benutzerId, erbringer, datum, betrag).ifPresent(n -> {
            throw new ApiFehler(409, "Eine Rechnung von „" + erbringer + "“ vom gleichen Tag über denselben Betrag haben Sie bereits mit Vorgang " + n
                    + " eingereicht.", "betrag", "DUPLIKAT");
        });
        return new Pruefung(lesbar, gruende, protokoll);
    }
}
