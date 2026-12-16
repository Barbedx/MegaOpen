// Cuts one car model out of a database pack: a small pack for an app that serves one car, and
// the texts that model uses as plain JSON files, one per language, that a person can edit.
//
//   node tools/subset.ts <pack.rsdb> <vehicle file, e.g. TCOM_086> <out dir> [langs, e.g. GB,RU]
//
// Writes <out dir>/<code>.rsdb (index, the model, its ECUs' fg/ and sg/, the scenarios they
// name; no lang/ entries, `langs` empty) and <out dir>/lang/<L>.json (id -> text, sorted by
// id, one line each) with lang/index.json, the list of the language files found there. A
// language added by hand (lang/UK.json) is just another such file: run again to list it.
import fs from 'node:fs';
import path from 'node:path';
import { Pack } from '../src/db/pack.ts';
import type { DbIndex, EcuInfo, VehicleModel } from '../src/db/types.ts';
import { FAMILY_TEXT } from '../src/diag/families.ts';
import { PackWriter } from './convert.ts';
import { fileSource } from './node-io.ts';

const base = (file: string) => file.replace(/\.[^.]+$/, '').toUpperCase();

/** The file a language's texts are written to and read from: stable order, one text a line. */
export function langFile(texts: Record<string, string>): string {
  const ids = Object.keys(texts).sort((a, b) => Number(a) - Number(b) || a.localeCompare(b));
  return `{\n${ids.map((id) => `${JSON.stringify(id)}: ${JSON.stringify(texts[id])}`).join(',\n')}\n}\n`;
}

export async function subset(packPath: string, vehFile: string, outDir: string, langs: string[]): Promise<void> {
  const pack = await Pack.open(fileSource(packPath));
  const index = await pack.json<DbIndex>('index');
  const ref = index.vehicles.find((v) => v.file === vehFile);
  if (!ref) throw new Error(`no vehicle ${vehFile} in the pack`);
  const veh = await pack.json<VehicleModel>(`veh/${vehFile}`);

  const ecus: Record<string, EcuInfo> = {};
  for (const e of [...veh.can.flatMap((n) => n.ecus), ...veh.iso.flatMap((n) => n.ecus)]) {
    if (index.ecus[e.name]) ecus[e.name] = index.ecus[e.name];
  }

  fs.mkdirSync(path.join(outDir, 'lang'), { recursive: true });
  const outPack = path.join(outDir, `${ref.code.toLowerCase()}.rsdb`);
  const w = new PackWriter(outPack);
  // The texts the code names itself: the "fault finding version" label (ecuDef.ts), the families.
  const used = new Set<string>(['51354', ...Object.values(FAMILY_TEXT)]);
  const scenarios = new Set<string>();
  const scan = (text: string) => {
    for (const m of text.matchAll(/codetext=\\?"(\d+)\\?"/g)) used.add(m[1]);
    for (const m of text.matchAll(/#\s*([\w.-]+\.xml)/gi)) scenarios.add(m[1].toLowerCase());
  };
  const done = new Set<string>();
  const copy = async (name: string) => {
    if (done.has(name) || !pack.has(name)) return;
    done.add(name);
    const text = await pack.text(name);
    scan(text);
    w.add(name, text);
  };

  w.add('index', JSON.stringify({ ...index, source: `${index.source} · ${ref.name}`, vehicles: [ref], ecus, langs: [] } satisfies DbIndex));
  w.add(`veh/${vehFile}`, JSON.stringify(veh));
  for (const info of Object.values(ecus)) {
    await copy(`fg/${base(info.modelId)}`);
    await copy(`sg/${base(info.optimizerId)}`);
  }
  for (const s of scenarios) {
    const name = `scn/${s}`;
    if (!pack.has(name)) continue;
    const text = await pack.text(name);
    // A scenario names its messages by text id in its parameters' values.
    for (const m of text.matchAll(/value="(\d+)"/g)) used.add(m[1]);
    w.add(name, text);
  }
  const { entries, bytes } = w.finish();
  console.log(`${outPack}: ${Object.keys(ecus).length} ECUs, ${entries} entries, ${bytes} bytes`);

  for (const lang of langs) {
    const all = await pack.json<Record<string, string>>(`lang/${lang}`);
    const mine: Record<string, string> = {};
    for (const id of used) if (all[id] !== undefined) mine[id] = all[id];
    const file = path.join(outDir, 'lang', `${lang}.json`);
    fs.writeFileSync(file, langFile(mine));
    console.log(`${file}: ${Object.keys(mine).length} texts, ${fs.statSync(file).size} bytes`);
  }
  const found = fs.readdirSync(path.join(outDir, 'lang')).filter((f) => /^[A-Z]{2}\.json$/.test(f)).map((f) => f.slice(0, 2)).sort();
  fs.writeFileSync(path.join(outDir, 'lang', 'index.json'), JSON.stringify(found) + '\n');
}

if (process.argv[1] && path.resolve(process.argv[1]) === path.resolve(import.meta.filename)) {
  const [packPath, vehFile, outDir, langs = 'GB'] = process.argv.slice(2);
  if (!packPath || !vehFile || !outDir) {
    console.error('usage: node tools/subset.ts <pack.rsdb> <vehicle file> <out dir> [langs]');
    process.exit(2);
  }
  await subset(packPath, vehFile, outDir, langs.split(','));
}
