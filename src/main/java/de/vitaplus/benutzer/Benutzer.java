package de.vitaplus.benutzer;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Benutzerkonto der Online-Geschäftsstelle. Anmelderelevante Angaben sind eigene Spalten; alle übrigen
 * Profilangaben liegen bis zur Umstellung der jeweiligen Bereiche im JSON-Dokument {@link #profil}.
 */
public class Benutzer {

    public static final String VERSICHERTER = "VERSICHERTER";
    /** Vertrieb (VitaSale): Innendienst, Außendienst und Vertriebsleitung. */
    public static final String VERTRIEB = "VERTRIEB";
    public static final String AUSSENDIENST = "AUSSENDIENST";
    public static final String VERTRIEBSLEITUNG = "VERTRIEBSLEITUNG";
    /** Rollen mit Zugriff auf Leads und Pipeline (VitaSale). */
    public static final java.util.List<String> VERTRIEBSROLLEN = java.util.List.of(VERTRIEB, AUSSENDIENST, VERTRIEBSLEITUNG);
    /** Partnermanagement (VitaSale): Betreuung der Partner, Compliance (Prüfung und Freigabe) und Revision (nur Protokolle lesen). */
    public static final String PARTNERBETREUER = "PARTNERBETREUER";
    public static final String COMPLIANCE = "COMPLIANCE";
    public static final String AUDITOR = "AUDITOR";
    /** Vergütung (VitaSale): Abrechnungsmitarbeiter – Vergütungsprüfung, Rechnungsprüfung, Zahlungsfreigabe. */
    public static final String ABRECHNUNG = "ABRECHNUNG";
    /** Kundenservice (VitaSale): Kundenberatung (Versichertenservice) und Servicecenter (telefonischer Kundenservice). */
    public static final String KUNDENBERATER = "KUNDENBERATER";
    public static final String SERVICECENTER = "SERVICECENTER";
    /** Vorgangsmanagement (VitaSale): Teamleitung im Kundenservice (Eskalationen, Zuweisung, Fristen) und CRM-Administration (Konfiguration). */
    public static final String TEAMLEITER = "TEAMLEITER";
    public static final String CRM_ADMINISTRATOR = "CRM_ADMINISTRATOR";
    /** Wissensmanagement (VitaSale): Redaktion der Wissensartikel (Anlegen, Fassungen, Freigabe im Vier-Augen-Prinzip). */
    public static final String WISSENSREDAKTION = "WISSENSREDAKTION";
    /** Beschwerdemanagement (VitaSale): Beschwerdeprozesse, Ursachenanalyse, Qualitätsberichte. */
    public static final String BESCHWERDEMANAGEMENT = "BESCHWERDEMANAGEMENT";
    /** Marketing (VitaSale): Kampagnen, Vorlagen, Kommunikationsstrecken; Versand erst nach Freigabe durch Compliance. */
    public static final String MARKETING = "MARKETING";
    /** Reporting (VitaSale): Vertriebscontrolling – alle Standardberichte, Dashboards, Berichtsabos (ohne Personenbezug). */
    public static final String VERTRIEBSCONTROLLING = "VERTRIEBSCONTROLLING";
    /** Datenschutz (VitaSale): Lösch- und Berechtigungskonzept, Anfragen von Betroffenen, Prüfung auffälliger Zugriffe – ohne Inhalte mit Leistungsbezug. */
    public static final String DATENSCHUTZ = "DATENSCHUTZ";
    /** Rollen mit Zugriff auf die Versichertenübersicht (360°); die Sachbearbeitung zusätzlich mit Gesundheitsdaten. */
    public static final java.util.List<String> KUNDENSERVICEROLLEN = java.util.List.of(KUNDENBERATER, SERVICECENTER, TEAMLEITER);
    /** Partnerportal (VitaSale): externe Konten eines Partnerunternehmens bzw. eines einzelnen Vermittlers. */
    public static final String EXTERNER_PARTNER = "EXTERNER_PARTNER";
    public static final String EXTERNER_VERMITTLER = "EXTERNER_VERMITTLER";
    /** Externe Konten: nur ausdrücklich freigegebene Endpunkte, zweiter Faktor Pflicht. */
    public static final java.util.List<String> EXTERNE_ROLLEN = java.util.List.of(EXTERNER_PARTNER, EXTERNER_VERMITTLER);
    /** Rollen mit Zugriff auf das Partnermanagement; der Auditor nur lesend auf Protokolle. */
    public static final java.util.List<String> PARTNERROLLEN = java.util.List.of(PARTNERBETREUER, COMPLIANCE, VERTRIEBSLEITUNG, AUDITOR);
    /** Alle Rollen des internen Bereichs VitaSale. */
    public static final java.util.List<String> VITASALE_ROLLEN = java.util.List.of(VERTRIEB, AUSSENDIENST, VERTRIEBSLEITUNG, PARTNERBETREUER, COMPLIANCE, AUDITOR, ABRECHNUNG,
            KUNDENBERATER, SERVICECENTER, TEAMLEITER, CRM_ADMINISTRATOR, WISSENSREDAKTION, BESCHWERDEMANAGEMENT, MARKETING, VERTRIEBSCONTROLLING, DATENSCHUTZ);
    /** Rollen, die in Vertriebsgebieten arbeiten (mindestens ein Gebiet Pflicht). */
    public static final java.util.List<String> GEBIETSROLLEN = java.util.List.of(VERTRIEB, AUSSENDIENST, PARTNERBETREUER);
    /** Mitarbeitende der Online-Geschäftsstelle (Sachbearbeitung und Administration). */
    public static final java.util.List<String> GESCHAEFTSSTELLE_ROLLEN = java.util.List.of("SACHBEARBEITER", "ADMIN");
    /** Alle Rollen für Mitarbeitende (zweiter Faktor Pflicht). */
    public static final java.util.List<String> MITARBEITERROLLEN = java.util.List.of("SACHBEARBEITER", "ADMIN", VERTRIEB, AUSSENDIENST, VERTRIEBSLEITUNG,
            PARTNERBETREUER, COMPLIANCE, AUDITOR, ABRECHNUNG, KUNDENBERATER, SERVICECENTER, TEAMLEITER, CRM_ADMINISTRATOR,
            WISSENSREDAKTION, BESCHWERDEMANAGEMENT, MARKETING, VERTRIEBSCONTROLLING, DATENSCHUTZ);

    public String id;
    public String rolle;
    public String email;
    public String passwortHash;
    public String versichertennummer;
    public String vorname;
    public String nachname;
    public LocalDate geburtsdatum;
    public String konto = "AKTIV";
    public boolean gesperrt;
    public int fehlversuche;
    /** Anmeldung mit Authenticator-App eingerichtet (dann ist {@link #totpGeheimnis} gesetzt). */
    public boolean zweiFaktorAktiv;
    /** Nicht mehr verwendet (früher SMS-Code); Spalte bleibt für alte Bestände. */
    public String zweiFaktorCode = "";
    /** Schlüssel der Authenticator-App, verschlüsselt (siehe {@code Geheimnisse}). */
    public String totpGeheimnis;
    /** Schlüssel während der Einrichtung, bis ein Code ihn bestätigt. */
    public String totpAusstehend;
    /** Zuletzt angenommenes 30-Sekunden-Fenster: jeder Code gilt nur einmal. */
    public long totpLetzterSchritt;
    /** SHA-256-Hashes der noch nicht verbrauchten Wiederherstellungscodes. */
    public List<String> wiederherstellungscodes = new ArrayList<>();
    public String aktivierungscode;
    public String letzterLogin;
    public String passwortGeaendertAm;
    public List<String> bekannteGeraete = new ArrayList<>();
    public ObjectNode profil;

    public boolean istVersicherter() {
        return VERSICHERTER.equals(rolle);
    }

    /** Externes Konto des Partnerportals (Partnerunternehmen oder Vermittler). */
    public boolean istExtern() {
        return EXTERNE_ROLLEN.contains(rolle);
    }

    /** Mitarbeitende der Krankenkasse (nicht Versicherte, nicht extern). */
    public boolean istMitarbeiter() {
        return MITARBEITERROLLEN.contains(rolle);
    }

    /** Mitarbeitende des internen Bereichs VitaSale (Vertrieb, Partnermanagement, Kundenservice, Marketing, Controlling). */
    public boolean istVitasale() {
        return VITASALE_ROLLEN.contains(rolle);
    }

    public boolean istVertrieb() {
        return VERTRIEBSROLLEN.contains(rolle);
    }

    public String profilText(String feld) {
        JsonNode n = profil.path(feld);
        return n.isValueNode() && !n.isNull() ? n.asString() : null;
    }

    /** Titel, Vor- und Nachname. */
    public String vollerName() {
        String titel = profilText("titel");
        return (titel != null && !titel.isBlank() ? titel + " " : "") + vorname + " " + nachname;
    }

    /** Darstellung für das Frontend – ohne Passwort, Sicherheitscode, Fehlversuche und Aktivierungscode. */
    public ObjectNode alsAntwort() {
        ObjectNode o = profil.deepCopy();
        o.put("id", id);
        o.put("rolle", rolle);
        o.put("email", email);
        if (versichertennummer != null) o.put("versichertennummer", versichertennummer);
        o.put("vorname", vorname);
        o.put("nachname", nachname);
        if (geburtsdatum != null) o.put("geburtsdatum", geburtsdatum.toString());
        o.put("konto", konto);
        o.put("gesperrt", gesperrt);
        o.put("zweiFaktorAktiv", zweiFaktorAktiv);
        if (letzterLogin != null) o.put("letzterLogin", letzterLogin);
        if (passwortGeaendertAm != null) o.put("passwortGeaendertAm", passwortGeaendertAm);
        var geraete = o.putArray("bekannteGeraete");
        bekannteGeraete.forEach(geraete::add);
        return o;
    }
}
