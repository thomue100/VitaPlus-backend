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
| alle übrigen (94) | | Simulation im Frontend |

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
      "/api/antraege/**", "/api/formulare/**", "/api/oeffentlich/formulare/**", "/api/erstattung/**", "/api/arbeitsunfaehigkeit",
      "/api/nachrichten/**", "/api/benachrichtigungen/**", "/api/takt", "/api/sb/**", "/api/demo/szenario", "/api/demo/status"]
  },
  "demo": true
}
```

Das sind alle Bereiche, die das Java-Backend schon bedient (siehe „Grenzen im Mischbetrieb“).

## Tests

    mvn test

Die Tests starten die Anwendung mit einem PostgreSQL in Testcontainers (Docker muss laufen) und rufen sie über echtes HTTP
auf: Anmeldung samt Sperre und zweitem Faktor, Registrierung mit Aktivierung, Passwort-Rücksetzung, Dateien mit Vollmachten,
Wartungsmodus, Störung und CORS.

## Konfiguration

| Umgebungsvariable | Standard | Bedeutung |
| --- | --- | --- |
| `PORT` | `8080` | HTTP-Port (setzt Render) |
| `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USER`, `DB_PASSWORD` | `localhost`, `5432`, `vitaplus`, `vitaplus`, `vitaplus` | PostgreSQL |
| `ERLAUBTE_URSPRUENGE` | `http://localhost:4200` | kommagetrennte Ursprünge für CORS, z. B. Vercel-Adresse und `http://localhost:4200` |
| `VITAPLUS_DEMO` | `true` | Aktivierungscode (`entwicklerCode`) und Rücksetz-Link (`entwicklerLink`) in den Antworten mitliefern |

CORS gilt für `/api/**` ohne Credentials (Anmeldung per `Authorization: Bearer`, keine Cookies). Erlaubte Header:
`Authorization`, `Content-Type`, `X-VP-Sandbox`; Methoden: `GET`, `POST`, `PUT`, `DELETE`, `OPTIONS`.

## Betrieb auf Render

`render.yaml` beschreibt einen Free Web Service (Docker, Region Frankfurt) und eine Free-PostgreSQL-Datenbank.
Nach dem Anlegen per Blueprint `ERLAUBTE_URSPRUENGE` setzen und im Frontend `basisUrl` auf die Render-Adresse
(Platzhalter: `https://vitaplus-backend.onrender.com`) stellen.

- Der Free-Dienst schläft nach 15 Minuten ohne Anfragen und braucht zum Aufwachen bis zu etwa einer Minute.
- Dateien liegen in der Datenbank (`datei.inhalt`), weil der Free-Dienst keinen dauerhaften Datenträger hat.
- Render löscht Free-Datenbanken nach Ablauf der Testzeit; die Startdaten lädt das Backend bei leerer Datenbank selbst neu.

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
    ├── kommunikation  Protokoll, Benachrichtigungen, Postfach, Versand (Postausgang)
    └── startdaten     Startdaten aus der Simulation

- Fehler kommen wie in der Simulation als `application/problem+json` mit `code`, `feld` und `details`.
- Fehlversuche, Sperren und Protokolleinträge bleiben auch bei einer Fehlerantwort gespeichert (kein Rollback bei `ApiFehler`).
- Profilangaben, die noch kein umgestellter Bereich braucht (Adresse, Bank, Einstellungen …), liegen im JSON-Feld
  `benutzer.profil`. Sie bekommen eigene Spalten, sobald der Bereich „Persönliche Daten“ umgestellt wird.
- Vorgänge sind JSON-Dokumente in derselben Form wie im API-Vertrag (`vorgang.daten`); Status, Typ und Zeitpunkte stehen
  zusätzlich in Spalten. Vorgangsnummern kommen aus der Sequenz `vorgangsnummer_seq` (ab 2000, hinter den Startdaten).
- Der Formularkatalog (`src/main/resources/formulare/formularkatalog.json`) ist eine Kopie von `docs/api/formularkatalog.json`
  aus dem Frontend-Repo; nach Änderungen dort `npm run api:vertrag` ausführen und die Datei hierher kopieren.
- Pflegeakte, Beitragskonto und Zuzahlungen liegen schon als Startdaten vor, weil Antragsregeln sie lesen
  (Pflegegrad, offene Beiträge, Belastungsgrenze). Ihre eigenen Bereiche folgen in Phase 5.
- Hintergrundverarbeitung ohne Dauer-Timer: Bei eingehenden Anfragen (höchstens alle 2 Sekunden, unter einer
  PostgreSQL-Advisory-Sperre) werden fällige Entscheidungen, Zuweisungen, Rückfragen, Zahlläufe, Antworten des
  Service-Teams und Fristerinnerungen nachgeholt – mit denselben Wartezeiten wie die Simulation (z. B. Dunkelentscheidung
  nach 45 Sekunden). So können Render und die Datenbank schlafen.
- Startdaten werden je Bereich geladen (`startdaten_bereich`); fehlt einer in einer bestehenden Datenbank, ergänzt ihn der Start.
- Versand (E-Mail, SMS, Brief) landet im Postausgang (`ausgehende_nachricht`); ein echtes Gateway kommt später dorthin.

## Startdaten aktualisieren

Ändern sich die Testdaten der Simulation, im Frontend (Simulationsmodus) in der Browser-Konsole
`copy(localStorage.getItem('vp_db'))` ausführen, in `store.json` speichern und dann:

    node werkzeuge/startdaten-export.mjs store.json

## Grenzen im Mischbetrieb

Empfohlene `echteRouten` für den aktuellen Stand (alle Prüfskripte laufen damit ohne Befund):

    /api/auth/**, /api/registrierung/**, /api/passwort/**, /api/dateien/**, /api/vorgaenge/**, /api/antraege/**,
    /api/formulare/**, /api/oeffentlich/formulare/**, /api/erstattung/**, /api/arbeitsunfaehigkeit,
    /api/nachrichten/**, /api/benachrichtigungen/**, /api/takt, /api/sb/**, /api/demo/szenario, /api/demo/status

- Demo-Werkzeuge gelten im Mischbetrieb für beide Backends: Das Frontend führt die Postausgänge zusammen und schaltet
  Störung und Zeitraffer in beiden. Dafür ist kein Eintrag in `echteRouten` nötig.
- „Testdaten zurücksetzen“ wirkt nur auf die Simulation. Zurücksetzen im Java-Backend kommt mit den Mandanten je Tester;
  ohne sie würde ein Aufruf den gemeinsamen Bestand aller löschen.
- Anders als die Simulation (je Browser ein eigener Bestand) teilen sich alle Tester den Bestand des Java-Backends, bis die
  Mandanten je Tester kommen.
- Vorgänge aus noch simulierten Bereichen (Familienversicherung, Ersatzkarte, Bonusauszahlung, Namensänderung …) entstehen
  in der Simulation und erscheinen erst nach deren Umstellung (Phase 5) in „Meine Vorgänge“ und in der Sachbearbeitung.
- Pflegeakte, Beitragskonto, Zuzahlungen, Karten und Profil liegen in beiden Backends; Änderungen in einem Backend sieht
  das andere nicht, bis der jeweilige Bereich umgestellt ist.
- Die Simulation kennt nur ihre eigenen Benutzer. Wer sich im Java-Backend neu registriert, kann simulierte Bereiche
  erst nutzen, wenn auch diese umgestellt sind.
- Die Sitzung im Java-Backend verlängert sich nur bei Aufrufen an das Java-Backend; mit `/api/takt` geschieht das nicht
  (Hintergrundabfrage), aber jede Seite mit Vorgängen oder Postfach verlängert sie.
