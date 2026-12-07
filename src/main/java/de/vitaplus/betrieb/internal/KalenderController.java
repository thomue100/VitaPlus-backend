package de.vitaplus.betrieb.internal;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import de.vitaplus.gemeinsam.Zeit;
import de.vitaplus.gemeinsam.Kalender;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.zugang.Zugang.Oeffentlich;

/** Gesetzliche Feiertage und Servicezeit je Bundesland (ohne Angabe: Bundesland der angemeldeten Person bzw. bundesweit). */
@RestController
@RequestMapping("/api")
public class KalenderController {

    private final Zeit zeit;

    public KalenderController(Zeit zeit) {
        this.zeit = zeit;
    }

    private static String land(String land, Anfragekontext k) {
        if (land != null && !land.isBlank()) {
            return Kalender.kuerzel(land).or(() -> "DE".equalsIgnoreCase(land) ? java.util.Optional.of(Kalender.STANDARD) : java.util.Optional.empty())
                    .orElseThrow(() -> new ApiFehler(400, "Unbekanntes Bundesland.", "land"));
        }
        return k.benutzer().map(Kalender::bundesland).orElse(Kalender.STANDARD);
    }

    @Oeffentlich
    @GetMapping("/feiertage")
    public Map<String, Object> feiertage(@RequestParam(required = false) String land, @RequestParam(required = false) Integer jahr, Anfragekontext k) {
        String l = land(land, k);
        int j = jahr == null ? zeit.heute().getYear() : jahr;
        if (j < 2000 || j > 2100) throw new ApiFehler(400, "Bitte ein Jahr zwischen 2000 und 2100 angeben.", "jahr");
        List<Map<String, String>> liste = new ArrayList<>();
        for (LocalDate d = LocalDate.of(j, 1, 1); d.getYear() == j; d = d.plusDays(1)) {
            LocalDate tag = d;
            Kalender.feiertag(d, l).ifPresent(n -> liste.add(Map.of("datum", tag.toString(), "name", n)));
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("land", l);
        m.put("jahr", j);
        m.put("feiertage", liste);
        m.put("servicezeit", Kalender.istServicezeit(zeit.jetztLokal(), l));
        m.put("naechsteServicezeit", Kalender.naechsteServicezeit(zeit.jetztLokal(), l).toString());
        return m;
    }
}
