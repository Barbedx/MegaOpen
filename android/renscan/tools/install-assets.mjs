// Puts the built page (dist/, from `vite build`) where the app packs it:
// android/app/src/main/assets/renscan/. The base (renscan.rsdb) and the texts (lang/) there are
// data and are left alone; only index.html and assets/ are replaced.
//
//   npm run assets            build and install
//   npm run assets -- --check build and compare only: exit 1 when the installed page differs
import fs from 'node:fs';
import path from 'node:path';

const here = path.dirname(import.meta.dirname);
const dist = path.join(here, 'dist');
const target = path.join(here, '..', 'app', 'src', 'main', 'assets', 'renscan');
const check = process.argv.includes('--check');

const files = (dir) => fs.readdirSync(dir).sort();
const built = ['index.html', ...files(path.join(dist, 'assets')).map((f) => `assets/${f}`)];
const there = ['index.html', ...(fs.existsSync(path.join(target, 'assets')) ? files(path.join(target, 'assets')) : []).map((f) => `assets/${f}`)];
const same =
  built.join() === there.join() &&
  built.every((f) => fs.existsSync(path.join(target, f)) && fs.readFileSync(path.join(dist, f)).equals(fs.readFileSync(path.join(target, f))));

if (check) {
  if (same) console.log(`the installed page is this source's build (${built.length} files)`);
  else {
    console.error(`the page in ${path.relative(process.cwd(), target)} is not this source's build:\n  built:     ${built.join(' ')}\n  installed: ${there.join(' ')}\nrun: npm run assets`);
    process.exit(1);
  }
} else {
  fs.rmSync(path.join(target, 'assets'), { recursive: true, force: true });
  for (const f of built) {
    fs.mkdirSync(path.dirname(path.join(target, f)), { recursive: true });
    fs.copyFileSync(path.join(dist, f), path.join(target, f));
  }
  console.log(`${same ? 'unchanged' : 'installed'}: ${built.join(' ')}`);
}
