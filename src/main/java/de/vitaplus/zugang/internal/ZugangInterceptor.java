package de.vitaplus.zugang.internal;

import java.util.Optional;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.web.cors.CorsUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import de.vitaplus.zugang.Zugang;
import de.vitaplus.zugang.Systemzustand;
import de.vitaplus.zugang.SitzungRepository;
import de.vitaplus.zugang.Sitzung;
import de.vitaplus.zugang.Drosselung;
import de.vitaplus.zugang.AnfrageZugelassen;
import de.vitaplus.zugang.Anfragekontext;
import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.benutzer.BenutzerRepository;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.Geraet;
import de.vitaplus.gemeinsam.VitaPlusEigenschaften;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Prüft Sitzung, Rolle, Wartungsmodus und Störung – in dieser Reihenfolge – und meldet danach
 * {@link AnfrageZugelassen}, damit die fällige Hintergrundverarbeitung nachgeholt wird.
 */
@Component
public class ZugangInterceptor implements HandlerInterceptor {

    private static final String STOERUNG = "Ihr Anliegen konnte gerade nicht übermittelt werden, weil ein Dienst vorübergehend nicht"
            + " erreichbar ist. Ihre Eingaben bleiben erhalten – bitte versuchen Sie es in einigen Minuten erneut.";

    private final SitzungRepository sitzungen;
    private final BenutzerRepository benutzer;
    private final Systemzustand system;
    private final VitaPlusEigenschaften eigenschaften;
    private final ApplicationEventPublisher ereignisse;
    private final Drosselung drosselung;

    public ZugangInterceptor(SitzungRepository sitzungen, BenutzerRepository benutzer, Systemzustand system, VitaPlusEigenschaften eigenschaften,
                             ApplicationEventPublisher ereignisse, Drosselung drosselung) {
        this.sitzungen = sitzungen;
        this.benutzer = benutzer;
        this.system = system;
        this.eigenschaften = eigenschaften;
        this.ereignisse = ereignisse;
        this.drosselung = drosselung;
    }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
        if (!(handler instanceof HandlerMethod methode) || CorsUtils.isPreFlightRequest(req)) return true;
        Zugang.Begrenzt grenze = methode.getMethodAnnotation(Zugang.Begrenzt.class);
        if (grenze != null) {
            drosselung.pruefen(methode.getBeanType().getSimpleName() + "." + methode.getMethod().getName(), drosselung.adresse(req),
                    grenze.anzahl(), grenze.sekunden());
        }
        String kopf = req.getHeader("Authorization");
        String token = kopf != null && kopf.startsWith("Bearer ") ? kopf.substring(7).trim() : null;
        String geraet = Geraet.beschreibung(req.getHeader("User-Agent"));
        Optional<Sitzung> sitzung = sitzungen.finden(token);
        Optional<Benutzer> angemeldet;

        if (methode.hasMethodAnnotation(Zugang.Oeffentlich.class)) {
            angemeldet = sitzung.filter(s -> !s.vorlaeufig).flatMap(s -> benutzer.nachId(s.benutzerId)).filter(b -> !b.gesperrt);
        } else {
            Sitzung s = sitzung.filter(x -> !x.vorlaeufig).orElseThrow(() -> new ApiFehler(401,
                    "Ihre Sitzung ist abgelaufen. Bitte melden Sie sich erneut an.", null, "SITZUNG_ABGELAUFEN"));
            Benutzer b = benutzer.nachId(s.benutzerId).filter(x -> !x.gesperrt)
                    .orElseThrow(() -> new ApiFehler(401, "Ihr Zugang ist nicht mehr gültig.", null, "SITZUNG_ABGELAUFEN"));
            // Für Mitarbeitende und externe Konten ist die Authenticator-App Pflicht: ohne sie nur die Einrichtung
            if (!b.istVersicherter() && !b.zweiFaktorAktiv && !methode.hasMethodAnnotation(Zugang.ZweiFaktorEinrichtung.class)) {
                throw new ApiFehler(403, b.istExtern() ? "Für das Partnerportal ist die Anmeldung mit Authenticator-App Pflicht. Bitte richten Sie sie jetzt ein."
                        : "Für Mitarbeitende ist die Anmeldung mit Authenticator-App Pflicht. Bitte richten Sie sie jetzt ein.", null, "ZWEI_FAKTOR_EINRICHTEN");
            }
            Zugang.NurRolle rolle = methode.getMethodAnnotation(Zugang.NurRolle.class);
            if (rolle != null && !java.util.Arrays.asList(rolle.value()).contains(b.rolle)) throw new ApiFehler(403, "Keine Berechtigung für diese Funktion.");
            // Externe Konten (Partnerportal): nur Endpunkte, die ihre Rolle ausdrücklich nennen, und die Grundfunktionen des Kontos
            if (b.istExtern() && rolle == null && !methode.hasMethodAnnotation(Zugang.ZweiFaktorEinrichtung.class)) {
                throw new ApiFehler(403, "Keine Berechtigung für diese Funktion.");
            }
            Systemzustand.Zustand z = system.lesen();
            if (z.wartungsmodus() && b.istVersicherter()) throw new ApiFehler(503, z.wartungstext(), null, "WARTUNG");
            if (!methode.hasMethodAnnotation(Zugang.Hintergrund.class)) sitzungen.verlaengern(s, eigenschaften.sitzungMinuten());
            angemeldet = Optional.of(b);
        }
        if (methode.hasMethodAnnotation(Zugang.StoerungBetroffen.class) && system.lesen().stoerung()) {
            throw new ApiFehler(503, STOERUNG, null, "DIENST_NICHT_ERREICHBAR");
        }
        // Keine Dauer-Timer: Fälliges (Entscheidungen, Zahlläufe, Antworten) bei eingehenden Anfragen nachholen
        ereignisse.publishEvent(new AnfrageZugelassen());
        req.setAttribute(Anfragekontext.ATTRIBUT, new Anfragekontext(token, angemeldet, geraet));
        return true;
    }
}
