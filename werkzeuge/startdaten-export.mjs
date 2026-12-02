// Übernimmt die Startdaten aus dem Simulations-Backend des Frontends, damit Benutzer-IDs, Testzugänge und
// Stammdaten in beiden Backends übereinstimmen (Voraussetzung für den Mischbetrieb).
//
//   1. Frontend im Simulationsmodus öffnen, Testdaten zurücksetzen (Demo-Bereich → „Neu aufsetzen“)
//   2. In der Browser-Konsole: copy(localStorage.getItem('vp_db'))  und in eine Datei speichern, z. B. store.json
//   3. node werkzeuge/startdaten-export.mjs store.json
//
// Übernommen werden nur die Bereiche, die das Java-Backend schon selbst bedient.

import { readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const quelle = process.argv[2];
if (!quelle) {
  console.error('Aufruf: node werkzeuge/startdaten-export.mjs <store.json>');
  process.exit(1);
}
const store = JSON.parse(readFileSync(quelle, 'utf8'));
// Testfälle zur Familienversicherung lädt das Backend eigens aus familienfaelle.json (relativ zum heutigen Datum)
const faelle = JSON.parse(readFileSync(join(dirname(fileURLToPath(import.meta.url)), "..", "src", "main", "resources", "startdaten", "familienfaelle.json"), "utf8"));
for (const teil of ["benutzer", "familie", "karten", "vorgaenge", "nachrichten"]) {
  const ids = new Set(faelle[teil].map(x => x.id));
  store[teil] = store[teil].filter(x => !ids.has(x.id));
}
const ziel = join(dirname(fileURLToPath(import.meta.url)), '..', 'src', 'main', 'resources', 'startdaten', 'startdaten.json');

const startdaten = {
  quelle: `Simulations-Backend, Datenstand ${store.version}`,
  system: { wartungsmodus: false, wartungstext: store.system.wartungstext, version: store.system.version, stoerung: false },
  benutzer: store.benutzer,
  stammdaten: store.stammdaten,
  epa: store.epa,
  vollmachten: store.vollmachten,
  familie: store.familie,
  vorgaenge: store.vorgaenge,
  nachrichten: store.nachrichten,
  pflege: store.pflege,
  beitragskonto: store.beitragskonto,
  zuzahlungen: store.zuzahlungen,
  dokumente: store.dokumente,
  benachrichtigungen: store.benachrichtigungen,
  karten: store.karten,
  einwilligungen: store.einwilligungen,
  aenderungshistorie: store.aenderungshistorie,
  protokoll: store.protokoll,
  leistungsdaten: store.leistungsdaten,
  arbeitgebermeldungen: store.arbeitgebermeldungen,
  krankengeldZahlungen: store.krankengeldZahlungen,
  bonus: store.bonus,
  termine: store.termine,
  kursbuchungen: store.kursbuchungen,
  gesundheitsziele: store.gesundheitsziele,
  challengeTeilnahmen: store.challengeTeilnahmen,
  arztFavoriten: store.arztFavoriten,
  inhalte: store.inhalte,
  feedback: store.feedback,
};
writeFileSync(ziel, JSON.stringify(startdaten, null, 2) + '\n');
console.log(`${ziel}: ${startdaten.benutzer.length} Benutzer, ${startdaten.familie.length} Familienmitglieder, ${startdaten.vorgaenge.length} Vorgänge, ${startdaten.nachrichten.length} Nachrichten`);
