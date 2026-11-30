package de.vitaplus.gemeinsam;

import java.util.Arrays;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Einstellungen unter {@code vitaplus.*}.
 *
 * @param erlaubteUrspruenge   kommagetrennte Ursprünge, die per CORS zugreifen dürfen
 * @param demo                 Aktivierungscodes und Rücksetz-Links in Antworten mitliefern (Testbetrieb)
 * @param zeitzone             Zeitzone für angezeigte Zeitpunkte
 * @param sitzungMinuten       Sitzungsdauer ohne Aktivität
 * @param maxLoginFehlversuche Fehlversuche bis zur Sperre
 */
@ConfigurationProperties("vitaplus")
public record VitaPlusEigenschaften(String erlaubteUrspruenge, boolean demo, String zeitzone, int sitzungMinuten,
                                    int maxLoginFehlversuche) {

    public List<String> urspruenge() {
        return Arrays.stream((erlaubteUrspruenge == null ? "" : erlaubteUrspruenge).split(","))
                .map(String::trim).map(s -> s.replaceAll("/+$", "")).filter(s -> !s.isEmpty()).toList();
    }
}
