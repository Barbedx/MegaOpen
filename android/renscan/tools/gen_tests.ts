/**
 * The requests of the actuators' tests, byte for byte as the base has them, by the block's address: the only `30`,
 * `31`, `32` that leave this app (src/diag/release.ts and RenScanTests.kt, both written by `npm run tests:list`).
 * The base has no test with a value to fill in, so the list is whole. tests/release.test.ts holds it to the base.
 */
import { writeFileSync } from 'node:fs';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { loadEcuDef } from '../src/db/ecuDef.ts';
import { Pack } from '../src/db/pack.ts';
import type { DbIndex } from '../src/db/types.ts';
import { DEFAULT_TX } from '../src/diag/addr.ts';
import { BOARD_TX } from '../src/diag/boardLink.ts';
import { testRequests } from '../src/diag/release.ts';
import { fileSource, nodeXml } from './node-io.ts';

const HERE = import.meta.dirname;
export const TS_FILE = path.join(HERE, '../src/diag/tests.ts');
export const KT_FILE = path.join(HERE, '../../app/src/main/java/ua/megaopen/companion/diag/RenScanTests.kt');

export async function testsOfBase(): Promise<Record<string, string[]>> {
  const pack = await Pack.open(fileSource(path.join(HERE, '../../app/src/main/assets/renscan/renscan.rsdb')));
  const index = await pack.json<DbIndex>('index');
  const by: Record<string, Set<string>> = {};
  for (const info of Object.values(index.ecus)) {
    const tx = DEFAULT_TX[info.dst.toUpperCase()] ?? '';
    if (!BOARD_TX.includes(tx)) continue;
    const def = await loadEcuDef(pack, info, {}, nodeXml).catch(() => null);
    if (def) for (const r of testRequests(def)) (by[tx] ??= new Set()).add(r);
  }
  return Object.fromEntries(Object.keys(by).sort().map((tx) => [tx, [...by[tx]].sort()]));
}

const wrap = (list: string[], pad: string): string => {
  const lines = [''];
  for (const r of list) {
    if (lines.at(-1)!.length + r.length > 110) lines.push('');
    lines[lines.length - 1] += `${lines.at(-1) ? ' ' : ''}${r}`;
  }
  return lines.map((l, i) => `${pad}'${l}${i < lines.length - 1 ? ' ' : ''}'`).join(' +\n');
};
export const tsText = (t: Record<string, string[]>): string =>
  `// Written by tools/gen_tests.ts from the base: do not edit.\n/** The requests of the actuators' tests by the block's address. */\nexport const TESTS: Record<string, string> = {\n${Object.entries(t).map(([tx, l]) => `  '${tx}':\n${wrap(l, '    ')},\n`).join('')}};\n`;
export const ktText = (t: Record<string, string[]>): string =>
  `package ua.megaopen.companion.diag\n\n// Written by android/renscan/tools/gen_tests.ts from the base: do not edit.\n/** The requests of the actuators' tests by the block's address: the only \`30\`, \`31\`, \`32\` the tab may send. */\nobject RenScanTests {\n    val BY_TX: Map<Int, Set<String>> = mapOf(\n${Object.entries(t).map(([tx, l]) => `        0x${tx} to (\n${wrap(l, '            ').replaceAll("'", '"')}\n        ).split(' ').toSet(),\n`).join('')}    )\n}\n`;

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const t = await testsOfBase();
  writeFileSync(TS_FILE, tsText(t));
  writeFileSync(KT_FILE, ktText(t));
  console.log(Object.entries(t).map(([tx, l]) => `${tx}: ${l.length}`).join(', '));
}
