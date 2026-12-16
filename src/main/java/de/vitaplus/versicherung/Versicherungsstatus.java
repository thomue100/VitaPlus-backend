package de.vitaplus.versicherung;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.gemeinsam.Datum;
import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.vorgaenge.VorgangRepository;

/**
 * Versicherungsstatus einer versicherten Person (Mitgliedschaft, Versicherungsart, Tarif, Versicherungszeiten, zuständige Beratung) –
 * eine Wahrheit für die eigene Ansicht der Versicherten und die Versichertenübersicht im Kundenservice.
 */
@Service
public class Versicherungsstatus {

    public static final Map<String, String[]> TARIFE = Map.of(
            "BASIS", new String[]{"VitaPlus Basis", "Gesetzliche Leistungen und digitale Services"},
            "KOMFORT", new String[]{"VitaPlus Komfort", "Zusätzlich Osteopathie, Zahnreinigung und Naturheilverfahren"},
            "PREMIUM", new String[]{"VitaPlus Premium", "Maximale Zusatzleistungen inkl. Sehhilfen und erweiterter Vorsorge"});

    public static final Map<String, String> VERSICHERUNGSARTEN = Map.of("PFLICHT", "Pflichtversicherung", "FREIWILLIG", "Freiwillige Versicherung",
            "KVDR", "Krankenversicherung der Rentner", "STUDENT", "Versicherung der Studierenden");

    private final BenutzerRepository benutzer;
    private final VorgangRepository vorgaenge;
    private final JsonMapper json;
    private final Zeit zeit;

    public Versicherungsstatus(BenutzerRepository benutzer, VorgangRepository vorgaenge, JsonMapper json, Zeit zeit) {
        this.benutzer = benutzer;
        this.vorgaenge = vorgaenge;
        this.json = json;
        this.zeit = zeit;
    }

    public static String tarif(Benutzer b) {
        String t = b.profilText("tarif");
        return TARIFE.containsKey(t) ? t : "BASIS";
    }

    public ObjectNode fuer(Benutzer b) {
        String mitgliedBis = b.profilText("mitgliedBis");
        List<ObjectNode> zeiten = new ArrayList<>();
        ObjectNode haupt = json.createObjectNode();
        haupt.put("von", b.profilText("mitgliedSeit"));
        if (mitgliedBis != null) haupt.put("bis", mitgliedBis);
        else haupt.putNull("bis");
        String art = b.profilText("versicherungsart");
        haupt.put("art", VERSICHERUNGSARTEN.get(art == null ? "PFLICHT" : art));
        haupt.put("kasse", "VitaPlus");
        zeiten.add(haupt);
        // Vorversicherungszeiten der Testpersonen
        if ("u1".equals(b.id)) zeiten.add(json.createObjectNode().put("von", "2004-09-01").put("bis", "2008-12-31").put("art", "Familienversicherung / Studierende").put("kasse", "VitaPlus"));
        if ("u3".equals(b.id)) zeiten.add(json.createObjectNode().put("von", "1955-11-30").put("bis", "1978-03-31").put("art", "Familienversicherung").put("kasse", "AOK Bayern"));
        zeiten.sort(Comparator.comparing((ObjectNode z) -> z.path("von").asString("")).reversed());
        Optional<ObjectNode> kuendigung = vorgaenge.vonBenutzerUndTyp(b.id, "KUENDIGUNG").stream()
                .filter(v -> !List.of("ABGELEHNT", "STORNIERT").contains(v.path("status").asString()) && !de.vitaplus.gemeinsam.JsWerte.wahr(v.path("daten").path("meldungId"))).findFirst();
        ObjectNode o = json.createObjectNode();
        o.put("status", mitgliedBis != null && Datum.parse(mitgliedBis).isBefore(zeit.heute()) ? "BEENDET" : kuendigung.isPresent() || (mitgliedBis != null && !mitgliedBis.isEmpty()) ? "GEKUENDIGT" : "AKTIV");
        if (art != null) o.put("versicherungsart", art);
        o.set("beschaeftigung", b.profil.path("beschaeftigung"));
        if (b.profil.hasNonNull("arbeitgeber")) o.set("arbeitgeber", b.profil.path("arbeitgeber"));
        o.put("tarif", tarif(b));
        o.put("tarifName", TARIFE.get(tarif(b))[0]);
        o.put("tarifBeschreibung", TARIFE.get(tarif(b))[1]);
        o.put("mitgliedSeit", b.profilText("mitgliedSeit"));
        String bis = mitgliedBis != null ? mitgliedBis : kuendigung.map(v -> v.path("daten").path("endeZum").asString(null)).orElse(null);
        if (bis != null) o.put("mitgliedBis", bis);
        else o.putNull("mitgliedBis");
        if (kuendigung.isPresent()) o.put("kuendigungVorgang", kuendigung.get().path("vorgangsnummer").asString());
        else o.putNull("kuendigungVorgang");
        o.set("zeiten", json.valueToTree(zeiten));
        o.put("pflegeversichert", true);
        o.put("krankengeldanspruch", List.of("ANGESTELLT", "SELBSTSTAENDIG").contains(String.valueOf(b.profilText("beschaeftigung"))));
        String beraterId = b.profilText("kundenberaterId");
        Optional<Benutzer> berater = beraterId == null ? Optional.empty() : benutzer.nachId(beraterId);
        if (berater.isPresent()) {
            Benutzer kb = berater.get();
            String nummer = kb.id.substring(1);
            int n = nummer.matches("\\d+") ? Integer.parseInt(nummer) : 0;
            o.putObject("kundenberater").put("name", kb.vollerName()).put("team", kb.profilText("team")).put("telefon", "030 99887-" + (100 + n));
        } else {
            o.putNull("kundenberater");
        }
        return o;
    }
}
