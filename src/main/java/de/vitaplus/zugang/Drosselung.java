package de.vitaplus.zugang;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.VitaPlusEigenschaften;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Begrenzt Anfragen je Client-Adresse und Bereich in festen Zeitfenstern (im Speicher, je Instanz). Schützt öffentliche
 * Endpunkte vor Durchprobieren (Anmeldung, Codes, Mitgliedschaftsprüfung) und vor Überflutung (Uploads, Kontaktwege).
 * <p>
 * Die Adresse kommt aus {@code vitaplus.client-ip-header}, sonst aus der Verbindung. Ohne vertrauenswürdigen Proxy-Header
 * lässt sich die Adresse über X-Forwarded-For fälschen – die Sperren je Konto (Fehlversuche) gelten unabhängig davon.
 */
@Component
public class Drosselung {

    static final String MELDUNG = "Zu viele Anfragen in kurzer Zeit. Bitte warten Sie einen Moment und versuchen Sie es dann erneut.";
    private static final int MAX_EINTRAEGE = 50_000;

    private record Fenster(long beginn, int anzahl) {
    }

    private final VitaPlusEigenschaften eigenschaften;
    private final Map<String, Fenster> zaehler = new ConcurrentHashMap<>();

    public Drosselung(VitaPlusEigenschaften eigenschaften) {
        this.eigenschaften = eigenschaften;
    }

    /** Client-Adresse der Anfrage. */
    public String adresse(HttpServletRequest req) {
        String kopf = eigenschaften.clientIpHeader();
        if (kopf != null && !kopf.isBlank()) {
            String wert = req.getHeader(kopf.trim());
            if (wert != null && !wert.isBlank()) return wert.split(",")[0].trim();
        }
        return req.getRemoteAddr();
    }

    /** Zählt die Anfrage und wirft 429, wenn im laufenden Fenster schon {@code max} Anfragen gezählt sind. */
    public void pruefen(String bereich, String adresse, int max, int sekunden) {
        if (!eigenschaften.drosselung()) return;
        long jetzt = System.currentTimeMillis();
        long dauer = sekunden * 1000L;
        if (zaehler.size() > MAX_EINTRAEGE) zaehler.entrySet().removeIf(e -> jetzt - e.getValue().beginn() > 3_600_000L);
        Fenster f = zaehler.compute(bereich + "|" + adresse,
                (k, alt) -> alt == null || jetzt - alt.beginn() >= dauer ? new Fenster(jetzt, 1) : new Fenster(alt.beginn(), alt.anzahl() + 1));
        if (f.anzahl() > max) throw new ApiFehler(429, MELDUNG, null, "ZU_VIELE_ANFRAGEN");
    }
}
