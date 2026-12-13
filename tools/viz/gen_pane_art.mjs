// The still pictures for the pane and the sprites MusicViz draws, made here
// and written as src/display/PaneArt.h (data, not edited by hand). The cow
// is the OEM "animals on the road" warning's cow (box 5, FW 0x090F6F02, in
// web/preview/ref/oem-pictures.json), cut out of its triangle and redrawn
// clean; the tryzub is PaneImages' kTryzubSmall.
//
//   node tools/viz/gen_pane_art.mjs [pngDir]
import fs from 'node:fs';
import path from 'node:path';
import { Canvas, glassPNG, sheetPNG, ascii } from './glass.mjs';

const ROOT = path.resolve(path.dirname(new URL(import.meta.url).pathname.replace(/^\/([A-Za-z]:)/, '$1')), '..', '..');
const hexList = s => s.match(/0x[0-9A-Fa-f]{2}/g).map(h => parseInt(h, 16));
const paneSrc = fs.readFileSync(path.join(ROOT, 'src', 'display', 'PaneImages.h'), 'utf8');
const TRYZUB_SMALL = hexList(paneSrc.match(/kTryzubSmall\[186\]\s*=\s*\{([^}]+)\}/)[1]);


// The cow, 30x18: the OEM cow's pose (facing left, head low, horns, four legs)
// drawn clean: a lit outline, three filled spots, the head lit with a dark eye
// and nostril; everything within a pixel of it dark, so it reads on any ground.
function cowRows() {
  const W = 30, H = 18, g = Array.from({ length: H }, () => new Array(W).fill(0));
  const set = (x, y, v = 1) => { if (x >= 0 && y >= 0 && x < W && y < H) g[y][x] = v; };
  const ell = (cx, cy, rx, ry) => (x, y) => ((x - cx) / rx) ** 2 + ((y - cy) / ry) ** 2 <= 1;
  const body = (x, y) => x >= 9 && x <= 27 && y >= 4 && y <= 12 && !((x === 9 || x === 27) && (y === 4 || y === 12));
  for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) {
    if (body(x, y)) { const edge = !body(x - 1, y) || !body(x + 1, y) || !body(x, y - 1) || !body(x, y + 1); set(x, y, edge ? 1 : 2); }
    if (ell(15, 7, 2.6, 1.8)(x, y) || ell(23, 9, 2.2, 1.6)(x, y) || ell(20, 4.6, 1.6, 1.0)(x, y)) if (body(x, y)) set(x, y);
    if (ell(5, 7, 3.6, 3.2)(x, y)) set(x, y);
  }
  set(5, 6, 2); set(2, 9, 2);                                   // the eye, the nostril
  set(3, 2); set(2, 1); set(7, 2); set(8, 1);                  // the horns
  set(0, 5); set(1, 5); set(9, 5);                             // the ears
  for (const x of [10, 13, 23, 26]) for (let y = 13; y <= 16; y++) { set(x, y); set(x + 1, y); }
  set(18, 13); set(19, 13); set(20, 13); set(19, 14);          // the udder
  set(28, 5); set(29, 6); set(29, 7); set(29, 8); set(29, 9); set(28, 10); set(29, 10); set(28, 11); // the tail
  const lit = (x, y) => x >= 0 && y >= 0 && x < W && y < H && g[y][x] === 1;
  return g.map((r, y) => r.map((v, x) => v === 1 ? '#' : v === 2 ? '.' :
    [[-1, 0], [1, 0], [0, -1], [0, 1], [-1, -1], [1, 1], [-1, 1], [1, -1]].some(([dx, dy]) => lit(x + dx, y + dy)) ? '.' : ' ').join(''));
}

// ---- sprites: '#' lit, '.' dark (cleared under it), ' ' left as it was ----
export const SPRITES = {
  // the OEM cow, facing left: drawn by cowRows() below
  cow: cowRows(),
  // the saucer: a dome, the rim with its lights, the underside
  ufo: [
    '...........######...........',
    '.........##......##.........',
    '........#..........#........',
    '........#..........#........',
    '.....################........',
    '...##..................##...',
    '.##..##..##..##..##..##..##.',
    '#..##..##..##..##..##..##..#',
    '.##....................##...',
    '...####################.....',
    '.......#..#..#..#..#........',
  ].map(r => r.padEnd(28, '.')),
};

const fixSprite = rows => { const w = Math.max(...rows.map(r => r.length)); return rows.map(r => r.padEnd(w, ' ')); };
for (const k in SPRITES) SPRITES[k] = fixSprite(SPRITES[k]);

const STARS = [[3, 3], [9, 6], [5, 12], [14, 2], [40, 3], [44, 9], [36, 1], [46, 15], [2, 19], [43, 20], [31, 5]];

function cowUfo() {
  const c = new Canvas();
  for (const [x, y] of STARS) c.set(x, y);
  // the beam: a dithered cone from the saucer to the ground, its edges dotted
  const top = 13, bot = 44, l0 = 17, r0 = 30, l1 = 7, r1 = 40;
  const edge = (y, a, b) => a + (b - a) * (y - top) / (bot - top);
  c.fill((x, y) => y >= top && y <= bot && x >= edge(y, l0, l1) && x <= edge(y, r0, r1), 1, 3);
  for (let y = top; y <= bot; y += 2) { c.set(edge(y, l0, l1), y); c.set(edge(y, r0, r1), y); }
  c.art(10, 2, SPRITES.ufo);
  c.art(9, 21, SPRITES.cow);
  // the ground, a few tufts
  c.line(0, 45, 47, 45);
  for (const x of [2, 5, 42, 45]) { c.set(x, 44); c.set(x + 1, 43); }
  return c.bits();
}

function sunflower() {
  const c = new Canvas(), cx = 24, cy = 17;
  // twelve petals, each a filled ellipse pointing out of the centre
  for (let k = 0; k < 12; k++) {
    const a = k * Math.PI / 6, ux = Math.cos(a), uy = Math.sin(a), px = cx + ux * 11.5, py = cy + uy * 11.5;
    c.fill((x, y) => { const dx = x - px, dy = y - py, u = dx * ux + dy * uy, v = -dx * uy + dy * ux; return (u * u) / 30 + (v * v) / 5 <= 1; });
  }
  c.fill((x, y) => (x - cx) ** 2 + (y - cy) ** 2 <= 9.2 ** 2, 0);          // a dark ring round the centre
  c.fill((x, y) => (x - cx) ** 2 + (y - cy) ** 2 <= 7.6 ** 2, 1, 8);        // the seeds, a checker
  c.fill((x, y) => (x - cx) ** 2 + (y - cy) ** 2 <= 7.6 ** 2 && (x - cx) ** 2 + (y - cy) ** 2 > 6.4 ** 2);
  // the stem, two leaves
  c.fill((x, y) => y > 30 && (x === 23 || x === 24));
  const leaf = (px, py, ux, uy) => c.fill((x, y) => { const dx = x - px, dy = y - py, u = dx * ux + dy * uy, v = -dx * uy + dy * ux; return u * u / 36 + v * v / 4 <= 1; });
  leaf(17, 38, 0.8, 0.6); leaf(31, 35, -0.8, 0.6);
  c.line(14, 36, 22, 41, 0); c.line(34, 33, 26, 38, 0);   // the leaves' veins
  return c.bits();
}

function nightRoad() {
  const c = new Canvas(), hz = 26, vx = 24;
  for (const [x, y] of STARS) if (y < 20) c.set(x, y);
  // the moon: a crescent
  c.fill((x, y) => (x - 37) ** 2 + (y - 8) ** 2 <= 30 && (x - 39.5) ** 2 + (y - 6.5) ** 2 > 24);
  // the hills on the horizon
  const hill = x => hz - Math.max(0, 6 - Math.abs(x - 9) * 0.6, 4 - Math.abs(x - 30) * 0.35, 5 - Math.abs(x - 44) * 0.5);
  c.fill((x, y) => y >= hill(x) && y < hz);
  c.line(0, hz, 47, hz);
  // the road to the vanishing point, its centre line dashed by perspective
  c.line(vx - 2, hz, 0, 47); c.line(vx + 2, hz, 47, 47);
  for (const [a, b] of [[28, 29], [32, 34], [37, 41], [44, 47]]) c.fill((x, y) => y >= a && y <= b && Math.abs(x - vx) <= (y - hz) / 12);
  // the fields beside the road, sparse
  c.fill((x, y) => y > hz + 1 && (x < vx - 2 - (y - hz) * (vx - 2) / 21 - 1 || x > vx + 2 + (y - hz) * (45 - vx - 2) / 21 + 1), 1, 1);
  return c.bits();
}

function tryzubHeart() {
  const c = new Canvas();
  // the heart: (x^2 + y^2 - 1)^3 <= x^2 y^3, 46 wide
  c.fill((x, y) => { const X = (x - 23.5) / 20, Y = (22 - y) / 19.5; const q = X * X + Y * Y - 1; return q * q * q - X * X * Y * Y * Y <= 0; });
  // the tryzub cut out of it, rows 0..30 of kTryzubSmall, moved down
  for (let y = 0; y < 31; y++) for (let x = 0; x < 48; x++) if ((TRYZUB_SMALL[y * 6 + (x >> 3)] >> (7 - (x & 7))) & 1) c.set(x, y + 9, 2);
  return c.bits();
}

export const PICTURES = { cow_ufo: cowUfo(), sunflower: sunflower(), night_road: nightRoad(), tryzub_heart: tryzubHeart() };

// ---- the header ----
const spriteBytes = rows => {
  const w = rows[0].length, stride = (w + 7) >> 3, out = [], mask = [];
  for (const r of rows) for (let b = 0; b < stride; b++) {
    let v = 0, m = 0;
    for (let i = 0; i < 8; i++) { const ch = r[b * 8 + i]; if (ch === '#') v |= 0x80 >> i; if (ch === '#' || ch === '.') m |= 0x80 >> i; }
    out.push(v); mask.push(m);
  }
  return { w, h: rows.length, stride, out, mask };
};
const hex = (a, ind = '        ', per = 12) => a.map(b => '0x' + b.toString(16).toUpperCase().padStart(2, '0')).reduce((s, h, i) => s + (i % per ? ' ' : (i ? '\n' : '') + ind) + h + ',', '');
const NAMES = { cow_ufo: 'kCowUfo', sunflower: 'kSunflower', night_road: 'kNightRoad', tryzub_heart: 'kTryzubHeart' };
const NOTES = { cow_ufo: 'a saucer takes the OEM cow up its beam', sunflower: 'a sunflower', night_road: 'a road to the horizon under the moon', tryzub_heart: 'the tryzub cut out of a heart' };
let h = `#pragma once
#include <stdint.h>

// Still pictures and sprites for the pane, 48x48 in the pane's own format
// (row-major, 6 bytes a row, MSB-first). Generated by tools/viz/gen_pane_art.mjs:
// do not edit, change the script and run it again.
namespace MegaOpen
{
namespace PaneArt
{
`;
for (const [k, n] of Object.entries(NAMES)) h += `    // ${NOTES[k]}\n    inline constexpr uint8_t ${n}[288] = {\n${hex(PICTURES[k], '        ', 6)}\n    };\n\n`;
h += `    // A sprite: w x h, stride bytes a row, MSB-first; mask = the pixels it owns
    // (lit or dark), the rest of its box shows through.
    struct Sprite { uint8_t w, h, stride; const uint8_t* bits; const uint8_t* mask; };
`;
for (const [k, rows] of Object.entries(SPRITES)) {
  const s = spriteBytes(rows), N = k[0].toUpperCase() + k.slice(1);
  h += `\n    inline constexpr uint8_t k${N}Bits[${s.out.length}] = {\n${hex(s.out, '        ', s.stride * 2)}\n    };\n`;
  h += `    inline constexpr uint8_t k${N}Mask[${s.mask.length}] = {\n${hex(s.mask, '        ', s.stride * 2)}\n    };\n`;
  h += `    inline constexpr Sprite k${N}{${s.w}, ${s.h}, ${s.stride}, k${N}Bits, k${N}Mask};\n`;
}
h += '}\n}\n';

if (process.argv[1] && process.argv[1].endsWith('gen_pane_art.mjs')) {
  fs.writeFileSync(path.join(ROOT, 'src', 'display', 'PaneArt.h'), h);
  const dir = process.argv[2];
  if (dir) {
    fs.mkdirSync(dir, { recursive: true });
    for (const [k, b] of Object.entries(PICTURES)) fs.writeFileSync(path.join(dir, 'still_' + k + '.png'), glassPNG(b, 6));
    const tz = hexList(paneSrc.match(/kTryzub\[288\]\s*=\s*\{([^}]+)\}/)[1]);
    fs.writeFileSync(path.join(dir, 'stills_sheet.png'), sheetPNG([tz, ...Object.values(PICTURES)], 5));
  }
  if (process.env.ASCII) for (const [k, b] of Object.entries(PICTURES)) console.log(k + '\n' + ascii(b) + '\n');
  console.log('src/display/PaneArt.h written');
}
