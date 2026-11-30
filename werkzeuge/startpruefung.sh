#!/usr/bin/env bash
# Startprüfung des gebauten Native Image: Es muss nicht nur starten, sondern typische Anfragen beantworten.
# Fehler durch fehlende Reflection-Hinweise, Ressourcen oder Migrationen zeigen sich erst zur Laufzeit.
# Aufruf: werkzeuge/startpruefung.sh [Basisadresse]   (Standard: http://localhost:8080)
set -euo pipefail

B="${1:-http://localhost:8080}"
SANDBOX="X-VP-Sandbox: startpruefung$(date +%s)"
ANTWORT="$(mktemp)"

anfrage() {
  local name="$1" erwartet="$2"
  shift 2
  local status
  status="$(curl -s -o "$ANTWORT" -w '%{http_code}' -H "$SANDBOX" "$@")"
  if [[ "$status" != "$erwartet" ]]; then
    echo "FEHLER  $name: Status $status statt $erwartet"
    cat "$ANTWORT"
    echo
    exit 1
  fi
  echo "ok      $name ($status)"
}

anfrage "Gesundheit" 200 "$B/actuator/health"
anfrage "Testbestand anlegen, FAQ" 200 "$B/api/inhalte/faq"
anfrage "Anmeldung" 201 -H 'Content-Type: application/json' -d '{"kennung":"anna.schmidt@example.de","passwort":"VitaPlus2026!"}' "$B/api/auth/login"
TOKEN="$(sed -E 's/.*"token":"([^"]+)".*/\1/' "$ANTWORT")"
AUTH="Authorization: Bearer $TOKEN"
anfrage "Vorgänge" 200 -H "$AUTH" "$B/api/vorgaenge"
anfrage "Formularkatalog" 200 -H "$AUTH" "$B/api/formulare"
anfrage "Profil" 200 -H "$AUTH" "$B/api/profil"
anfrage "Beiträge" 200 -H "$AUTH" "$B/api/beitraege"
anfrage "Bonusprogramm" 200 -H "$AUTH" "$B/api/bonus"
anfrage "Postfach" 200 -H "$AUTH" "$B/api/nachrichten?ordner=EINGANG"
anfrage "Kurse" 200 -H "$AUTH" "$B/api/kurse"
anfrage "Chat" 201 -H "$AUTH" -H 'Content-Type: application/json' -d '{"text":"Karte verloren","einwilligung":true}' "$B/api/chat"
anfrage "Demo-Postausgang" 200 "$B/api/demo/postausgang"
anfrage "Fehlerantwort (Problem Details)" 401 "$B/api/profil"
anfrage "Testdaten zurücksetzen" 201 -X POST "$B/api/demo/zuruecksetzen"
echo "Startprüfung bestanden."
