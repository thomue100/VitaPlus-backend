package de.vitaplus.gemeinsam;

import java.net.URI;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Fehlerantworten im Format „Problem Details for HTTP APIs“ (RFC 9457) mit den Erweiterungen
 * {@code code}, {@code feld} und {@code details} – so, wie sie auch das Simulations-Backend liefert.
 */
@RestControllerAdvice
public class ProblemAntworten {

    private static final Logger LOG = LoggerFactory.getLogger(ProblemAntworten.class);

    private final ApplicationEventPublisher ereignisse;

    public ProblemAntworten(ApplicationEventPublisher ereignisse) {
        this.ereignisse = ereignisse;
    }

    private static final Map<Integer, String> TITEL = Map.ofEntries(
            Map.entry(400, "Ungültige Anfrage"), Map.entry(401, "Nicht angemeldet"), Map.entry(403, "Keine Berechtigung"),
            Map.entry(404, "Nicht gefunden"), Map.entry(409, "Konflikt"), Map.entry(410, "Nicht mehr verfügbar"),
            Map.entry(413, "Inhalt zu groß"), Map.entry(415, "Nicht unterstütztes Format"), Map.entry(422, "Nicht verarbeitbar"),
            Map.entry(423, "Gesperrt"), Map.entry(429, "Zu viele Anfragen"), Map.entry(500, "Interner Fehler"),
            Map.entry(503, "Dienst nicht verfügbar"));

    public static ProblemDetail problem(int status, String detail, String instance, String code, String feld, Object details) {
        ProblemDetail p = ProblemDetail.forStatus(status);
        p.setType(URI.create(code != null ? "/probleme/" + code.toLowerCase().replace('_', '-') : "about:blank"));
        p.setTitle(TITEL.getOrDefault(status, "Fehler"));
        p.setDetail(detail);
        p.setInstance(URI.create(instance));
        if (code != null) p.setProperty("code", code);
        if (feld != null) p.setProperty("feld", feld);
        if (details != null) p.setProperty("details", details);
        return p;
    }

    private static ResponseEntity<ProblemDetail> antwort(HttpServletRequest req, int status, String detail, String code, String feld, Object details) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem(status, detail, req.getRequestURI(), code, feld, details));
    }

    @ExceptionHandler(ApiFehler.class)
    ResponseEntity<ProblemDetail> apiFehler(ApiFehler e, HttpServletRequest req) {
        return antwort(req, e.status(), e.getMessage(), e.code(), e.feld(), e.details());
    }

    @ExceptionHandler({NoResourceFoundException.class, HttpRequestMethodNotSupportedException.class})
    ResponseEntity<ProblemDetail> nichtGefunden(Exception e, HttpServletRequest req) {
        return antwort(req, 404, "Die angeforderte Ressource wurde nicht gefunden.", null, null, null);
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, HttpMediaTypeNotSupportedException.class,
            MissingServletRequestParameterException.class})
    ResponseEntity<ProblemDetail> unlesbar(Exception e, HttpServletRequest req) {
        return antwort(req, 400, "Die Anfrage konnte nicht gelesen werden.", null, null, null);
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<ProblemDetail> zuGross(Exception e, HttpServletRequest req) {
        return antwort(req, 413, "Die Datei ist größer als 5 MB.", "DATEI_ZU_GROSS", "datei", null);
    }

    @ExceptionHandler({MissingServletRequestPartException.class, MultipartException.class})
    ResponseEntity<ProblemDetail> dateiFehlt(Exception e, HttpServletRequest req) {
        return antwort(req, 400, "Es wurde keine Datei übermittelt.", "DATEI_FEHLT", "datei", null);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> intern(Exception e, HttpServletRequest req) {
        LOG.error("Interner Fehler bei {} {}", req.getMethod(), req.getRequestURI(), e);
        java.io.StringWriter stack = new java.io.StringWriter();
        e.printStackTrace(new java.io.PrintWriter(stack));
        // Fehlerprotokoll der Administration (Modul betrieb)
        ereignisse.publishEvent(new InternerFehler("BACKEND", String.valueOf(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()),
                stack.toString(), req.getMethod() + " " + req.getRequestURI()));
        return antwort(req, 500, "Es ist ein technischer Fehler aufgetreten. Bitte versuchen Sie es später erneut.", null, null, null);
    }
}
