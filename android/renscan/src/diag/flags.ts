/**
 * The faults of an ECU the database reads by flags (FAILFLAG: the UCH), as data for a host that reads
 * them in the background: it must count what the page shows, and it has no database.
 */
import { postfix } from '../db/calc.ts';
import type { EcuDef } from '../db/ecuDef.ts';

/**
 * The UCH's codes (`17FF00`) and the flags that tell the same fault, by the devices of its DDT files:
 * `UCH_84_J84_03_60` and `UCH_84_0B_xx_serie` list a code per fault. 9501 (INJ) has no flag in the base.
 */
export const FLAGS_OF: Record<string, string[]> = {
  '9500': ['DF001'],
  '9502': ['DF011'],
  '9503': ['DF010'],
  '9504': ['DF013'],
  '9505': ['DF012'],
  '9506': ['DF014'],
  '9507': ['DF003'],
  '9508': ['DF004'],
  '9509': ['DF015'],
  '950A': ['DF005'],
  '950D': ['DF020', 'DF021', 'DF022', 'DF023', 'DF024', 'DF025', 'DF026', 'DF032', 'DF033', 'DF034', 'DF035'],
  '950E': ['DF027'],
  '9209': ['DF002', 'DF029', 'DF030', 'DF147'],
};

/**
 * What 9500 alone stands for: `UCH_84_J84_05_00`'s and `UCH_84P2_85`'s «UCH DTC unique», one code for these
 * flags. Not the cards' batteries (DF005) nor the tyres' sensors, which that device does not list.
 */
export const UNIQUE = [...Object.entries(FLAGS_OF).flatMap(([c, f]) => (c === '950A' ? [] : f)), 'DF031', 'DF072', 'DF073', 'DF074', 'DF075'];

export interface FlagData {
  /** Each flag: its bits (`request:byte:bit:length`, byte from 1, bit from the MSB) and the two formulas over them ([postfix], `v0` = the first of `in`). */
  list: { code: string; name: string; in: string[]; on: string; state: string }[];
  /** The codes of `17FF00` that repeat a flag, and what 9500 alone stands for. */
  same: Record<string, string[]>;
  unique: string[];
}

export function flagData(def: Pick<EcuDef, 'faults' | 'mnemonics'>): FlagData {
  const list: FlagData['list'] = [];
  for (const f of Object.values(def.faults).sort((a, b) => a.code.localeCompare(b.code))) {
    if (!f.infoPeriod) continue; // no state formula: never shown (EcuSession.hit)
    const names = [...new Set([...f.mnemos, ...f.infoPeriodMnemos])];
    list.push({
      code: f.code,
      name: f.label,
      in: names.map((n) => {
        const m = def.mnemonics[n];
        if (!m || m.littleEndian || m.type !== 'UNUM8') throw new Error(`ознака ${f.code}: ${n} не описано`);
        return [m.request, m.startByte, m.startBit, m.bits].join(':').toUpperCase();
      }),
      on: f.computation ? postfix(f.computation, names) : '1',
      state: postfix(f.infoPeriod, names),
    });
  }
  return { list, same: FLAGS_OF, unique: UNIQUE };
}
