// A 48x48 pane bitmap (288 bytes, row-major, MSB-first) as a PNG that looks
// like the glass (the editor's day palette), and a 1-bit canvas to draw on.
import zlib from 'node:zlib';

export const W = 48, H = 48, BYTES = 288;

const CRC = new Int32Array(256).map((_, n) => { let c = n; for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1; return c; });
const crc = b => { let c = -1; for (const x of b) c = CRC[(c ^ x) & 255] ^ (c >>> 8); return (c ^ -1) >>> 0; };
function chunk(t, d) {
  const len = Buffer.alloc(4); len.writeUInt32BE(d.length);
  const td = Buffer.concat([Buffer.from(t), d]), c = Buffer.alloc(4); c.writeUInt32BE(crc(td));
  return Buffer.concat([len, td, c]);
}
export function png(w, h, rgb) {
  const raw = Buffer.alloc((w * 3 + 1) * h);
  for (let y = 0; y < h; y++) { raw[y * (w * 3 + 1)] = 0; rgb.copy(raw, y * (w * 3 + 1) + 1, y * w * 3, (y + 1) * w * 3); }
  const ihdr = Buffer.alloc(13); ihdr.writeUInt32BE(w); ihdr.writeUInt32BE(h, 4); ihdr[8] = 8; ihdr[9] = 2;
  return Buffer.concat([Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]), chunk('IHDR', ihdr), chunk('IDAT', zlib.deflateSync(raw)), chunk('IEND', Buffer.alloc(0))]);
}

const BG = [0x17, 0x09, 0x08], OFF = [0x22, 0x0e, 0x0b], ON = [0xff, 0x4b, 0x1f];
// bits -> RGB buffer, `s` screen pixels per dot (s-1 lit, 1 gap), `pad` border.
export function glassRGB(bits, s = 6, pad = 8) {
  const w = W * s + pad * 2, h = H * s + pad * 2, out = Buffer.alloc(w * h * 3);
  for (let i = 0; i < w * h; i++) out.set(BG, i * 3);
  for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) {
    const on = (bits[y * 6 + (x >> 3)] >> (7 - (x & 7))) & 1, c = on ? ON : OFF;
    for (let dy = 0; dy < s - 1; dy++) for (let dx = 0; dx < s - 1; dx++) out.set(c, ((pad + y * s + dy) * w + pad + x * s + dx) * 3);
  }
  return { w, h, rgb: out };
}
export const glassPNG = (bits, s, pad) => { const g = glassRGB(bits, s, pad); return png(g.w, g.h, g.rgb); };

// Several pictures side by side with gaps (a contact sheet).
export function sheetPNG(list, s = 5, cols = list.length) {
  const tiles = list.map(b => glassRGB(b, s, 6)), tw = tiles[0].w, th = tiles[0].h, rows = Math.ceil(list.length / cols);
  const w = tw * cols, h = th * rows, out = Buffer.alloc(w * h * 3);
  tiles.forEach((t, i) => {
    const ox = (i % cols) * tw, oy = Math.floor(i / cols) * th;
    for (let y = 0; y < th; y++) t.rgb.copy(out, ((oy + y) * w + ox) * 3, y * tw * 3, (y + 1) * tw * 3);
  });
  return png(w, h, out);
}

const BAYER = [0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5];
export class Canvas {
  constructor() { this.b = new Uint8Array(BYTES); }
  in(x, y) { return x >= 0 && y >= 0 && x < W && y < H; }
  get(x, y) { return this.in(x, y) && (this.b[y * 6 + (x >> 3)] >> (7 - (x & 7))) & 1; }
  set(x, y, on = 1) {
    x = Math.round(x); y = Math.round(y);
    if (!this.in(x, y)) return;
    const m = 0x80 >> (x & 7);
    if (on === 2) this.b[y * 6 + (x >> 3)] ^= m; else if (on) this.b[y * 6 + (x >> 3)] |= m; else this.b[y * 6 + (x >> 3)] &= ~m;
  }
  line(x0, y0, x1, y1, on = 1) {
    const n = Math.max(Math.abs(x1 - x0), Math.abs(y1 - y0), 1);
    for (let i = 0; i <= n; i++) this.set(x0 + (x1 - x0) * i / n, y0 + (y1 - y0) * i / n, on);
  }
  // Pixels where test(x,y) holds: on, or dithered to `level` 0..16.
  fill(test, on = 1, level = 16) {
    for (let y = 0; y < H; y++) for (let x = 0; x < W; x++)
      if (test(x, y) && BAYER[(y & 3) * 4 + (x & 3)] < level) this.set(x, y, on);
  }
  // ASCII art: '#' on, '.' off (cleared), ' ' untouched. Top-left at (x, y).
  art(x, y, rows, flip = false) {
    rows.forEach((r, j) => [...r].forEach((ch, i) => {
      const xx = flip ? x + r.length - 1 - i : x + i;
      if (ch === '#') this.set(xx, y + j, 1); else if (ch === '.') this.set(xx, y + j, 0);
    }));
  }
  bits() { return Array.from(this.b); }
}
export const fromBits = a => { const c = new Canvas(); c.b.set(a); return c; };
export const ascii = bits => Array.from({ length: H }, (_, y) => Array.from({ length: W }, (_, x) => (bits[y * 6 + (x >> 3)] >> (7 - (x & 7))) & 1 ? '#' : '.').join('')).join('\n');
