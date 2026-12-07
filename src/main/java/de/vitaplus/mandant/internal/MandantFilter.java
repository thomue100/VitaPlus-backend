package de.vitaplus.mandant.internal;

import java.io.IOException;
import java.net.URI;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import de.vitaplus.mandant.MandantVerwaltung;
import de.vitaplus.gemeinsam.Mandant;
import de.vitaplus.gemeinsam.ApiFehler;
import de.vitaplus.gemeinsam.ProblemAntworten;
import de.vitaplus.gemeinsam.VitaPlusEigenschaften;
import de.vitaplus.zugang.Drosselung;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

/** Wählt für jede API-Anfrage den Bestand des Mandanten aus dem Header {@code X-VP-Sandbox} (ohne Header: gemeinsamer Bestand). */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class MandantFilter extends OncePerRequestFilter {

    private final MandantVerwaltung verwaltung;
    private final JsonMapper json;
    private final VitaPlusEigenschaften eigenschaften;
    private final Drosselung drosselung;

    public MandantFilter(MandantVerwaltung verwaltung, JsonMapper json, VitaPlusEigenschaften eigenschaften, Drosselung drosselung) {
        this.verwaltung = verwaltung;
        this.json = json;
        this.eigenschaften = eigenschaften;
        this.drosselung = drosselung;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest req) {
        return !req.getRequestURI().startsWith("/api/") || "OPTIONS".equals(req.getMethod());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain kette) throws ServletException, IOException {
        String kennung = req.getHeader(Mandant.HEADER);
        // Testbestände gibt es nur im Demo-Betrieb; sonst gilt immer der gemeinsame Bestand
        if (kennung == null || kennung.isBlank() || !eigenschaften.demo()) {
            kette.doFilter(req, res);
            return;
        }
        if (!Mandant.gueltig(kennung)) {
            fehler(req, res, new ApiFehler(400, "Die Kennung des Testbestands ist ungültig.", null, "SANDBOX_UNGUELTIG"));
            return;
        }
        String schema;
        try {
            schema = verwaltung.sicherstellen(kennung, drosselung.adresse(req));
        } catch (ApiFehler f) {
            fehler(req, res, f);
            return;
        }
        try {
            Mandant.mit(schema, () -> {
                try {
                    kette.doFilter(req, res);
                } catch (IOException | ServletException e) {
                    throw new Weitergereicht(e);
                }
            });
        } catch (Weitergereicht w) {
            if (w.getCause() instanceof IOException io) throw io;
            throw (ServletException) w.getCause();
        }
    }

    /**
     * Fehler als Problem Details schreiben. Der Filter läuft vor Spring MVC und damit vor dessen CORS-Behandlung – damit
     * das Frontend die Meldung lesen kann, setzt er den CORS-Header für erlaubte Ursprünge selbst.
     */
    private void fehler(HttpServletRequest req, HttpServletResponse res, ApiFehler f) throws IOException {
        String ursprung = req.getHeader("Origin");
        if (ursprung != null && eigenschaften.urspruenge().contains(ursprung)) {
            res.setHeader("Access-Control-Allow-Origin", ursprung);
            res.addHeader("Vary", "Origin");
        }
        res.setStatus(f.status());
        res.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        var p = ProblemAntworten.problem(f.status(), f.getMessage(), req.getRequestURI(), f.code(), f.feld(), f.details());
        p.setInstance(URI.create(req.getRequestURI()));
        json.writeValue(res.getOutputStream(), p);
    }

    /** Transportiert geprüfte Ausnahmen durch {@link Mandant#mit}. */
    private static final class Weitergereicht extends RuntimeException {
        Weitergereicht(Exception ursache) {
            super(ursache);
        }
    }
}
