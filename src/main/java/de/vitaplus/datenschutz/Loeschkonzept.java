package de.vitaplus.datenschutz;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.datenschutz.internal.DatenschutzRepository;
import de.vitaplus.gemeinsam.Ids;
import de.vitaplus.gemeinsam.Loeschregel;
import de.vitaplus.gemeinsam.Mandant;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.vertrieb.Partnerverwaltung;
import de.vitaplus.zugang.AnfrageZugelassen;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Lösch- und Aufbewahrungskonzept (Pflichtenheft 12.3): Katalog aller Löschregeln mit Rechtsgrundlage und Vorschau, täglicher
 * Löschlauf (bei der ersten Anfrage des Tages, kein Zeitplaner) und Löschprotokoll mit Anzahlen je Regel. Datenarten ohne
 * festgelegte Frist sind ausgewiesen. Die Fachmodule löschen selbst; dieses Modul liest keine fremden Tabellen.
 */
@Service
public class Loeschkonzept {

    private static final Logger LOG = LoggerFactory.getLogger(Loeschkonzept.class);
    /** Vorschau: was in so vielen Tagen fällig ist */
    public static final int VORSCHAU_TAGE = 30;
    static final long SPERRE = 7_310;
    public static final String TAEGLICH = "TAEGLICH", MANUELL = "MANUELL";

    private final List<Loeschregel> module;
    private final DatenschutzRepository repo;
    private final Datenschutzkatalog katalog;
    private final Partnerverwaltung revision;
    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Zeit zeit;
    private final TransactionTemplate eigeneTransaktion;
    /** Je Bestand der Tag des letzten geprüften täglichen Laufs */
    private final Map<String, LocalDate> zuletzt = new ConcurrentHashMap<>();

    public Loeschkonzept(List<Loeschregel> module, DatenschutzRepository repo, Datenschutzkatalog katalog, Partnerverwaltung revision, JdbcClient jdbc,
                         JsonMapper json, Zeit zeit, PlatformTransactionManager transaktionen) {
        this.module = module;
        this.repo = repo;
        this.katalog = katalog;
        this.revision = revision;
        this.jdbc = jdbc;
        this.json = json;
        this.zeit = zeit;
        this.eigeneTransaktion = new TransactionTemplate(transaktionen);
        this.eigeneTransaktion.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    private record Eintrag(Loeschregel modul, Loeschregel.Regel regel) {
    }

    private List<Eintrag> eintraege() {
        List<Eintrag> l = new ArrayList<>();
        for (Loeschregel m : module) for (Loeschregel.Regel r : m.regeln()) l.add(new Eintrag(m, r));
        l.sort(Comparator.comparing((Eintrag e) -> katalog.bereichPosition(e.regel().bereich())).thenComparing(e -> e.regel().datenart()));
        return l;
    }

    // ------------------------------------------------------------------ Täglicher Lauf

    /** Nach der Zugangsprüfung jeder Anfrage: einmal je Tag und Bestand den Löschlauf ausführen. Fehler brechen die Anfrage nicht ab. */
    @EventListener
    public void anfrageZugelassen(AnfrageZugelassen ereignis) {
        String schema = Mandant.aktuellesSchema();
        LocalDate heute = zeit.heute();
        if (heute.equals(zuletzt.get(schema))) return;
        try {
            eigeneTransaktion.executeWithoutResult(s -> {
                if (!Boolean.TRUE.equals(jdbc.sql("select pg_try_advisory_xact_lock(?, hashtext(current_schema()))").param((int) SPERRE).query(Boolean.class).single())) return;
                if (!repo.taeglicherLauf(heute)) ausfuehren(TAEGLICH, null, heute);
                zuletzt.put(schema, heute);
            });
        } catch (RuntimeException e) {
            LOG.warn("Täglicher Löschlauf fehlgeschlagen", e);
        }
    }

    private ObjectNode ausfuehren(String ausloeser, Benutzer b, LocalDate heute) {
        ObjectNode lauf = json.createObjectNode();
        String id = Ids.neu("LL");
        lauf.put("id", id).put("tag", heute.toString()).put("zeitpunkt", zeit.jetzt().toString()).put("ausloeser", ausloeser);
        if (b != null) lauf.put("von", b.vollerName());
        ArrayNode ergebnis = lauf.putArray("ergebnis");
        long summe = 0;
        for (Eintrag e : eintraege()) {
            long n = e.modul().durchsetzen(e.regel().code(), heute);
            summe += n;
            if (n > 0) ergebnis.addObject().put("code", e.regel().code()).put("datenart", e.regel().datenart()).put("aktion", e.regel().aktion()).put("anzahl", n);
        }
        lauf.put("summe", summe);
        repo.laufSpeichern(id, heute, zeit.jetzt(), lauf);
        return lauf;
    }

    /** Löschlauf sofort ausführen (Datenschutz); steht im Löschprotokoll und im Revisionsprotokoll. */
    public ObjectNode jetztAusfuehren(Benutzer b) {
        LocalDate heute = zeit.heute();
        return eigeneTransaktion.execute(s -> {
            jdbc.sql("select 1 from (select pg_advisory_xact_lock(?, hashtext(current_schema()))) s").param((int) SPERRE).query(Integer.class).single();
            ObjectNode lauf = ausfuehren(MANUELL, b, heute);
            revision.revisionEintragen("DATENSCHUTZ", lauf.path("id").asString(), "LOESCHLAUF", b,
                    "Löschlauf ausgeführt: " + lauf.path("summe").asLong() + " Datensätze gelöscht oder anonymisiert", null);
            return lauf;
        });
    }

    // ------------------------------------------------------------------ Ansicht

    public ObjectNode uebersicht(Benutzer b) {
        LocalDate heute = zeit.heute();
        ObjectNode o = json.createObjectNode();
        o.put("hinweis", katalog.hinweis()).put("heute", heute.toString()).put("vorschauTage", VORSCHAU_TAGE);
        ArrayNode regeln = o.putArray("regeln");
        for (Eintrag e : eintraege()) {
            Loeschregel.Regel r = e.regel();
            regeln.addObject().put("code", r.code()).put("datenart", r.datenart()).put("bereich", r.bereich()).put("bereichName", katalog.bereichName(r.bereich()))
                    .put("modul", r.modul()).put("frist", r.frist()).put("rechtsgrundlage", r.rechtsgrundlage()).put("aktion", r.aktion())
                    .put("faelligHeute", e.modul().faellig(r.code(), heute)).put("faelligVorschau", e.modul().faellig(r.code(), heute.plusDays(VORSCHAU_TAGE)));
        }
        ArrayNode ohne = o.putArray("ohneFrist");
        for (JsonNode x : katalog.ohneFrist()) {
            ObjectNode y = ohne.addObject().setAll((ObjectNode) x.deepCopy());
            y.put("bereichName", katalog.bereichName(x.path("bereich").asString()));
        }
        ArrayNode laeufe = o.putArray("laeufe");
        repo.laeufe(20).forEach(laeufe::add);
        o.putObject("rechte").put("ausfuehren", Benutzer.DATENSCHUTZ.equals(b.rolle));
        return o;
    }
}
