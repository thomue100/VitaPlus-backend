package de.vitaplus.zugang.internal;

import java.io.IOException;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import de.vitaplus.gemeinsam.ProblemAntworten;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

/**
 * Grundschutz für jede Antwort: Sicherheits-Header (kein Einbetten, kein MIME-Sniffing, keine aktiven Inhalte),
 * kein Zwischenspeichern von API-Antworten (Gesundheits- und Sozialdaten) und eine Obergrenze für Anfragen ohne
 * Datei-Upload, damit übergroße JSON-Rümpfe den Speicher nicht füllen.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class Schutzfilter extends OncePerRequestFilter {

    /** Höchstgröße für Anfragen ohne Datei (JSON); Dateien begrenzt {@code spring.servlet.multipart}. */
    static final long MAX_RUMPF_BYTES = 1024 * 1024;

    private final JsonMapper json;

    public Schutzfilter(JsonMapper json) {
        this.json = json;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain kette) throws ServletException, IOException {
        res.setHeader("X-Content-Type-Options", "nosniff");
        res.setHeader("X-Frame-Options", "DENY");
        res.setHeader("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'; sandbox");
        res.setHeader("Referrer-Policy", "no-referrer");
        if (req.isSecure()) res.setHeader("Strict-Transport-Security", "max-age=31536000; includeSubDomains");
        if (!req.getRequestURI().startsWith("/api/")) {
            kette.doFilter(req, res);
            return;
        }
        res.setHeader("Cache-Control", "no-store");
        String typ = req.getContentType();
        if (typ != null && typ.toLowerCase().startsWith("multipart/")) {
            kette.doFilter(req, res);
            return;
        }
        if (req.getContentLengthLong() > MAX_RUMPF_BYTES) {
            zuGross(req, res);
            return;
        }
        kette.doFilter(new Begrenzt(req), res);
    }

    private void zuGross(HttpServletRequest req, HttpServletResponse res) throws IOException {
        res.setStatus(413);
        res.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        json.writeValue(res.getOutputStream(),
                ProblemAntworten.problem(413, "Die Anfrage ist zu groß.", req.getRequestURI(), "ANFRAGE_ZU_GROSS", null, null));
    }

    /** Liest höchstens {@link #MAX_RUMPF_BYTES} – auch ohne Content-Length (chunked). */
    private static final class Begrenzt extends HttpServletRequestWrapper {

        private ServletInputStream strom;

        Begrenzt(HttpServletRequest req) {
            super(req);
        }

        @Override
        public ServletInputStream getInputStream() throws IOException {
            if (strom == null) strom = new Zaehlend(super.getInputStream());
            return strom;
        }
    }

    private static final class Zaehlend extends ServletInputStream {

        private final ServletInputStream quelle;
        private long gelesen;

        Zaehlend(ServletInputStream quelle) {
            this.quelle = quelle;
        }

        private int zaehlen(int n) throws IOException {
            if (n > 0) gelesen += n;
            if (gelesen > MAX_RUMPF_BYTES) throw new IOException("Anfrage größer als " + MAX_RUMPF_BYTES + " Bytes");
            return n;
        }

        @Override
        public int read() throws IOException {
            int b = quelle.read();
            if (b >= 0) zaehlen(1);
            return b;
        }

        @Override
        public int read(byte[] puffer, int von, int laenge) throws IOException {
            return zaehlen(quelle.read(puffer, von, laenge));
        }

        @Override
        public boolean isFinished() {
            return quelle.isFinished();
        }

        @Override
        public boolean isReady() {
            return quelle.isReady();
        }

        @Override
        public void setReadListener(ReadListener listener) {
            quelle.setReadListener(listener);
        }
    }
}
