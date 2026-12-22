# VitaPlus Backend

Java-Backend der VitaPlus Online-Geschäftsstelle (Spring Boot 4.2, Java 25, Maven, PostgreSQL, Flyway).
Es ist das einzige Backend des Frontends und enthält die gesamte Fachlogik. Ausgangspunkt war der API-Vertrag im
Frontend-Repo (`docs/api/openapi.json`, letzter erzeugter Stand); maßgeblich sind heute die Controller hier.

## Stand

| Bereich | Endpunkte | Status |
| --- | --- | --- |
| Anmeldung & Registrierung | `/api/auth/**`, `/api/registrierung/**`, `/api/passwort/**` (12) | umgesetzt |
| Dateien | `/api/dateien/**` (3) | umgesetzt |
| Demo-Werkzeuge | `/api/demo/postausgang`, `/api/demo/postausgang/gelesen`, `/api/demo/status`, `/api/demo/stoerung`, `/api/demo/zeitraffer`, `/api/demo/szenario` (6) | umgesetzt, nur mit `VITAPLUS_DEMO=true` |
| Vorgänge, Anträge, Formulare | `/api/vorgaenge/**`, `/api/antraege/**`, `/api/formulare/**`, `/api/oeffentlich/formulare/**`, `/api/erstattung/**`, `/api/arbeitsunfaehigkeit` (20) | umgesetzt (Phase 3) |
| Postfach & Benachrichtigungen | `/api/nachrichten/**`, `/api/benachrichtigungen/**`, `/api/takt` (11) | umgesetzt (Phase 4) |
| Sachbearbeitung | `/api/sb/**` (11) | umgesetzt (Phase 4) |
| Persönliche Daten & Konto | `/api/profil/**`, `/api/bank/**`, `/api/konto/**`, `/api/einwilligungen/**`, `/api/datenschutz/**`, `/api/vollmachten/**`, `/api/epa` (36) | umgesetzt (Phase 5) |
| Versicherung | `/api/familie/**`, `/api/karten/**`, `/api/dokumente/**`, `/api/versicherung`, `/api/beitraege`, `/api/krankengeld`, `/api/zuzahlungen`, `/api/leistungsdaten`, `/api/pflege/**`, `/api/digital` (23) | umgesetzt (Phase 5) |
| Gesundheit | `/api/bonus/**`, `/api/termine/**`, `/api/kurse/**`, `/api/ziele/**`, `/api/challenges/**`, `/api/vorsorge`, `/api/aerzte/**` (27) | umgesetzt (Phase 5) |
| Inhalte, Service & Administration | `/api/inhalte/**`, `/api/suche`, `/api/leistungsfinder`, `/api/kontakt`, `/api/chat/**`, `/api/feedback`, `/api/analyse`, `/api/fehler`, `/api/admin/**` (30) | umgesetzt (Phase 5) |
| Testdaten zurücksetzen | `/api/demo/zuruecksetzen` (1) | umgesetzt (Phase 6), nur im eigenen Testbestand |
| Fragebögen mit Brief-PIN | `/api/einmalformular/**` (8), `/api/einmalformulare/**` (6), `/api/sb/einmalformulare/**` (4), `/api/demo/einmalformulare` (1) | umgesetzt, siehe [Fragebögen mit Brief-PIN](#fragebögen-mit-brief-pin) |
| VitaSale (Vertrieb) | `/api/vertrieb/**` (69), `/api/oeffentlich/einladung/{token}` (1) | Leads & Pipeline, Partnermanagement, Vergütung und Partnerportal intern, siehe [VitaSale](#vitasale-vertrieb) |
| Partnerportal | `/api/portal/**` (39) | externe Partner und Vermittler, siehe [Partnerportal](#partnerportal) |

## Lokal starten

Voraussetzungen: JDK 25 und Docker. Maven muss nicht installiert sein: `./mvnw` (Windows: `mvnw.cmd`) lädt beim ersten Aufruf die im Projekt festgelegte Version (`.mvn/wrapper/maven-wrapper.properties`).

    docker compose up -d                       # PostgreSQL auf Port 5432 (vitaplus/vitaplus)
    VITAPLUS_DEMO=true ./mvnw spring-boot:run  # Backend mit Demo-Werkzeugen auf http://localhost:8080

Ohne `VITAPLUS_DEMO=true` startet das Backend im Echtbetrieb: ohne Demo-Werkzeuge, Testbestände und simulierte
GesundheitsID (siehe „Sicherheit“).

Beim ersten Start legt Flyway das Schema an, und `StartdatenLader` lädt die Testzugänge aus
`src/main/resources/startdaten/startdaten.json` (z. B. `anna.schmidt@example.de` / `VitaPlus2026!`).
Zustand: `GET /actuator/health`.

Frontend dazu (`public/konfiguration.json` im Frontend, nur lokal ändern):

```json
{ "backend": { "basisUrl": "http://localhost:8080" }, "demo": true }
```

`ERLAUBTE_URSPRUENGE` muss dafür den Ursprung des Entwicklungsservers enthalten (Standard: `http://localhost:4200`).

## Konfiguration

| Umgebungsvariable | Standard | Bedeutung |
| --- | --- | --- |
| `PORT` | `8080` | HTTP-Port (setzt Render) |
| `DB_URL` | `jdbc:postgresql://localhost:5432/vitaplus` | JDBC-Adresse der PostgreSQL-Datenbank (Neon: direkte Verbindung, siehe unten) |
| `DB_USER`, `DB_PASSWORD` | `vitaplus`, `vitaplus` | Zugang zur Datenbank |
| `DB_POOL` | `5` | höchstens so viele Datenbankverbindungen |
| `ERLAUBTE_URSPRUENGE` | `http://localhost:4200` | kommagetrennte Ursprünge für CORS, z. B. Vercel-Adresse und `http://localhost:4200` |
| `BREVO_API_KEY` | – | API-Schlüssel von Brevo; ohne ihn landen E-Mails nur im Demo-Postausgang |
| `EMAIL_ABSENDER`, `EMAIL_ABSENDER_NAME` | –, `VitaPlus Online-Geschäftsstelle` | bei Brevo bestätigte Absenderadresse und Anzeigename |
| `EMAIL_EMPFAENGER` | – | Positivliste der Empfänger, kommagetrennt: Adressen oder Domains mit `@` davor (`pia@firma.de,@team.de`) |
| `FRONTEND_URL` | – | Adresse des Frontends für Links in E-Mails |
| `EMAIL_TAGESLIMIT` | `250` | höchstens so viele E-Mails am Tag (Brevo Free: 300) |
| `VITAPLUS_DEMO` | `false` | Demo-Betrieb: Demo-Werkzeuge (`/api/demo/**`), Testbestände je Tester (`X-VP-Sandbox`), simulierte Anmeldung mit GesundheitsID/Online-Ausweis, Aktivierungscode (`entwicklerCode`) und Rücksetz-Link (`entwicklerLink`) in den Antworten. Die Render-Demo setzt `true` (`render.yaml`). |
| `VITAPLUS_DROSSELUNG` | `true` | Anfragen je Client-Adresse begrenzen (siehe „Sicherheit“) |
| `CLIENT_IP_HEADER` | – | Header mit der echten Client-Adresse, den der vorgeschaltete Proxy setzt und Clients nicht fälschen können (z. B. `CF-Connecting-IP`). Ohne Angabe: Verbindung bzw. erster Eintrag von `X-Forwarded-For` |
| `MAX_TESTBESTAENDE` | `150` | höchstens so viele Testbestände gleichzeitig (je rund 1,7 MB) |
| `NEUE_TESTBESTAENDE_PRO_STUNDE` | `30` | höchstens so viele neue Testbestände je Stunde, alle Clients zusammen |
| `TOTP_SCHLUESSEL` | – | 32 Byte (Base64, z. B. `openssl rand -base64 32`) zum Verschlüsseln der Schlüssel der Authenticator-App in der Datenbank. Im Echtbetrieb Pflicht (sonst startet das Backend nicht); im Demo-Betrieb ohne Angabe ein öffentlicher Entwicklungswert. Nicht nachträglich ändern – sonst lassen sich gespeicherte Schlüssel nicht mehr lesen. |

CORS gilt für `/api/**` ohne Credentials (Anmeldung per `Authorization: Bearer`, keine Cookies). Erlaubte Header:
`Authorization`, `Content-Type`, `X-VP-Sandbox`; Methoden: `GET`, `POST`, `PUT`, `DELETE`, `OPTIONS`.

## Sicherheit

**Grundsätze:** Jeder Endpunkt verlangt eine gültige Sitzung, außer er ist ausdrücklich öffentlich (`@Oeffentlich`);
Rollen prüft `@NurRolle`. Datensätze werden immer zusammen mit der Person abgefragt, der sie gehören. Passwörter liegen als
BCrypt-Hash vor, SQL ist durchgehend parametrisiert, Fehlerantworten enthalten keine technischen Details.

**Echtbetrieb und Demo-Betrieb:** Der Demo-Betrieb schwächt die Sicherheit bewusst, damit sich die Anwendung ohne echte
Briefe und Identitätsdienste ausprobieren lässt – etwa zeigt der Demo-Postausgang Rücksetz-Links, die Schlüssel der
Authenticator-App der Testzugänge sind öffentlich, und die GesundheitsID-Anmeldung nimmt jede PIN an. Er ist deshalb standardmäßig **aus** und darf nur für Test- und
Vorführumgebungen mit erfundenen Daten eingeschaltet werden. Auch im Demo-Betrieb gilt:

- Ohne Anmeldung zeigt der Demo-Postausgang nur Nachrichten aus dem eigenen Testbestand; im gemeinsamen Bestand ist er leer.
- Störung und Zeitraffer wirken nur im eigenen Testbestand, nicht für alle.
- Neue Testbestände sind begrenzt (`MAX_TESTBESTAENDE`, `NEUE_TESTBESTAENDE_PRO_STUNDE`, 20 je Adresse und Stunde),
  damit niemand mit immer neuen Kennungen die Datenbank füllen kann.

**Anmeldung:**

- Nach drei Fehlversuchen ist der Zugang gesperrt. Als Fehlversuch zählt auch jede Code-Abfrage, die nach dreimal
  falschem Code endet; zurückgesetzt wird erst nach vollständiger Anmeldung. Erneutes Anmelden mit bekanntem Passwort
  eröffnet also keine weiteren Rateversuche.
- Zweiter Faktor ist die Authenticator-App (siehe „Zwei-Faktor-Anmeldung mit Authenticator-App“). Die Anmeldung mit
  GesundheitsID/Online-Ausweis ist ohne angebundenen Identitätsdienst abgeschaltet (sie wäre sonst eine Anmeldung allein
  mit der Versichertennummer).
- Der Aktivierungscode aus dem Brief sperrt nach fünf falschen Eingaben; entsperren kann die Sachbearbeitung.
- Unbekannte Kennungen werden genauso lange geprüft wie bekannte (keine Erkennung von Konten über die Antwortzeit).
- Sitzungstokens (256 Bit) und Links zum Zurücksetzen des Passworts liegen nur als SHA-256-Hash in der Datenbank.

**Drosselung:** Öffentliche Endpunkte, an denen sich etwas durchprobieren oder fluten lässt, sind je Client-Adresse und
Minute begrenzt (`@Begrenzt`), z. B. Anmeldung 20, Mitgliedschaftsprüfung 10, „Passwort vergessen“ 5, Einrichtung der
Authenticator-App 10, Uploads 30; darüber antwortet das Backend mit 429 `ZU_VIELE_ANFRAGEN`. Die Zähler liegen im Speicher der Instanz. Hinter
einem Proxy sollte `CLIENT_IP_HEADER` auf einen Header zeigen, den der Proxy setzt – sonst lässt sich die Adresse über
`X-Forwarded-For` fälschen. Die Sperren je Konto gelten unabhängig davon.

**Antworten und Uploads:** Jede Antwort trägt `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, eine
Content-Security-Policy ohne aktive Inhalte und `Referrer-Policy: no-referrer`; API-Antworten zusätzlich
`Cache-Control: no-store`, über HTTPS auch HSTS. JSON-Anfragen sind auf 1 MB begrenzt. Hochgeladene Dateien müssen zum
angegebenen Typ passen (Dateisignatur von PDF, PNG, JPEG).

## Zwei-Faktor-Anmeldung mit Authenticator-App

Nach dem Passwort fragt die Anmeldung einen Code aus einer Authenticator-App ab (TOTP nach RFC 6238: HMAC-SHA1, 6 Ziffern,
30 Sekunden; z. B. Google Authenticator, Microsoft Authenticator, FreeOTP). Ohne externen Dienst, ohne Kosten.

- **Einrichten** in den Einstellungen: `POST /api/profil/zwei-faktor/einrichten` (mit Passwort) liefert Schlüssel und
  `otpauth://`-Adresse für den QR-Code; aktiv wird die App erst mit `POST /api/profil/zwei-faktor/bestaetigen` und einem
  gültigen Code. Die Antwort enthält einmalig zehn **Wiederherstellungscodes** für den Fall, dass das Smartphone weg ist
  (neue über `POST /api/profil/zwei-faktor/wiederherstellungscodes`; jeder Code gilt einmal, gespeichert nur als SHA-256-Hash).
- **Anmelden:** `POST /api/auth/login` antwortet mit `zweiFaktorErforderlich: true, verfahren: "AUTHENTICATOR_APP"`, dann
  `POST /api/auth/zwei-faktor` mit dem Code oder einem Wiederherstellungscode. Akzeptiert wird das aktuelle 30-Sekunden-Fenster
  und je eines davor und danach; jeder Code gilt nur einmal. Drei falsche Codes beenden die Abfrage und zählen als
  Fehlversuch des Kontos.
- **Mitarbeitende** brauchen die App: Ohne sie sind nur Einrichtung, `/api/auth/ich` und die Sitzungsliste erreichbar
  (`@ZweiFaktorEinrichtung`), alle anderen Endpunkte antworten mit 403 `ZWEI_FAKTOR_EINRICHTEN`. Neu angelegte Mitarbeitende
  richten die App bei der ersten Anmeldung ein; ausschalten können sie sie nicht.
- **Smartphone und Codes verloren:** Die Sachbearbeitung setzt die App nach Prüfung der Identität zurück
  (`POST /api/sb/versicherte/{id}/zwei-faktor-zuruecksetzen`); die Person richtet sie danach neu ein.
- **Speicherung:** Die Schlüssel liegen mit AES-256-GCM verschlüsselt in der Datenbank (`TOTP_SCHLUESSEL` steht nur in der
  Umgebung). Wer allein die Datenbank liest, kann keine Codes erzeugen.

**Testzugänge mit Authenticator-App** – Schlüssel zum Eintragen in eine App (Base32); im Demo-Betrieb zeigt die
Anmeldeseite der Anwendung die aktuellen Codes an:

| Zugang | Schlüssel |
| --- | --- |
| max.mustermann@example.de | `KZUXIYKQNR2XGRDFNVXS2TLBPAWTAMBR` |
| sabine.mueller@vitaplus.de | `KZUXIYKQNR2XGRDFNVXS2U3BMJUW4ZJR` |
| kai.brandt@vitaplus.de | `KZUXIYKQNR2XGRDFNVXS2S3BNEWTAMBR` |
| nicole.hartmann@vitaplus.de | `KZUXIYKQNR2XGRDFNVXS2TTJMNXWYZJR` |
| oemer.arslan@vitaplus.de | `KZUXIYKQNR2XGRDFNVXS2T3FNVSXEMBR` |
| admin@vitaplus.de | `KZUXIYKQNR2XGRDFNVXS2QLENVUW4MBR` |
| lena.vogt@vitaplus.de | `KZUXIYKQNR2XGRDFNVXS2TDFNZQS2MBR` |
| tobias.brandt@vitaplus.de | `KZUXIYKQNR2XGRDFNVXS2VDPMJUWC4ZR` |
| miriam.schaefer@vitaplus.de | `KZUXIYKQNR2XGRDFNVXS2TLJOJUWC3JR` |
| jan.kowalski@vitaplus.de | `KZUXIYKQNR2XGRDFNVXS2STBNYWTAMBR` |
| petra.albrecht@vitaplus.de | `KZUXIYKQNR2XGRDFNVXS2UDFORZGCMBR` |
| svenja.kraemer@vitaplus.de | `KZUXIYKQNR2XGRDFNVXS2U3WMVXGUYJR` |
| malte.jansen@vitaplus.de | `KZUXIYKQNR2XGRDFNVXS2TLBNR2GKMBR` |
| hanna.berger@vitaplus.de | `KZUXIYKQNR2XGRDFNVXS2SDBNZXGCMBR` |
| robert.kuehn@vitaplus.de | `KZUXIYKQNR2XGRDFNVXS2UTPMJSXE5BR` |
| ingrid.vossberg@vitaplus.de | `KZUXIYKQNR2XGRDFNVXS2SLOM5ZGSZBR` |
| katrin.lorenz@vitaplus.de | `KZUXIYKQNR2XGRDFNVXS2S3BORZGS3RR` |
| oliver.brandes@vitaplus.de | `KZUXIYKQNR2XGRDFNVXS2T3MNF3GK4RR` |
| lisa.hoffmann@vitaplus.de | `KZUXIYKQNR2XGRDFNVXS2TDJONQS2MBR` |
| deniz.yildiz@vitaplus.de | `KZUXIYKQNR2XGRDFNVXS2RDFNZUXUMBR` |
| mona.fischer@vitaplus.de | `KZUXIYKQNR2XGRDFNVXS2TLPNZQS2MBR` |
| thomas.reuter@vitaplus.de | `KZUXIYKQNR2XGRDFNVXS2VDIN5WWC4ZR` |
| carina.wolff@vitaplus.de | `KZUXIYKQNR2XGRDFNVXS2Q3BOJUW4YJR` |
| jana.koehler@vitaplus.de | `KZUXIYKQNR2XGRDFNVXS2STBNZQS2MBR` |
| sabine.krause@vitaplus.de | `KZUXIYKQNR2XGRDFNVXS2S3SMF2XGZJR` |
| vanessa.kessler@vitaplus.de | `KZUXIYKQNR2XGRDFNVXS2VTBNZSXG43B` |
| eva.winkler@vitaplus.de | `KZUXIYKQNR2XGRDFNVXS2RLWMEWTAMBR` |

## Grenzwerte und Familienversicherung

Die jährlich festgelegten Grenzwerte stehen an einer Stelle: `regelwerk/Grenzwerte.java`. Erfasst sind das Gesamteinkommen (ein Siebtel der Bezugsgröße), die Geringfügigkeitsgrenze und die Jahresarbeitsentgeltgrenze.
- Maßgeblich ist das Kalenderjahr des Stichtags, z. B. des Beginns der Familienversicherung.
- Die Werte für 2027 sind als vorläufig gekennzeichnet.
- Für spätere Jahre gelten die Werte des letzten Tabellenjahres.
- Das Frontend hat dieselbe Tabelle (`core/grenzwerte.ts`) für berechnete Werte in Formularen und lädt sie zusätzlich über `/api/grenzwerte`.

| Endpunkt | Zweck |
|---|---|
| `GET /api/grenzwerte` | Tabelle aller Jahre, ohne Anmeldung |
| `POST /api/familie/vorpruefung` | Vorprüfung einer Person nach § 10 SGB V (Versicherte), dieselbe Prüfung wie beim Absenden des Antrags `FAMILIENVERSICHERUNG` (auch Abgleich mit gespeicherten Angehörigen; Anmeldung nur über diesen Antrag): Einstufung `MOEGLICH`, `PRUEFUNG` oder `NICHT_MOEGLICH` mit Gründen und Feldbezug, Beginn, voraussichtliches Ende, Gesamteinkommen und benötigte Nachweise |

Die Regeln stehen in `familie/Familienregeln.java`. Sie arbeiten ohne Datenbank: Vorhandene Angehörige und das Einkommen des Mitglieds kommen über den Kontext aus `FamilienversicherungController`.

## Kassenwahl (§§ 173–175 SGB V)

Fristen und Grenzen der Kassenwahl stehen an einer Stelle: `regelwerk/Kassenwahlfristen.java`. Dazu gehören Bindungsfrist, Kündigungsfrist, Rückmeldefrist, Wahl- und Beitrittsfristen, Altersgrenzen und der Verlauf des Zusatzbeitrags. Die Beitragsübersicht liest den Zusatzbeitrag ebenfalls dort. Das Frontend nutzt Bindungsfrist und Verlauf des Zusatzbeitrags für Anzeigen (`core/kassenwahlfristen.ts`).

Die Regeln stehen in `kassenwahl/Kassenwahlregeln.java` und arbeiten ohne Datenbank. Drei Sichten teilen sich eine Regelbasis:
- Mitgliedsbescheinigung
- Beitritt bzw. Wechsel zur VitaPlus
- Kündigung bzw. Wechsel weg

Konto- und Testbestandsdaten kommen über `Kassenwahlkontext`. Der Kontext beschreibt immer die abzuwählende Kasse und ihren Zusatzbeitrag.

Einstufungen:
- `MOEGLICH`
- `SPAETER`: möglich, aber erst zu einem späteren Termin, z. B. nach Ablauf der Bindungsfrist
- `PRUEFUNG`
- `NICHT_MOEGLICH`: mit Gründen und Feldbezug

| Endpunkt | Zweck |
|---|---|
| `GET /api/kassenwahl/fristen` | Fristen und Zusatzbeitragsverlauf, ohne Anmeldung |
| `POST /api/kassenwahl/rechner` | Wechselrechner ohne Konto: `sicht` (`BEITRITT` oder `KUENDIGUNG`), `angaben`, `kontext` |
| `POST /api/kassenwahl/vorpruefung/{kuendigung\|beitritt\|bescheinigung}` | Vorprüfung mit den Daten des angemeldeten Mitglieds |
| `GET /api/kassenwahl/meldungen` | Kassenwechsel des angemeldeten Mitglieds im Meldeverfahren |
| `POST /api/kassenwahl/meldungen` | Wechsel zu einer anderen gesetzlichen Kasse anzeigen (`grund`, `neueKasse`, ggf. `wunschBeginn`, `ereignisAm`) |
| `GET /api/demo/kassenwahl` | Demo: Meldungen des Testbestands und heutiger Zusatzbeitrag |
| `POST /api/demo/kassenwahl/{id}/antwort` | Demo: Die andere Kasse antwortet (`BESTAETIGEN` oder `ABLEHNEN`) |
| `POST /api/demo/zusatzbeitrag` | Demo: Zusatzbeitrag zum nächsten Monatsersten um 0,3 Punkte erhöhen, Hinweisbriefe |

**Meldeverfahren** (`kassenwahl/Meldeverfahren.java`, Tabelle `kassenwahlmeldung`): Die andere Krankenkasse ist simuliert und überall als „Demo“ gekennzeichnet.
- Zugang: Ein Mitgliedsantrag mit bisheriger gesetzlicher Kasse meldet die Mitgliedschaft an die bisherige Kasse. Deren Kündigungsbestätigung bestätigt den Wechsel.
- Abgang: Das Mitglied zeigt den Wechsel an. Sobald die neue Kasse die Aufnahme meldet, bestätigt die VitaPlus das Ende (`mitgliedBis`) mit Kündigungsbestätigung in Postfach und Brief.
- Status: `GEMELDET` → `BESTAETIGT` → `WIRKSAM` oder `ABGELEHNT`. Antwortet die andere Kasse nicht, antwortet sie am Tag nach Ablauf der Rückmeldefrist von 14 Tagen von selbst; wirksam wird der Wechsel zum Beginn der neuen Mitgliedschaft. Beides wird bei Anfragen und beim Verschieben des Demo-Datums nachgeholt, es gibt keinen Zeitgeber.
- Zusatzbeitrag: Erhöhungen im Testbestand stehen in `zusatzbeitragsaenderung` und ergänzen den festen Verlauf (`Kassenwahlkontext.verlauf()`). Die Demo-Werkzeuge wirken nur im eigenen Testbestand.

**Formulare** – alle drei nutzen dieselben Regeln, die Zusammenfassung zeigt die Vorprüfung in Klartext (`Ergebnis.klartext()`), ausgeblendete Angaben werden verworfen, Fehler kommen als Problem Details mit `feld`:
- Kündigung (Formular `KUENDIGUNG`): Grund mit abhängigen Feldern. Ein Wechsel zu einer anderen gesetzlichen Kasse startet nach dem Einreichen das Meldeverfahren (Vorgang mit `meldungId`); das Ende bestätigt dann das Meldeverfahren, nicht die Sachbearbeitung. Ohne neue gesetzliche Mitgliedschaft (private Versicherung, Familienversicherung, Ausland) endet die Mitgliedschaft nur mit Nachweis bis `nachweisBis`. Fälle zur persönlichen Prüfung gehen ohne Meldung an die Sachbearbeitung.
- Mitgliedsantrag (öffentliches Formular `MITGLIEDSANTRAG`): bisheriger Status, Wechselart (nur die Kasse oder eine neue Versicherung), bisherige Kasse und Datum. `Kassenwahlangaben` übersetzt die Formularfelder in die Angaben der Regeln und Regelfelder zurück. Der Beginn der Mitgliedschaft kommt aus den Regeln; die Meldung an die bisherige Kasse nur bei eindeutigem Ergebnis.
- Mitgliedsbescheinigung (`POST /api/dokumente`, Typ `MITGLIEDSBESCHEINIGUNG`): Zweck (Behörde, Arbeitgeber, Hochschule, Vermieter oder Bank, Sonstiges) mit abhängigen Angaben und optionalem Stichtag; gespeichert werden nur die zum Zweck gehörenden Angaben. Ergebnis ist ein PDF.

## Fragebögen mit Brief-PIN

Die Kasse schickt einen Fragebogen per Brief mit Vorgangskennung (`FB-XXXX-XXXX`) und Einmal-PIN. Die Person beantwortet ihn ohne Benutzerkonto oder im Online-Konto. Es gibt vier Fragebögen: Bestandsprüfung Familienversicherung, Unfallfragebogen, Einkommensanfrage und Statusklärung. Ihre Felder und Wenn-dann-Regeln kommen aus dem Formularkatalog des Frontends (`resources/formulare/formularkatalog.json`). Wie sie in der Oberfläche aussehen, beschreibt das README des Frontends.

| Klasse | Aufgabe |
|---|---|
| `einmal/Einmalformulare.java` | Anstoßen, Brief, Freischalten, Zugang, Zwischenstand, Absenden, Erinnerung, Fristablauf, neuer Brief |
| `einmal/EinmalPin.java` | PIN erzeugen, normalisieren, hashen und prüfen |
| `einmal/Fragebogenauswertung.java` | Auswertung der Antwort und fachliche Folge bei Nichtbeantwortung |
| `einmal/EinmalformularController.java` | Brief-Weg ohne Anmeldung, dazu `POST /api/demo/einmalformulare` (nur mit `VITAPLUS_DEMO=true`) |
| `einmal/EinmalformularKontoController.java` | derselbe Fragebogen im Online-Konto (Rolle `VERSICHERTER`) |
| `einmal/EinmalformularSbController.java` | Liste mit Frist-Ampel, anstoßen, neuer Brief, sperren/widerrufen (Rolle `SACHBEARBEITER`) |

Tabellen: `einmalformular` und `einmal_zugang` (Migration `V14`).

**Sicherheit**
- Die PIN hat 8 Zeichen aus einem Alphabet ohne verwechselbare Zeichen. Gespeichert wird nur ein PBKDF2-Hash (HMAC-SHA256, 60 000 Iterationen, eigenes Salt).
- Bei der Eingabe zählen Groß-/Kleinschreibung und Trennzeichen nicht.
- Bei falscher Eingabe kommt immer dieselbe Meldung, auch wenn es die Versichertennummer nicht gibt; die Prüfung dauert dann gleich lang. Nach 5 Fehlversuchen ist der Fragebogen gesperrt.
- `POST /api/einmalformular/freischalten` liefert einen Zugang für genau diesen Fragebogen. Er wird in der Kopfzeile `X-VP-Einmal` mitgeschickt und gilt 60 Minuten ab der letzten Aktivität. Gespeichert wird nur sein SHA-256-Hash.
- Nach dem Absenden sind PIN und Zugang verbraucht.
- `POST /api/einmalformular/neuer-brief` prüft Versichertennummer und Geburtsdatum. Die Antwort ist immer gleich, damit sich nicht erkennen lässt, ob es die Person oder einen offenen Fragebogen gibt. Pro Fragebogen gibt es höchstens 4 Briefe.

**Fristen** (Werktage nach Bundesland, siehe `Kalender`)
- Zustellung nach der Postlaufzeit von zwei Werktagen, Frist 30 Tage ab Zustellung.
- 14 Tage nach Zustellung ohne Antwort geht einmal eine Erinnerung mit neuer PIN und neuer Frist raus.
- Nach Fristablauf wird der Fragebogen `ABGELAUFEN` und es folgt ein Folgebrief samt Vorgang:
  - Bestandsprüfung: Die Familienversicherung endet zum Monatsende, die Karten werden gesperrt.
  - Einkommensanfrage: Höchstbeitrag.
  - Statusklärung: obligatorische Anschlussversicherung mit Höchstbeitrag.
  - Unfall: Entscheidung nach Aktenlage.
- Ohne Timer: Fälliges wird bei Anfragen nachgeholt (Online-Konto, Liste der Sachbearbeitung, Demo-Datum).

**Automatisch angestoßen** werden Fragebögen nur für Personen ohne Online-Konto. Die anderen bekommen die Anfrage ins Postfach.
- Jährliche Bestandsprüfung der Familienversicherung (`familie/Familienfristen.java`)
- Jährliche Einkommensanfrage für freiwillig Versicherte (`versicherung/FreiwilligeVersicherung.java`)

Pro Person und Fragebogen ist nur ein Brief gleichzeitig unterwegs (HTTP 409).

## VitaSale (Vertrieb)

Internes Vertriebswerkzeug für Mitarbeitende mit den Rollen `VERTRIEB` (Innendienst), `AUSSENDIENST` und `VERTRIEBSLEITUNG`.
Alle drei melden sich immer mit zweitem Faktor an. `/api/vertrieb/**` ist nur für diese Rollen erreichbar, alle anderen erhalten 403.
Die Fachregeln stehen ohne Datenbank in `vertrieb/Leadregeln.java`, die Abläufe in `vertrieb/Vertriebstrichter.java`.

- **Sichtbarkeit:** Die Leitung sieht alle Leads. Der Vertrieb sieht die eigenen, der Außendienst die eigenen und alle seiner Gebiete
  (Gebiet aus der ersten Ziffer der PLZ: 0–1 Ost, 2–3 Nord, 4–5 West, 6–9 Süd). Fremde Leads antworten mit 404.
- **Pipeline:** Neu → Kontaktiert → Qualifiziert → Antrag läuft → Gewonnen | Verloren (mit Grund). Von Hand geht nur ein Schritt vorwärts oder
  „Verloren“. „Antrag läuft“ entsteht über den verknüpften Mitgliedsantrag, „Gewonnen“ automatisch, sobald die Mitgliedschaft
  begonnen hat. Ein abgelehnter oder zurückgezogener Antrag macht den Lead „Verloren“. Jede Änderung steht in der Historie (`lead_ereignis`).
- **Einwilligung:** Kontakt, Statuswechsel nach „Kontaktiert“ und Einladung sind nur mit dokumentierter Werbeeinwilligung (Datum und
  Nachweis) oder einer Rechtsgrundlage (eigene Anfrage, gestellter Antrag) möglich. Sonst antwortet das Backend mit 409
  `KONTAKT_NICHT_ZULAESSIG` (Feld `einwilligung`) und protokolliert den Versuch.
- **Dubletten:** Gleiche E-Mail, gleiche Telefonnummer oder gleicher Name mit gleichem Geburtsdatum → 409 `DUBLETTE`.
  Gleicher Name mit gleicher PLZ → 409 `DUBLETTE_MOEGLICH`; mit `dubletteBestaetigt: true` wird trotzdem angelegt.
- **Web-Lead:** Ein Mitgliedsantrag über „Mitglied werden“ meldet `antraege.MitgliedsantragEingegangen`. Das Modul löst daraufhin die
  Einladung ein, verknüpft einen offenen Lead derselben Person oder legt einen Lead mit Quelle „Website“ an.
- **Einladung:** Für einen qualifizierten Lead schickt `POST /api/vertrieb/leads/{id}/antrag` mit `{"einladen": true}` eine E-Mail mit
  `/mitglied-werden?einladung=<token>`. `GET /api/oeffentlich/einladung/{token}` liefert die Vorbelegung. Das Token geht beim
  Einreichen mit und verfällt danach.
- **Ohne Timer:** Wiedervorlagen (Fristen-Ampel), Ergebnisse verknüpfter Anträge und der Beginn der Mitgliedschaft werden bei Anfragen
  (`zugang.AnfrageZugelassen`, gedrosselt) sowie im Zeitraffer und bei Demo-Zeit nachgeholt.

| Methode und Pfad | Zweck |
|---|---|
| `GET /api/vertrieb/kataloge` | Status, Quellen, Kanäle, Gebiete, Verlustgründe, Mitarbeitende, eigene Rolle, heutiges Datum |
| `GET /api/vertrieb/leads` | sichtbare Leads; Filter `status` (kommagetrennt), `quelle`, `zustaendig` (`ohne`), `gebiet`, `von`, `bis`, `einwilligung`, `suche` |
| `GET /api/vertrieb/leads/{id}` | Lead mit Historie, Ampel und `kontaktErlaubt` |
| `POST /api/vertrieb/leads`, `PUT …/{id}` | anlegen (mit Dublettenprüfung) bzw. Angaben ändern |
| `POST …/{id}/status`, `…/kontakte`, `…/notizen`, `PUT …/{id}/wiedervorlage` | Pipeline, Kontakt, Notiz, Wiedervorlage |
| `POST …/{id}/antrag` | `{"vorgangsnummer": …}` verknüpfen oder `{"einladen": true}` |
| `GET /api/vertrieb/cockpit` | Kennzahlen über die sichtbaren Leads |

Die Startdaten (`startdaten/vertrieb.json`) enthalten fünf Mitarbeitende: drei im Vertrieb, eine Person im Außendienst und die Leitung (Zugänge siehe Frontend-README).
Dazu kommen 26 Leads, darunter ein Web-Lead, ein Lead ohne Einwilligung und einer, der niemandem zugeordnet ist.

### Partnermanagement

Partner (Unternehmen, Vertriebspartner, Vermittler, Werber, Onlinepartner, Kooperationen, Verbände) und ihre Vermittler.
Zugang haben `PARTNERBETREUER`, `COMPLIANCE` und `VERTRIEBSLEITUNG`. `AUDITOR` liest nur das Protokoll. Alle anderen erhalten 403.
Gesundheits- und Leistungsdaten kommen nicht vor; von Vermittlungen sind nur Lead-Nummer, Status und Datum sichtbar, die IBAN nur maskiert.
Regeln in `vertrieb/Partnerregeln.java`, Abläufe in `vertrieb/Partnerverwaltung.java`.

- **Partnertypen** (`partnertyp`) sind konfigurierbar: Pflichtnachweise für Partner und Vermittler, Vergütung möglich (nur dann
  Bankdaten), Vertragspflicht, Rechtsformpflicht, höchstens n Vermittler.
- **Lebenszyklus** für Partner und Vermittler: Interessent → Registrierung begonnen → Registrierung vollständig (Pflichtangaben) →
  Prüfung ausstehend → Freigegeben → Aktiv; dazu Gesperrt, Vertragsbeendigung, Inaktiv. Jeder Wechsel steht mit Person, Zeit und
  Grund im Protokoll.
- **Freigabe:** Compliance oder Leitung schließt die Prüfung ab. Freigeben darf nur eine andere Person (Vier-Augen-Prinzip), und erst,
  wenn die Pflichtnachweise vorliegen und nicht abgelaufen sind. Bei Vertragspflicht braucht es außerdem einen freigegebenen Vertrag.
  Vermittler werden erst nach ihrem Partner freigegeben. Vertragsversionen gibt ebenfalls eine zweite Person frei.
- **Vermittlung:** Ein Lead mit `vermittlerId` (Quelle Vermittler, optional bei Empfehlung) wird nur angenommen, wenn Partner und
  Vermittler freigegeben oder aktiv sind, der Berechtigungszeitraum läuft und die Nachweise des Vermittlers gültig sind. Sonst kommt 409
  `VERMITTLUNG_NICHT_ZULAESSIG` (Feld `vermittlerId`) mit Begründung, und der Versuch steht im Protokoll.
- **Ohne Timer** (mit dem Vertriebstrichter): Freigegebene werden aktiv, sobald der Vertrag begonnen hat. 30 Tage vor Vertragsende
  entsteht eine Aufgabe für die Betreuung. Ein abgelaufener oder gekündigter Vertrag führt zur Vertragsbeendigung. Vermittler folgen dem
  Berechtigungszeitraum und ihrem Partner.
- **Protokoll** (`partner_protokoll`): nur anhängen, ein Trigger verhindert Änderung und Löschung. Jeder Eintrag enthält den SHA-256-Hash
  seines Vorgängers. `GET /api/vertrieb/protokoll/pruefung` rechnet die Kette nach.

| Methode und Pfad | Zweck |
|---|---|
| `GET /api/vertrieb/partner/kataloge` | Status, Aktionen, Nachweise, Kategorien, Partnertypen, Partnerbetreuung, eigene Rolle |
| `GET /api/vertrieb/partner` | sichtbare Partner; Filter `typ`, `status`, `region`, `betreuer`, `ablaufTage`, `suche` |
| `GET /api/vertrieb/partner/dashboard` | Kennzahlen, ausstehende Freigaben, Vertragsabläufe, gesperrte Partner, fällige Aufgaben |
| `POST /api/vertrieb/partner`, `GET`/`PUT …/{id}` | anlegen, Detail (mit Vermittlern, Verträgen, Betreuung, Bewertung, Historie), ändern |
| `POST …/{id}/status` | Lebenszyklus: `aktion` (z. B. `PRUEFEN` mit `ergebnis`, `FREIGEBEN`, `SPERREN` mit `grund`) |
| `POST …/{id}/nachweise`, `…/vertraege`, `…/vertraege/{v}`, `…/betreuung`, `…/betreuung/{nr}/erledigt` | Nachweise, Vertragsversionen (einreichen, freigeben, ablehnen, kündigen), Betreuung |
| `POST …/{id}/vermittler`, `GET`/`PUT /api/vertrieb/vermittler/{id}`, `POST …/status`, `…/nachweise` | Vermittler |
| `GET /api/vertrieb/vermittlerauswahl` | Vermittler mit Zulässigkeit, für das Lead-Formular (Vertriebsrollen) |
| `GET`/`POST /api/vertrieb/partnertypen`, `PUT …/{schluessel}` | Partnertypen lesen bzw. pflegen (Compliance, Leitung) |
| `GET /api/vertrieb/protokoll`, `…/pruefung` | Revisionsprotokoll (Filter `partner`, `objekt`, `aktion`, `von`, `bis`) und Prüfung der Kette |

Die Startdaten (`startdaten/partnerzugaenge.json`, `startdaten/partner.json`) enthalten zwei Personen in der Partnerbetreuung, zwei in der
Compliance und eine in der Revision, außerdem 11 Partner aller Typen und Status mit 15 Vermittlern. Darunter sind ein gesperrter Partner,
ein Vertrag, der in zehn Tagen endet, ein Vermittler ohne Schulungsnachweis und ein geprüfter Onlinepartner, der auf die zweite Freigabe wartet.

### Vergütung

Vergütung von Vermittlungen nach § 4a Abs. 4 Nr. 4 SGB V. Zugang haben `ABRECHNUNG`, `COMPLIANCE` und `VERTRIEBSLEITUNG`; die
Partnerbetreuung liest nur die Vergütung ihrer sichtbaren Partner. Regeln in `vertrieb/Verguetungsregeln.java`, Abläufe in
`vertrieb/Verguetung.java`, Tabellen `verguetungsmodell`, `vermittlung`, `verguetungsbuchung`, `abrechnung`, `verguetung_einstellung` (V23).
Beträge in Cent.

- **Vermittlung:** Jeder Lead mit Vermittler-ID erhält genau eine Vermittlung mit dem Stand zum Übermittlungszeitpunkt. Danach ändert
  nur die Compliance die Zuordnung (mit Grund, einmal); Mehrfachmeldungen und bestehende Interessentenbeziehungen gehen in die Klärung.
- **Höchstbeträge:** gewerbliche Vermittler höchstens 3 %, Laienwerber höchstens 0,7 % (auf durch 5 teilbare Euro aufgerundet) der
  monatlichen Bezugsgröße des Jahres (`Grenzwerte.bezugsgroesse()`). Gewerbliche brauchen den Nachweis der Erlaubnis nach § 34d GewO.
- **Modelle:** je Partnertyp ein Festbetrag mit Haftungszeit und Abrechnungsweg; wirksam erst nach Freigabe durch eine andere Person der
  Compliance.
- **Ablauf:** Mitgliedschaft begonnen → vergütungsfähig (oder Mängel) → geprüft → freigegeben (zweite Person) → am Ersten des
  Folgemonats Abrechnung je Partner → Rechnung prüfen oder Gutschrift → Zahlung freigeben (zweite Person, Bankverbindung freigegeben) →
  bezahlt. Endet die Mitgliedschaft in der Haftungszeit, wird storniert und Abgerechnetes zurückgefordert. Alles ohne Timer beim Nachholen.
- **Protokoll:** jeder Schritt im Revisionsprotokoll des Partnermanagements.

| Methode und Pfad | Zweck |
|---|---|
| `GET /api/vertrieb/verguetung/kataloge` | Status, Buchungsarten, Abrechnungswege, Klassen, eigene Rolle |
| `GET /api/vertrieb/verguetung/vermittlungen`, `…/{id}` | Vermittlungen (Filter `status`, `partner`, `suche`), Detail mit Grundlage, Buchungen, Verlauf |
| `POST …/vermittlungen/{id}/aktion`, `…/zuordnung`, `…/bewerten` | Prüfen, Freigeben, Zurückweisen, Stornieren; Zuordnung klären; neu bewerten |
| `GET …/regelwerk`, `POST …/modelle`, `POST …/modelle/{id}/entscheidung` | Grenzen und Modelle; Modellantrag; Freigeben, Ablehnen, Zurückziehen |
| `GET …/buchungen`, `POST …/korrekturen`, `POST …/korrekturen/{nr}/entscheidung` | Buchungen; Korrekturbuchung beantragen und entscheiden |
| `GET …/abrechnungen`, `…/{id}`, `POST …/abrechnungen/{id}/schritt` | Abrechnungen; Rechnung, Gutschrift, Prüfen, Zurückweisen, Zahlung freigeben, Bezahlt |
| `GET …/bankfreigaben`, `POST …/bankfreigaben/{partnerId}` | geänderte Bankverbindungen freigeben |
| `GET …/export?periode=JJJJ-MM` | CSV für die Finanzbuchhaltung |
| `GET`/`POST …/kontrollen`, `PUT …/werbebudget` | Auffälligkeiten, Kennzahlen, Werbebudget; Prüfung dokumentieren; Mitgliederzahl |
| `GET /api/vertrieb/partner/{id}/verguetung` | Vermittlungen und Abrechnungen eines Partners |

Die Startdaten (`startdaten/verguetung.json`, `startdaten/verguetungszugaenge.json`) enthalten zwei Personen in der Abrechnung, fünf
freigegebene Modelle, einen offenen Modellantrag und vier Vermittlungen.

### Partnerportal

Externes Portal für Vertriebspartner (Pflichtenheft Abschnitt 15). Zwei Rollen: `EXTERNER_PARTNER` (Unternehmenskonto, sieht alles
seines Partners) und `EXTERNER_VERMITTLER` (sieht nur eigene Vermittlungen, Positionen und Nachrichten). Externe Konten erreichen nur
Endpunkte, die ihre Rolle ausdrücklich nennen (`@NurRolle`); ohne eingerichtete Authenticator-App nur die Einrichtung (403
`ZWEI_FAKTOR_EINRICHTEN`). Konten in `vertrieb/Portalkonten.java`, Fachlichkeit in `vertrieb/Partnerportal.java`, Tabellen
`portal_token` (V24), `portal_dokument`, `portal_kenntnisnahme`, `portal_nachricht`, `portal_benachrichtigung` (V25).

- **Zugang:** Registrierung legt Konto und Partner (Status „Registrierung begonnen“) an, Bestätigungslink 7 Tage, Einladungen 14 Tage,
  „Passwort vergessen“ 24 Stunden; immer dieselbe Antwort, ob die Adresse bekannt ist oder nicht. Vermittlungen erst nach Freigabe
  durch die Partnerbetreuung; das Portal reicht die Registrierung nur ein.
- **Übermittlung:** nur Name und Kontaktdaten, nur mit dokumentierter Einwilligung (Fassung PP-2026-12, höchstens 12 Monate alt,
  schriftlich mit Datei); danach informiert die VitaPlus die Person per E-Mail (Art. 14 DSGVO). Es entsteht ein Lead mit Quelle
  „Vermittler“ und die feste Vermittlung; Dubletten und bestehende Mitgliedschaften meldet das Portal nicht zurück.
- **Sicht:** Stufen und Vergütungsstand statt Antrags- oder Versichertendaten; Abrechnungen mit Beleg (PDF) und Rechnungsupload in die
  bestehende Rechnungsprüfung.
- **Kommunikation:** Nachrichten mit Anhängen, Dokumentbibliothek mit Kenntnisnahme, Benachrichtigungen im Portal; E-Mails
  enthalten nur den Hinweis auf eine Neuigkeit.
- **Gesperrter Partner:** Anmeldung und Lesen bleiben möglich, Schreiben endet mit 409 `GESPERRT`.
- **Protokoll:** jede schreibende Portalhandlung im Revisionsprotokoll des Partnermanagements.

| Methode und Pfad | Zweck |
|---|---|
| `POST /api/portal/registrierung`, `…/aktivieren`, `GET`/`POST …/einladung`, `POST …/passwort/vergessen`, `…/passwort/neu` | öffentlicher Zugang |
| `GET /api/portal/ich`, `/start`, `PUT …/konto/passwort` | eigenes Konto, Übersicht |
| `GET …/konten`, `POST …/vermittler/{id}/einladung`, `POST …/konten/{id}/sperre` | Zugänge der Vermittler (Unternehmen) |
| `GET`/`POST …/vermittlungen`, `GET …/vermittlungen/formular`, `GET`/`PUT …/vermittlungen/{id}`, `POST …/{id}/nachweise` | Vermittlungen übermitteln, ansehen, korrigieren |
| `GET …/abrechnungen`, `…/{id}`, `…/{id}/beleg`, `POST …/{id}/rechnung` | Abrechnungen, Beleg, Rechnung |
| `GET`/`PUT …/stammdaten`, `POST …/nachweise`, `…/vermittler`, `…/vermittler/{id}/nachweise`, `…/registrierung/einreichen` | Unternehmen |
| `GET …/dokumente`, `…/{id}/inhalt`, `POST …/{id}/kenntnisnahme` | Dokumente |
| `GET`/`POST …/nachrichten`, `GET …/{id}`, `POST …/{id}/antwort`, `GET …/benachrichtigungen` | Kommunikation |
| `/api/vertrieb/portalnachrichten/**`, `/api/vertrieb/portaldokumente/**`, `/api/vertrieb/partner/{id}/portalkonten`, `…/portalnachrichten` | Gegenstücke in VitaSale |

Die Startdaten (`startdaten/portalzugaenge.json`, `startdaten/portal.json`) enthalten vier Portalzugänge (Unternehmen und Vermittler
von P-1001, eine Einzelvermittlerin, ein gesperrter Partner), fünf Dokumente und zwei Nachrichten (Zugänge siehe Frontend-README).

### Kundenservice (Versichertenübersicht 360°)

Modul `kundenservice` (Pflichtenheft Abschnitt 3): führt vorhandene Daten über die öffentlichen Klassen der Fachmodule zusammen und
legt keine neuen Fachdaten an. Eigene Tabellen (V26): `kundenhinweis` (interne Hinweise mit Wiedervorlage), `kundenabgleich` (letzter
Stand aus dem Bestand je Kunde), `kundenservice_einstellung`. Rollen `KUNDENBERATER` und `SERVICECENTER` (VitaSale, Authenticator-App).

- **Kunden-ID:** `K-<Versichertennummer>` für Versicherte (mit oder ohne Online-Konto, auch Familienversicherte), `I-<Lead>` für Interessenten.
- **Suche** nur nach zulässigen Merkmalen: Name ab 3 Zeichen (optional Geburtsdatum), Versichertennummer/Kunden-ID, E-Mail, Telefon ab 6
  Ziffern; höchstens 25 Treffer ohne Kontaktdaten.
- **Rechte** (`kundenservice/Kundenregeln.java`): Das Servicecenter sieht keine Angaben mit Leistungs- oder Gesundheitsbezug
  (Sozialgeheimnis, § 35 SGB I); die Kundenberatung sieht alles. Alle anderen Rollen erhalten 403.
- **Bestand:** Stammdaten und Versicherungsstatus (`versicherung.Versicherungsstatus`, dieselbe Logik wie `/api/versicherung`) werden
  live gelesen und als Abgleich gespeichert. Ist der Bestand nicht erreichbar (Demo-Schalter), liefert die Übersicht den letzten
  Abgleich mit `bestand.aktuell=false` und sperrt Änderungen (503 `BESTAND_NICHT_ERREICHBAR`).
- **Änderungen:** Telefon, Mobil, Sprache, Kontaktwege (Anlass Pflicht) landen in der Änderungshistorie der Person, bei Telefonnummern
  zusätzlich als Postfach-Nachricht; Widerruf nur für Werbe-Einwilligungen. Jeder Aufruf, jede Änderung und jeder Hinweis steht im
  Revisionsprotokoll von VitaSale (Objekt `KUNDE`, Hash-Kette).

| Methode und Pfad | Zweck |
|---|---|
| `GET /api/kundenservice/kunden?q=…&geburtsdatum=…` | Suche |
| `GET /api/kundenservice/kunden/{kundenId}` | Versichertenübersicht |
| `PUT …/kunden/{kundenId}/kontakt` | Kontaktdaten und Kontaktwege ändern |
| `POST …/kunden/{kundenId}/einwilligungen/{code}/widerruf` | Widerruf erfassen |
| `POST …/kunden/{kundenId}/hinweise`, `…/hinweise/{id}/erledigt` | interne Hinweise, Wiedervorlage erledigen |
| `GET /api/kundenservice/wiedervorlagen`, `…/mitarbeitende` | eigene Wiedervorlagen, mögliche Zuständige |
| `GET`/`PUT /api/kundenservice/demo/bestand` | Demo: Bestandssystem erreichbar oder nicht |

Die Startdaten (`startdaten/kundenservicezugaenge.json`, `startdaten/kundenservice.json`) enthalten zwei Personen in der Kundenberatung,
eine im Servicecenter und drei Hinweise (Zugänge siehe Frontend-README).

### Kundenservice: Kontaktcenter (Omnichannel)

Pflichtenheft Abschnitt 4, ebenfalls im Modul `kundenservice` (`Kontaktcenter.java`, Regeln in `Kontaktregeln.java`). Eigene Tabellen
(V27): `kundenkontakt` (Kontakte aller Kanäle mit Zuordnung, Notizen, Verlauf, Anrufdaten) und `rueckruf`.

- **Kanäle:** Telefon, E-Mail, Website, Live-Chat, Chatbot, App, Brief, digitaler Posteingang, Video, Geschäftsstelle. Das Anliegen
  wird aus Betreff und Text erkannt, wenn es nicht angegeben ist.
- **Zuordnung:** automatisch, wenn E-Mail, Telefonnummer oder Versichertennummer genau eine Person treffen (eine genannte
  Vorgangsnummer der Person wird mit verknüpft), sonst von Hand; Vorgänge nur, wenn sie offen sind.
- **Doppelte Anliegen:** offene Kontakte derselben Person zum selben Vorgang oder mit demselben Anliegen innerhalb von 14 Tagen;
  verknüpfen oder verwerfen.
- **Bearbeitung:** Notizen, Weiterleitung an Fachabteilungen (mit Vorschlag), Status, Eingangsbestätigung (nur schriftlich, einmal),
  Nachrichten mit Vorlagen über Postfach, E-Mail, Brief oder SMS (bestehender Versand); jeder Schritt im Verlauf und im
  Revisionsprotokoll (Objekte `KONTAKT`, `RUECKRUF`).
- **Telefonie (simuliert):** Warteschlangen mit Annahme, Identifikation über Geburtsdatum und PLZ oder Versichertennummer (nach drei
  Fehlversuchen gesperrt), Weiterleitung, Gesprächsende mit Notiz; Kennzahlen mit Servicelevel (angenommen in 20 s). Keine
  Aufzeichnung. Anrufe und Beispiel-Eingänge nur im Demo-Betrieb (`demo/anruf`, `demo/eingang`).
- **Rückrufe:** an Werktagen 08–18 Uhr, höchstens 30 Tage voraus; nach drei erfolglosen Versuchen beendet, mit Nachricht ins Postfach.
- **Termine:** `gesundheit/Beratungstermine.java` (öffentlich) belegt dieselben Zeiten wie die Terminbuchung im Portal; die
  Geschäftsstelle zählt nur bei Terminen vor Ort.
- **Servicecenter:** sieht Kontakte mit Leistungsbezug nur maskiert, nimmt keine Anrufe der Leistungsschlange an und sieht keine
  Rückrufe mit Leistungsbezug.

| Methode und Pfad (`/api/kundenservice`) | Zweck |
|---|---|
| `GET kataloge` | Kanäle, Anliegen, Abteilungen, Warteschlangen, Vorlagen, Grenzwerte |
| `GET kontakte?status&kanal&q`, `POST kontakte`, `GET kontakte/{id}` | Eingangskorb, erfassen, Detail |
| `POST kontakte/{id}/zuordnung`, `PUT …/anliegen`, `POST …/notizen` | Person/Vorgang, Anliegen, Notiz |
| `POST kontakte/{id}/weiterleitung`, `…/status`, `…/verknuepfung`, `…/kein-doppel`, `…/eingangsbestaetigung` | Bearbeitung |
| `GET telefonie`, `POST telefonie/annehmen`, `POST kontakte/{id}/identifizierung`, `…/ende` | Telefonie |
| `GET kunden/{id}/vorlagen/{code}`, `POST kunden/{id}/nachrichten` | Vorlage füllen, Nachricht senden |
| `GET rueckrufe?alle`, `POST kunden/{id}/rueckrufe`, `POST rueckrufe/{id}/versuch` | Rückrufe |
| `GET termine/tage`, `GET termine/slots`, `POST kunden/{id}/termine` | Beratungstermin für die Person |
| `GET statistik?tage` | Kennzahlen 1/7/30 Tage |
| `POST demo/anruf`, `POST demo/eingang` | Demo: Anruf bzw. Eingang simulieren |

### Kundenservice: Vorgangs- und Fallmanagement

Pflichtenheft Abschnitt 5, im Modul `kundenservice` (`Vorgangsmanagement.java`, Regeln in `Vorgangsregeln.java`). Eigene
CRM-Vorgänge (Tabelle `servicevorgang`, V28, Nummer `VG-<Jahr>-<laufende Nummer>`), getrennt von den Portal-Anträgen (`vorgang`):
Ein CRM-Vorgang kann auf einen Antrag verweisen und zeigt dessen Status an; über die Leistung entscheidet weiter die Sachbearbeitung.
Kontakte aus dem Kontaktcenter werden CRM-Vorgängen zugeordnet. Vorgangsarten, Workflows und Eskalationsregeln liegen in den Tabellen
`vorgangsart`, `vorgangsworkflow` und `eskalationsregel` und werden von der CRM-Administration gepflegt.

- **Rollen:** `KUNDENBERATER` (alle Vorgänge), `SERVICECENTER` (nur ohne Leistungsbezug), `TEAMLEITER` (zusätzlich Fristen
  ändern, Eskalationen übernehmen), `CRM_ADMINISTRATOR` (nur Konfiguration, keine Vorgänge).
- **Workflows:** 3–12 Schritte, erster Schritt Eingang, letzter Abschluss; optionale Schritte dürfen übersprungen werden, zurück nur
  mit Begründung; Schritte vom Typ „Wartet“ halten die Frist an. Schritte mit offenen Vorgängen lassen sich nicht entfernen.
- **Fristen:** interne Servicefristen in Arbeitstagen (bundeseinheitliche Feiertage), je Vorgangsart, nach Priorität verkürzt oder
  verlängert. Gesetzliche Entscheidungsfristen (§ 13 Abs. 3a SGB V, § 14 SGB IX) überwacht das Fachsystem.
- **Eskalation:** Regeln mit Bedingung (Frist läuft ab, Frist überschritten, nicht zugewiesen, ohne Bearbeitung), Stufe 0–2, optional
  Vorgangsarten, Mindestpriorität und Erhöhung der Priorität; ohne Zeitgeber bei jeder Abfrage ausgewertet, je Regel und Vorgang
  einmal (nach Wiedereröffnung erneut).
- **Nachvollziehbarkeit:** jeder Schritt im Verlauf des Vorgangs und im Revisionsprotokoll (Objekte `VORGANG`,
  `VORGANGSKONFIGURATION`).

| Methode und Pfad (`/api/kundenservice/vorgaenge`) | Zweck |
|---|---|
| `GET kataloge` | Arten, Workflows, Prioritäten, Abteilungen, Mitarbeitende, Rechte, Grenzwerte |
| `GET ?ansicht&art&prioritaet&abteilung&bearbeiterId&q`, `POST`, `GET {id}` | Arbeitskorb, anlegen, Detail |
| `POST {id}/schritt`, `…/zustaendigkeit`, `…/prioritaet`, `…/frist` (Teamleitung) | Workflow und Zuständigkeit |
| `POST {id}/aufgaben`, `…/aufgaben/{aufgabeId}/erledigt`, `…/kommentare`, `PUT …/wiedervorlage` | Aufgaben, Kommentare, Wiedervorlage |
| `POST {id}/dokumente`, `…/dokumente/entfernen`, `PUT …/fachvorgang` | Dokumente, Antrag im Fachsystem |
| `POST {id}/abschluss`, `…/wiedereroeffnung`, `…/eskalation/quittung` (Teamleitung) | Abschluss, Wiedereröffnung, Eskalation |
| `GET konfiguration`, `PUT konfiguration/arten/{code}`, `PUT konfiguration/workflows/{code}`, `POST`/`PUT`/`DELETE konfiguration/regeln…` | CRM-Administration |

Die Startdaten (`startdaten/vorgangszugaenge.json`, `startdaten/vorgangsmanagement.json`) enthalten die Teamleitung, die
CRM-Administration, 13 Vorgangsarten, drei Workflows, fünf Eskalationsregeln und acht Beispielvorgänge.

### Kundenservice: Wissensmanagement

Pflichtenheft Abschnitt 9, im Modul `kundenservice` (`Wissensmanagement.java`, Regeln in `Wissensregeln.java`). Wissensartikel
liegen als JSON-Dokumente in der Tabelle `wissensartikel` (V29, Nummer `WA-<laufende Nummer>`); jeder Artikel hat Fassungen mit
Gültigkeitszeitraum, Freigabe und Verlauf.

- **Arten:** Leistung, Prozess, Leitfaden (Gesprächsleitfäden), Arbeitsanweisung, FAQ, Rechtliche Grundlage (Fundstelle Pflicht),
  Zuständigkeit.
- **Rollen:** lesen alle internen VitaSale-Rollen außer der Revision (`AUDITOR`); eine Fassung kann auf Zielrollen und
  Bundesländer beschränkt werden und regionale Hinweise je Bundesland tragen (wer dort arbeitet, sieht sie oben). Pflegen dürfen
  `WISSENSREDAKTION` (neu) und `TEAMLEITER`.
- **Fassungen:** Entwurf (unvollständig speicherbar) → zur Freigabe (vollständig geprüft, gültig frühestens ab heute, ab Fassung 2
  mit Änderungsgrund) → freigegeben durch eine **zweite Person** (wer bearbeitet oder eingereicht hat, gibt nicht frei; sonst 409
  `VIER_AUGEN`) oder mit Begründung zurück an den Entwurf. Bei der Freigabe endet die bisherige Fassung am Vortag (oder gilt als
  ersetzt, wenn sie nicht früher beginnt). Maßgeblich ist die heute gültige Fassung, sonst die angekündigte, sonst die abgelaufene;
  ältere Fassungen bleiben lesbar (`?version=`).
- **Veraltet:** Überprüfung je Artikel nach Intervall (1–36 Monate, Standard 12; die Freigabe zählt als Überprüfung), Meldungen
  von Mitarbeitenden (je Person eine offene), abgelaufene Gültigkeit. Die Redaktion hat Arbeitslisten für Entwürfe, Freigaben,
  fällige Überprüfungen, Meldungen und zurückgezogene Artikel.
- **Suche:** alle Begriffe müssen vorkommen (Umlaute ausgeschrieben); Titel zählt mehr als Schlagwort, Fundstelle und Inhalt.
  Vorgänge (Vorgangsart) und Kontakte (Anliegen) schlagen passende gültige Artikel vor.
- **Nachvollziehbarkeit:** Verlauf je Artikel und Revisionsprotokoll (Objekt `WISSENSARTIKEL`).

| Methode und Pfad (`/api/wissen`) | Zweck |
|---|---|
| `GET kataloge`, `GET ?q&art&region&ansicht`, `GET passend?vorgangsart&anliegen`, `GET {id}?version` | Lesen und Suchen |
| `POST {id}/meldungen` | Artikel als veraltet melden (alle Lesenden) |
| `POST`, `POST {id}/fassungen`, `PUT {id}/entwurf`, `DELETE {id}/entwurf` | Artikel und Fassungen anlegen, Entwurf bearbeiten oder verwerfen |
| `POST {id}/einreichung`, `…/freigabe`, `…/rueckgabe` | Freigabeprozess |
| `POST {id}/pruefung`, `…/zurueckziehen`, `…/reaktivieren`, `…/meldungen/{meldung}/erledigt` | Pflege |

Die Startdaten (`startdaten/wissenszugaenge.json`, `startdaten/wissen.json`) enthalten die Wissensredaktion (Jana Köhler) und 13
Artikel, darunter Kinderkrankengeld mit dem Wechsel der Anspruchstage zum 1. Januar 2027, einen abgelaufenen, einen zur Überprüfung
fälligen, einen gemeldeten, einen regionalen und einen eingereichten Artikel.

### Kundenservice: Servicecenter und Mitarbeiterverwaltung

Pflichtenheft Abschnitt 6 (Modul 4), im Modul `kundenservice` (`Servicecenter.java`, Regeln in `Servicecenterregeln.java`). Tabellen
(V30): `serviceteam`, `mitarbeiterprofil`, `servicekennzahl` (Tageswerte), `gespraechsbewertung`. Das Pflichtenheft nennt keine
Abnahmekriterien; die eigenen stehen im Prüfrepo.

- **Teams und Profile:** Teams mit Servicecenter-Standort (Berlin, Leipzig, München), Abteilung und Teamleitung; Profile mit Team,
  Skills (Warteschlangen; ohne Leistungsbezug keine Leistungsschlange), Sprachen, Durchwahl und Anwesenheit. Teams, Teamzuordnung und
  Service-Level-Ziele pflegt die CRM-Administration, Skills/Sprachen/Durchwahl auch die eigene Teamleitung. Rollen werden nur angezeigt.
- **Anwesenheit:** Verfügbar, Nacharbeit, Pause, Besprechung/Schulung, Abwesend; Anrufe nimmt nur an, wer verfügbar ist oder in der
  Nacharbeit (sonst 409 `NICHT_VERFUEGBAR`).
- **Telefonat:** Gesprächsleitfäden aus dem Wissensmanagement (freigegebene Leitfäden zum Anliegen oder ohne Bezug), Schritte
  abhakbar; beim Beenden Lösungsart (im Gespräch gelöst, Vorgang, Rückruf, weitergeleitet, ohne Lösung) – Grundlage der
  Erstlösungsquote. „Im Gespräch gelöst“ nur mit dem Ergebnis „Erledigt“.
- **Service-Dashboard:** eingehende und bearbeitete Kontakte, Ø Bearbeitungs- und Wartezeit, offene und überfällige Vorgänge,
  Erstlösungs- und Wiederkontaktquote (erneuter Kontakt derselben Person binnen N Tagen), Service-Level (angenommen binnen N Sekunden)
  gegen das Ziel; heute, 7, 30 oder 90 Tage; Livestand je Warteschlange; Teamwerte erst ab drei Mitgliedern. Vergangene Tage werden
  beim ersten Abruf aus den Kontakten festgeschrieben, Tageswerte älter als 90 Tage gelöscht.
- **Persönliche Kennzahlen (eng begrenzt, Dienstvereinbarung, § 26 BDSG):** nur die Person selbst und ihre eigene Teamleitung, keine
  Rangliste, erst ab 20 Kontakten, höchstens die letzten 90 Tage; jeder Abruf durch die Teamleitung wird protokolliert.
- **Stichproben-Coaching:** Die Teamleitung bewertet Kontakte ihres Teams aus den letzten 30 Tagen (nicht eigene, je Kontakt einmal)
  nach sechs Kriterien (1–4 oder nicht beurteilbar). Die Person sieht jede Bewertung und nimmt einmal Stellung. Keine Aufzeichnung;
  Löschung nach 12 Monaten.
- **Aufgabenverteilung:** Arbeitsvorrat je Teammitglied und nicht zugewiesene Vorgänge mit Vorschlag (anwesend, passend berechtigt,
  geringster Vorrat); zugewiesen wird über `/api/kundenservice/vorgaenge/{id}/zustaendigkeit`.
- **Nachvollziehbarkeit:** Revisionsprotokoll (Objekt `SERVICECENTER`).

| Methode und Pfad (`/api/servicecenter`) | Zweck | Rollen |
|---|---|---|
| `GET`, `GET dashboard?zeitraum`, `GET personal` | Übersicht, Dashboard, Teams und Mitarbeitende | KB, SC, TL, CRM-Admin |
| `POST teams`, `PUT teams/{id}`, `PUT ziele` | Teams, Service-Level-Ziele | CRM-Admin |
| `PUT mitarbeitende/{id}` | Profil (Team nur CRM-Admin) | TL (eigenes Team), CRM-Admin |
| `PUT anwesenheit`, `GET leitfaeden?anliegen`, `GET auswertung?mitarbeiter&von&bis` | Status, Leitfäden, persönliche Kennzahlen | KB, SC, TL |
| `GET aufgabenverteilung`, `GET stichprobe`, `POST bewertungen` | Teamsteuerung und Coaching | TL |
| `GET bewertungen`, `POST bewertungen/{id}/kenntnisnahme` | eigene Bewertungen, Stellungnahme | KB, SC, TL |

Die Startdaten (`startdaten/servicecenter.json`) enthalten zwei Teams, die Profile von Lisa Hoffmann, Deniz Yildiz, Mona Fischer und
Thomas Reuter, zwei Bewertungen und erzeugen einen reproduzierbaren Verlauf der letzten 89 Arbeitstage (Tageswerte).

### Kundenservice: Beschwerdemanagement

Pflichtenheft Abschnitt 8 (Modul 6), im Modul `kundenservice` (`Beschwerdemanagement.java`, `Befragungen.java`, Regeln in
`Beschwerderegeln.java`). Beschwerden sind Vorgänge der Art `BESCHWERDE` (Modul 3) mit dem Zusatzobjekt `beschwerde`; damit hat
jede Beschwerde Nummer, Verantwortliche/n und Status (Abnahmekriterium 8.2). Migration V31: Rolle `BESCHWERDEMANAGEMENT`, Tabelle
`zufriedenheitsbefragung`.

- **Rolle Beschwerdemanagement:** sieht und legt nur Beschwerden an (sonst 403 `NUR_BESCHWERDEN`), keine 360°-Sicht und keine
  Kontakte – die Person prüft es über `GET personen/{kundenId}`; darf bei Beschwerden Fristen ändern und Eskalationen übernehmen.
  Zuweisbar ist es nur bei Beschwerden (`nurBeschwerden` in den Katalogen).
- **Erfassung:** Kategorie, Eingangskanal (aus dem Kontakt übernommen), Aufsichtsbeschwerde; Wiederholung = frühere Beschwerde
  derselben Person in 12 Monaten. Aufsicht oder Wiederholung heben die Priorität auf mindestens Hoch. Eingangsbestätigung binnen zwei
  Arbeitstagen (Postfach versendet, Telefon/Brief/E-Mail werden dokumentiert, einmal).
- **Abschluss** erst mit Kategorie, Ursache, Ergebnis und Lösung (409 `BESCHWERDE_UNVOLLSTAENDIG`); danach Einladung zur
  Zufriedenheitsbefragung ins Postfach (Nachricht mit `verweis` auf `/befragung/{id}`).
- **Befragung:** nur die eingeladene Person, einmal, 1–5 Sterne + ≤ 500 Zeichen, 30 Tage; nach Antwort oder Fristablauf ohne
  `benutzerId`, Löschung nach 12 Monaten; ausgewertet nur zusammengefasst und erst ab 5 Antworten.
- **Betroffene Mitarbeitende:** `betroffenId` setzt nur das Beschwerdemanagement (Mitarbeiterrolle, nicht die bearbeitende Person);
  der Name erscheint nur für das Beschwerdemanagement und nach einmaliger Weitergabe für die Teamleitung des Teams der Person – nie
  in Historie, Revisionsprotokoll oder Bericht. Die betroffene Person ist nicht zuweisbar (409 `BETROFFEN`).
- **Qualitätsbericht:** Zeitraum ≤ 24 Monate (Standard 12), Eingang/Abschluss je Monat, Quote je 1.000 Kontakte (ab 100 Kontakten),
  berechtigt-, Wiederholungs- und Fristquoten, Ø Dauer, Verteilungen, Maßnahmen, Zufriedenheit; keine Werte je Person.
- **Nachvollziehbarkeit:** Revisionsprotokoll Objekt `BESCHWERDE` (`GEAENDERT`, `EINGANG_BESTAETIGT`, `LOESUNG`, `WEITERGEGEBEN`).

| Methode und Pfad | Zweck | Rollen |
|---|---|---|
| `GET /api/kundenservice/beschwerden` | Kataloge, Grenzen, Hinweise | KB, SC, TL, BM |
| `GET …/beschwerden/cockpit`, `GET …/beschwerden/bericht?von&bis` | Cockpit, Qualitätsbericht | TL, BM |
| `GET …/beschwerden/personen/{kundenId}` | Personenprüfung ohne 360°-Sicht | BM |
| `PUT …/beschwerden/{id}`, `POST …/{id}/bestaetigung`, `PUT …/{id}/loesung` | Angaben, Eingangsbestätigung, Lösung | KB, SC, TL, BM |
| `POST …/beschwerden/{id}/weitergabe` | Weitergabe an die Teamleitung | BM |
| `GET /api/befragungen/{id}`, `POST /api/befragungen/{id}/antwort` | Befragung beantworten | Versicherte |

Die Startdaten (`startdaten/beschwerdezugaenge.json`, `startdaten/beschwerden.json`) enthalten das Beschwerdemanagement (Sabine
Krause), fünf offene und neun abgeschlossene Beschwerden der letzten zehn Monate mit Befragungsantworten und einen noch nicht
erfassten Beschwerdekontakt.

### Marketing Automation und Mitgliederbindung

Pflichtenheft Abschnitt 7 (Modul 5), eigenes Modul `marketing` (`Marketing.java`, `Zielgruppen.java`, Regeln in
`Marketingregeln.java`); Marketingdaten liegen getrennt von den Fachdaten (12.4). Migration V32: Rolle `MARKETING`, Tabellen
`kampagne`, `kommunikationsvorlage`, `kommunikationsstrecke`, `kampagnenversand` (Versandprotokoll mit Reaktionen) und
`werbewiderspruch`; Kanal `PUSH` im Postausgang. Neue Einwilligungen `WERBUNG_POST` und `WERBUNG_PUSH` (Modul `konto`).

- **Freigabe:** Marketing legt an und reicht ein, Compliance gibt frei oder gibt mit Begründung zurück (403 `NUR_MARKETING` bzw.
  `NUR_COMPLIANCE`); versandt wird nur Freigegebenes – sofort oder am geplanten Tag. Strecken werden mit dem eingereichten Inhalt
  freigegeben; jede Änderung setzt sie in den Entwurf zurück.
- **Rechtsgrundlage je Zweck:** Werbung nur mit Einwilligung für den Kanal (`WERBUNG_EMAIL`, `WERBUNG_POST`, `WERBUNG_PUSH`),
  Interessenten nur mit Werbeeinwilligung aus dem Vertrieb und nur per E-Mail; Information (Satzungsleistungen, Bonus, allgemeine
  Vorsorge) an Versicherte bis zum Widerspruch; Befragungen nur mit `KUNDENBEFRAGUNG`. Geprüft wird zum Versandzeitpunkt.
  Familienversicherte werden nicht direkt angeschrieben. Kontaktgrenze: höchstens 2 Sendungen je Person in 30 Tagen.
- **Zielgruppen** nur aus Stammdaten: Personenkreis, Alter, Mitglied seit, Kinder, Beschäftigung, Bundesland, Bonusprogramm. Jedes
  andere Kriterium – insbesondere Gesundheits- und Leistungsdaten – wird abgewiesen (400 `KRITERIUM_UNZULAESSIG`). Die Vorschau
  liefert nur Anzahlen mit Ausschlussgründen.
- **Messung ohne Öffnungspixel:** jede Sendung hat ein zufälliges Token (`/k/{token}`): Klick, Abmeldung, Befragungsantwort;
  Zielaktionen (Bonusanmeldung, Kursbuchung, Mitgliedschaft, Antwort) werden nachträglich festgestellt. Auswertung erst ab 10
  Empfängerinnen und Empfängern, Befragungsverteilung ab 5 Antworten; Antworten ohne Bezug zur Person. Je Person nur in der
  Kampagnenhistorie der Versichertenübersicht und in der Datenauskunft. Versandprotokoll 24 Monate.
- **Abmeldung** über den Link: widerruft die Einwilligung des Kanals bzw. der Befragung, bei Interessenten die Werbeeinwilligung
  (Lead-Historie), bei Information den Widerspruch. Widerspruch auch in der Online-Geschäftsstelle und durch den Kundenservice.
- **Zeitsteuerung:** fällige Kampagnen und Streckenschritte laufen beim Aufruf der Kampagnenliste (kein Zeitplaner im kostenlosen
  Betrieb); Streckenschritte höchstens 7 Tage nachgeholt.
- **Nachvollziehbarkeit:** Verlauf an Kampagne und Strecke; Revisionsprotokoll `KAMPAGNE`, `STRECKE`, `VORLAGE`,
  `WERBEWIDERSPRUCH` (`WIDERSPRUCH_ERFASST`, `WIDERSPRUCH_AUFGEHOBEN`), Abmeldungen als `ABMELDUNG` an der Kampagne.

| Methode und Pfad | Zweck | Rollen |
|---|---|---|
| `GET /api/marketing/kataloge`, `POST /api/marketing/vorschau`, `GET /api/marketing/einwilligungen` | Kataloge, Zielgruppenvorschau, Einwilligungsübersicht (Anzahlen) | MK, CO |
| `GET`/`POST /api/marketing/kampagnen`, `GET`/`PUT …/kampagnen/{id}` | Kampagnen (Anlegen und Ändern nur MK) | MK, CO |
| `POST …/kampagnen/{id}/einreichung`, `…/versand`, `…/abbruch` | Einreichen, Versenden, Abbrechen | MK |
| `POST …/kampagnen/{id}/freigabe`, `…/rueckgabe` | Freigabe, Rückgabe mit Begründung | CO |
| `GET`/`POST /api/marketing/vorlagen`, `PUT …/vorlagen/{id}` | Kommunikationsvorlagen | MK (lesen auch CO) |
| `GET`/`POST /api/marketing/strecken`, `PUT …/{id}`, `POST …/{id}/einreichung`, `…/pause`, `…/fortsetzung` | Kommunikationsstrecken | MK (lesen auch CO) |
| `POST …/strecken/{id}/freigabe`, `…/rueckgabe` | Freigabe der Strecke | CO |
| `GET`/`PUT /api/marketing/mein-widerspruch` | Widerspruch gegen Informationen | Versicherte |
| `PUT /api/marketing/personen/{kundenId}/widerspruch` | Widerspruch im Auftrag der Person | KB, SC, TL |
| `GET /api/oeffentlich/marketing/{token}`, `POST …/klick`, `…/abmeldung`, `…/antwort` | Kampagnenlink | öffentlich |

Die Startdaten (`startdaten/marketingzugaenge.json`, `startdaten/marketing.json`) enthalten das Marketing (Vanessa Kessler), fünf
Vorlagen, Kampagnen in jedem Status (eine an 9 Interessenten versandt – unter der Auswertungsgrenze –, eine freigegebene an 11), eine
aktive Willkommensstrecke und einen Streckenentwurf.

### Reporting und Analytics

Pflichtenheft Abschnitt 11 (Modul 9), eigenes Modul `reporting` (`Reporting.java`, Regeln in `Berichtsregeln.java`). Die Fachmodule
liefern anonyme Tagesfakten über den Erweiterungspunkt `gemeinsam.Berichtsquelle` (Kundenservice, Vorgänge, Marketing, Vertrieb); das
Reporting greift auf keine fremde Tabelle zu. Migration V33: Rolle `VERTRIEBSCONTROLLING`, Tabellen `berichtsdashboard`, `berichtsabo`,
`berichtsstand`.

- **Berichte:** Versichertenentwicklung, Kontaktvolumen, Kontaktkanalverteilung, Vorgangsvolumen, Bearbeitungszeiten, Beschwerdequoten,
  Servicequalität, Kampagnenerfolg, Partnerperformance, Vermittlungszahlen, Vergütungsvolumen, Mitarbeiterproduktivität (nur je Team,
  Teams ab 3 Personen, höchstens 90 Tage) und Automatisierungsquoten.
- **Zugang:** Vertriebscontrolling alle Berichte; Teamleitung Service und Vorgänge, Marketing Kampagnen, Vertriebsleitung Partner,
  Vermittlung und Vergütung, Beschwerdemanagement Beschwerden (sonst 403 `BERICHT_GESPERRT`).
- **Kleinzahlen:** In Aufschlüsselungen, Zeitreihen und gefilterten Werten erscheinen Werte mit 1–4 Fällen als „< 5“ (`grund: KLEINZAHL`);
  Gesamtwerte bleiben genau. Quoten erst ab Mindestmengen. Drill-down endet beim Aggregat.
- **Abos:** wöchentlich (Montag, Vorwoche) oder monatlich (1., Vormonat), höchstens 10 je Person. Ohne Zeitplaner führt der nächste Aufruf
  des Reportings fällige Läufe aus (Datenbanksperre je Bestand); Stände bleiben 13 Monate, die E-Mail enthält keine Zahlen.
- **Servicecenter:** Gesamtwerte ohne Personenbezug werden 24 Monate aufbewahrt, Werte je Person weiter 90 Tage.

| Endpunkt | Zweck | Rollen |
|---|---|---|
| `GET /api/berichte` | Katalog (nach Rolle), Zeiträume, Rhythmen | VC, TL, MK, VL, BM |
| `GET /api/berichte/{code}?zeitraum=…&von=…&bis=…&filter=merkmal:wert&nach=…` | Auswertung | je Bericht |
| `GET /api/berichte/{code}/export` | CSV (Revision `BERICHT/EXPORT`) | je Bericht |
| `GET`/`PUT`/`DELETE /api/berichte/dashboard` | Dashboard lesen, speichern, auf Standard zurücksetzen | VC, TL, MK, VL, BM |
| `GET`/`POST /api/berichte/abos`, `DELETE …/{id}`, `POST …/{id}/lauf` | Berichtsabos | eigene |
| `GET /api/berichte/ablage`, `…/{id}`, `…/{id}/export` | Abgelegte Stände | eigene |

Die Startdaten (`startdaten/reportingzugaenge.json`, `startdaten/reporting.json`) enthalten das Vertriebscontrolling (Nora Brückner) mit
einem Dashboard aus 8 Kennzahlen und einem heute fälligen Monatsabo sowie ein Wochenabo der Teamleitung.

### Datenschutz

Pflichtenheft Abschnitt 12 (Modul 10), eigenes Modul `datenschutz`. Migration V37: Rolle `DATENSCHUTZ`, Tabelle `loeschlauf`;
V38: Tabelle `betroffenenanfrage`; V39: `datenzugriff`, `zugriffsmeldung`, `schutzvermerk`.

- **Rolle Datenschutz** (Eva Winkler): Anfragen von Betroffenen, Löschkonzept, Löschlauf, Berechtigungskonzept; kein Zugriff auf Kundendaten, Vorgänge oder
  Marketing. Die Revision liest Lösch- und Berechtigungskonzept mit, die CRM-Administration das Berechtigungskonzept.
- **Löschkonzept:** Jedes Fachmodul beschreibt die Löschregeln seiner Tabellen über den Erweiterungspunkt `gemeinsam.Loeschregel`
  (Datenart, Bereich, Frist, Rechtsgrundlage, Löschen oder Personenbezug entfernen) und setzt sie selbst durch. Der Löschlauf läuft
  einmal am Tag je Bestand bei der ersten Anfrage (`AnfrageZugelassen`, Demo-Zeit, Datenbanksperre) und auf Knopfdruck; das
  Löschprotokoll enthält nur Anzahlen je Regel. Vorschau: fällig heute und in 30 Tagen. Datenarten ohne festgelegte Frist (Kontakte,
  Vorgänge, Leads, Revisionsprotokoll) stehen mit einem Vorschlag im Katalog `kataloge/datenschutz.json`. Die bisherigen Löschungen
  beim Zugriff bleiben zusätzlich bestehen.
- **Berechtigungskonzept:** Die Matrix Rolle × Datenbereich (Pflichtenheft 12.4) entsteht zur Laufzeit aus den `@NurRolle`-Angaben aller
  Endpunkte und den Pfadpräfixen der Bereiche im Katalog („ändern“, sobald ein nicht lesender Endpunkt erlaubt ist). Schutzregeln
  innerhalb eines Bereichs und die Maßnahmen aus 12.3 (mit Stand) stehen im Katalog, jeweils mit Fundstelle.
- **Anfragen von Betroffenen** (Art. 15–21 DSGVO): Vorgang mit Monatsfrist ab Eingang (Fristende nach VO 1182/71, Wochenende und
  Feiertag → nächster Arbeitstag), Ampel ab 7 Tagen, einmalige Verlängerung um zwei Monate nur innerhalb der ersten Frist und mit
  Begründung. An die Abteilung Datenschutz weitergeleitete Kontakte werden über das Ereignis `kundenservice.KontaktWeitergeleitet`
  automatisch zur Anfrage (Art aus festen Schlagwörtern, Wortlaut nur ohne Leistungsbezug). Identitätsprüfung (Art. 12 Abs. 6) vor
  Umsetzung und Schreiben. Jedes Fachmodul beschreibt seine Daten zur Person über `gemeinsam.Kundenauskunft` (Zweck,
  Rechtsgrundlage, Empfänger, Speicherdauer, Herkunft, löschbar mit Begründung) und setzt Löschung, Einschränkung und Widerspruch
  selbst um; was aus Rechtsgründen bleibt, steht im Ergebnis („teilweise“). Antwortschreiben als PDF mit Beschwerderecht.
  Die Revision sieht Liste und Fristen, aber keine Auskunft. Abgeschlossene Anfragen löscht der Löschlauf nach drei Jahren.
- **Auffällige Zugriffe:** Jeder Aufruf der Versichertenübersicht meldet das Ereignis `kundenservice.PersonAufgerufen` mit dem
  erkennbaren Anlass (offener oder kürzlicher Kontakt, Rückruf, Vorgang, offene Wiedervorlage; Interessenten immer). Drei feste Regeln:
  15 verschiedene Personen in 30 Minuten, Aufruf ohne Anlass, Aufruf mit Schutzvermerk (Mitarbeitende, Personen des öffentlichen
  Lebens; Erweiterungspunkt `gemeinsam.Schutzvermerke`, Hinweis in der Übersicht). Je Regel, Person und Tag eine Meldung, weitere
  Aufrufe werden angehängt. Der Datenschutz bewertet mit Begründung als berechtigt oder Verstoß (mit Angabe zur Meldepflicht nach
  Art. 33 DSGVO). Aufrufdaten 7 Tage, Meldungen 12 Monate (berechtigt) bzw. 3 Jahre (Verstoß).

| Endpunkt | Zweck | Rollen |
|---|---|---|
| `GET /api/datenschutz/loeschkonzept` | Regeln mit Vorschau, offene Fristen, Löschprotokoll | Datenschutz, Revision |
| `POST /api/datenschutz/loeschlauf` | Löschlauf sofort (Revision `DATENSCHUTZ/LOESCHLAUF`) | Datenschutz |
| `GET /api/datenschutz/berechtigungskonzept` | Matrix, Bereiche mit Endpunkten, Maßnahmen | Datenschutz, Revision, CRM-Administration |
| `GET /api/datenschutz/anfragen` | Anfragen mit Frist und Ampel, Kennzahlen | Datenschutz, Revision |
| `POST /api/datenschutz/anfragen` | Anfrage von Hand erfassen (Kunden- oder Versichertennummer) | Datenschutz |
| `GET /api/datenschutz/anfragen/{id}` | Anfrage; für den Datenschutz mit Auskunft aus allen Modulen (Revision `ANGESEHEN`) | Datenschutz, Revision |
| `POST /api/datenschutz/anfragen/{id}/art` · `/identitaet` · `/verlaengern` · `/abschliessen` | Bearbeitungsschritte, je mit Revision | Datenschutz |
| `GET /api/datenschutz/anfragen/{id}/schreiben` | Antwortschreiben als PDF (nach Identitätsprüfung) | Datenschutz |
| `GET /api/datenschutz/zugriffe` · `/zugriffe/{id}` | Meldungen auffälliger Zugriffe, Regeln, Schutzvermerke | Datenschutz, Revision |
| `POST /api/datenschutz/zugriffe/{id}/bewertung` | Berechtigt oder Verstoß mit Begründung (Revision `ZUGRIFFSMELDUNG/BEWERTET`) | Datenschutz |
| `POST /api/datenschutz/schutzvermerke` · `DELETE …/{kundenId}` | Schutzvermerk setzen oder entfernen | Datenschutz |

## E-Mail-Versand

E-Mails (Passwort zurücksetzen, Willkommen, Eingangsbestätigung, Entscheidung, Mitgliedsbestätigung, Hinweis auf neue
Nachrichten) landen immer im Demo-Postausgang. Zusätzlich verschickt das Backend sie über die HTTP-Schnittstelle von
[Brevo](https://www.brevo.com) (kostenlos bis 300 E-Mails am Tag, keine eigene Domain nötig), wenn `BREVO_API_KEY`,
`EMAIL_ABSENDER` und `EMAIL_EMPFAENGER` gesetzt sind.

- **Nur an erlaubte Empfänger:** Die Testzugänge haben Adressen wie `anna.schmidt@example.de` – diese Domains gehören
  echten Dritten. Verschickt wird deshalb nur an Adressen oder Domains aus `EMAIL_EMPFAENGER`. Wer echte E-Mails
  bekommen möchte, registriert sich bzw. wird Mitglied mit einer dort eingetragenen Adresse.
- Jede E-Mail trägt `[VitaPlus Test]` im Betreff und einen Hinweis, dass VitaPlus eine fiktive Krankenkasse ist.
- Verschickt wird nach dem erfolgreichen Speichern im Hintergrund; eine gestörte Schnittstelle verzögert keine Anfrage
  und lässt keinen Antrag scheitern (Fehler stehen im Log). Links zeigen auf `FRONTEND_URL`.
- SMS und Briefe bleiben simuliert.

Einrichtung: Bei Brevo ein kostenloses Konto anlegen, unter *Senders, Domains & Dedicated IPs → Senders* eine
Absenderadresse hinzufügen und bestätigen, unter *SMTP & API → API Keys* einen Schlüssel erzeugen. Die Werte bei Render
als Umgebungsvariablen eintragen.

## Testbestände je Tester (Mandanten)

Jede Testerin und jeder Tester arbeitet mit eigenen Daten. Das Frontend erzeugt dazu (mit
Demo-Werkzeugen) eine zufällige Kennung, speichert sie im Browser und schickt sie im Header `X-VP-Sandbox` mit.

- Jede Kennung bekommt ein eigenes Datenbankschema `m_<kennung>`. Bei der ersten Anfrage legt das Backend es an, führt
  die Flyway-Migrationen aus und lädt die Startdaten (etwa 1–2 Sekunden, rund 1,7 MB je Bestand).
- Jede Datenbankverbindung bekommt beim Ausleihen den `search_path` des Bestands der laufenden Anfrage
  (`MandantDataSource`). Abfragen, Transaktionen und die Hintergrundverarbeitung laufen so ohne weitere Änderungen
  im richtigen Bestand; die Hintergrundverarbeitung und ihre Sperre gelten je Bestand.
- „Testdaten zurücksetzen“ löscht den Bestand; das Frontend wechselt danach auf eine neue Kennung und bekommt so einen
  frischen Bestand mit den Startdaten.
- Bestände, die 14 Tage nicht genutzt wurden, löscht das Backend. Nur kurz benutzte Bestände (zuletzt höchstens eine Stunde
  nach dem Anlegen genutzt, z. B. Prüfläufe und kurze Besuche) löscht es schon nach 2 Tagen ohne Nutzung. Geprüft wird bei
  eingehenden Anfragen, höchstens stündlich, und sofort (höchstens alle fünf Minuten), wenn die Obergrenze erreicht ist;
  Verzeichnis in `public.mandant`.
- Ohne Header gilt der gemeinsame Bestand im Schema `public`. Er lässt sich nicht über die API zurücksetzen.

Anstelle von Hibernate mit `@TenantId` (eine Spalte je Tabelle) trennt das Backend die Bestände über Schemas, weil es
JSON-Dokumente mit `JdbcClient` speichert und keine JPA-Entitäten hat. Die Wirkung ist dieselbe: Jeder Tester sieht nur
seinen Bestand.

## Auslieferung

`.github/workflows/auslieferung.yml` läuft bei jedem Push auf `main`:

1. GraalVM Native Image bauen: `./mvnw -Pnative native:compile` → `target/vitaplus-backend`.
2. Das Native Image gegen ein PostgreSQL im Workflow starten und mit `werkzeuge/startpruefung.sh` typische Anfragen
   prüfen (Reflection, Ressourcen und Migrationen fallen im Native Image erst zur Laufzeit auf).
3. Image nach `ghcr.io/<besitzer>/vitaplus-backend` (`latest` und Commit-Kürzel) veröffentlichen.
4. Deploy über den Render-Deploy-Hook mit genau diesem Image (Digest), wenn das Secret `RENDER_DEPLOY_HOOK` gesetzt ist.

Lokal lässt sich das Native Image mit einer GraalVM (JDK 25) genauso bauen. Ohne GraalVM genügt für die Entwicklung
`./mvnw spring-boot:run`; die Hinweise für das Native Image (`NativeHinweise`) prüft `./mvnw -Pnative compile spring-boot:process-aot`.

## Betrieb auf Render und Neon

Einmalig einrichten:

1. **Neon** (Free): Projekt in der Region Frankfurt (`aws-eu-central-1`) anlegen. Die Verbindungsdaten der **direkten**
   Verbindung verwenden (Host ohne `-pooler`): Jede Verbindung setzt den `search_path` ihres Testbestands, das verträgt
   sich nicht mit dem Transaktions-Pooler. Als `DB_URL` z. B.
   `jdbc:postgresql://ep-xxx.eu-central-1.aws.neon.tech/neondb?sslmode=require`, dazu `DB_USER` und `DB_PASSWORD`.
2. **GitHub**: Nach dem ersten Lauf des Workflows das Paket `vitaplus-backend` unter „Packages“ auf *Public* stellen,
   damit Render das Image ohne Zugangsdaten laden kann.
3. **Render**: Blueprint aus `render.yaml` anlegen (Web Service aus dem Image, Free, Frankfurt). `DB_URL`, `DB_USER`,
   `DB_PASSWORD` und `ERLAUBTE_URSPRUENGE` (Vercel-Adresse und `http://localhost:4200`) eintragen.
4. Den Deploy-Hook des Dienstes (Render: Settings → Deploy Hook) im GitHub-Repo als Secret `RENDER_DEPLOY_HOOK` hinterlegen.
5. Im Frontend in `public/konfiguration.json` `backend.basisUrl` auf die Render-Adresse stellen
   (derzeit `https://vitaplus-backend-latest.onrender.com`).

Im Betrieb:

- Der Free-Dienst schläft nach 15 Minuten ohne Anfragen. Das Native Image startet in unter einer Sekunde; bis Render den
  Container wieder bereitstellt, vergeht trotzdem bis zu etwa eine Minute. Das Frontend zeigt dann „Der Server wacht auf“.
- Neon pausiert die Datenbank ohne Verbindungen nach wenigen Minuten. Der Verbindungspool gibt ruhende Verbindungen nach
  zwei Minuten frei; es gibt keine Dauer-Timer, die Render oder Neon wachhalten.
- Arbeitsspeicher: Der Container hat 512 MB; das Native Image läuft mit `-Xmx256m` und höchstens 5 Datenbankverbindungen.
- Dateien liegen in der Datenbank (`datei.inhalt`, `bytea`), weil der Free-Dienst keinen dauerhaften Datenträger hat.

## Aufbau

Das Backend ist ein modularer Monolith mit [Spring Modulith](https://spring.io/projects/spring-modulith) (siehe unten). Jedes Paket
unter `de.vitaplus` ist ein fachliches Modul, von unten (Basis) nach oben (nutzt viele andere, wird von niemandem genutzt):

    de.vitaplus
    ├── gemeinsam      Fehler (Problem Details, RFC 9457), Zeit, Kalender, IDs, Eingabe, Prüfregeln, POST → 201 (offenes Modul)
    ├── regelwerk      Rechengrößen (Beitragssätze, Grenzwerte je Kalenderjahr, Kassenwahlfristen), Beitrags- und Erstattungsrechnung
    ├── benutzer       Benutzerkonten
    ├── zugang         Sitzungen (Bearer-Token, 15 Minuten), Rollen, Wartungsmodus, Störung, CORS
    ├── mandant        Testbestände je Tester (X-VP-Sandbox): Schema je Bestand, Anlegen, Aufräumen
    ├── kommunikation  Protokoll, Benachrichtigungen, Postfach, Versand (Postausgang)
    ├── vorgaenge      Meine Vorgänge: Liste, Übersicht, Zurückziehen, Nachreichen, Archivieren
    ├── formulare      Formularkatalog, JSON Schema und UI Schema für JSON Forms, formale Prüfung
    ├── familie        Familienversicherung nach § 10 SGB V: Regeln, Antrag, Fristen
    ├── kassenwahl     Kassenwahl nach §§ 173–175 SGB V: Mitgliedsbescheinigung, Beitritt, Kündigung und Wechsel
    ├── versicherung   Gesundheitskarten, Dokumente, Versicherung, Beiträge, freiwillige Versicherung, Pflege
    ├── krankengeld    Arbeitsunfähigkeit (eAU) und Krankengeld
    ├── erstattung     Belege lesen und auf Duplikate prüfen
    ├── antraege       Anträge mit fachlichen Regeln je Formular, Kostenerstattung, Krankmeldung
    ├── einmal         Fragebögen mit Brief-PIN
    ├── gesundheit     Bonusprogramm, Termine, Kurse, Ziele & Challenges, Vorsorge
    ├── arztsuche      Arztsuche mit OpenStreetMap-Daten
    ├── ausweis        Online-Ausweis und GesundheitsID (Demo-Identitätsdienst)
    ├── anmeldung      Anmeldung, zweiter Faktor, Passkeys, externe Identität, Registrierung, Passwort
    ├── konto          Persönliche Daten, Sicherheit, Einstellungen, Einwilligungen, Datenexport, Vollmachten, ePA
    ├── dateien        Upload und Abruf von Anhängen
    ├── bearbeitung    Entscheidungen, Hintergrundverarbeitung (Dunkelverarbeitung, Zahllauf, Antworten), Sachbearbeitung
    ├── betrieb        Inhalte (FAQ, Glossar, Meldungen), Suche, Chat-Assistent, Feedback, Monitoring, Administration
    ├── vertrieb       VitaSale: Leads, Pipeline, Einwilligung, Dubletten, Wiedervorlagen, Conversion; Partner, Vermittler, Verträge, Revisionsprotokoll
    ├── kundenservice  VitaSale: Versichertenübersicht (360°), interne Hinweise, Abgleich mit dem Bestand
    ├── startdaten     Startdaten (Testpersonen, Vorgänge, Familienfälle, Vertrieb)
    └── demo           Postausgang, Störung, Zeitraffer, Testszenarien

### Module (Spring Modulith)

- **Modul** ist nur ein Paket mit `package-info.java` und `@ApplicationModule` (`spring.modulith.detection-strategy=explicitly-annotated`).
  Ein neues fachliches Paket braucht also diese Datei, sonst prüft Modulith es nicht.
- **Öffentlich ist nur das Hauptpaket** eines Moduls (z. B. `de.vitaplus.einmal.Einmalformulare`). Controller, Repositories und interne
  Dienste liegen in `<modul>.internal` und sind für andere Module tabu. Ausnahme: `gemeinsam` ist ein offenes Modul.
- **Keine Kreise:** Braucht ein unteres Modul eine Reaktion von oben, meldet es ein Ereignis (ein `record` im Hauptpaket), und das
  andere Modul hört mit `@EventListener` zu. Die Zuhörer laufen im selben Ablauf und in derselben Transaktion wie der Aufruf.

  | Ereignis | gemeldet von | gehört von |
  |---|---|---|
  | `zugang.AnfrageZugelassen` | Zugangsprüfung jeder Anfrage | `bearbeitung` (Hintergrundverarbeitung nachholen), `vertrieb` (Wiedervorlagen und Antragsergebnisse nachholen), `datenschutz` (täglicher Löschlauf) |
  | `kundenservice.KontaktWeitergeleitet` | Kontaktcenter (Weiterleitung an eine Abteilung) | `datenschutz` (Abteilung Datenschutz → Anfrage von Betroffenen) |
  | `kundenservice.PersonAufgerufen` | Versichertenübersicht (Aufruf mit erkennbarem Anlass) | `datenschutz` (Regeln für auffällige Zugriffe) |
  | `antraege.MitgliedsantragEingegangen` | Mitgliedsantrag über „Mitglied werden“ | `vertrieb` (Einladung einlösen, Lead verknüpfen oder Web-Lead anlegen) |
  | `anmeldung.Angemeldet` | erfolgreiche Anmeldung | `familie`, `krankengeld`, `versicherung`, `einmal` (Fälliges nachholen, in dieser Reihenfolge) |
  | `vorgaenge.VorgangStatusGeaendert` | Statuswechsel eines Vorgangs | `kommunikation` (Benachrichtigung) |
  | `familie.BestandspruefungFaellig` | Bestandsprüfung ohne Online-Konto | `einmal` (Fragebogen mit Brief-PIN) |
  | `versicherung.EinkommensanfrageFaellig` | Einkommensanfrage ohne Online-Konto | `einmal` (Fragebogen, einmal im Jahr) |
  | `gemeinsam.InternerFehler` | Fehlerantwort HTTP 500 | `betrieb` (Fehlerprotokoll) |
  | `anmeldung.Registriert` | neuer Online-Zugang | `versicherung` (Karten und Angehörige aus den Stammdaten anlegen) |
  | `familie.FamilienversicherungBeendet` | Ende der Familienversicherung (`familie`, `bearbeitung`, `einmal`) | `versicherung` (Karten sperren) |
  | `vorgaenge.VorgangZurueckgezogen` | Antrag zurückgezogen | `familie` (vorgemerkte Angehörige entfernen) |

- **Erweiterungspunkte:** Braucht ein unteres Modul eine Auskunft von oben, definiert es eine Schnittstelle, und das obere Modul stellt
  eine Spring-Bean dafür bereit:

  | Schnittstelle | bereitgestellt von | Zweck |
  |---|---|---|
  | `dateien.DateiZugriff` | `konto` | Bevollmächtigte mit Online-Zugriff dürfen Dateien abrufen |
  | `anmeldung.GesundheitsIdPruefung` | `konto` | Anmeldung mit GesundheitsID nur, wenn sie eingerichtet ist |
  | `gemeinsam.Datenauskunft` | `familie`, `kommunikation`, `gesundheit`, `versicherung` | Bereiche der Datenauskunft (Art. 15 DSGVO), zusammengesetzt von `konto` |
  | `gemeinsam.Loeschregel` | `kundenservice`, `marketing`, `assistenz`, `reporting`, `datenschutz` | Löschregeln je Datenart, Löschlauf durch `datenschutz` |
  | `gemeinsam.Kundenauskunft` | `kundenservice`, `marketing` | Daten zur Person für Anfragen von Betroffenen; Löschung, Einschränkung, Widerspruch |
  | `gemeinsam.Schutzvermerke` | `datenschutz` | Hinweis auf besonders geschützte Datensätze in der Versichertenübersicht (`kundenservice`) |

- **Jede Tabelle hat genau ein Besitzer-Modul.** Nur dieses spricht sie per SQL an; andere Module nutzen seine öffentlichen Klassen
  (z. B. `dateien.Dateiablage`, `versicherung.Gesundheitskarten`, `benutzer.Stammdaten`, `konto.Einwilligungen`, `konto.Aenderungshistorie`, `kommunikation.Postausgang`).
  Eine neue Tabelle bekommt ihr Besitzer-Modul mit der Migration, die sie anlegt. Ausnahme: `startdaten` lädt die Testdaten
  in alle Tabellen.

- Fehler kommen als `application/problem+json` mit `code`, `feld` und `details`.
- Fehlversuche, Sperren und Protokolleinträge bleiben auch bei einer Fehlerantwort gespeichert (kein Rollback bei `ApiFehler`).
- Profilangaben (Adresse, Bank, Einstellungen …) liegen im JSON-Feld `benutzer.profil`, in derselben Form wie im Frontend (`Benutzer` in `core/models.ts`).
- Feste Kataloge (Arztsuche, Gesundheitskurse, Leistungen A–Z) liegen in `src/main/resources/kataloge/` und werden dort gepflegt.
- Monitoring misst je Testbestand die letzten 800 Anfragen im Speicher; das Fehlerprotokoll (Backend-Fehler und gemeldete Frontend-Fehler)
  liegt in der Datenbank (`fehlereintrag`, höchstens 300 Einträge).
- In JSON-Antworten fallen leere Eigenschaften von Java-Objekten weg (wie `undefined` in JavaScript); ausdrückliche
  `null`-Werte in Maps bleiben erhalten.
- Vorgänge sind JSON-Dokumente in derselben Form wie im API-Vertrag (`vorgang.daten`); Status, Typ und Zeitpunkte stehen
  zusätzlich in Spalten. Vorgangsnummern kommen aus der Sequenz `vorgangsnummer_seq` (ab 2000, hinter den Startdaten).
- Der Formularkatalog (`src/main/resources/formulare/formularkatalog.json`) ist eine Kopie von `docs/api/formularkatalog.json`
  aus dem Frontend-Repo; nach Änderungen dort `npm run formularkatalog` ausführen und die Datei hierher kopieren.
- Hintergrundverarbeitung ohne Dauer-Timer: Bei eingehenden Anfragen (höchstens alle 2 Sekunden, unter einer
  PostgreSQL-Advisory-Sperre) werden fällige Entscheidungen, Zuweisungen, Rückfragen, Zahlläufe, Antworten des
  Service-Teams und Fristerinnerungen je Testbestand nachgeholt – mit festen Wartezeiten (z. B. Dunkelentscheidung
  nach 45 Sekunden). So können Render und die Datenbank schlafen.
- Startdaten werden je Bereich geladen (`startdaten_bereich`); fehlt einer in einer bestehenden Datenbank, ergänzt ihn der Start.
- Versand (E-Mail, SMS, Brief) landet im Postausgang (`ausgehende_nachricht`); E-Mails an erlaubte Empfänger verschickt zusätzlich Brevo (siehe „E-Mail-Versand“).

## Startdaten

Die Startdaten werden direkt in `src/main/resources/startdaten/startdaten.json` gepflegt. Relative Termine darin
(z. B. Fristen, Beratungstermine) altern mit der Zeit. Neue Testbestände bekommen einen geänderten Stand sofort,
der gemeinsame Bestand ergänzt beim Start nur fehlende Bereiche.

Anhänge der Beispielvorgänge bekommen einen Inhalt: PDF-Belege entstehen beim Laden aus den Angaben des Vorgangs,
Bilder liegen als `startdaten/anhang-<id>.<endung>` bei (z. B. `anhang-d3.jpg`).
