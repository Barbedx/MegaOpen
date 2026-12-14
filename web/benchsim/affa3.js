/* Copied verbatim from feat/screen-editor:web/preview/affa3.js (d509964): the
   screen editor's glass renderer, used here by the bench emulator's page
   (web/benchsim/index.html). Change it there, then copy it again. */
/* AFFA3 glass preview: a screen description in, the panel's pixels out.

   Pure JS, no DOM in the core: AFFA3.render(screen) returns a frame buffer
   {w, h, px} (px: Uint8Array, 1 = lit) that a canvas (AFFA3.paint) or a PNG
   writer (tools/build_preview.mjs) turns into an image. The same file runs in
   the browser (global AFFA3) and in node (module.exports).

   Geometry is in panel pixels, measured on photos of the glass in the car,
   the ruler being the bitmaps the board sends (the OEM arrow, 28x28; the
   thermometer, 22x45): the 21 05 box and the B3 52 street put their vertical
   line at the same x (187), which is what ties the two together. What each
   number rests on and how sure it is: docs/design/screen-preview.md.

   The big font: 8x11 caps, 2-px stems, 1-px bars, 11-px pitch (22 cells fill
   the full-width row). It is built from a 5x7 base: columns 0,1,1,2,3,3,4,
   then one px bolder to the right; rows stretched to 11 (caps) / 8 (x-height).
   The clock cells use it with 2-px bars. A reconstruction, not the panel's
   ROM: shapes are close, a glyph here and there differs. */
(function (root) {
  'use strict';

  const W = 260, H = 60;            // the glass the car's bezel shows
  const LINE_X = 187;               // the vertical line before the picture (box and street)
  const PIC_X = 204, PIC_Y = 1;     // the picture beside it
  const PITCH = 11, SMALL_PITCH = 6;

  /* ---- the 5x7 base font (rows top to bottom, 5 bits, MSB left; row 7 = descender) ---- */
  const BASE = {};
  const def = (ch, hex) => { BASE[ch] = hex.split(' ').map(h => parseInt(h, 16)); };
  [[' ', '00 00 00 00 00 00 00 00'], ['!', '04 04 04 04 04 00 04 00'], ['"', '0A 0A 0A 00 00 00 00 00'],
   ['#', '0A 0A 1F 0A 1F 0A 0A 00'], ['$', '04 0F 14 0E 05 1E 04 00'], ['%', '18 19 02 04 08 13 03 00'],
   ['&', '0C 12 14 08 15 12 0D 00'], ["'", '0C 04 08 00 00 00 00 00'], ['(', '02 04 08 08 08 04 02 00'],
   [')', '08 04 02 02 02 04 08 00'], ['*', '00 04 15 0E 15 04 00 00'], ['+', '00 04 04 1F 04 04 00 00'],
   [',', '00 00 00 00 0C 04 08 00'], ['-', '00 00 00 1F 00 00 00 00'], ['.', '00 00 00 00 00 0C 0C 00'],
   ['/', '00 01 02 04 08 10 00 00'], ['0', '0E 11 13 15 19 11 0E 00'], ['1', '04 0C 04 04 04 04 0E 00'],
   ['2', '0E 11 01 02 04 08 1F 00'], ['3', '1F 02 04 02 01 11 0E 00'], ['4', '02 06 0A 12 1F 02 02 00'],
   ['5', '1F 10 1E 01 01 11 0E 00'], ['6', '06 08 10 1E 11 11 0E 00'], ['7', '1F 01 02 04 08 08 08 00'],
   ['8', '0E 11 11 0E 11 11 0E 00'], ['9', '0E 11 11 0F 01 02 0C 00'], [':', '00 0C 0C 00 0C 0C 00 00'],
   [';', '00 0C 0C 00 0C 04 08 00'], ['<', '02 04 08 10 08 04 02 00'], ['=', '00 00 1F 00 1F 00 00 00'],
   ['>', '08 04 02 01 02 04 08 00'], ['?', '0E 11 01 02 04 00 04 00'], ['@', '0E 11 01 0D 15 15 0E 00'],
   ['A', '0E 11 11 11 1F 11 11 00'], ['B', '1E 11 11 1E 11 11 1E 00'], ['C', '0E 11 10 10 10 11 0E 00'],
   ['D', '1C 12 11 11 11 12 1C 00'], ['E', '1F 10 10 1E 10 10 1F 00'], ['F', '1F 10 10 1E 10 10 10 00'],
   ['G', '0E 11 10 17 11 11 0F 00'], ['H', '11 11 11 1F 11 11 11 00'], ['I', '0E 04 04 04 04 04 0E 00'],
   ['J', '07 02 02 02 02 12 0C 00'], ['K', '11 12 14 18 14 12 11 00'], ['L', '10 10 10 10 10 10 1F 00'],
   ['M', '11 1B 15 15 11 11 11 00'], ['N', '11 11 19 15 13 11 11 00'], ['O', '0E 11 11 11 11 11 0E 00'],
   ['P', '1E 11 11 1E 10 10 10 00'], ['Q', '0E 11 11 11 15 12 0D 00'], ['R', '1E 11 11 1E 14 12 11 00'],
   ['S', '0F 10 10 0E 01 01 1E 00'], ['T', '1F 04 04 04 04 04 04 00'], ['U', '11 11 11 11 11 11 0E 00'],
   ['V', '11 11 11 11 11 0A 04 00'], ['W', '11 11 11 15 15 15 0A 00'], ['X', '11 11 0A 04 0A 11 11 00'],
   ['Y', '11 11 11 0A 04 04 04 00'], ['Z', '1F 01 02 04 08 10 1F 00'], ['[', '0E 08 08 08 08 08 0E 00'],
   ['\\', '00 10 08 04 02 01 00 00'], [']', '0E 02 02 02 02 02 0E 00'], ['^', '04 0A 11 00 00 00 00 00'],
   ['_', '00 00 00 00 00 00 1F 00'], ['`', '08 04 02 00 00 00 00 00'], ['a', '00 00 0E 01 0F 11 0F 00'],
   ['b', '10 10 16 19 11 11 1E 00'], ['c', '00 00 0E 10 10 11 0E 00'], ['d', '01 01 0D 13 11 11 0F 00'],
   ['e', '00 00 0E 11 1F 10 0E 00'], ['f', '06 09 08 1C 08 08 08 00'], ['g', '00 00 0F 11 11 0F 01 0E'],
   ['h', '10 10 16 19 11 11 11 00'], ['i', '04 00 0C 04 04 04 0E 00'], ['j', '02 00 06 02 02 02 12 0C'],
   ['k', '10 10 12 14 18 14 12 00'], ['l', '0C 04 04 04 04 04 0E 00'], ['m', '00 00 1A 15 15 11 11 00'],
   ['n', '00 00 16 19 11 11 11 00'], ['o', '00 00 0E 11 11 11 0E 00'], ['p', '00 00 1E 11 11 1E 10 10'],
   ['q', '00 00 0F 11 11 0F 01 01'], ['r', '00 00 16 19 10 10 10 00'], ['s', '00 00 0E 10 0E 01 1E 00'],
   ['t', '08 08 1C 08 08 09 06 00'], ['u', '00 00 11 11 11 13 0D 00'], ['v', '00 00 11 11 11 0A 04 00'],
   ['w', '00 00 11 11 15 15 0A 00'], ['x', '00 00 11 0A 04 0A 11 00'], ['y', '00 00 11 11 11 0F 01 0E'],
   ['z', '00 00 1F 02 04 08 1F 00'], ['{', '02 04 04 08 04 04 02 00'], ['|', '04 04 04 04 04 04 04 00'],
   ['}', '08 04 04 02 04 04 08 00'], ['~', '00 00 08 15 02 00 00 00'], ['°', '0C 12 12 0C 00 00 00 00'],
  ].forEach(([c, h]) => def(c, h));
  const baseOf = ch => BASE[ch] || BASE['?'];

  /* A glyph: {w, h, rows: array of bit arrays}. */
  const cache = {};
  function bits5(v) { return [16, 8, 4, 2, 1].map(m => (v & m) ? 1 : 0); }

  function small(ch) {
    const k = 's' + ch; if (cache[k]) return cache[k];
    const rows = baseOf(ch).map(bits5);
    return (cache[k] = { w: 5, h: 8, rows });
  }

  // Caps rows 0..6 -> 11 rows; a glyph with nothing in rows 0..1 (x-height)
  // stretches rows 2..6 to 8 so its bars stay 1 px; the descender row -> 2.
  const CAPS = [1, 2, 2, 1, 2, 2, 1], XH = [0, 0, 1, 3, 1, 2, 1];
  function big(ch) {
    const k = 'b' + ch; if (cache[k]) return cache[k];
    const b = baseOf(ch), lower = !b[0] && !b[1] && b.slice(2).some(v => v);
    const rep = lower ? XH : CAPS, rows = [];
    if (lower) rows.push(Array(8).fill(0), Array(8).fill(0), Array(8).fill(0));
    for (let r = 0; r < 8; r++) {
      const thin = bits5(b[r]), wide = [0, 1, 1, 2, 3, 3, 4].map(i => thin[i]);
      const bold = Array.from({ length: 8 }, (_, x) => (wide[x] || wide[x - 1]) ? 1 : 0);
      const n = r === 7 ? 2 : rep[r];
      for (let i = 0; i < n; i++) rows.push(bold.slice());
    }
    return (cache[k] = { w: 8, h: rows.length, rows });
  }
  // The clock cells' digits: the big glyph with 2-px bars, same height (the
  // top half grows down, the bottom half up).
  function heavy(ch) {
    const k = 'h' + ch; if (cache[k]) return cache[k];
    const g = big(ch).rows, rows = g.map((r, y) => r.map((v, x) =>
      (v || (y > 0 && y < 5 && g[y - 1][x]) || (y >= 5 && y < 10 && g[y + 1][x])) ? 1 : 0));
    return (cache[k] = { w: 8, h: rows.length, rows });
  }

  /* ---- the frame buffer ---- */
  function Fb(w, h) { this.w = w; this.h = h; this.px = new Uint8Array(w * h); this.clip = null; }
  Fb.prototype.set = function (x, y, v) {
    if (x < 0 || y < 0 || x >= this.w || y >= this.h) return;
    const c = this.clip; if (c && (x < c[0] || x >= c[2] || y < c[1] || y >= c[3])) return;
    this.px[y * this.w + x] = v === undefined ? 1 : v;
  };
  Fb.prototype.hline = function (x0, x1, y) { for (let x = x0; x <= x1; x++) this.set(x, y); };
  Fb.prototype.vline = function (x, y0, y1) { for (let y = y0; y <= y1; y++) this.set(x, y); };
  Fb.prototype.fill = function (x0, y0, x1, y1, v) { for (let y = y0; y <= y1; y++) for (let x = x0; x <= x1; x++) this.set(x, y, v); };
  Fb.prototype.glyph = function (g, x, y, inv) {
    for (let r = 0; r < g.rows.length; r++) for (let c = 0; c < g.w; c++) if (g.rows[r][c]) this.set(x + c, y + r, inv ? 0 : 1);
  };
  // Text on a fixed pitch (the panel's cells); returns the x after it.
  Fb.prototype.text = function (s, x, y, font, pitch, inv) {
    const f = font || big, p = pitch || PITCH;
    for (const ch of String(s)) { if (ch !== ' ') this.glyph(f(ch), x, y, inv); x += p; }
    return x;
  };
  // The clock's text: digits on the pitch, a colon (two 2x2 dots) or its
  // blank narrower (glass, "12:27" / "12 27": the colon blinks).
  Fb.prototype.clock = function (s, x, y) {
    for (const ch of String(s)) {
      if (ch === ':') { this.fill(x + 1, y + 2, x + 2, y + 3); this.fill(x + 1, y + 7, x + 2, y + 8); x += 5; continue; }
      if (ch === ' ') { x += 5; continue; }
      this.glyph(heavy(ch), x, y); x += 10;
    }
    return x;
  };
  // A 48x48 picture: 288 bytes, 6 a row, MSB first (the 21 0B bitmap).
  Fb.prototype.picture = function (bytes, x, y) {
    if (!bytes) return;
    for (let i = 0; i < 2304; i++) if (bytes[i >> 3] & (0x80 >> (i & 7))) this.set(x + (i % 48), y + ((i / 48) | 0));
  };
  // A cell: top edge at y from x0 to x1, its 1-px rounded corners, sides down
  // to yl (left) / yr (right); -1 = no side.
  Fb.prototype.cell = function (x0, x1, y, yl, yr) {
    this.hline(x0 + 2, x1 - 2, y);
    if (yl >= 0) { this.set(x0 + 1, y + 1); this.vline(x0, y + 2, yl); }
    if (yr >= 0) { this.set(x1 - 1, y + 1); this.vline(x1, y + 2, yr); }
  };

  /* ---- the screens ---- */
  const pad = (s, n) => String(s || '').slice(0, n);
  const centre = (s, n) => { s = pad(s, n); return ' '.repeat(Math.floor((n - s.length) / 2)) + s; };

  // The panel's clock and outside temperature (its own frames, kept under
  // the B3 52 street screen): two cells along the bottom, the temperature's
  // top a step higher, the clock's left side down to the edge.
  function bottomCells(fb, sc) {
    if (sc.clock === undefined && sc.temp === undefined) return;
    fb.cell(18, 84, 38, H, -1);
    fb.vline(83, 37, 56);
    fb.cell(83, 143, 36, -1, 52);
    if (sc.clock !== undefined) fb.clock(sc.clock, 27, 43);
    if (sc.temp !== undefined) {
      const x = fb.clock(sc.temp, 97, 43);
      if (sc.tempUnit) fb.text(sc.tempUnit, x + 2, 43, small, SMALL_PITCH);
    }
  }

  // The picture's own text (its header, 5 characters): the line from the
  // picture turns left into a cell for it, under the text (glass: Golovi).
  function valueCell(fb, sc) {
    fb.vline(LINE_X, 0, 27);
    fb.set(LINE_X - 1, 28);
    fb.hline(157, LINE_X - 2, 29);
    fb.set(156, 30);
    fb.vline(155, 31, 54);
    fb.text(pad(sc.value, 5), 159, 33, big, 10);
  }

  const LAYOUTS = {
    /* 21 05, its picture variant ([3]=50, [4]=90): a title with a line under
       it and two rows, the vertical line, the picture. Covers the panel's
       clock/temperature. The rows start at x 18 and the line cuts them at
       16 cells: the 16th runs into it, a 17th is not seen (glass: "80C",
       "12.43V"; "MEGANE CC" is centred on 16, not 17). */
    box(fb, sc) {
      const rows = sc.rows || [], n = 16;
      const put = (s, y) => { fb.clip = [0, 0, LINE_X, H]; fb.text(String(s || '').length >= n ? s : centre(s, n), 18, y); fb.clip = null; };
      put(rows[0], 3);
      fb.hline(13, LINE_X, 15);
      put(rows[1], 19); put(rows[2], 34);
      fb.vline(LINE_X, 0, H - 1);
      fb.picture(sc.picture, PIC_X, PIC_Y);
      // the picture's caption here is NOT known to show (needs the glass):
      // drawn small under the picture so it can be tried
      if (sc.value) fb.text(pad(sc.value, 5), PIC_X + 8, 51, small, SMALL_PITCH);
    },
    /* B3 52 (the street): one text the panel wraps by characters, 15 cells a
       row, two rows; the clock and temperature cells stay; the vertical line
       and the picture. */
    street(fb, sc) {
      if (sc.value) return LAYOUTS.streetValue(fb, sc);
      const t = String(sc.text || ''), r1 = t.slice(0, 15), r2 = t.slice(15, 30);
      fb.text(sc.centre ? centre(r1.trim(), 15) : r1, 20, 5);
      if (r2) fb.text(r2, 20, 21);
      bottomCells(fb, sc);
      fb.vline(LINE_X, 0, H - 1);
      fb.picture(sc.picture, PIC_X, PIC_Y);
    },
    /* B3 52 with the picture's own text (its header, 5 characters): the line
       turns left into a cell for it, under the street, beside the picture. */
    streetValue(fb, sc) {
      const t = String(sc.text || '');
      fb.text(sc.centre ? centre(t.slice(0, 15).trim(), 15) : t.slice(0, 15), 20, 5);
      if (t.length > 15) fb.text(t.slice(15, 30), 20, 21);
      bottomCells(fb, sc);
      valueCell(fb, sc);
      fb.picture(sc.picture, PIC_X, PIC_Y);
    },
    _unused(fb, sc) {
      fb.vline(LINE_X, 0, 27);
      fb.set(LINE_X - 1, 28);
      fb.hline(157, LINE_X - 2, 29);
      fb.set(156, 30);
      fb.vline(155, 31, 54);
      fb.text(pad(sc.value, 5), 159, 33, big, 10);
      fb.picture(sc.picture, PIC_X, PIC_Y);
    },
    /* 76, one message a row: three rows of 8, the selected one a lit bar with
       the text dark in it, the scroll capsule, the value, the picture. */
    info(fb, sc) {
      const rows = sc.rows || [], sel = sc.sel === undefined ? 0 : sc.sel;
      for (let i = 0; i < 3; i++) {
        const y = 5 + i * 15;
        if (i === sel) { fb.fill(18, y - 3, 121, y + 11); fb.text(pad(rows[i], 8), 22, y, big, PITCH, true); }
        else fb.text(pad(rows[i], 8), 22, y);
      }
      const cx0 = 124, cx1 = 137, y0 = 1, y1 = 47, mid = (cx0 + cx1) >> 1;
      fb.vline(cx0, y0 + 3, y1 - 3); fb.vline(cx1, y0 + 3, y1 - 3);
      fb.hline(cx0 + 3, cx1 - 3, y0); fb.hline(cx0 + 3, cx1 - 3, y1);
      [[1, 1], [2, 2]].forEach(([dx, dy]) => { fb.set(cx0 + 3 - dx, y0 + dy); fb.set(cx1 - 3 + dx, y0 + dy); fb.set(cx0 + 3 - dx, y1 - dy); fb.set(cx1 - 3 + dx, y1 - dy); });
      if (sc.up !== false) for (let k = 0; k < 4; k++) fb.hline(mid - k, mid + 1 + k, 5 + k);
      fb.hline(cx0 + 2, cx1 - 2, 10);
      if (sc.down !== false) for (let k = 0; k < 4; k++) fb.hline(mid - k, mid + 1 + k, y1 - 4 - k);
      fb.hline(cx0 + 2, cx1 - 2, y1 - 9);
      if (sc.value) fb.text(pad(sc.value, 5), 141, 35, big, 10);
      fb.picture(sc.picture, 182, PIC_Y);
    },
    /* 77: the radio's own text, 8 cells, one row, the picture and the
       panel's clock/temperature kept. Placement NOT measured (no photo known
       to be a 77): centred on the street's cells. fmt 0x19..0x3F = radio
       style: the panel puts a dot before the last cell ("   1056 " = 105.6);
       `digit` the small preset digit after the text ("Track" + 1). `icons`:
       which of NEWS / TA / AF / MODE are lit (placement a guess). `blink`:
       a cell index drawn as a cursor (B0..B9, the radio code screen). */
    text77(fb, sc) {
      const t = pad(sc.text, 8).padEnd(8), x0 = 20 + 38, y = 9;
      for (let i = 0; i < 8; i++) {
        const ch = t[i];
        if (sc.blink === i) { fb.fill(x0 + i * PITCH - 1, y - 1, x0 + i * PITCH + 8, y + 11); if (ch !== ' ') fb.glyph(big(ch), x0 + i * PITCH, y, true); }
        else if (ch !== ' ') fb.glyph(big(ch), x0 + i * PITCH, y);
      }
      if (sc.radio) fb.fill(x0 + 7 * PITCH - 3, y + 9, x0 + 7 * PITCH - 2, y + 10);
      if (sc.digit !== undefined && sc.digit !== '') fb.text(String(sc.digit).slice(0, 1), x0 + 8 * PITCH, y - 1, small, SMALL_PITCH);
      if (sc.src) fb.text(sc.src, 20, 24, small, SMALL_PITCH);
      if (sc.icons && sc.icons.length) fb.text(sc.icons.join(' '), 20, 0, small, SMALL_PITCH);
      bottomCells(fb, sc);
      if (sc.value) valueCell(fb, sc); else fb.vline(LINE_X, 0, H - 1);
      fb.picture(sc.picture, PIC_X, PIC_Y);
    },
    /* 74: the popup, one row over everything ("VOL 28"). Its frame is NOT
       measured: a box round the text, drawn over `under` if given. */
    popup74(fb, sc) {
      if (sc.under) LAYOUTS[sc.under.layout](fb, sc.under);
      if (sc.open === false) return;
      const t = pad(sc.text, 16), w = Math.max(t.length, 4) * PITCH + 12, x0 = ((W - w) >> 1), y0 = 17;
      fb.fill(x0, y0, x0 + w, y0 + 21, 0);
      fb.hline(x0, x0 + w, y0); fb.hline(x0, x0 + w, y0 + 21); fb.vline(x0, y0, y0 + 21); fb.vline(x0 + w, y0, y0 + 21);
      fb.text(t, x0 + 7, y0 + 5);
    },
    /* 21 01: the list. Header 26 small cells, two rows of 20 big cells, the
       selected one lit, the selected item's glyph on the left (the panel's
       own table, `glyph`), the scrollbar thumb on the right (0 none, 0x10..
       0x58), arrows (`up`/`down`). Widths: glass sweep 2026-10-25; the
       placement is NOT measured. Rows may start with a check box (B8 B9 on /
       A7 A8 off), given here as {box: true|false}. */
    menu(fb, sc) {
      const items = sc.items || sc.rows || [], n = items.length, sel = Math.min(sc.sel || 0, Math.max(0, n - 1));
      const first = Math.max(0, Math.min(sel - (sc.selRow === undefined ? (sel ? 1 : 0) : sc.selRow), Math.max(0, n - 2)));
      fb.text(pad(sc.header, 26), 30, 2, small, 8);
      fb.hline(30, W - 12, 11);
      for (let r = 0; r < 2 && first + r < n; r++) {
        const it = items[first + r], y = 17 + r * 18, on = first + r === sel;
        const txt = typeof it === 'string' ? it : it.text, box = typeof it === 'object' ? it.box : undefined;
        if (on) fb.fill(28, y - 3, W - 14, y + 12);
        let x = 30;
        if (box !== undefined) {
          fb.set = fb.set; const v = on ? 0 : 1;
          for (let k = 0; k < 9; k++) { fb.set(x + k, y + 1, v); fb.set(x + k, y + 9, v); fb.set(x, y + 1 + k, v); fb.set(x + 8, y + 1 + k, v); }
          if (box) for (let k = 2; k < 7; k++) { fb.set(x + k, y + k, v); fb.set(x + 8 - k, y + k, v); }
          x += 2 * PITCH;
        }
        fb.text(pad(txt, box !== undefined ? 18 : 20), x, y, big, PITCH, on);
      }
      drawGlyph(fb, sc.glyph, 3, 15);
      fb.vline(W - 6, 2, H - 3);
      if (sc.thumb) { const ty = 2 + Math.round((Math.min(0x58, Math.max(0x10, sc.thumb)) - 0x10) / 0x48 * (H - 16)); fb.fill(W - 8, ty, W - 4, ty + 10); }
      if (sc.up) for (let k = 0; k < 3; k++) fb.hline(W - 15 - k, W - 15 + k, 13 + k);
      if (sc.down) for (let k = 0; k < 3; k++) fb.hline(W - 15 - k, W - 15 + k, H - 4 - k);
    },
    /* 21 05: the fullscreen (0 buttons, three rows of 22) and the message
       box (1-2 buttons of 6, two rows of body). The rows are glass; where the
       buttons sit is NOT known (the transfer was seen, the glass was not). */
    full(fb, sc) {
      const rows = sc.rows || [], btn = sc.buttons || [];
      const nRows = btn.length ? 2 : 3;
      for (let i = 0; i < nRows; i++) fb.text(sc.centre ? centre(pad(rows[i], 22), 22) : pad(rows[i], 22), 16, 5 + i * 15);
      btn.forEach((b, i) => {
        const w = 6 * PITCH + 8, x0 = btn.length === 1 ? (W - w) >> 1 : (i ? W / 2 + 8 : W / 2 - 8 - w), y0 = 37, on = sc.selected === i;
        if (on) fb.fill(x0, y0, x0 + w, y0 + 17); else { fb.hline(x0, x0 + w, y0); fb.hline(x0, x0 + w, y0 + 17); fb.vline(x0, y0, y0 + 17); fb.vline(x0 + w, y0, y0 + 17); }
        fb.text(centre(pad(b, 6), 6), x0 + 4, y0 + 3, big, PITCH, on);
      });
    },
    /* 21 03: the text entry (speller), from the firmware only: title, the
       typed text, a character set of two rows (29 cells), softkeys of 5, a
       cursor in the set or on a softkey. Everything about the look is a
       guess; the fields are the firmware's. */
    speller(fb, sc) {
      fb.text(pad(sc.title, 14), 4, 1, small, 6);
      fb.text(pad(sc.text, 18) + '_', 96, 1, small, 6);
      fb.hline(0, W - 1, 9);
      const rows = [pad(sc.row1, 29), pad(sc.row2, 29)], cur = sc.cursor || 0;
      rows.forEach((r, ri) => { for (let i = 0; i < r.length; i++) {
        const idx = ri ? 0x1D + i : i, x = 6 + i * 8.5 | 0, y = 13 + ri * 12, on = cur === idx;
        if (on) fb.fill(x - 1, y - 1, x + 6, y + 8);
        if (r[i] !== ' ') fb.glyph(small(r[i]), x, y, on);
      } });
      const keys = sc.keys || [], kw = keys.length ? Math.floor((W - 4) / keys.length) : 0;
      keys.forEach((k, i) => {
        const x0 = 2 + i * kw, y0 = 41, on = cur === 0x40 + i;
        if (on) fb.fill(x0, y0, x0 + kw - 3, y0 + 13); else { fb.hline(x0, x0 + kw - 3, y0); fb.vline(x0, y0, y0 + 13); fb.vline(x0 + kw - 3, y0, y0 + 13); }
        fb.text(centre(pad(k, 5), 5), x0 + ((kw - 33) >> 1), y0 + 4, small, 6, on);
      });
    },
  };

  /* The list glyphs ([3] of 21 01): a table in the PANEL. Seven are named on
     glass (CarminatConstants kMenuIcon*); their drawings below are ours, made
     to look like the name, not read from the panel. The rest of 0x11..0x7F
     draw something not catalogued: a dotted box with the number. */
  const GLYPH_NAMES = { 0x11: 'книга + лупа', 0x19: 'відкрита книга', 0x26: 'Bluetooth', 0x30: 'GPS', 0x34: 'літак', 0x3D: 'OEM: Навігація', 0x47: 'OEM: Налаштування' };
  const GLYPH_ART = {
    0x11: ['....................', '..#######...........', '..#.....#...........', '..#.###.#...........', '..#.....#...........', '..#.###.#...####....', '..#.....#..#....#...', '..#.###.#.#......#..', '..#.....#.#......#..', '..#.###.#.#......#..', '..#.....#.#......#..', '..#######..#....#...', '............####....', '...............##...', '................##..', '.................##.', '..................#.'],
    0x19: ['....................', '....................', '..#####......#####..', '.#.....##..##.....#.', '.#.###...##...###.#.', '.#.......##.......#.', '.#.###...##...###.#.', '.#.......##.......#.', '.#.###...##...###.#.', '.#.......##.......#.', '.#.###...##...###.#.', '.#.......##.......#.', '.########..########.', '.........##.........'],
    0x26: ['.........#..........', '.........##.........', '.........#.#........', '.....#...#..#.......', '......#..#...#......', '.......#.#..#.......', '........###.........', '.........#..........', '........###.........', '.......#.#..#.......', '......#..#...#......', '.....#...#..#.......', '.........#.#........', '.........##.........', '.........#..........'],
    0x30: ['..............#.....', '.............#.#....', '............#...#...', '...........#.###.#..', '..........#.#...#...', '....##...#.#....#...', '...#..#...#....#....', '..#....#...#..#.....', '..#.....#...##......', '...#.....#..........', '....#.....#.........', '.....#....#.........', '......#..#..........', '.......##...........', '......#..#..........', '.....######.........'],
    0x34: ['.........##.........', '.........##.........', '.........##.........', '........####........', '......########......', '...##############...', '.##################.', '.........##.........', '.........##.........', '.........##.........', '.......######.......', '......########......'],
    0x3D: ['.........#..........', '........###.........', '.......#.#.#........', '......#..#..#.......', '.....#...#...#......', '....#....#....#.....', '...#.....#.....#....', '..#######O#######...', '...#.....#.....#....', '....#....#....#.....', '.....#...#...#......', '......#..#..#.......', '.......#.#.#........', '........###.........', '.........#..........'],
    0x47: ['........####........', '....##..#..#..##....', '...#..###..###..#...', '...#............#...', '....#...####...#....', '..###..#....#..###..', '..#....#....#....#..', '..###..#....#..###..', '....#...####...#....', '...#............#...', '...#..###..###..#...', '....##..#..#..##....', '........####........'],
  };
  function drawGlyph(fb, g, x, y) {
    if (g === undefined || g === null) return;
    g = g & 0xFF;
    if (g & 0x80 || g <= 0x10) return;                 // bit 7 and 0x00..0x10: blank (bench)
    const art = GLYPH_ART[g];
    if (art) { art.forEach((row, ry) => [...row].forEach((c, rx) => c !== '.' && fb.set(x + rx, y + ry))); return; }
    for (let k = 0; k < 22; k += 2) { fb.set(x + k, y); fb.set(x + k, y + 21); fb.set(x, y + k); fb.set(x + 21, y + k); }
    fb.text(g.toString(16).toUpperCase().padStart(2, '0'), x + 5, y + 7, small, 6);
  }

  function render(sc) {
    const fb = new Fb(W, H), lay = LAYOUTS[sc.layout];
    if (!lay) throw new Error('AFFA3: no layout ' + sc.layout);
    lay(fb, sc);
    return fb;
  }

  /* ---- drawing it ---- */
  const THEMES = {
    // daylight: the dark glass, orange-red dots (photos 7, 8, 3)
    day: { bg: '#170908', off: '#1c0c0a', on: '#ff4b1f', glow: 'rgba(255,80,30,0.35)' },
    // night, backlit: a red field, amber dots (photo 2)
    night: { bg: '#b8160c', off: '#bc180d', on: '#ffb02a', glow: 'rgba(255,190,60,0.4)' },
  };
  // Paint `fb` on a 2D context; s = screen px per panel px (dots with a gap).
  function paintCtx(ctx, fb, s, theme) {
    const t = THEMES[theme] || THEMES.day, gap = s >= 5 ? 1 : 0;
    ctx.fillStyle = t.bg; ctx.fillRect(0, 0, fb.w * s, fb.h * s);
    ctx.fillStyle = t.off;
    for (let y = 0; y < fb.h; y++) for (let x = 0; x < fb.w; x++) ctx.fillRect(x * s, y * s, s - gap, s - gap);
    ctx.fillStyle = t.on;
    for (let y = 0; y < fb.h; y++) for (let x = 0; x < fb.w; x++) if (fb.px[y * fb.w + x]) ctx.fillRect(x * s, y * s, s - gap, s - gap);
  }
  function paint(canvas, fb, opt) {
    opt = opt || {};
    const s = opt.scale || 4;
    canvas.width = fb.w * s; canvas.height = fb.h * s;
    paintCtx(canvas.getContext('2d'), fb, s, opt.theme);
  }
  // RGBA pixels, for a PNG writer without a canvas (node).
  function rgba(fb, s, theme) {
    const t = THEMES[theme] || THEMES.day, gap = s >= 4 ? 1 : 0;
    const hex = h => [1, 3, 5].map(i => parseInt(h.slice(i, i + 2), 16));
    const bg = hex(t.bg), off = hex(t.off), on = hex(t.on);
    const w = fb.w * s, h = fb.h * s, out = new Uint8Array(w * h * 4);
    for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) {
      const px = (x / s) | 0, py = (y / s) | 0, inDot = (x % s) < s - gap && (y % s) < s - gap;
      const c = !inDot ? bg : fb.px[py * fb.w + px] ? on : off, o = (y * w + x) * 4;
      out[o] = c[0]; out[o + 1] = c[1]; out[o + 2] = c[2]; out[o + 3] = 255;
    }
    return { w, h, data: out };
  }

  /* ---- 48x48 helpers for samples (the firmware's MediaPane primitives) ---- */
  const Pic = {
    blank: () => new Uint8Array(288),
    px(b, x, y) { if (x >= 0 && y >= 0 && x < 48 && y < 48) b[y * 6 + (x >> 3)] |= 0x80 >> (x & 7); },
    hline(b, x0, x1, y) { for (let x = x0; x <= x1; x++) Pic.px(b, x, y); },
    vline(b, x, y0, y1) { for (let y = y0; y <= y1; y++) Pic.px(b, x, y); },
    rect(b, x0, y0, x1, y1, fill) {
      if (fill) { for (let y = y0; y <= y1; y++) Pic.hline(b, x0, x1, y); return; }
      Pic.hline(b, x0, x1, y0); Pic.hline(b, x0, x1, y1); Pic.vline(b, x0, y0, y1); Pic.vline(b, x1, y0, y1);
    },
    disc(b, cx, cy, r) {
      for (let dy = -r; dy <= r; dy++) { let dx = 0; while ((dx + 1) * (dx + 1) + dy * dy <= r * r) dx++; Pic.hline(b, cx - dx, cx + dx, cy + dy); }
    },
    // src/display/CarIcon.cpp thermometer()
    thermometer() {
      const b = Pic.blank();
      Pic.rect(b, 19, 2, 27, 34, false); Pic.rect(b, 21, 12, 25, 34, true); Pic.disc(b, 23, 38, 8);
      for (let y = 6; y <= 26; y += 5) Pic.hline(b, 30, y === 16 ? 36 : 33, y);
      return b;
    },
    // MediaPane::line / circle (src/display/MediaPane.cpp)
    line(b, x0, y0, x1, y1) {
      const dx = Math.abs(x1 - x0), dy = -Math.abs(y1 - y0), sx = x0 < x1 ? 1 : -1, sy = y0 < y1 ? 1 : -1; let e = dx + dy;
      for (;;) { Pic.px(b, x0, y0); if (x0 === x1 && y0 === y1) break; const e2 = 2 * e; if (e2 >= dy) { e += dy; x0 += sx; } if (e2 <= dx) { e += dx; y0 += sy; } }
    },
    circle(b, cx, cy, r) { for (let a = 0; a < 360; a += 2) Pic.px(b, cx + Math.round(r * Math.cos(a * Math.PI / 180)), cy + Math.round(r * Math.sin(a * Math.PI / 180))); },
    // src/display/CarIcon.cpp: the other icons, the same calls
    battery() { const b = Pic.blank(); Pic.rect(b, 3, 12, 40, 35); Pic.rect(b, 4, 13, 39, 34); Pic.rect(b, 41, 19, 44, 28, true); for (let i = 0; i < 3; i++) Pic.rect(b, 8 + i * 11, 17, 15 + i * 11, 30, true); return b; },
    fuel() { const b = Pic.blank(); Pic.rect(b, 8, 8, 27, 44); Pic.rect(b, 9, 9, 26, 43); Pic.rect(b, 12, 13, 23, 22, true); Pic.hline(b, 4, 31, 45); Pic.hline(b, 4, 31, 46);
      Pic.line(b, 27, 14, 35, 14); Pic.line(b, 35, 14, 39, 20); Pic.vline(b, 39, 20, 36); Pic.vline(b, 40, 20, 36); Pic.line(b, 39, 36, 34, 40); return b; },
    gauge() { const b = Pic.blank(); Pic.circle(b, 24, 26, 21); Pic.circle(b, 24, 26, 20);
      for (let a = -90; a <= 90; a += 30) { const s = Math.sin(a * Math.PI / 180), c = Math.cos(a * Math.PI / 180); Pic.line(b, 24 + Math.trunc(s * 15), 26 - Math.trunc(c * 15), 24 + Math.trunc(s * 19), 26 - Math.trunc(c * 19)); }
      Pic.line(b, 24, 26, 36, 14); Pic.disc(b, 24, 26, 3); return b; },
    play() { const b = Pic.blank(); for (let x = 14; x <= 38; x++) { const h = Math.trunc((38 - x) * 14 / 24); Pic.vline(b, x, 24 - h, 24 + h); } return b; },
    pause() { const b = Pic.blank(); Pic.rect(b, 13, 10, 20, 38, true); Pic.rect(b, 28, 10, 35, 38, true); return b; },
    // small text into a picture (5x7 base font, pitch 6)
    text(b, s, x, y) {
      for (const ch of s) { const g = small(ch); g.rows.forEach((r, ry) => r.forEach((v, rx) => v && Pic.px(b, x + rx, y + ry))); x += ch === ':' ? 4 : 6; }
    },
    /* Pictures that move, for the media screens (the board's MediaPane has
       these scenes; these are sketches of them, not ports): t in ms. The
       wire carries ~8 pictures a second (T-2CAN logs), so 125 ms a step. */
    anim(name, t) {
      if (Pic.scenes[name]) return Pic.scenes[name](t, Pic);   // scenes from outside: genpics.js, extra-pictures.js
      const b = Pic.blank(), k = Math.floor(t / 125);
      if (name === 'beat') {
        /* src/display/BeatPane.h (1.20.5): eight bars from the BEAT frame's
           bands, x = i*6, 5 wide, up to 40 rows from the bottom; a peak mark
           over each falls 2 rows a picture; the level as a strip on top.
           The bands here are made up (no phone): a beat every ~0.5 s. */
        const st = Pic._beat || (Pic._beat = { k: -1, h: new Array(8).fill(0), pk: new Array(8).fill(0), lv: 0 });
        while (st.k < k) {
          st.k = st.k < 0 ? k : st.k + 1;
          const kick = Math.max(0, 1 - ((st.k % 4) / 2)), lv = 0.35 + 0.65 * kick * (0.6 + 0.4 * Math.abs(Math.sin(st.k * 1.7)));
          for (let i = 0; i < 8; i++) {
            const band = Math.min(1, lv * (1.1 - i * 0.09) * (0.55 + 0.45 * Math.abs(Math.sin(st.k * 0.9 + i * 1.3))));
            st.h[i] = Math.round(band * 40);
            st.pk[i] = st.h[i] >= st.pk[i] ? st.h[i] : Math.max(st.h[i], st.pk[i] - 2);
          }
          st.lv = lv;
        }
        const lw = Math.round(st.lv * 48); if (lw > 0) Pic.rect(b, 0, 0, lw - 1, 2, true);
        for (let i = 0; i < 8; i++) { const x0 = i * 6, x1 = x0 + 4;
          if (st.h[i]) Pic.rect(b, x0, 47 - st.h[i] + 1, x1, 47, true);
          const pk = 47 - st.pk[i] - 1; if (st.pk[i] > st.h[i] && pk >= 5) Pic.hline(b, x0, x1, pk); }
      } else if (name === 'spectrum') {
        for (let i = 0; i < 11; i++) { const h = 6 + Math.round(18 * (0.5 + 0.5 * Math.sin(k * 0.7 + i * 1.3) * Math.cos(k * 0.31 + i * 0.6)) + 8 * Math.abs(Math.sin(k * 1.9 + i))); Pic.rect(b, 2 + i * 4, 46 - h, 4 + i * 4, 46, true); }
      } else if (name === 'vu') {
        [14, 30].forEach((y, j) => { const w = 8 + Math.round(36 * Math.abs(Math.sin(k * 0.9 + j * 1.7) * Math.cos(k * 0.37 + j))); Pic.rect(b, 2, y, 45, y + 9, false); Pic.rect(b, 4, y + 2, 4 + w - 4, y + 7, true); });
        Pic.text(b, 'L', 2, 4); Pic.text(b, 'R', 40, 4);
      } else if (name === 'clock') {
        const d = new Date(t), cx = 23, cy = 23;
        for (let a = 0; a < 360; a += 3) Pic.px(b, cx + Math.round(21 * Math.sin(a * Math.PI / 180)), cy - Math.round(21 * Math.cos(a * Math.PI / 180)));
        for (let h = 0; h < 12; h++) { const a = h * 30 * Math.PI / 180; Pic.px(b, cx + Math.round(18 * Math.sin(a)), cy - Math.round(18 * Math.cos(a))); }
        const hand = (deg, len) => { const a = deg * Math.PI / 180; for (let r = 0; r <= len; r++) Pic.px(b, cx + Math.round(r * Math.sin(a)), cy - Math.round(r * Math.cos(a))); };
        hand((d.getHours() % 12 + d.getMinutes() / 60) * 30, 11); hand(d.getMinutes() * 6, 16); hand(d.getSeconds() * 6, 19);
      } else if (name === 'stars') {
        for (let i = 0; i < 40; i++) { const sd = (i * 7919) % 997, z = 1 - ((k * 0.03 + sd / 997) % 1), x = 24 + Math.round(((sd % 41) - 20) / z * 0.6), y = 24 + Math.round((((sd / 41) | 0) % 41 - 20) / z * 0.6); Pic.px(b, x, y); if (z < 0.3) Pic.px(b, x + 1, y); }
      } else if (name === 'wave') {
        for (let x = 0; x < 48; x++) { const y = 24 + Math.round(14 * Math.sin(x * 0.25 + k * 0.6) * Math.sin(k * 0.13 + x * 0.05)); Pic.px(b, x, y); Pic.px(b, x, y + 1); }
      }
      return b;
    },
    fromHex(s) { return Uint8Array.from(s.trim().split(/\s+/).map(h => parseInt(h, 16))); },
  };

  Pic.scenes = {};
  const api = { W, H, LINE_X, PIC_X, GLYPH_NAMES, render, paint, paintCtx, rgba, THEMES, LAYOUTS, Pic, fonts: { big, small, heavy } };
  if (typeof module !== 'undefined' && module.exports) module.exports = api; else root.AFFA3 = api;
})(typeof window !== 'undefined' ? window : globalThis);
