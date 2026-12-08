package de.vitaplus.mandant;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import de.vitaplus.mandant.internal.MandantDataSource;
import de.vitaplus.gemeinsam.Mandant;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.VitaPlusEigenschaften;
import de.vitaplus.startdaten.StartdatenLader;
import de.vitaplus.zugang.Drosselung;

/**
 * Legt Mandanten bei der ersten Anfrage an (Schema, Migrationen, Startdaten), hält ihre letzte Nutzung fest und löscht
 * Mandanten nach 14 Tagen ohne Nutzung; nur kurz benutzte (Prüfläufe, kurze Besuche) schon nach 2 Tagen. Aufgeräumt wird
 * ohne Timer bei eingehenden Anfragen (höchstens stündlich) und sofort, wenn die Obergrenze erreicht ist.
 */
@Service
public class MandantVerwaltung {

    private static final Logger LOG = LoggerFactory.getLogger(MandantVerwaltung.class);
    private static final Duration AUFBEWAHRUNG = Duration.ofDays(14);
    /** Kurz benutzt: zuletzt weniger als eine Stunde nach dem Anlegen genutzt – solche Bestände nur so lange aufheben */
    private static final Duration AUFBEWAHRUNG_KURZ = Duration.ofDays(2);
    private static final Duration KURZE_NUTZUNG = Duration.ofHours(1);
    private static final long NUTZUNG_MERKEN_MS = 10 * 60 * 1000L;
    private static final long AUFRAEUMEN_MS = 60 * 60 * 1000L;
    private static final int NEUE_JE_ADRESSE_UND_STUNDE = 20;

    private final DataSource roh;
    private final JdbcClient jdbc;
    private final StartdatenLader startdaten;
    /** Mandanten, die seit dem Start bereits geprüft und migriert sind, mit dem Zeitpunkt der zuletzt gemerkten Nutzung. */
    private final Map<String, Long> bereit = new ConcurrentHashMap<>();
    /** Je Kennung ein Sperrobjekt, solange ihr Bestand eingerichtet wird. */
    private final Map<String, Object> sperren = new ConcurrentHashMap<>();
    private final AtomicLong zuletztAufgeraeumt = new AtomicLong();
    private final AtomicLong zuletztBeiGrenze = new AtomicLong();

    private final Flyway vorlage;
    private final VitaPlusEigenschaften eigenschaften;
    private final Drosselung drosselung;
    private final de.vitaplus.gemeinsam.Zeit zeit;
    /** Zeitpunkte, zu denen in der letzten Stunde neue Bestände angelegt wurden. */
    private final Deque<Long> neuAngelegt = new ArrayDeque<>();

    public MandantVerwaltung(DataSource dataSource, JdbcClient jdbc, StartdatenLader startdaten, Flyway flyway, VitaPlusEigenschaften eigenschaften,
                             Drosselung drosselung, de.vitaplus.gemeinsam.Zeit zeit) {
        this.zeit = zeit;
        this.eigenschaften = eigenschaften;
        this.drosselung = drosselung;
        // Übernimmt die Einstellungen der Anwendung, im Native Image auch den Zugriff auf die Migrationsdateien
        this.vorlage = flyway;
        this.roh = dataSource instanceof MandantDataSource m ? m.getTargetDataSource() : dataSource;
        this.jdbc = jdbc;
        this.startdaten = startdaten;
        Mandant.mit(Mandant.STANDARD, () -> jdbc.sql("""
                create table if not exists public.mandant (
                    kennung   text primary key,
                    angelegt  timestamptz not null default now(),
                    zuletzt   timestamptz not null default now()
                )""").update());
    }

    /**
     * Sorgt dafür, dass der Bestand des Mandanten existiert und aktuell ist; liefert den Schemanamen. Neue Bestände
     * sind begrenzt (siehe {@link #neuenZulassen}), weil jeder Speicherplatz in der Datenbank belegt.
     *
     * @param adresse Client-Adresse (für die Begrenzung neuer Bestände je Adresse)
     */
    public String sicherstellen(String kennung, String adresse) {
        String schema = Mandant.schema(kennung);
        long jetzt = System.currentTimeMillis();
        Long gemerkt = bereit.get(kennung);
        if (gemerkt == null) {
            // Das Frontend schickt beim ersten Laden mehrere Anfragen gleichzeitig. Sie warten hier aufeinander, ohne eine
            // Datenbankverbindung zu halten – sonst belegen die Wartenden den Pool, und die Migration des ersten bekommt keine.
            synchronized (sperren.computeIfAbsent(kennung, k -> new Object())) {
                if (bereit.get(kennung) == null) {
                    if (!vorhanden(kennung)) {
                        aufraeumenWennFaellig();
                        drosselung.pruefen("Testbestand", adresse, NEUE_JE_ADRESSE_UND_STUNDE, 3600);
                        neuenZulassen();
                    }
                    einrichten(kennung, schema);
                    bereit.put(kennung, jetzt);
                }
            }
            sperren.remove(kennung);
        } else if (jetzt - gemerkt > NUTZUNG_MERKEN_MS) {
            bereit.put(kennung, jetzt);
            Mandant.mit(Mandant.STANDARD, () -> jdbc.sql("update public.mandant set zuletzt = now() where kennung = ?").param(kennung).update());
        }
        aufraeumenWennFaellig();
        return schema;
    }

    private boolean vorhanden(String kennung) {
        return Mandant.mit(Mandant.STANDARD, () -> jdbc.sql("select count(*) from public.mandant where kennung = ?").param(kennung)
                .query(Long.class).single() > 0);
    }

    /**
     * Ohne Grenze könnte jeder mit immer neuen Kennungen beliebig viele Bestände anlegen lassen (je etwa 1,7 MB) und so
     * die Datenbank füllen. Begrenzt sind deshalb die Gesamtzahl und die neuen Bestände je Stunde (alle Clients zusammen –
     * das lässt sich nicht über gefälschte Adressen umgehen).
     */
    private synchronized void neuenZulassen() {
        long jetzt = System.currentTimeMillis();
        while (!neuAngelegt.isEmpty() && jetzt - neuAngelegt.peekFirst() > 3_600_000L) neuAngelegt.removeFirst();
        long anzahl = anzahl();
        // Grenze erreicht: erst aufräumen (sonst bliebe sie bis zum nächsten stündlichen Aufräumen bestehen) – höchstens alle fünf Minuten
        long vorher = zuletztBeiGrenze.get();
        if (anzahl >= eigenschaften.maxTestbestaende() && jetzt - vorher >= 5 * 60 * 1000L && zuletztBeiGrenze.compareAndSet(vorher, jetzt)) {
            aufraeumen();
            anzahl = anzahl();
        }
        if (neuAngelegt.size() >= eigenschaften.neueTestbestaendeProStunde() || anzahl >= eigenschaften.maxTestbestaende()) {
            LOG.warn("Neuer Testbestand abgelehnt: {} in der letzten Stunde, {} insgesamt", neuAngelegt.size(), anzahl);
            throw new ApiFehler(503, "Zurzeit können keine weiteren Testbestände angelegt werden. Bitte versuchen Sie es später erneut.", null,
                    "TESTBESTAENDE_ERSCHOEPFT");
        }
        neuAngelegt.addLast(jetzt);
    }

    /** Schema anlegen bzw. migrieren und fehlende Startdaten laden – unter einer Sperre, damit parallele Erstaufrufe nicht doppelt arbeiten. */
    private void einrichten(String kennung, String schema) {
        try (Connection c = roh.getConnection()) {
            try (PreparedStatement sperre = c.prepareStatement("select pg_advisory_lock(hashtext(?))")) {
                sperre.setString(1, schema);
                sperre.execute();
            }
            try {
                Flyway.configure().configuration(vorlage.getConfiguration()).dataSource(roh).schemas(schema).defaultSchema(schema).load().migrate();
                Mandant.mit(schema, () -> {
                    try {
                        startdaten.einrichten();
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                });
                try (PreparedStatement p = c.prepareStatement("""
                        insert into public.mandant (kennung) values (?) on conflict (kennung) do update set zuletzt = now()""")) {
                    p.setString(1, kennung);
                    p.executeUpdate();
                }
            } finally {
                try (PreparedStatement frei = c.prepareStatement("select pg_advisory_unlock(hashtext(?))")) {
                    frei.setString(1, schema);
                    frei.execute();
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Mandant " + kennung + " konnte nicht eingerichtet werden", e);
        }
    }

    /** Bestand eines Mandanten löschen („Testdaten zurücksetzen“: das Frontend wechselt danach auf eine neue Kennung). */
    public void entfernen(String kennung) {
        String schema = Mandant.schema(kennung);
        bereit.remove(kennung);
        zeit.vergessen(schema);
        try (Connection c = roh.getConnection(); Statement s = c.createStatement()) {
            s.execute("drop schema if exists " + schema + " cascade");
            try (PreparedStatement p = c.prepareStatement("delete from public.mandant where kennung = ?")) {
                p.setString(1, kennung);
                p.executeUpdate();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Mandant " + kennung + " konnte nicht gelöscht werden", e);
        }
        LOG.info("Mandant {} gelöscht", kennung);
    }

    private void aufraeumenWennFaellig() {
        long jetzt = System.currentTimeMillis();
        long vorher = zuletztAufgeraeumt.get();
        if (jetzt - vorher < AUFRAEUMEN_MS || !zuletztAufgeraeumt.compareAndSet(vorher, jetzt)) return;
        aufraeumen();
    }

    private long anzahl() {
        return Mandant.mit(Mandant.STANDARD, () -> jdbc.sql("select count(*) from public.mandant").query(Long.class).single());
    }

    /** Löscht Bestände nach 14 Tagen ohne Nutzung; kurz benutzte (zuletzt höchstens eine Stunde nach dem Anlegen) schon nach 2 Tagen */
    private void aufraeumen() {
        try {
            Instant jetzt = Instant.now();
            List<String> alt = Mandant.mit(Mandant.STANDARD, () -> jdbc.sql("""
                            select kennung from public.mandant
                            where zuletzt < ? or (zuletzt < ? and zuletzt < angelegt + make_interval(secs => ?))""")
                    .params(Timestamp.from(jetzt.minus(AUFBEWAHRUNG)), Timestamp.from(jetzt.minus(AUFBEWAHRUNG_KURZ)), (double) KURZE_NUTZUNG.toSeconds())
                    .query(String.class).list());
            for (String k : alt) {
                if (Mandant.gueltig(k)) entfernen(k);
            }
            if (!alt.isEmpty()) LOG.info("{} Mandanten ohne Nutzung gelöscht (nach {} Tagen, kurz benutzte nach {} Tagen)", alt.size(), AUFBEWAHRUNG.toDays(),
                    AUFBEWAHRUNG_KURZ.toDays());
        } catch (RuntimeException e) {
            LOG.warn("Aufräumen der Mandanten fehlgeschlagen", e);
        }
    }
}
