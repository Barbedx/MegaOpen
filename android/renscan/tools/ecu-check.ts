// Usage: node tools/ecu-check.ts <pack.rsdb>
// Loads the definition of every ECU in the pack and compiles every formula with dummy values.
// Prints what fails; a healthy database gives zeros.
import { Pack } from '../src/db/pack.ts';
import type { DbIndex } from '../src/db/types.ts';
import { calculate } from '../src/db/calc.ts';
import { ecuEntries, loadEcuDef } from '../src/db/ecuDef.ts';
import { fileSource, nodeXml } from './node-io.ts';

const file = process.argv[2];
if (!file) {
  console.error('usage: node tools/ecu-check.ts <pack.rsdb>');
  process.exit(1);
}
const pack = await Pack.open(fileSource(file));
const index = await pack.json<DbIndex>('index');

const t0 = performance.now();
const done = new Set<string>();
const stats = { ecus: 0, loadErrors: 0, formulas: 0, formulaErrors: 0, noRequest: 0, warnings: 0 };
const badFormulas = new Map<string, string>();
const loadErrors: string[] = [];

for (const info of Object.values(index.ecus)) {
  const entries = ecuEntries(pack, info);
  if (!entries) continue;
  const key = `${entries.fg} ${entries.sg}`;
  if (done.has(key)) continue;
  done.add(key);
  stats.ecus++;
  let def;
  try {
    def = await loadEcuDef(pack, info, {}, nodeXml);
  } catch (e) {
    stats.loadErrors++;
    loadErrors.push(`${info.name}: ${(e as Error).message}`);
    continue;
  }
  stats.warnings += def.warnings.length;
  const check = (kind: string, computation: string, mnemos: string[], raw: boolean) => {
    if (!computation) return;
    stats.formulas++;
    for (const m of mnemos) if (!def.mnemonics[m]?.request) stats.noRequest++;
    try {
      calculate(computation, Object.fromEntries(mnemos.map((m) => [m, raw ? '31' : 1])));
    } catch (e) {
      stats.formulaErrors++;
      if (badFormulas.size < 40) badFormulas.set(computation.slice(0, 160), `${kind} ${info.name}: ${(e as Error).message}`);
    }
  };
  for (const p of Object.values(def.parameters)) check('Parameter', p.computation, p.mnemos, p.computation.includes('$('));
  for (const s of Object.values(def.states)) check('State', s.computation, s.mnemos, false);
  for (const i of Object.values(def.identifications)) check('Identification', i.computation, i.mnemos, true);
  for (const f of Object.values(def.faults)) {
    check('Fault', f.computation, f.mnemos, false);
    check('Fault.InfoComp', f.infoComp, f.infoCompMnemos, false);
    check('Fault.InfoPeriod', f.infoPeriod, f.infoPeriodMnemos, false);
  }
}

console.log({ ...stats, seconds: Math.round((performance.now() - t0) / 1000) });
for (const e of loadErrors.slice(0, 20)) console.log('LOAD', e);
for (const [f, why] of badFormulas) console.log('FORMULA', why, '\n   ', f);
