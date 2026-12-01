package de.vitaplus.gemeinsam;

import java.util.Arrays;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Einstellungen unter {@code vitaplus.*}.
 *
 * @param erlaubteUrspruenge         kommagetrennte Ursprünge, die per CORS zugreifen dürfen
 * @param demo                       Demo- und Testbetrieb: Demo-Werkzeuge, Testbestände je Tester, simulierte
 *                                   GesundheitsID/Online-Ausweis, Aktivierungscodes und Rücksetz-Links in Antworten
 * @param zeitzone                   Zeitzone für angezeigte Zeitpunkte
 * @param sitzungMinuten             Sitzungsdauer ohne Aktivität
 * @param maxLoginFehlversuche       Fehlversuche bis zur Sperre
 * @param drosselung                 Anfragen je Client-Adresse begrenzen (Schutz vor Durchprobieren und Überflutung)
 * @param clientIpHeader             Header mit der echten Client-Adresse, den der vorgeschaltete Proxy setzt
 *                                   (leer: Adresse der Verbindung bzw. X-Forwarded-For)
 * @param maxTestbestaende           höchstens so viele Testbestände gleichzeitig
 * @param neueTestbestaendeProStunde höchstens so viele neue Testbestände je Stunde (alle Clients zusammen)
 */
@ConfigurationProperties("vitaplus")
public record VitaPlusEigenschaften(String erlaubteUrspruenge, boolean demo, String zeitzone, int sitzungMinuten,
                                    int maxLoginFehlversuche, boolean drosselung, String clientIpHeader, int maxTestbestaende,
                                    int neueTestbestaendeProStunde) {

    public List<String> urspruenge() {
        return Arrays.stream((erlaubteUrspruenge == null ? "" : erlaubteUrspruenge).split(","))
                .map(String::trim).map(s -> s.replaceAll("/+$", "")).filter(s -> !s.isEmpty()).toList();
    }
}
