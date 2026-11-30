# VitaPlus Backend

Java-Backend der VitaPlus Online-Geschäftsstelle (Spring Boot 4.2, Java 25, Maven, PostgreSQL, Flyway).
Es löst das Simulations-Backend des Frontends Bereich für Bereich ab. Grundlage ist der API-Vertrag im Frontend-Repo
(`docs/api/openapi.json`): gleiche Pfade, gleiche Antworten, gleiche Fehlermeldungen.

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

## Lokal starten

Voraussetzungen: JDK 25, Maven 3.9+, Docker.

    docker compose up -d          # PostgreSQL auf Port 5432 (vitaplus/vitaplus)
    mvn spring-boot:run           # Backend auf http://localhost:8080

Beim ersten Start legt Flyway das Schema an, und `StartdatenLader` lädt die Testzugänge aus
`src/main/resources/startdaten/startdaten.json` (dieselben wie in der Simulation, z. B. `anna.schmidt@example.de` / `VitaPlus2026!`).
Zustand: `GET /actuator/health`.

Frontend dazu im Mischbetrieb (`public/konfiguration.json` im Frontend):

```json
{
  "backend": {
    "modus": "mischbetrieb",
    "basisUrl": "http://localhost:8080",
    "echteRouten": ["/api/auth/**", "/api/registrierung/**", "/api/passwort/**", "/api/dateien/**", "/api/vorgaenge/**",
      "/api/antraege/**", "/api/formulare/**", "/api/oeffentlich/**", "/api/erstattung/**",
      "/api/arbeitsunfaehigkeit", "/api/nachrichten/**", "/api/benachrichtigungen/**", "/api/takt", "/api/sb/**",
      "/api/demo/szenario", "/api/demo/status", "/api/profil/**", "/api/bank/**", "/api/konto/**",
      "/api/einwilligungen/**", "/api/datenschutz/**", "/api/vollmachten/**", "/api/epa", "/api/familie/**",
      "/api/karten/**", "/api/dokumente/**", "/api/versicherung", "/api/beitraege", "/api/krankengeld",
      "/api/zuzahlungen", "/api/leistungsdaten", "/api/pflege/**", "/api/digital", "/api/bonus/**",
      "/api/termine/**", "/api/kurse/**", "/api/ziele/**", "/api/challenges/**", "/api/vorsorge", "/api/aerzte/**",
      "/api/inhalte/**", "/api/suche", "/api/leistungsfinder", "/api/kontakt", "/api/chat/**", "/api/feedback",
      "/api/analyse", "/api/fehler", "/api/admin/**"]
  },
  "demo": true
}
```

Das sind alle Bereiche außer den Demo-Werkzeugen, die das Frontend an beide Backends schickt (siehe „Mischbetrieb und echter Betrieb“).

## Tests

    mvn test

Die Tests starten die Anwendung mit einem PostgreSQL in Testcontainers (Docker muss laufen) und rufen sie über echtes HTTP
auf: Anmeldung samt Sperre und zweitem Faktor, Registrierung mit Aktivierung, Passwort-Rücksetzung, Dateien mit Vollmachten,
Wartungsmodus, Störung und CORS, alle Fachbereiche sowie getrennte Testbestände je Tester.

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
| `VITAPLUS_DEMO` | `true` | Aktivierungscode (`entwicklerCode`) und Rücksetz-Link (`entwicklerLink`) in den Antworten mitliefern |

CORS gilt für `/api/**` ohne Credentials (Anmeldung per `Authorization: Bearer`, keine Cookies). Erlaubte Header:
`Authorization`, `Content-Type`, `X-VP-Sandbox`; Methoden: `GET`, `POST`, `PUT`, `DELETE`, `OPTIONS`.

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

Wie in der Simulation arbeitet jede Testerin und jeder Tester mit eigenen Daten. Das Frontend erzeugt dazu (mit
Demo-Werkzeugen) eine zufällige Kennung, speichert sie im Browser und schickt sie im Header `X-VP-Sandbox` mit.

- Jede Kennung bekommt ein eigenes Datenbankschema `m_<kennung>`. Bei der ersten Anfrage legt das Backend es an, führt
  die Flyway-Migrationen aus und lädt die Startdaten (etwa 1–2 Sekunden, rund 1,7 MB je Bestand).
- Jede Datenbankverbindung bekommt beim Ausleihen den `search_path` des Bestands der laufenden Anfrage
  (`MandantDataSource`). Abfragen, Transaktionen und die Hintergrundverarbeitung laufen so ohne weitere Änderungen
  im richtigen Bestand; die Hintergrundverarbeitung und ihre Sperre gelten je Bestand.
- „Testdaten zurücksetzen“ löscht den Bestand; das Frontend wechselt danach auf eine neue Kennung und bekommt so einen
  frischen Bestand mit den Startdaten.
- Bestände, die 14 Tage nicht genutzt wurden, löscht das Backend (geprüft bei eingehenden Anfragen, höchstens stündlich;
  Verzeichnis in `public.mandant`).
- Ohne Header gilt der gemeinsame Bestand im Schema `public`. Er lässt sich nicht über die API zurücksetzen.

Anstelle von Hibernate mit `@TenantId` (eine Spalte je Tabelle) trennt das Backend die Bestände über Schemas, weil es
JSON-Dokumente mit `JdbcClient` speichert und keine JPA-Entitäten hat. Die Wirkung ist dieselbe: Jeder Tester sieht nur
seinen Bestand.

## Auslieferung

`.github/workflows/auslieferung.yml` läuft bei jedem Push auf `main`:

1. Tests auf der JVM (Testcontainers).
2. GraalVM Native Image bauen: `mvn -Pnative -DskipTests native:compile` → `target/vitaplus-backend`.
3. Das Native Image gegen ein PostgreSQL im Workflow starten und mit `werkzeuge/startpruefung.sh` typische Anfragen
   prüfen (Reflection, Ressourcen und Migrationen fallen im Native Image erst zur Laufzeit auf).
4. Image nach `ghcr.io/<besitzer>/vitaplus-backend` (`latest` und Commit-Kürzel) veröffentlichen.
5. Deploy über den Render-Deploy-Hook mit genau diesem Image (Digest), wenn das Secret `RENDER_DEPLOY_HOOK` gesetzt ist.

Lokal lässt sich das Native Image mit einer GraalVM (JDK 25) genauso bauen. Ohne GraalVM genügt für die Entwicklung
`mvn spring-boot:run`; die Hinweise für das Native Image (`NativeHinweise`) prüft `mvn -Pnative -DskipTests compile spring-boot:process-aot`.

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
5. Im Frontend `public/konfiguration.json` auf `"modus": "echt"` und `basisUrl` auf die Render-Adresse stellen
   (derzeit `https://vitaplus-backend-latest.onrender.com`).

Im Betrieb:

- Der Free-Dienst schläft nach 15 Minuten ohne Anfragen. Das Native Image startet in unter einer Sekunde; bis Render den
  Container wieder bereitstellt, vergeht trotzdem bis zu etwa eine Minute. Das Frontend zeigt dann „Der Server wacht auf“.
- Neon pausiert die Datenbank ohne Verbindungen nach wenigen Minuten. Der Verbindungspool gibt ruhende Verbindungen nach
  zwei Minuten frei; es gibt keine Dauer-Timer, die Render oder Neon wachhalten.
- Arbeitsspeicher: Der Container hat 512 MB; das Native Image läuft mit `-Xmx256m` und höchstens 5 Datenbankverbindungen.
- Dateien liegen in der Datenbank (`datei.inhalt`, `bytea`), weil der Free-Dienst keinen dauerhaften Datenträger hat.

## Aufbau

    de.vitaplus
    ├── gemeinsam      Fehler (Problem Details, RFC 9457), Zeit, IDs, Eingabe, POST → 201
    ├── zugang         Sitzungen (Bearer-Token, 15 Minuten), Rollen, Wartungsmodus, Störung, CORS
    ├── benutzer       Benutzerkonten
    ├── anmeldung      Anmeldung, zweiter Faktor, externe Identität, Registrierung, Passwort
    ├── dateien        Upload und Abruf von Anhängen
    ├── vorgaenge      Meine Vorgänge: Liste, Übersicht, Zurückziehen, Nachreichen, Archivieren
    ├── formulare      Formularkatalog, JSON Schema und UI Schema für JSON Forms, formale Prüfung
    ├── antraege       Anträge mit fachlichen Regeln je Formular, Kostenerstattung, Krankmeldung
    ├── familie        Familienversicherte (Auswahl in Anträgen)
    ├── bearbeitung    Entscheidungen, Hintergrundverarbeitung (Dunkelverarbeitung, Zahllauf, Antworten), Sachbearbeitung
    ├── demo           Postausgang, Störung, Zeitraffer, Testszenarien
    ├── konto          Persönliche Daten, Sicherheit, Einstellungen, Einwilligungen, Datenexport, Vollmachten, ePA
    ├── versicherung   Familie, Gesundheitskarten, Dokumente, Versicherung, Beiträge, Zuzahlungen, Krankengeld, Pflege
    ├── gesundheit     Bonusprogramm, Termine, Kurse, Ziele & Challenges, Vorsorge, Arztsuche
    ├── betrieb        Inhalte (FAQ, Glossar, Meldungen), Suche, Chat-Assistent, Feedback, Monitoring, Administration
    ├── kommunikation  Protokoll, Benachrichtigungen, Postfach, Versand (Postausgang)
    ├── mandant        Testbestände je Tester (X-VP-Sandbox): Schema je Bestand, Anlegen, Aufräumen
    └── startdaten     Startdaten aus der Simulation

- Fehler kommen wie in der Simulation als `application/problem+json` mit `code`, `feld` und `details`.
- Fehlversuche, Sperren und Protokolleinträge bleiben auch bei einer Fehlerantwort gespeichert (kein Rollback bei `ApiFehler`).
- Profilangaben (Adresse, Bank, Einstellungen …) liegen im JSON-Feld `benutzer.profil`, in derselben Form wie in der Simulation.
- Feste Kataloge (Arztsuche, Gesundheitskurse, Leistungen A–Z) kommen aus dem Frontend: `node werkzeuge/kataloge-export.mjs`.
- Monitoring misst je Testbestand die letzten 800 Anfragen im Speicher; das Fehlerprotokoll (Backend-Fehler und gemeldete Frontend-Fehler)
  liegt in der Datenbank (`fehlereintrag`, höchstens 300 Einträge).
- In JSON-Antworten fallen leere Eigenschaften von Java-Objekten weg (wie `undefined` in der Simulation); ausdrückliche
  `null`-Werte in Maps bleiben erhalten.
- Vorgänge sind JSON-Dokumente in derselben Form wie im API-Vertrag (`vorgang.daten`); Status, Typ und Zeitpunkte stehen
  zusätzlich in Spalten. Vorgangsnummern kommen aus der Sequenz `vorgangsnummer_seq` (ab 2000, hinter den Startdaten).
- Der Formularkatalog (`src/main/resources/formulare/formularkatalog.json`) ist eine Kopie von `docs/api/formularkatalog.json`
  aus dem Frontend-Repo; nach Änderungen dort `npm run api:vertrag` ausführen und die Datei hierher kopieren.
- Hintergrundverarbeitung ohne Dauer-Timer: Bei eingehenden Anfragen (höchstens alle 2 Sekunden, unter einer
  PostgreSQL-Advisory-Sperre) werden fällige Entscheidungen, Zuweisungen, Rückfragen, Zahlläufe, Antworten des
  Service-Teams und Fristerinnerungen je Testbestand nachgeholt – mit denselben Wartezeiten wie die Simulation (z. B. Dunkelentscheidung
  nach 45 Sekunden). So können Render und die Datenbank schlafen.
- Startdaten werden je Bereich geladen (`startdaten_bereich`); fehlt einer in einer bestehenden Datenbank, ergänzt ihn der Start.
- Versand (E-Mail, SMS, Brief) landet im Postausgang (`ausgehende_nachricht`); E-Mails an erlaubte Empfänger verschickt zusätzlich Brevo (siehe „E-Mail-Versand“).

## Startdaten aktualisieren

Ändern sich die Testdaten der Simulation, im Frontend (Simulationsmodus) in der Browser-Konsole
`copy(localStorage.getItem('vp_db'))` ausführen, in `store.json` speichern und dann:

    node werkzeuge/startdaten-export.mjs store.json

## Mischbetrieb und echter Betrieb

Das Java-Backend bedient alle Endpunkte des API-Vertrags. Für den echten Betrieb genügt im Frontend `"modus": "echt"`.

Im Mischbetrieb schickt die Konfiguration oben alle Bereiche an das Java-Backend. Bewusst nicht enthalten sind Postausgang,
Störung, Zeitraffer und „Testdaten zurücksetzen“: Diese Demo-Werkzeuge leitet das Frontend im Mischbetrieb an beide
Backends weiter. `"/api/**"` würde sie nur an das Java-Backend schicken.

- Die Startdaten sind ein fester Stand der Simulation (Datenstand 6). Relative Termine darin (z. B. Fristen, Beratungstermine)
  altern deshalb mit der Zeit; `werkzeuge/startdaten-export.mjs` holt einen neuen Stand. Neue Testbestände bekommen ihn sofort,
  der gemeinsame Bestand ergänzt beim Start nur fehlende Bereiche.
