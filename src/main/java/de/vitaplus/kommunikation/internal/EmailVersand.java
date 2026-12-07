package de.vitaplus.kommunikation.internal;

import de.vitaplus.kommunikation.Versand;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.util.HtmlUtils;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Echter E-Mail-Versand über die HTTP-Schnittstelle von Brevo (kostenlos bis 300 E-Mails am Tag). Ergänzt den
 * Demo-Postausgang: Jede E-Mail landet weiterhin dort, verschickt wird sie nur an ausdrücklich erlaubte Empfänger.
 *
 * <p>Die Testzugänge haben Adressen wie {@code anna.schmidt@example.de}; solche Domains gehören echten Dritten.
 * Deshalb gilt eine Positivliste ({@code EMAIL_EMPFAENGER}): einzelne Adressen oder ganze Domains ({@code @firma.de}).
 * Ohne Schlüssel oder ohne Positivliste wird nichts verschickt.
 *
 * <p>Verschickt wird erst nach erfolgreichem Abschluss der Transaktion und im Hintergrund, damit eine langsame oder
 * gestörte Schnittstelle weder die Anfrage verzögert noch einen Antrag scheitern lässt.
 */
@Service
public class EmailVersand {

    private static final Logger LOG = LoggerFactory.getLogger(EmailVersand.class);


    private final URI brevo;
    private final String schluessel;
    private final String absender;
    private final String absenderName;
    private final List<String> erlaubt;
    private final String frontendUrl;
    private final int tageslimit;
    private final JsonMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final ExecutorService hintergrund = Executors.newVirtualThreadPerTaskExecutor();
    private final AtomicReference<LocalDate> zaehltag = new AtomicReference<>(LocalDate.now());
    private final AtomicInteger heuteVersendet = new AtomicInteger();

    public EmailVersand(@Value("${vitaplus.email.brevo-schluessel:}") String schluessel,
                        @Value("${vitaplus.email.absender:}") String absender,
                        @Value("${vitaplus.email.absender-name:VitaPlus Online-Geschäftsstelle}") String absenderName,
                        @Value("${vitaplus.email.empfaenger:}") String empfaenger,
                        @Value("${vitaplus.email.frontend-url:}") String frontendUrl,
                        @Value("${vitaplus.email.tageslimit:250}") int tageslimit,
                        @Value("${vitaplus.email.brevo-url:https://api.brevo.com/v3/smtp/email}") String brevoUrl,
                        JsonMapper json) {
        this.schluessel = schluessel.strip();
        this.absender = absender.strip();
        this.absenderName = absenderName.strip();
        this.erlaubt = Arrays.stream(empfaenger.split(",")).map(s -> s.strip().toLowerCase(Locale.ROOT)).filter(s -> !s.isEmpty()).toList();
        this.frontendUrl = frontendUrl.strip().replaceAll("/+$", "");
        this.tageslimit = tageslimit;
        this.brevo = URI.create(brevoUrl);
        this.json = json;
        if (aktiv()) LOG.info("E-Mail-Versand über Brevo aktiv: {} erlaubte Empfänger/Domains, höchstens {} am Tag", erlaubt.size(), tageslimit);
        else LOG.info("E-Mail-Versand aus (nur Demo-Postausgang): BREVO_API_KEY, EMAIL_ABSENDER und EMAIL_EMPFAENGER setzen");
    }

    public boolean aktiv() {
        return !schluessel.isEmpty() && !absender.isEmpty() && !erlaubt.isEmpty();
    }

    /** Erlaubt sind Adressen aus der Positivliste oder aus einer dort genannten Domain ({@code @firma.de}). */
    public boolean empfaengerErlaubt(String an) {
        if (an == null) return false;
        String a = an.strip().toLowerCase(Locale.ROOT);
        if (!a.matches("^[^@\\s]+@[^@\\s]+\\.[a-z]{2,}$")) return false;
        return erlaubt.stream().anyMatch(e -> e.startsWith("@") ? a.endsWith(e) : a.equals(e));
    }

    /** Verschickt die E-Mail nach erfolgreichem Abschluss der laufenden Transaktion (ohne Transaktion sofort). */
    public void senden(String an, String betreff, String text, Versand.Link link) {
        if (!aktiv() || !empfaengerErlaubt(an)) return;
        Runnable auftrag = () -> hintergrund.execute(() -> uebertragen(an, betreff, text, link));
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    auftrag.run();
                }
            });
        } else {
            auftrag.run();
        }
    }

    /** Zählt je Kalendertag (Brevo Free: 300 am Tag); nach einem Neustart beginnt die Zählung neu. */
    private synchronized boolean kontingentFrei() {
        LocalDate heute = LocalDate.now(ZoneId.of("Europe/Berlin"));
        if (!heute.equals(zaehltag.get())) {
            zaehltag.set(heute);
            heuteVersendet.set(0);
        }
        return heuteVersendet.incrementAndGet() <= tageslimit;
    }

    private void uebertragen(String an, String betreff, String text, Versand.Link link) {
        if (!kontingentFrei()) {
            LOG.warn("Tageslimit von {} E-Mails erreicht, „{}“ bleibt nur im Postausgang", tageslimit, betreff);
            return;
        }
        try {
            ObjectNode body = json.createObjectNode();
            body.putObject("sender").put("name", absenderName).put("email", absender);
            body.putArray("to").addObject().put("email", an);
            body.put("subject", "[VitaPlus Test] " + betreff);
            body.put("textContent", textFassung(text, link));
            body.put("htmlContent", htmlFassung(betreff, text, link));
            HttpRequest anfrage = HttpRequest.newBuilder(brevo)
                    .timeout(Duration.ofSeconds(20))
                    .header("api-key", schluessel)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                    .build();
            HttpResponse<String> antwort = http.send(anfrage, HttpResponse.BodyHandlers.ofString());
            if (antwort.statusCode() >= 300) {
                LOG.warn("E-Mail „{}“ nicht verschickt: Brevo antwortet {} {}", betreff, antwort.statusCode(), kuerzen(antwort.body()));
            } else {
                LOG.info("E-Mail „{}“ verschickt", betreff);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            LOG.warn("E-Mail „{}“ nicht verschickt: {}", betreff, e.toString());
        }
    }

    private String absolut(String ziel) {
        if (ziel == null || ziel.startsWith("http")) return ziel;
        return frontendUrl.isEmpty() ? null : frontendUrl + ziel;
    }

    static final String HINWEIS = "Diese E-Mail stammt aus der Testumgebung der VitaPlus Online-Geschäftsstelle. VitaPlus ist eine fiktive Krankenkasse; "
            + "es handelt sich nicht um eine echte Versicherung.";

    String textFassung(String text, Versand.Link link) {
        String ziel = link == null ? null : absolut(link.ziel());
        return text + (ziel != null ? "\n\n" + link.text() + ": " + ziel : "") + "\n\n--\n" + HINWEIS;
    }

    String htmlFassung(String betreff, String text, Versand.Link link) {
        String ziel = link == null ? null : absolut(link.ziel());
        String absaetze = Arrays.stream(text.split("\n\n"))
                .map(a -> "<p style=\"margin:0 0 16px\">" + HtmlUtils.htmlEscape(a).replace("\n", "<br>") + "</p>").reduce("", String::concat);
        String knopf = ziel == null ? "" : "<p style=\"margin:24px 0\"><a href=\"" + HtmlUtils.htmlEscape(ziel)
                + "\" style=\"background:#0b6e69;color:#ffffff;text-decoration:none;padding:12px 20px;border-radius:6px;display:inline-block;font-weight:bold\">"
                + HtmlUtils.htmlEscape(link.text()) + "</a></p>";
        return """
                <!doctype html><html lang="de"><head><meta charset="utf-8"><title>%s</title></head>
                <body style="margin:0;padding:0;background:#f3f6f6;font-family:Arial,Helvetica,sans-serif;color:#1d2b2a">
                <div style="max-width:600px;margin:0 auto;padding:24px">
                <div style="background:#0b6e69;color:#ffffff;padding:16px 24px;border-radius:8px 8px 0 0;font-size:20px;font-weight:bold">VitaPlus</div>
                <div style="background:#ffffff;padding:24px;border-radius:0 0 8px 8px;font-size:16px;line-height:1.5">%s%s</div>
                <p style="font-size:12px;color:#5b6b6a;margin:16px 4px">%s</p>
                </div></body></html>""".formatted(HtmlUtils.htmlEscape(betreff), absaetze, knopf, HtmlUtils.htmlEscape(HINWEIS));
    }

    private static String kuerzen(String s) {
        return s == null ? "" : s.length() > 300 ? s.substring(0, 300) : s;
    }
}
