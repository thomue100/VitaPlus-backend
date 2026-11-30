// Übernimmt feste Kataloge der Simulation, die im Frontend als TypeScript-Konstanten vorliegen (Arztsuche, Gesundheitskurse, Leistungen A–Z).
//
//   node werkzeuge/kataloge-export.mjs [Pfad zum Frontend-Repo, Standard: ../VitaPlus]
//
// Benötigt die installierten Abhängigkeiten des Frontends (esbuild kommt mit Angular).

import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const hier = dirname(fileURLToPath(import.meta.url));
const frontend = resolve(process.argv[2] || join(hier, '..', '..', 'VitaPlus'));
const ziel = join(hier, '..', 'src', 'main', 'resources', 'kataloge');
const arbeit = mkdtempSync(join(tmpdir(), 'vp-kataloge-'));
const pfad = p => join(frontend, p).replace(/\\/g, '/');

try {
  writeFileSync(join(arbeit, 'eintrag.ts'),
    `export { AERZTE } from '${pfad('src/app/core/backend/seed')}';\nexport { KURSE } from '${pfad('src/app/core/backend/seed-erweiterung')}';\n` +
    `export { LEISTUNGEN } from '${pfad('src/app/core/inhalte/leistungen')}';\n`);
  const esbuild = await import(pathToFileURL(join(frontend, 'node_modules', 'esbuild', 'lib', 'main.js')).href);
  await esbuild.build({ entryPoints: [join(arbeit, 'eintrag.ts')], bundle: true, platform: 'node', format: 'esm', outfile: join(arbeit, 'kataloge.mjs'), logLevel: 'error' });
  const { AERZTE, KURSE, LEISTUNGEN } = await import(pathToFileURL(join(arbeit, 'kataloge.mjs')).href);
  mkdirSync(ziel, { recursive: true });
  writeFileSync(join(ziel, 'aerzte.json'), JSON.stringify(AERZTE, null, 2) + '\n');
  writeFileSync(join(ziel, 'kurse.json'), JSON.stringify(KURSE, null, 2) + '\n');
  writeFileSync(join(ziel, 'leistungen.json'), JSON.stringify(LEISTUNGEN, null, 2) + '\n');
  console.log(`${ziel}: ${AERZTE.length} Ärztinnen und Ärzte, ${KURSE.length} Kurse, ${LEISTUNGEN.length} Leistungen`);
} finally {
  rmSync(arbeit, { recursive: true, force: true });
}
