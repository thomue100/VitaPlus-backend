package de.vitaplus.betrieb.internal;

import de.vitaplus.betrieb.internal.Betriebsdaten;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/** Misst Laufzeit und Status jeder API-Anfrage für das Monitoring (ohne Hintergrund-, Demo- und Analyseaufrufe). */
@Component
public class MessInterceptor implements HandlerInterceptor {

    private static final String START = MessInterceptor.class.getName() + ".start";

    private final Betriebsdaten betrieb;

    public MessInterceptor(Betriebsdaten betrieb) {
        this.betrieb = betrieb;
    }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
        req.setAttribute(START, System.nanoTime());
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest req, HttpServletResponse res, Object handler, Exception ex) {
        String pfad = req.getRequestURI();
        if (!(req.getAttribute(START) instanceof Long start) || "OPTIONS".equals(req.getMethod()) || pfad.equals("/api/fehler") || pfad.equals("/api/analyse")
                || pfad.equals("/api/takt") || pfad.startsWith("/api/demo/")) {
            return;
        }
        Object muster = req.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        String route = muster == null ? pfad : muster.toString().replaceAll("\\{(\\w+)}", ":$1");
        betrieb.messen(new Betriebsdaten.Messpunkt(route, req.getMethod(), res.getStatus(), (System.nanoTime() - start) / 1_000_000, System.currentTimeMillis()));
    }
}
