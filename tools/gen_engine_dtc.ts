// Usage: node tools/gen_engine_dtc.ts <pyren-web dir> [ecu=10088] [lang=RU] > android/app/src/main/assets/diag/s3000_dtc.json
//
// The engine's fault texts for Companion (diag/poll/EngineDtcNames.kt), from pyren-web's
// database (data/renscan.rsdb) until RenScan gives car.json: code -> "DFnnn text". Minimal on
// purpose: one ECU (10088, INJ_S3000 _A791_44_A, this car's engine), one language.
import { pathToFileURL } from 'node:url';
import { join } from 'node:path';

const [dir, ecu = '10088', lang = 'RU'] = process.argv.slice(2);
if (!dir) { console.error('usage: node tools/gen_engine_dtc.ts <pyren-web dir> [ecu] [lang]'); process.exit(1); }
const at = (p: string) => import(pathToFileURL(join(dir, p)).href);
const { Pack } = await at('src/db/pack.ts');
const { loadEcuDef } = await at('src/db/ecuDef.ts');
const { fileSource, nodeXml } = await at('tools/node-io.ts');

const pack = await Pack.open(fileSource(join(dir, 'data/renscan.rsdb')));
const index = await pack.json('index');
const info = index.ecus[ecu];
if (!info) throw new Error(`no ECU ${ecu}`);
const texts = pack.has(`lang/${lang}`) ? await pack.json(`lang/${lang}`) : {};
const def = await loadEcuDef(pack, info, texts, nodeXml);
const codes: Record<string, string> = {};
for (const f of Object.values(def.faults) as { code: string; codeMR: string; label: string }[])
  codes[f.code.toUpperCase()] = `${f.codeMR} ${f.label}`.trim();
const sorted = Object.fromEntries(Object.entries(codes).sort(([a], [b]) => a.localeCompare(b)));
process.stdout.write(JSON.stringify({ src: `pyren-web renscan.rsdb, ECU ${ecu} ${def.title} (${info.name})`, lang, codes: sorted }, null, 1) + '\n');
