// Praxen, Apotheken und Postleitzahl-Mittelpunkte aus OpenStreetMap für die Arztsuche aufbereiten.
//
//   node werkzeuge/osm/aufbereiten.mjs <praxen.geojsonseq> <plz.geojsonseq> <zielordner>
//
// Eingabe: Ausgaben von „osmium export -f geojsonseq -a type,id“ (siehe arztsuche-import.yml).
// Ausgabe: praxis.csv und plz.csv für laden.sql (COPY … csv header).
// Daten: © OpenStreetMap-Mitwirkende, Open Database License (ODbL) 1.0.
import { createReadStream, mkdirSync, writeFileSync } from 'node:fs';
import { createInterface } from 'node:readline';
import { join } from 'node:path';

const [praxenDatei, plzDatei, ziel] = process.argv.slice(2);
if (!praxenDatei || !plzDatei || !ziel) {
  console.error('Aufruf: node aufbereiten.mjs <praxen.geojsonseq> <plz.geojsonseq> <zielordner>');
  process.exit(1);
}

/** healthcare:speciality → deutsche Fachrichtung (Bezeichnungen der Suche) */
const FACH = {
  general: 'Allgemeinmedizin', family_medicine: 'Allgemeinmedizin', general_practice: 'Allgemeinmedizin',
  internal: 'Innere Medizin', internal_medicine: 'Innere Medizin',
  paediatrics: 'Kinder- und Jugendmedizin', pediatrics: 'Kinder- und Jugendmedizin',
  gynaecology: 'Frauenheilkunde', gynecology: 'Frauenheilkunde', obstetrics: 'Frauenheilkunde',
  ophthalmology: 'Augenheilkunde',
  otolaryngology: 'Hals-Nasen-Ohren-Heilkunde', otorhinolaryngology: 'Hals-Nasen-Ohren-Heilkunde', ent: 'Hals-Nasen-Ohren-Heilkunde',
  dermatology: 'Haut- und Geschlechtskrankheiten', dermatovenereology: 'Haut- und Geschlechtskrankheiten',
  orthopaedics: 'Orthopädie', orthopedics: 'Orthopädie', trauma: 'Orthopädie', orthopaedic_surgery: 'Orthopädie',
  surgery: 'Chirurgie', general_surgery: 'Chirurgie', plastic_surgery: 'Chirurgie', vascular_surgery: 'Chirurgie',
  neurology: 'Neurologie',
  psychiatry: 'Psychiatrie und Psychotherapie', child_psychiatry: 'Psychiatrie und Psychotherapie',
  psychotherapy: 'Psychotherapie', psychotherapist: 'Psychotherapie', psychosomatic_medicine: 'Psychotherapie',
  urology: 'Urologie',
  radiology: 'Radiologie', nuclear_medicine: 'Radiologie', radiotherapy: 'Radiologie',
  cardiology: 'Kardiologie',
  gastroenterology: 'Gastroenterologie',
  pulmonology: 'Lungenheilkunde', pneumology: 'Lungenheilkunde',
  nephrology: 'Nephrologie', dialysis: 'Nephrologie',
  endocrinology: 'Endokrinologie und Diabetologie', diabetology: 'Endokrinologie und Diabetologie',
  rheumatology: 'Rheumatologie',
  oncology: 'Hämatologie und Onkologie', haematology: 'Hämatologie und Onkologie', hematology: 'Hämatologie und Onkologie',
  anaesthetics: 'Anästhesiologie', anaesthesiology: 'Anästhesiologie',
  occupational: 'Arbeitsmedizin',
  dentist: 'Zahnmedizin', dental: 'Zahnmedizin', orthodontics: 'Kieferorthopädie', oral_surgery: 'Mund-Kiefer-Gesichtschirurgie',
  maxillofacial_surgery: 'Mund-Kiefer-Gesichtschirurgie',
};

function art(t) {
  const h = t['healthcare'], a = t['amenity'];
  if (h === 'pharmacy' || a === 'pharmacy') return 'APOTHEKE';
  if (h === 'dentist' || a === 'dentist') return 'ZAHNARZT';
  if (h === 'physiotherapist') return 'PHYSIOTHERAPIE';
  if (h === 'psychotherapist') return 'PSYCHOTHERAPIE';
  if (h === 'doctor' || a === 'doctors') return 'ARZTPRAXIS';
  return null;
}

function fachrichtungen(t, a) {
  const f = new Set();
  for (const s of String(t['healthcare:speciality'] || '').split(/[;,]/)) {
    const d = FACH[s.trim().toLowerCase()];
    if (d) f.add(d);
  }
  if (a === 'ZAHNARZT' && ![...f].some(x => ['Kieferorthopädie', 'Mund-Kiefer-Gesichtschirurgie'].includes(x))) f.add('Zahnmedizin');
  if (a === 'PHYSIOTHERAPIE') f.add('Physiotherapie');
  if (a === 'PSYCHOTHERAPIE') f.add('Psychotherapie');
  if (a === 'APOTHEKE') f.clear();
  return [...f].sort();
}

/** Schwerpunkt der größten Fläche (Polygon) bzw. der Punkt */
function mittelpunkt(g) {
  if (!g) return null;
  if (g.type === 'Point') return g.coordinates;
  const ringe = g.type === 'Polygon' ? [g.coordinates[0]] : g.type === 'MultiPolygon' ? g.coordinates.map(p => p[0]) : [];
  let best = null;
  for (const r of ringe) {
    let a = 0, x = 0, y = 0;
    for (let i = 0; i < r.length - 1; i++) {
      const [x0, y0] = r[i], [x1, y1] = r[i + 1];
      const k = x0 * y1 - x1 * y0;
      a += k; x += (x0 + x1) * k; y += (y0 + y1) * k;
    }
    if (a === 0) continue;
    const c = { flaeche: Math.abs(a / 2), p: [x / (3 * a), y / (3 * a)] };
    if (!best || c.flaeche > best.flaeche) best = c;
  }
  return best?.p ?? null;
}

const kurz = (s, n) => (s == null ? '' : String(s).trim().slice(0, n));
const csv = v => {
  if (v == null || v === '') return '';
  const s = String(v);
  return /[",\n\r]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s;
};
const pgArray = l => `{${l.map(x => `"${x.replace(/(["\\])/g, '\\$1')}"`).join(',')}}`;
const runden = n => Math.round(n * 1e6) / 1e6;

async function* features(datei) {
  const rl = createInterface({ input: createReadStream(datei, 'utf8'), crlfDelay: Infinity });
  for await (const zeile of rl) {
    const z = zeile.replace(/^\x1e/, '').trim();
    if (!z) continue;
    try { yield JSON.parse(z); } catch { /* unvollständige Zeile überspringen */ }
  }
}

mkdirSync(ziel, { recursive: true });

// Praxen
const praxen = new Map();
const ortJePlz = new Map();   // plz → Map(ort → Anzahl), für Postleitzahlen ohne Ortsangabe
const punkteJePlz = new Map(); // plz → [summeLat, summeLon, n], falls die Postleitzahl-Fläche fehlt
let gelesen = 0;
for await (const f of features(praxenDatei)) {
  gelesen++;
  const t = f.properties || {};
  const a = art(t);
  const name = kurz(t['name'] || t['official_name'], 200);
  const p = mittelpunkt(f.geometry);
  if (!a || !name || !p) continue;
  const [lon, lat] = p;
  if (lat < 47 || lat > 55.2 || lon < 5.5 || lon > 15.5) continue;
  const id = `${String(f.properties['@type'] || f.properties.type || 'n')[0]}${f.properties['@id'] ?? f.properties.id ?? f.id}`;
  const plz = /^\d{5}$/.test(t['addr:postcode'] || '') ? t['addr:postcode'] : '';
  const ort = kurz(t['addr:city'] || t['addr:place'] || t['addr:suburb'], 100);
  praxen.set(id, {
    id, art: a, name, fach: fachrichtungen(t, a),
    strasse: kurz(t['addr:street'] || t['addr:place'], 150), hausnummer: kurz(t['addr:housenumber'], 20), plz, ort,
    telefon: kurz(t['phone'] || t['contact:phone'], 60), webseite: kurz(t['website'] || t['contact:website'] || t['url'], 300),
    oeffnungszeiten: kurz(t['opening_hours'], 300), rollstuhl: ['yes', 'limited', 'no'].includes(t['wheelchair']) ? t['wheelchair'] : '',
    lat: runden(lat), lon: runden(lon),
  });
  if (plz) {
    if (ort) {
      const m = ortJePlz.get(plz) ?? new Map();
      m.set(ort, (m.get(ort) ?? 0) + 1);
      ortJePlz.set(plz, m);
    }
    const s = punkteJePlz.get(plz) ?? [0, 0, 0];
    s[0] += lat; s[1] += lon; s[2]++;
    punkteJePlz.set(plz, s);
  }
}

// Postleitzahl-Mittelpunkte (boundary=postal_code)
const plz = new Map();
for await (const f of features(plzDatei)) {
  const t = f.properties || {};
  const code = String(t['postal_code'] || '').trim();
  if (!/^\d{5}$/.test(code)) continue;
  const p = mittelpunkt(f.geometry);
  if (!p) continue;
  const note = /^\d{5}\s+(.+)$/.exec(String(t['note'] || '').trim());
  const ort = kurz(note?.[1] || t['name'] || '', 100).replace(/^\d{5}\s+/, '');
  if (!plz.has(code)) plz.set(code, { plz: code, ort, lat: runden(p[1]), lon: runden(p[0]) });
}
const haeufigster = m => [...m.entries()].sort((a, b) => b[1] - a[1])[0]?.[0] ?? '';
for (const [code, s] of punkteJePlz) {
  if (!plz.has(code)) plz.set(code, { plz: code, ort: haeufigster(ortJePlz.get(code) ?? new Map()), lat: runden(s[0] / s[2]), lon: runden(s[1] / s[2]) });
}
for (const e of plz.values()) if (!e.ort && ortJePlz.has(e.plz)) e.ort = haeufigster(ortJePlz.get(e.plz));

const kopf = 'id,art,name,fachrichtungen,strasse,hausnummer,plz,ort,telefon,webseite,oeffnungszeiten,rollstuhl,lat,lon';
writeFileSync(join(ziel, 'praxis.csv'), [kopf, ...[...praxen.values()].map(x =>
  [x.id, x.art, x.name, pgArray(x.fach), x.strasse, x.hausnummer, x.plz, x.ort, x.telefon, x.webseite, x.oeffnungszeiten, x.rollstuhl, x.lat, x.lon]
    .map(csv).join(','))].join('\n') + '\n');
writeFileSync(join(ziel, 'plz.csv'), ['plz,ort,lat,lon', ...[...plz.values()].sort((a, b) => a.plz.localeCompare(b.plz))
  .map(x => [x.plz, x.ort, x.lat, x.lon].map(csv).join(','))].join('\n') + '\n');

const jeArt = {};
for (const x of praxen.values()) jeArt[x.art] = (jeArt[x.art] ?? 0) + 1;
console.log(`Gelesen: ${gelesen}, Praxen: ${praxen.size} ${JSON.stringify(jeArt)}, Postleitzahlen: ${plz.size}`);
