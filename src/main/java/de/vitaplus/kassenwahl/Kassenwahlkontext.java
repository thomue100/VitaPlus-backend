package de.vitaplus.kassenwahl;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.Kalender;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.regelwerk.Grenzwerte;
import de.vitaplus.regelwerk.Kassenwahlfristen;
import de.vitaplus.regelwerk.Kassenwahlfristen.Zusatzbeitrag;
import tools.jackson.databind.JsonNode;

/** Was die Kassenwahlregeln über Konto und Testbestand wissen müssen – wie kassenwahlKontext der Simulation. */
@Component
public class Kassenwahlkontext {

    private final Zeit zeit;
    private final JdbcClient jdbc;

    public Kassenwahlkontext(Zeit zeit, JdbcClient jdbc) {
        this.zeit = zeit;
        this.jdbc = jdbc;
    }

    /** Im Testbestand angekündigte Änderungen des Zusatzbeitrags der VitaPlus */
    public List<Zusatzbeitrag> aenderungen() {
        return jdbc.sql("select ab, satz, bekanntgabe from zusatzbeitragsaenderung order by ab")
                .query((rs, n) -> new Zusatzbeitrag(rs.getObject(1, LocalDate.class), rs.getDouble(2), rs.getObject(3, LocalDate.class))).list();
    }

    /** Zusatzbeitragsverlauf der VitaPlus einschließlich der Änderungen im Testbestand */
    public List<Zusatzbeitrag> verlauf() {
        return Kassenwahlfristen.verlauf(aenderungen());
    }

    /** Freiwilliges Mitglied: so versichert, selbstständig oder als Beschäftigter über der Jahresarbeitsentgeltgrenze */
    public boolean freiwillig(Benutzer b) {
        String beschaeftigung = b.profilText("beschaeftigung");
        return "FREIWILLIG".equals(b.profilText("versicherungsart")) || "SELBSTSTAENDIG".equals(beschaeftigung)
                || ("ANGESTELLT".equals(beschaeftigung)
                && b.profil.path("bruttoMonat").asDouble(0) * 12 > Grenzwerte.fuer(zeit.heute()).jahresarbeitsentgeltgrenze());
    }

    /** Kontext eines Mitglieds der VitaPlus (Kündigung, Bescheinigung) */
    public Kassenwahlregeln.Kontext mitglied(Benutzer b) {
        return new Kassenwahlregeln.Kontext(zeit.heute(), Kalender.bundesland(b), b.geburtsdatum, b.profilText("versicherungsart"), freiwillig(b),
                datum(b.profil.path("mitgliedSeit")), datum(b.profil.path("mitgliedBis")), verlauf());
    }

    /** Kontext eines Beitritts: die bisherige Kasse mit ihrem Zusatzbeitragsverlauf */
    public Kassenwahlregeln.Kontext beitritt(List<Zusatzbeitrag> bisherigeKasse) {
        return new Kassenwahlregeln.Kontext(zeit.heute(), Kalender.STANDARD, null, null, false, null, null, bisherigeKasse);
    }

    /** Kontext des öffentlichen Wechselrechners aus den Angaben der Person */
    public Kassenwahlregeln.Kontext rechner(JsonNode k, boolean beitritt) {
        List<Zusatzbeitrag> verlauf = new ArrayList<>();
        for (JsonNode z : k.path("zusatzbeitraege")) {
            LocalDate ab = datum(z.path("ab"));
            if (ab != null) verlauf.add(new Zusatzbeitrag(ab, z.path("satz").asDouble(0), datum(z.path("bekanntgabe"))));
        }
        verlauf.sort(java.util.Comparator.comparing(Zusatzbeitrag::ab));
        String land = k.path("bundesland").asString("");
        return new Kassenwahlregeln.Kontext(zeit.heute(), land.isEmpty() ? Kalender.STANDARD : land, datum(k.path("geburtsdatum")),
                k.path("versicherungsart").asString(""), k.path("freiwillig").asBoolean(false), datum(k.path("mitgliedSeit")), null,
                beitritt ? List.copyOf(verlauf) : verlauf());
    }

    private static LocalDate datum(JsonNode n) {
        String s = n.isMissingNode() || n.isNull() ? "" : n.asString("");
        return s.matches("\\d{4}-\\d{2}-\\d{2}.*") ? LocalDate.parse(s.substring(0, 10)) : null;
    }
}
