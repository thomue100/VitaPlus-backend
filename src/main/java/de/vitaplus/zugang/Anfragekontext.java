package de.vitaplus.zugang;

import java.util.Optional;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.gemeinsam.ApiFehler;

/**
 * Wer fragt an? Wird je Anfrage vom {@link ZugangInterceptor} gefüllt und kann in Controllern als Parameter stehen.
 *
 * @param token    Bearer-Token aus dem Authorization-Header (auch vorläufige oder unbekannte Tokens)
 * @param benutzer angemeldete Person, falls eine gültige, endgültige Sitzung besteht
 * @param geraet   Gerätebeschreibung aus dem User-Agent
 */
public record Anfragekontext(String token, Optional<Benutzer> benutzer, String geraet) {

    public static final String ATTRIBUT = Anfragekontext.class.getName();

    /** Datenbankschlüssel der Sitzung dieser Anfrage (Hash des Tokens), zum Vergleich mit {@link Sitzung#token}. */
    public String sitzungsschluessel() {
        return SitzungRepository.schluessel(token);
    }

    public Benutzer angemeldet() {
        return benutzer.orElseThrow(() -> new ApiFehler(401, "Ihre Sitzung ist abgelaufen. Bitte melden Sie sich erneut an.", null,
                "SITZUNG_ABGELAUFEN"));
    }
}
