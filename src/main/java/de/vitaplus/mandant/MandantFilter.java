package de.vitaplus.mandant;

import java.io.IOException;
import java.net.URI;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import de.vitaplus.gemeinsam.ProblemAntworten;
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

    public MandantFilter(MandantVerwaltung verwaltung, JsonMapper json) {
        this.verwaltung = verwaltung;
        this.json = json;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest req) {
        return !req.getRequestURI().startsWith("/api/") || "OPTIONS".equals(req.getMethod());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain kette) throws ServletException, IOException {
        String kennung = req.getHeader(Mandant.HEADER);
        if (kennung == null || kennung.isBlank()) {
            kette.doFilter(req, res);
            return;
        }
        if (!Mandant.gueltig(kennung)) {
            res.setStatus(400);
            res.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
            var p = ProblemAntworten.problem(400, "Die Kennung des Testbestands ist ungültig.", req.getRequestURI(), "SANDBOX_UNGUELTIG", null, null);
            p.setInstance(URI.create(req.getRequestURI()));
            json.writeValue(res.getOutputStream(), p);
            return;
        }
        String schema = verwaltung.sicherstellen(kennung);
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

    /** Transportiert geprüfte Ausnahmen durch {@link Mandant#mit}. */
    private static final class Weitergereicht extends RuntimeException {
        Weitergereicht(Exception ursache) {
            super(ursache);
        }
    }
}
