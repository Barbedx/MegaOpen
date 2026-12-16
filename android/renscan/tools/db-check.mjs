// Usage: node tools/db-check.mjs <unpacked pyrendata dir>
// Parses every *.p file and prints totals; a quick integrity check of the database and of the reader.
import fs from 'node:fs';
import path from 'node:path';
import { unpickle } from './pickle.mjs';

const root = process.argv[2];
if (!root) throw new Error('usage: node tools/db-check.mjs <dir>');
const BS = String.fromCharCode(92);
const dirs = ['EcuRenault/Sessions', 'Location'];
let files = 0, keys = 0;
const bad = [];
const kinds = new Map();
for (const dir of dirs) {
  for (const name of fs.readdirSync(path.join(root, dir))) {
    if (!name.endsWith('.p')) continue;
    files++;
    try {
      const d = unpickle(fs.readFileSync(path.join(root, dir, name)));
      for (const k of d.keys()) {
        keys++;
        if (dir.endsWith('Sessions')) {
          const kind = k.split(BS)[0].replace(/^DF_.*/, 'DF_*').replace(/^D\d+$/, 'D#');
          kinds.set(kind, (kinds.get(kind) ?? 0) + 1);
        }
      }
    } catch (e) {
      bad.push(`${dir}/${name}: ${e.message}`);
    }
  }
}
console.log({ files, keys, failed: bad.length });
bad.slice(0, 20).forEach((b) => console.log('  ' + b));
console.log([...kinds].sort((a, b) => b[1] - a[1]).map(([k, n]) => `${k}=${n}`).join('  '));
