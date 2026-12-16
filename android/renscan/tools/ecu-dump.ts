// Usage: node tools/ecu-dump.ts <pack.rsdb> <ecu name> [lang] [request=response ...]
// Prints what the database knows about an ECU. With request=response pairs (hex, as logged
// by the app) it also decodes every value those responses allow.
import { Pack } from '../src/db/pack.ts';
import type { DbIndex } from '../src/db/types.ts';
import { loadEcuDef, type DataRef, type Texts } from '../src/db/ecuDef.ts';
import { readDataRef, requestsFor } from '../src/db/values.ts';
import { fileSource, nodeXml } from './node-io.ts';

const [file, ecuName, ...rest] = process.argv.slice(2);
if (!file || !ecuName) {
  console.error('usage: node tools/ecu-dump.ts <pack.rsdb> <ecu name> [lang] [request=response ...]');
  process.exit(1);
}
const lang = rest.find((a) => !a.includes('=')) ?? 'RU';
const responses = new Map(
  rest.filter((a) => a.includes('=')).map((a) => a.toUpperCase().split('=') as [string, string]),
);

const pack = await Pack.open(fileSource(file));
const index = await pack.json<DbIndex>('index');
const info = index.ecus[ecuName];
if (!info) throw new Error(`no ECU ${ecuName} in the index`);
const texts = pack.has(`lang/${lang}`) ? await pack.json<Texts>(`lang/${lang}`) : {};

const t0 = performance.now();
const def = await loadEcuDef(pack, info, texts, nodeXml);
const ms = Math.round(performance.now() - t0);

const n = (o: object) => Object.keys(o).length;
console.log(`${def.title}  ${info.name}  ${info.stdType}  dst=${info.dst}  session=${info.startDiagReq}  (loaded in ${ms} ms)`);
console.log(
  `services ${n(def.services)}, mnemonics ${n(def.mnemonics)}, parameters ${n(def.parameters)}, states ${n(def.states)}, ` +
    `identifications ${n(def.identifications)}, faults ${n(def.faults)}, commands ${n(def.commands)}, dataIds ${n(def.dataIds)}`,
);
console.log(`DTC mnemonic: ${def.dtcMnemo || '-'}   erase command: ${def.eraseCommand || '-'}`);
if (def.warnings.length) console.log(`warnings (${def.warnings.length}):`, def.warnings.slice(0, 10));

const everything: DataRef[] = [];
console.log('\nScreens:');
for (const s of def.screens) {
  const refs = [...s.datarefs, ...s.functions.flatMap((f) => [...f.datarefs, ...f.subfunctions.flatMap((sf) => sf.datarefs)])];
  everything.push(...refs);
  console.log(`  ${s.name.padEnd(4)} ${s.text.padEnd(30)} functions ${s.functions.length}, entries ${refs.length}, requests ${requestsFor(def, refs).length}`);
}

if (responses.size) {
  console.log('\nDecoded from the given responses:');
  const seen = new Set<string>();
  const refs: DataRef[] = [
    ...Object.keys(def.identifications).map((name) => ({ name, type: 'Identification' })),
    ...everything,
  ];
  for (const ref of refs) {
    const key = `${ref.type} ${ref.name}`;
    if (seen.has(key)) continue;
    seen.add(key);
    const r = readDataRef(def, ref, (req) => responses.get(req.toUpperCase()));
    if (r?.ok) console.log(`  ${ref.name.padEnd(6)} ${r.label.padEnd(50)} ${r.text} ${r.unit}`);
  }
} else {
  console.log('\nFaults:');
  for (const f of Object.values(def.faults).slice(0, 8)) console.log(`  ${f.code} ${f.codeMR.padEnd(6)} ${f.label}`);
  console.log('Identification requests:', requestsFor(def, Object.keys(def.identifications).map((name) => ({ name, type: 'Identification' }))).join(' '));
}
