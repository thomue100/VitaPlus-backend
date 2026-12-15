package de.vitaplus.vertrieb;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import de.vitaplus.benutzer.Benutzer;
import de.vitaplus.formulare.Formularpruefung.FeldFehler;
import de.vitaplus.gemeinsam.Pruefregeln;
import tools.jackson.databind.JsonNode;

/**
 * Fachregeln des Partnermanagements: Lebenszyklus von Partnern und Vermittlern, Pflichtangaben, Nachweise je Partnertyp,
 * Vier-Augen-Prinzip, Zulässigkeit einer Vermittlung, Vertragslaufzeit und Sichtbarkeit. Ohne Datenbankzugriff.
 */
public final class Partnerregeln {

    /** Lebenszyklus (für Partner und Vermittler gleich). */
    public static final Map<String, String> STATUS = geordnet("INTERESSENT", "Interessent", "REGISTRIERUNG_BEGONNEN", "Registrierung begonnen",
            "REGISTRIERUNG_VOLLSTAENDIG", "Registrierung vollständig", "PRUEFUNG_AUSSTEHEND", "Prüfung ausstehend", "FREIGEGEBEN", "Freigegeben",
            "AKTIV", "Aktiv", "GESPERRT", "Gesperrt", "VERTRAGSBEENDIGUNG", "Vertragsbeendigung", "INAKTIV", "Inaktiv");

    /** Status, in denen Vermittlungen angenommen werden. */
    public static final List<String> VERMITTLUNG_ERLAUBT = List.of("FREIGEGEBEN", "AKTIV");

    /** Aktionen im Lebenszyklus mit ihren Ausgangsstatus und dem Zielstatus (Freigeben, Sperren und Entsperren eigens geregelt). */
    public static final Map<String, String> AKTIONEN = geordnet("REGISTRIERUNG_BEGINNEN", "Registrierung beginnen", "REGISTRIERUNG_ABSCHLIESSEN",
            "Registrierung abschließen", "ZUR_PRUEFUNG", "Zur Prüfung einreichen", "PRUEFEN", "Prüfung abschließen", "FREIGEBEN", "Freigeben",
            "SPERREN", "Sperren", "ENTSPERREN", "Sperre aufheben", "BEENDEN", "Zusammenarbeit beenden", "INAKTIV_SETZEN", "Abwicklung abschließen (inaktiv)");

    /** Nachweise (Legitimation), die ein Partnertyp verlangen kann. */
    public static final Map<String, String> NACHWEISE = geordnet(
            "HANDELSREGISTER", "Handelsregisterauszug",
            "GEWERBEANMELDUNG", "Gewerbeanmeldung",
            "VEREINSREGISTER", "Vereinsregisterauszug oder Satzung",
            "VERTRAULICHKEIT", "Verpflichtung auf Sozialgeheimnis und Datenschutz",
            "AUFTRAGSVERARBEITUNG", "Vertrag zur Auftragsverarbeitung (Art. 28 DSGVO, § 80 SGB X)",
            "IDENTITAET", "Identitätsnachweis",
            "SCHULUNG_WETTBEWERB", "Schulung Wettbewerbsgrundsätze (Werbung nach § 4a SGB V)",
            "ERLAUBNIS_GEWERBE", "Gewerberechtliche Erlaubnis zur Vermittlung (§ 34d GewO)");

    public static final Map<String, String> KATEGORIEN = geordnet("STRATEGISCH", "Strategischer Partner", "STANDARD", "Standardpartner", "GELEGENTLICH",
            "Gelegentlicher Partner");

    public static final Map<String, String> VERMITTLERTYPEN = geordnet("ANGESTELLT", "Beschäftigt beim Partner", "SELBSTSTAENDIG", "Selbstständig",
            "LAIE", "Laienwerber (nebenbei, privat)", "ONLINE", "Online (Website, Portal)");

    public static final Map<String, String> BETREUUNGSARTEN = geordnet("KONTAKT", "Kontakt", "BESUCH", "Besuchsbericht", "TELEFON", "Telefonprotokoll",
            "EMAIL", "E-Mail", "NOTIZ", "Notiz", "TERMIN", "Termin", "AUFGABE", "Aufgabe / Wiedervorlage", "BESCHWERDE", "Beschwerde über Werbung");

    public static final Map<String, String> VERTRAGSSTATUS = geordnet("ENTWURF", "Entwurf", "IN_FREIGABE", "In Freigabe", "FREIGEGEBEN", "Freigegeben",
            "ABGELOEST", "Abgelöst");

    /** Erinnerung an das Vertragsende (Tage vorher). */
    public static final int ERINNERUNG_TAGE = 30;
    public static final int KUENDIGUNGSFRIST_MAX_MONATE = 12;

    private static final String TELEFON = "^\\+?[0-9 ()/-]{6,20}$";

    private Partnerregeln() {
    }

    private static Map<String, String> geordnet(String... paare) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < paare.length; i += 2) m.put(paare[i], paare[i + 1]);
        return java.util.Collections.unmodifiableMap(m);
    }

    static String t(JsonNode d, String feld) {
        JsonNode n = d.path(feld);
        return n.isValueNode() && !n.isNull() ? n.asString("").strip() : "";
    }

    private static boolean leer(JsonNode d, String feld) {
        return t(d, feld).isEmpty();
    }

    // ------------------------------------------------------------------ Angaben

    /**
     * Formale Angaben eines Partners (bei jeder Speicherung). Bankdaten nur, wenn der Partnertyp vergütet werden kann
     * (Datenminimierung, Art. 5 Abs. 1 lit. c DSGVO).
     */
    public static List<FeldFehler> partnerFormal(JsonNode p, JsonNode typ) {
        List<FeldFehler> f = new ArrayList<>();
        if (leer(p, "name")) f.add(new FeldFehler("name", "Bitte geben Sie den Namen bzw. Firmennamen an."));
        String plz = t(p.path("anschrift"), "plz");
        if (!plz.matches("\\d{5}")) f.add(new FeldFehler("plz", "Bitte geben Sie eine Postleitzahl mit fünf Ziffern an (sie bestimmt die Region)."));
        String email = t(p, "email"), telefon = t(p, "telefon");
        if (email.isEmpty() && telefon.isEmpty()) f.add(new FeldFehler("email", "Bitte geben Sie eine E-Mail-Adresse oder Telefonnummer an."));
        if (!email.isEmpty() && !Pruefregeln.istEmailGueltig(email)) f.add(new FeldFehler("email", "Bitte geben Sie eine gültige E-Mail-Adresse an."));
        if (!telefon.isEmpty() && !telefon.matches(TELEFON)) f.add(new FeldFehler("telefon", "Bitte geben Sie eine gültige Telefonnummer an."));
        String web = t(p, "website");
        if (!web.isEmpty() && !web.matches("^https://[^\\s/]+\\.[^\\s]+$")) f.add(new FeldFehler("website", "Bitte geben Sie die Website mit https:// an."));
        if (!leer(p, "kategorie") && !KATEGORIEN.containsKey(t(p, "kategorie"))) f.add(new FeldFehler("kategorie", "Unbekannte Kategorie."));
        int i = 0;
        for (JsonNode a : p.path("ansprechpartner")) {
            if (leer(a, "name")) f.add(new FeldFehler("ansprechpartner." + i + ".name", "Bitte geben Sie den Namen des Ansprechpartners an."));
            if (!leer(a, "email") && !Pruefregeln.istEmailGueltig(t(a, "email"))) {
                f.add(new FeldFehler("ansprechpartner." + i + ".email", "Bitte geben Sie eine gültige E-Mail-Adresse an."));
            }
            i++;
        }
        JsonNode bank = p.path("bank");
        boolean bankAngegeben = !leer(bank, "iban") || !leer(bank, "kontoinhaber");
        if (bankAngegeben && !typ.path("verguetung").asBoolean(false)) {
            f.add(new FeldFehler("iban", "Für „" + typ.path("name").asString() + "“ ist keine Vergütung vorgesehen – Bankdaten werden deshalb nicht gespeichert."));
        } else if (!leer(bank, "iban") && !Pruefregeln.istIbanGueltig(t(bank, "iban").replace(" ", ""))) {
            f.add(new FeldFehler("iban", "Die IBAN ist ungültig (Prüfziffer)."));
        }
        String ust = t(p.path("rechnung"), "ustId");
        if (!ust.isEmpty() && !ust.replace(" ", "").matches("^DE\\d{9}$")) f.add(new FeldFehler("ustId", "Die USt-IdNr. hat die Form DE und neun Ziffern."));
        return f;
    }

    /** Pflichtangaben für „Registrierung vollständig“. */
    public static List<FeldFehler> partnerVollstaendig(JsonNode p, JsonNode typ, int vermittlerAnzahl) {
        List<FeldFehler> f = new ArrayList<>();
        if (typ.path("rechtsformPflicht").asBoolean(false) && leer(p, "rechtsform")) f.add(new FeldFehler("rechtsform", "Bitte geben Sie die Rechtsform an."));
        JsonNode a = p.path("anschrift");
        if (leer(a, "strasse") || leer(a, "hausnummer")) f.add(new FeldFehler("strasse", "Bitte geben Sie Straße und Hausnummer an."));
        if (leer(a, "ort")) f.add(new FeldFehler("ort", "Bitte geben Sie den Ort an."));
        if (leer(p, "email")) f.add(new FeldFehler("email", "Für die Zusammenarbeit wird eine E-Mail-Adresse benötigt."));
        if (!p.path("ansprechpartner").isArray() || p.path("ansprechpartner").isEmpty()) {
            f.add(new FeldFehler("ansprechpartner", "Bitte erfassen Sie mindestens einen Ansprechpartner."));
        }
        if (leer(p, "kategorie")) f.add(new FeldFehler("kategorie", "Bitte wählen Sie eine Kategorie."));
        if (leer(p, "betreuerId")) f.add(new FeldFehler("betreuerId", "Bitte legen Sie eine Betreuerin oder einen Betreuer fest."));
        if ("AFFILIATE".equals(typ.path("schluessel").asString("")) && leer(p, "website")) {
            f.add(new FeldFehler("website", "Bei Onlinepartnern gehört die Website zur Registrierung (Prüfung der Werbeinhalte)."));
        }
        if (typ.path("verguetung").asBoolean(false)) {
            if (leer(p.path("bank"), "iban") || leer(p.path("bank"), "kontoinhaber")) {
                f.add(new FeldFehler("iban", "Für die spätere Vergütung werden Kontoinhaber und IBAN benötigt."));
            }
            if (leer(p.path("rechnung"), "empfaenger")) f.add(new FeldFehler("rechnungEmpfaenger", "Bitte geben Sie den Rechnungs- bzw. Gutschriftempfänger an."));
        }
        if (vermittlerAnzahl == 0) f.add(new FeldFehler("vermittler", "Bitte ordnen Sie mindestens einen Vermittler zu."));
        return f;
    }

    public static List<FeldFehler> vermittlerFormal(JsonNode v, LocalDate heute) {
        List<FeldFehler> f = new ArrayList<>();
        if (leer(v, "vorname")) f.add(new FeldFehler("vorname", "Bitte geben Sie den Vornamen an."));
        if (leer(v, "nachname")) f.add(new FeldFehler("nachname", "Bitte geben Sie den Nachnamen an."));
        String email = t(v, "email"), telefon = t(v, "telefon");
        if (email.isEmpty() && telefon.isEmpty()) f.add(new FeldFehler("email", "Bitte geben Sie eine E-Mail-Adresse oder Telefonnummer an."));
        if (!email.isEmpty() && !Pruefregeln.istEmailGueltig(email)) f.add(new FeldFehler("email", "Bitte geben Sie eine gültige E-Mail-Adresse an."));
        if (!telefon.isEmpty() && !telefon.matches(TELEFON)) f.add(new FeldFehler("telefon", "Bitte geben Sie eine gültige Telefonnummer an."));
        String plz = t(v.path("anschrift"), "plz");
        if (!plz.isEmpty() && !plz.matches("\\d{5}")) f.add(new FeldFehler("plz", "Die Postleitzahl hat fünf Ziffern."));
        if (!VERMITTLERTYPEN.containsKey(t(v, "typ"))) f.add(new FeldFehler("typ", "Bitte wählen Sie die Art des Vermittlers."));
        Optional<LocalDate> von = Pruefregeln.datum(t(v, "berechtigungVon")), bis = Pruefregeln.datum(t(v, "berechtigungBis"));
        if (!leer(v, "berechtigungVon") && von.isEmpty()) f.add(new FeldFehler("berechtigungVon", "Bitte geben Sie ein gültiges Datum an."));
        if (!leer(v, "berechtigungBis") && bis.isEmpty()) f.add(new FeldFehler("berechtigungBis", "Bitte geben Sie ein gültiges Datum an."));
        if (von.isPresent() && bis.isPresent() && bis.get().isBefore(von.get())) {
            f.add(new FeldFehler("berechtigungBis", "Das Ende des Berechtigungszeitraums liegt vor seinem Beginn."));
        }
        return f;
    }

    public static List<FeldFehler> vermittlerVollstaendig(JsonNode v) {
        List<FeldFehler> f = new ArrayList<>();
        JsonNode a = v.path("anschrift");
        if (leer(a, "strasse") || leer(a, "hausnummer") || leer(a, "plz") || leer(a, "ort")) f.add(new FeldFehler("strasse", "Bitte geben Sie die vollständige Anschrift an."));
        if (leer(v, "berechtigungVon")) f.add(new FeldFehler("berechtigungVon", "Bitte geben Sie den Beginn des Berechtigungszeitraums an."));
        return f;
    }

    // ------------------------------------------------------------------ Nachweise

    /**
     * Fehlende oder abgelaufene Pflichtnachweise. {@code nachweise} ist das Objekt je Nachweisart mit {@code dateiId} und
     * optional {@code gueltigBis}.
     */
    public static List<String> nachweisMaengel(JsonNode nachweise, JsonNode pflicht, LocalDate heute) {
        List<String> m = new ArrayList<>();
        for (JsonNode n : pflicht) {
            String art = n.asString("");
            JsonNode e = nachweise.path(art);
            String name = NACHWEISE.getOrDefault(art, art);
            if (!e.isObject() || leer(e, "dateiId")) m.add(name + " fehlt");
            else if (!leer(e, "gueltigBis") && Pruefregeln.datum(t(e, "gueltigBis")).map(heute::isAfter).orElse(false)) {
                m.add(name + " abgelaufen am " + de.vitaplus.gemeinsam.Datum.format(t(e, "gueltigBis")));
            }
        }
        return m;
    }

    // ------------------------------------------------------------------ Lebenszyklus

    /** Ergebnis einer Aktion im Lebenszyklus: Zielstatus oder Fehler. */
    public record Uebergang(String ziel, FeldFehler fehler) {
        static Uebergang nach(String ziel) {
            return new Uebergang(ziel, null);
        }

        static Uebergang fehler(String meldung) {
            return new Uebergang(null, new FeldFehler("aktion", meldung));
        }
    }

    /**
     * Zielstatus einer Aktion. Das Vier-Augen-Prinzip und die Nachweise prüft {@link #freigabePruefen}. {@code statusVorSperre} braucht nur das Entsperren. Gründe sind Pflicht für Sperren, Entsperren,
     * Beenden und die Abwicklung, außerdem bei einer Prüfung mit Mängeln.
     */
    public static Uebergang uebergang(String status, String aktion, String grund, String statusVorSperre) {
        String s = STATUS.getOrDefault(status, status);
        boolean ohneGrund = grund == null || grund.isBlank();
        return switch (aktion) {
            case "REGISTRIERUNG_BEGINNEN" -> "INTERESSENT".equals(status) ? Uebergang.nach("REGISTRIERUNG_BEGONNEN")
                    : Uebergang.fehler("Die Registrierung beginnt nur bei Interessenten (aktuell: „" + s + "“).");
            case "REGISTRIERUNG_ABSCHLIESSEN" -> "REGISTRIERUNG_BEGONNEN".equals(status) ? Uebergang.nach("REGISTRIERUNG_VOLLSTAENDIG")
                    : Uebergang.fehler("Abschließen lässt sich nur eine begonnene Registrierung (aktuell: „" + s + "“).");
            case "ZUR_PRUEFUNG" -> "REGISTRIERUNG_VOLLSTAENDIG".equals(status) ? Uebergang.nach("PRUEFUNG_AUSSTEHEND")
                    : Uebergang.fehler("Zur Prüfung geht nur eine vollständige Registrierung (aktuell: „" + s + "“).");
            case "PRUEFEN" -> "PRUEFUNG_AUSSTEHEND".equals(status) ? Uebergang.nach("PRUEFUNG_AUSSTEHEND")
                    : Uebergang.fehler("Geprüft wird nur, was zur Prüfung eingereicht ist (aktuell: „" + s + "“).");
            case "FREIGEBEN" -> "PRUEFUNG_AUSSTEHEND".equals(status) ? Uebergang.nach("FREIGEGEBEN")
                    : Uebergang.fehler("Freigeben lässt sich nur nach der Prüfung (aktuell: „" + s + "“).");
            case "SPERREN" -> {
                if (List.of("GESPERRT", "INAKTIV").contains(status)) yield Uebergang.fehler("Im Status „" + s + "“ ist keine Sperre möglich.");
                yield ohneGrund ? new Uebergang(null, new FeldFehler("grund", "Bitte geben Sie den Grund der Sperre an.")) : Uebergang.nach("GESPERRT");
            }
            case "ENTSPERREN" -> {
                if (!"GESPERRT".equals(status)) yield Uebergang.fehler("Nur gesperrte Partner und Vermittler lassen sich entsperren.");
                if (ohneGrund) yield new Uebergang(null, new FeldFehler("grund", "Bitte begründen Sie die Aufhebung der Sperre."));
                yield Uebergang.nach(statusVorSperre == null || statusVorSperre.isBlank() ? "REGISTRIERUNG_BEGONNEN" : statusVorSperre);
            }
            case "BEENDEN" -> {
                if (List.of("VERTRAGSBEENDIGUNG", "INAKTIV").contains(status)) yield Uebergang.fehler("Die Zusammenarbeit ist bereits beendet.");
                yield ohneGrund ? new Uebergang(null, new FeldFehler("grund", "Bitte geben Sie den Grund der Beendigung an.")) : Uebergang.nach("VERTRAGSBEENDIGUNG");
            }
            case "INAKTIV_SETZEN" -> {
                if (!List.of("VERTRAGSBEENDIGUNG", "INTERESSENT", "REGISTRIERUNG_BEGONNEN").contains(status)) {
                    yield Uebergang.fehler("Inaktiv wird ein Partner nach der Vertragsbeendigung oder ein Interessent ohne Registrierung (aktuell: „" + s + "“).");
                }
                yield ohneGrund ? new Uebergang(null, new FeldFehler("grund", "Bitte geben Sie einen Grund an.")) : Uebergang.nach("INAKTIV");
            }
            default -> Uebergang.fehler("Unbekannte Aktion.");
        };
    }

    /** Aktionen, die nur Compliance und Vertriebsleitung ausführen (Prüfung, Freigabe, Sperre). */
    public static boolean nurCompliance(String aktion) {
        return List.of("PRUEFEN", "FREIGEBEN", "SPERREN", "ENTSPERREN").contains(aktion);
    }

    /**
     * Vier-Augen-Prinzip und Nachweise vor der Freigabe. {@code pruefung} enthält {@code vonId} und {@code ergebnis}.
     *
     * @return Meldung, warum nicht freigegeben werden darf
     */
    public static Optional<FeldFehler> freigabePruefen(JsonNode pruefung, String freigebenderId, List<String> nachweisMaengel) {
        if (!"OK".equals(t(pruefung, "ergebnis"))) {
            return Optional.of(new FeldFehler("aktion", "Vor der Freigabe muss die Prüfung ohne Mängel abgeschlossen sein."));
        }
        if (freigebenderId.equals(t(pruefung, "vonId"))) {
            return Optional.of(new FeldFehler("aktion", "Vier-Augen-Prinzip: Sie haben die Prüfung selbst abgeschlossen. Die Freigabe muss eine andere berechtigte Person erteilen."));
        }
        if (!nachweisMaengel.isEmpty()) {
            return Optional.of(new FeldFehler("nachweise", "Freigabe nicht möglich – Nachweise unvollständig: " + String.join(", ", nachweisMaengel) + "."));
        }
        return Optional.empty();
    }

    // ------------------------------------------------------------------ Vermittlung

    /**
     * Darf über diesen Vermittler eine Vermittlung übermittelt werden? Partner und Vermittler müssen freigegeben oder aktiv sein,
     * der Berechtigungszeitraum muss laufen und die Pflichtnachweise des Vermittlers müssen gültig sein.
     *
     * @return verständliche Begründung der Ablehnung
     */
    public static Optional<String> vermittlungAbgelehnt(JsonNode partner, JsonNode vermittler, JsonNode typ, LocalDate heute) {
        String name = t(vermittler, "vorname") + " " + t(vermittler, "nachname");
        String pStatus = t(partner, "status"), vStatus = t(vermittler, "status");
        if ("GESPERRT".equals(pStatus)) return Optional.of("Der Partner „" + t(partner, "name") + "“ ist gesperrt. Vermittlungen werden nicht angenommen.");
        if (!VERMITTLUNG_ERLAUBT.contains(pStatus)) {
            return Optional.of("Der Partner „" + t(partner, "name") + "“ ist nicht freigegeben (Status „" + STATUS.getOrDefault(pStatus, pStatus)
                    + "“). Vermittlungen werden erst nach der Freigabe angenommen.");
        }
        if ("GESPERRT".equals(vStatus)) return Optional.of("Der Vermittler " + name + " ist gesperrt. Vermittlungen werden nicht angenommen.");
        if (!VERMITTLUNG_ERLAUBT.contains(vStatus)) {
            return Optional.of("Der Vermittler " + name + " ist nicht freigegeben (Status „" + STATUS.getOrDefault(vStatus, vStatus) + "“).");
        }
        Optional<LocalDate> von = Pruefregeln.datum(t(vermittler, "berechtigungVon")), bis = Pruefregeln.datum(t(vermittler, "berechtigungBis"));
        if (von.isPresent() && heute.isBefore(von.get())) {
            return Optional.of("Der Berechtigungszeitraum von " + name + " beginnt erst am " + de.vitaplus.gemeinsam.Datum.format(von.get()) + ".");
        }
        if (bis.isPresent() && heute.isAfter(bis.get())) {
            return Optional.of("Der Berechtigungszeitraum von " + name + " ist am " + de.vitaplus.gemeinsam.Datum.format(bis.get()) + " abgelaufen.");
        }
        List<String> maengel = nachweisMaengel(vermittler.path("nachweise"), typ.path("nachweiseVermittler"), heute);
        if (!maengel.isEmpty()) return Optional.of("Nachweise von " + name + " nicht gültig: " + String.join(", ", maengel) + ".");
        return Optional.empty();
    }

    // ------------------------------------------------------------------ Verträge

    /** Angaben einer Vertragsversion. Ab Version 2 ist die Änderung zu dokumentieren. */
    public static List<FeldFehler> vertragPruefen(JsonNode v, int version) {
        List<FeldFehler> f = new ArrayList<>();
        Optional<LocalDate> beginn = Pruefregeln.datum(t(v, "beginn")), ende = Pruefregeln.datum(t(v, "ende"));
        if (beginn.isEmpty()) f.add(new FeldFehler("beginn", "Bitte geben Sie den Vertragsbeginn an."));
        if (!leer(v, "ende") && ende.isEmpty()) f.add(new FeldFehler("ende", "Bitte geben Sie ein gültiges Datum an."));
        if (beginn.isPresent() && ende.isPresent() && !ende.get().isAfter(beginn.get())) f.add(new FeldFehler("ende", "Das Vertragsende liegt nicht nach dem Beginn."));
        JsonNode k = v.path("kuendigungsfristMonate");
        if (!k.isNumber() || k.asInt() < 0 || k.asInt() > KUENDIGUNGSFRIST_MAX_MONATE || k.asDouble() != k.asInt()) {
            f.add(new FeldFehler("kuendigungsfristMonate", "Die Kündigungsfrist beträgt 0 bis " + KUENDIGUNGSFRIST_MAX_MONATE + " volle Monate."));
        }
        if (leer(v, "verguetungsvereinbarung")) f.add(new FeldFehler("verguetungsvereinbarung", "Bitte geben Sie die Vergütungsvereinbarung an (Referenz, z. B. „keine“)."));
        if (version > 1 && leer(v, "aenderung")) f.add(new FeldFehler("aenderung", "Bitte dokumentieren Sie, was sich gegenüber der vorigen Version ändert."));
        return f;
    }

    /** Frühestmöglicher Kündigungstermin: Eingang der Kündigung plus Frist in Monaten. */
    public static LocalDate fruehesterKuendigungstermin(LocalDate eingang, int fristMonate) {
        return de.vitaplus.gemeinsam.Datum.plusMonate(eingang, fristMonate);
    }

    /** Tatsächliches Ende eines Vertrags: das frühere von Vertragsende und Kündigungstermin (leer = unbefristet). */
    public static Optional<LocalDate> wirksamesEnde(JsonNode vertrag) {
        Optional<LocalDate> ende = Pruefregeln.datum(t(vertrag, "ende")), kuendigung = Pruefregeln.datum(t(vertrag.path("kuendigung"), "zum"));
        if (ende.isPresent() && kuendigung.isPresent()) return Optional.of(ende.get().isBefore(kuendigung.get()) ? ende.get() : kuendigung.get());
        return ende.isPresent() ? ende : kuendigung;
    }

    /** Gültige Vertragsversion (die zuletzt freigegebene). */
    public static Optional<JsonNode> gueltigerVertrag(JsonNode partner) {
        JsonNode g = null;
        for (JsonNode v : partner.path("vertraege")) if ("FREIGEGEBEN".equals(t(v, "status"))) g = v;
        return Optional.ofNullable(g);
    }

    /** Vertragsstatus für Liste und Filter: kein Vertrag, Entwurf/in Freigabe, läuft, gekündigt, abgelaufen. */
    public static String vertragsstatus(JsonNode partner, LocalDate heute) {
        Optional<JsonNode> g = gueltigerVertrag(partner);
        if (g.isEmpty()) {
            for (JsonNode v : partner.path("vertraege")) if ("IN_FREIGABE".equals(t(v, "status"))) return "IN_FREIGABE";
            return partner.path("vertraege").isEmpty() ? "KEIN_VERTRAG" : "ENTWURF";
        }
        Optional<LocalDate> ende = wirksamesEnde(g.get());
        if (ende.isPresent() && heute.isAfter(ende.get())) return "ABGELAUFEN";
        Optional<LocalDate> beginn = Pruefregeln.datum(t(g.get(), "beginn"));
        if (beginn.isPresent() && heute.isBefore(beginn.get())) return "BEGINNT";
        return g.get().path("kuendigung").isObject() ? "GEKUENDIGT" : "LAEUFT";
    }

    public static final Map<String, String> VERTRAGSSTATUS_PARTNER = geordnet("KEIN_VERTRAG", "Kein Vertrag", "ENTWURF", "Vertrag im Entwurf", "IN_FREIGABE",
            "Vertrag in Freigabe", "BEGINNT", "Vertrag beginnt", "LAEUFT", "Vertrag läuft", "GEKUENDIGT", "Gekündigt", "ABGELAUFEN", "Abgelaufen");

    // ------------------------------------------------------------------ Bewertung

    /**
     * Bewertung nach objektiven Kriterien: Abschlussquote der abgeschlossenen Vermittlungen, Anteil abgelehnter oder zurückgezogener
     * Anträge, Beschwerden über Werbung und Vollständigkeit der Nachweise. Keine Merkmale der vermittelten Personen
     * (Risikoselektion unzulässig, § 4a Abs. 1 SGB V). Unter fünf abgeschlossenen Vermittlungen keine Stufe.
     */
    public static Map<String, Object> bewertung(long gewonnen, long verloren, long storniert, long beschwerden, boolean nachweiseVollstaendig) {
        Map<String, Object> m = new LinkedHashMap<>();
        long abgeschlossen = gewonnen + verloren;
        Double quote = abgeschlossen == 0 ? null : Math.round(1000.0 * gewonnen / abgeschlossen) / 10.0;
        Double storno = abgeschlossen == 0 ? null : Math.round(1000.0 * storniert / abgeschlossen) / 10.0;
        m.put("abgeschlossen", abgeschlossen);
        m.put("abschlussquote", quote);
        m.put("stornoquote", storno);
        m.put("beschwerden", beschwerden);
        m.put("nachweiseVollstaendig", nachweiseVollstaendig);
        String stufe;
        String begruendung;
        if (beschwerden >= 2 || !nachweiseVollstaendig) {
            stufe = "C";
            begruendung = beschwerden >= 2 ? "Mindestens zwei Beschwerden über Werbung" : "Nachweise unvollständig oder abgelaufen";
        } else if (abgeschlossen < 5) {
            stufe = null;
            begruendung = "Noch keine Stufe: weniger als fünf abgeschlossene Vermittlungen";
        } else if (quote >= 30 && storno <= 10 && beschwerden == 0) {
            stufe = "A";
            begruendung = "Abschlussquote ab 30 %, Stornoquote höchstens 10 %, keine Beschwerden";
        } else {
            stufe = "B";
            begruendung = "Unauffällig";
        }
        m.put("stufe", stufe);
        m.put("begruendung", begruendung);
        return m;
    }

    // ------------------------------------------------------------------ Sichtbarkeit und Rechte

    /** Partnerbetreuung sieht die eigenen Partner und die ihrer Regionen; Vertriebsleitung und Compliance alle; sonst niemand. */
    public static boolean sichtbar(JsonNode partner, Benutzer b) {
        if (b == null) return false;
        if (Benutzer.VERTRIEBSLEITUNG.equals(b.rolle) || Benutzer.COMPLIANCE.equals(b.rolle)) return true;
        if (!Benutzer.PARTNERBETREUER.equals(b.rolle)) return false;
        if (b.id.equals(t(partner, "betreuerId"))) return true;
        String region = t(partner, "region");
        for (JsonNode g : b.profil.path("gebiete")) if (g.asString("").equals(region)) return true;
        return false;
    }

    /** Stammdaten, Vermittler, Verträge (Entwurf) und Registrierung pflegen: Partnerbetreuung und Vertriebsleitung. */
    public static boolean darfPflegen(Benutzer b) {
        return Benutzer.PARTNERBETREUER.equals(b.rolle) || Benutzer.VERTRIEBSLEITUNG.equals(b.rolle);
    }

    /** Prüfen, freigeben, sperren, Verträge freigeben, Partnertypen ändern: Compliance und Vertriebsleitung. */
    public static boolean darfFreigeben(Benutzer b) {
        return Benutzer.COMPLIANCE.equals(b.rolle) || Benutzer.VERTRIEBSLEITUNG.equals(b.rolle);
    }

    // ------------------------------------------------------------------ Protokoll

    /** Anfang der Hash-Kette des Protokolls. */
    public static final String KETTENANFANG = "0".repeat(64);

    /** Hash eines Protokolleintrags: SHA-256 über den Hash des Vorgängers, einen Zeilenumbruch und den gespeicherten Text. */
    public static String protokollHash(String vorher, String daten) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            md.update(vorher.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            md.update((byte) '\n');
            md.update(daten.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(md.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** IBAN für Anzeige und Protokoll: nur Länderkennung und die letzten vier Stellen. */
    public static String ibanMaskiert(String iban) {
        String s = iban == null ? "" : iban.replace(" ", "");
        if (s.length() < 8) return s.isEmpty() ? "" : "****";
        return s.substring(0, 2) + "** **** **** **** " + s.substring(s.length() - 4);
    }
}
