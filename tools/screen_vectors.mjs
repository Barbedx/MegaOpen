// The screen editor's frames, for the firmware's test (test/test_screens).
//
//   node tools/screen_vectors.mjs [<a checkout with the editor>]
//
// The editor (web/preview, feat/screen-editor) plays each profile and sends
// its calls through AffaDisplay as WebAssembly; this writes what came out:
// the payloads on 0x151 / 0x1F1, the bitmap of every layer the library does
// not draw itself (icon:, bmp:, scene:), and the errors its schema check
// gives for files outside schema 1. test_screens runs the same profiles
// through src/display/ScreenProfile and the library natively, and wants the
// same bytes. The checkout defaults to this one, then ../screen-editor.
import fs from 'node:fs';
import path from 'node:path';
import { createRequire } from 'node:module';
import { pathToFileURL } from 'node:url';

const HERE = path.dirname(new URL(import.meta.url).pathname.replace(/^\/([A-Za-z]:)/, '$1'));
const OWN = path.dirname(HERE);
const pick = [process.argv[2], OWN, path.join(OWN, '..', 'screen-editor')].filter(Boolean)
  .find(d => fs.existsSync(path.join(d, 'web', 'preview', 'modes.js')));
if (!pick) throw new Error('no editor (web/preview/modes.js): give the checkout of feat/screen-editor');
const ED = path.resolve(pick), WEB = path.join(ED, 'web', 'preview');

const require = createRequire(import.meta.url);
const { signals, bitmaps, demoCtx, AFFA_TAG } = await import(pathToFileURL(path.join(ED, 'tools', 'build_preview.mjs')).href);
const AFFA3 = require(path.join(WEB, 'affa3.js'));
const Modes = require(path.join(WEB, 'modes.js'));
const Signals = require(path.join(WEB, 'signals.js'));
const SchemaCheck = require(path.join(WEB, 'schema-check.js'));
const { PROFILES } = require(path.join(WEB, 'profiles.js'));
const AffaBytes = await require(path.join(WEB, 'affa-bytes.js')).init(require(path.join(WEB, 'affa-lib.js')));
const SCHEMA = JSON.parse(fs.readFileSync(path.join(ED, 'docs', 'screen-profile.schema.json'), 'utf8'));
const SCHEMA2 = JSON.parse(fs.readFileSync(path.join(ED, 'docs', 'screen-profile.schema-2.json'), 'utf8'));
const EXAMPLE = JSON.parse(fs.readFileSync(path.join(ED, 'docs', 'screen-profiles.example.json'), 'utf8'));
// The board's own built-in file (it may be ahead of the editor's: scene:pos_tail).
const DEFAULT = JSON.parse(fs.readFileSync(path.join(OWN, 'docs', 'screen-profiles.default.json'), 'utf8'));
const GenPics = require(path.join(WEB, 'genpics.js'));
const BITMAPS = bitmaps(AFFA3);
GenPics.install(AFFA3, require(path.join(WEB, 'extra-pictures.js')), BITMAPS);
const SIG = signals(), CTX = demoCtx(SIG), bits = Modes.picBits(BITMAPS, AFFA3.Pic, (l, t, c) => GenPics.draw(l, t, c, AFFA3));
const v2 = p => Modes.needsSchema2(p);
const fileOf = (profiles, schema = 1) => ({ kind: 'megaopen-screen-profiles', schema, profiles });
const hex = b => Array.from(b, v => v.toString(16).toUpperCase().padStart(2, '0')).join('');

// ---- the cases: a profile, a time, the values ----
const cases = [];
const add = (name, profile, t = 0, ctx = CTX, pic = 0) => cases.push({ name, profile, t, ctx, pic });
const prof = (mode, lines, more) => Object.assign({ id: 't', mode, lines: lines.map(text => ({ text })) }, more);
const T = [0, 1900, 5000, 61234];

for (const p of PROFILES) for (const t of T) add('ours ' + p.id, p, t);
for (const p of EXAMPLE.profiles) for (const t of T) add('example ' + p.id, p, t);
// schema 2: the board's built-in screens, every picture of each set
for (const p of DEFAULT.profiles) for (let i = 0; i < (p.pictures || [0]).length; ++i) for (const t of [0, 5000]) add('default ' + p.id + ' #' + i, p, t, CTX, i);
add('dur', prof('full', ['{media.pos} / {media.dur}', '{media.dur:5}', '']));
add('tiles stale', { id: 't', mode: 'box', lines: [{ text: 'GEN' }], pictures: [{ layers: [{ src: 'gen:tiles', tiles: [{ icon: 'temp', text: '{out_temp:num}°' }, { icon: 'batt', text: '{batt_v}' }, { icon: 'none', text: 'Ж{clock}' }] }] }] }, 0, Object.assign({}, CTX, { val: Object.assign({}, CTX.val, { out_temp: undefined }) }));
add('tiles six blend', { id: 't', mode: 'info', lines: [{ text: 'a' }], pictures: [{ layers: [{ src: 'oem:block:96' }, { src: 'gen:tiles', blend: 'xor', tiles: ['temp', 'fuel', 'batt', 'cool', 'speed', 'rpm'].map((icon, k) => ({ icon, text: String(k * 111) })) }], caption: '{media.dur}' }] });
for (const m of Modes.MODES) for (const t of [0, 5000]) add('blank ' + m.id, Modes.blank(m.id), t);
// editor.test.mjs's own
add('text aux', prof('text', ['AUX']));
add('text 531', prof('text', ['M  531'], { options: { icons: ['mode'], source: 'none', format: 0x60 } }));
add('text freq', prof('text', ['   1056'], { options: { icons: ['af', 'mode'], format: 0x31 } }));
add('text lw', prof('text', ['L  153'], { options: { source: 'manu', format: 0x71 } }));
add('text icons all', prof('text', ['ICONS'], { options: { icons: ['news', 'news_arrow', 'ta', 'ta_arrow', 'af', 'af_arrow', 'mode'], source: 'preset' } }));
add('info', prof('info', ['AUX  OFF', 'AF   ON', 'SPEED 0'], { options: { selected: 0 } }));
add('info sel 2 pic', prof('info', ['{eng_temp:row}', '{out_temp:row}', '{batt_v:row}'], { options: { selected: 2 }, picture: { layers: [{ src: 'icon:battery' }], caption: '{clock}', number: 7 } }));
add('full', prof('full', ['New time settings', 'are now effective', '']));
add('msgbox yes no', prof('msgbox', ['Delete', 'destination memory?'], { options: { buttons: ['Yes', 'No'], selected: 1 } }));
add('msgbox ok', prof('msgbox', ['Occupied: 3', 'Avail.: 47'], { options: { buttons: ['OK'], selected: 0 } }));
add('msgbox none', prof('msgbox', ['No buttons', ''], { options: { buttons: [], selected: 3 } }));
add('box guidance', prof('box', ['The route is', 'being computed', ''], { picture: { layers: [] }, options: { header: 'guidance' } }));
add('box guidance pic', prof('box', ['A', 'B', 'C'], { picture: { layers: [{ src: 'bmp:arrow' }] }, options: { header: 'guidance' } }));
add('box no pic', prof('box', ['TITLE', '{speed:row}', '{rpm:row}'], { picture: { layers: [] } }));
add('menu dest', prof('menu', ['FFFF', 'GROSS-ZIMMERN'], { options: { title: 'Dest. memory', selected: -1, glyph: 0x80, thumb: 0, arrows: 'down' } }));
add('menu boxes', prof('menu', ['{B8}{B9}Box screens', '{A7}{A8}Other'], { options: { title: 'SETTINGS', selected: 0 } }));
add('menu thumb', prof('menu', ['Row one', 'Row two'], { options: { title: 'T', selected: 1, glyph: 0x26, thumb: 0x30, arrows: 'both' } }));
add('list settings', prof('list', ['Time', 'Voice', 'Measuring unit', 'Back'], { options: { title: 'Settings', selected: 0, glyph: 0x47, arrows: 'both' } }));
add('list nav', prof('list', ['Destination', 'Dest. memory', 'Last destinations', 'P.O.I.', 'Route settings', 'Back'], { options: { title: 'Navigation', selected: 1, glyph: 0x3D, arrows: 'both' } }));
add('list ten', prof('list', ['1', '2', '3', '4', '5', '6', '7', '8', '9', '{speed:row}'], { options: { title: 'Ten', selected: 9, arrows: 'up' } }));
add('list empty', prof('list', ['', ''], { options: { selected: 4 } }));
add('speller', prof('speller', ['KYI'], { options: { title: 'CITY', charset: ['ABC', ''], keys: ['OK'], cursor: 3 } }));
add('speller nokeys', prof('speller', ['X'], { options: { charset: [], keys: [] } }));
add('clock', prof('clock', ['12:34']));
add('clock live', prof('clock', ['{clock}']));
add('clock short', prof('clock', ['7']));
add('code', prof('code', ['1234'], { picture: { layers: [] }, options: { cursor: 2 } }));
add('code pic', prof('code', ['9{speed:num}'], { picture: { layers: [{ src: 'icon:gauge' }] }, options: { cursor: 7 } }));
add('popup', prof('full', ['a', '', ''], { popup: { text: 'VOL 28' } }));
add('popup signal', prof('text', ['x'], { popup: { text: '{eng_temp:label} {eng_temp} past sixteen', ms: 2000 } }));
add('caption', prof('street', ['x', ''], { picture: { layers: [{ src: 'bmp:arrow' }], caption: '{batt_v:5}' } }));
add('caption raw', prof('street', ['x', 'y'], { picture: { layers: [{ src: 'bmp:renault' }], caption: 'ab{B8}cd', layout: 'boot', number: 3 } }));
add('street prefix', prof('street', ['LITOMSKA', 'ULICA 12345'], { options: { prefix: '>' }, picture: { layers: [{ src: 'bmp:tryzub' }] } }));
add('street long', prof('street', ['REPUBLIQUE PLACE DE LA CONCORDE ET DES CHAMPS ELYSEES', ''], {}));
add('street plain', prof('street', ['A', ''], { picture: { layers: [{ src: 'bmp:arrow_offroad' }], layout: 'plain' } }));
for (const t of [0, 1199, 1200, 1900, 2600, 9000, 20000]) {
  add('anim left ' + t, prof('text', ['HELLO WORLD AGAIN'], { lines: [{ text: 'HELLO WORLD AGAIN', anim: 'left' }] }), t);
  add('anim right ' + t, prof('info', [], { lines: [{ text: 'RIGHTWARDS', anim: 'right', stepMs: 500, leadMs: 0 }, { text: 'AB', anim: 'ping', stepMs: 600 }, { text: 'LONGER THAN EIGHT', anim: 'ping', leadMs: 0 }] }), t);
  add('anim blink ' + t, prof('full', [], { lines: [{ text: 'BLINK', blink: true, blinkMs: 700 }, { text: '{B8}{B9}raw cells scroll', anim: 'left', stepMs: 500 }, { text: 'static' }] }), t);
  add('anim street ' + t, prof('street', [], { lines: [{ text: 'whole and blinking past fifteen cells', blink: true }, { text: '' }] }), t);
}
// the values: missing (stale), negative, a boolean, unicode text
const stale = Object.assign({}, CTX, { val: Object.assign({}, CTX.val, { eng_temp: undefined, batt_v: undefined }) });
add('stale', prof('full', ['{eng_temp:row}', '{batt_v} {batt_v:num} {batt_v:3}', '{eng_temp:label}']), 0, stale);
const odd = Object.assign({}, CTX, { val: Object.assign({}, CTX.val, { out_temp: -12, batt_v: 999, handbrake: 0, steering: -5 }) });
add('values', prof('full', ['{out_temp:row}', '{handbrake} {handbrake:num} {steering:num}', '{batt_v:2}|{batt_v:4}|{batt_v:9}']), 0, odd);
add('unknown', prof('full', ['{nosuch} {B8}{eng_temp:zz}', '{ab} {media.foo} {Eng_temp}', '{eng_temp:Row} {clock:5}']));
const uni = Object.assign({}, CTX, { media: { title: 'Океан Ельзи — Обійми', artist: 'Скрябін', album: '', pos: '12:03' } });
add('unicode', prof('street', ['{media.title}', '{media.artist} {media.album}'], { lines: [{ text: '{media.title}', anim: 'left' }, { text: '{media.artist}' }] }), 3000, uni);
add('unicode box', prof('box', ['{media.title}', 'Так {B8}{B9}', '{media.pos}']), 0, uni);
const none = Object.assign({}, CTX, { clock: '', media: {} });
add('no clock', prof('full', ['{clock}', '{media.title}|', '{media.pos}']), 0, none);
add('control chars', prof('full', ['a{09}b{0D}c{01}d{00}e', '{41}{7F}{80}{FF}', 'tab\there']));

// ---- run them through the editor ----
const used = (text, ctx) => Signals.used(text, ctx).filter(u => ctx.sig[u.name]).map(u => u.name);
const out = cases.map(({ name, profile, t, ctx, pic }) => {
  const two = v2(profile), file = fileOf([profile], two ? 2 : 1);
  const errs = SchemaCheck.check(two ? SCHEMA2 : SCHEMA, file);
  if (errs.length) throw new Error(name + ': ' + errs.join('; '));
  const picture = Modes.pictureOf(profile, pic);
  const P = Modes.play(profile, t, ctx, pic), layers = Modes.libLayers(picture.layers, bits, t, ctx);
  const calls = Modes.calls(P).map(c => c.slice(1));
  const res = AffaBytes.run(AffaBytes.picCalls(layers).concat(calls));
  const tiles = (picture.layers || []).flatMap(l => (l.tiles || []).map(x => x.text));
  const texts = [(profile.lines || []).map(l => l.text), picture.caption, profile.popup && profile.popup.text, tiles].flat().filter(Boolean);
  const names = [...new Set(texts.flatMap(x => used(x, ctx)))];
  // gen:* the board draws itself (TilePane, its own golden test): not handed over
  const own = [...new Set((picture.layers || []).map(l => l.src).filter(s => !/^(oem|raw|gen):/.test(s)))];
  return {
    name, t, pic, profile: JSON.stringify(file), id: profile.id,
    vals: names.map(n => n + '=' + (ctx.val[n] === undefined ? '' : ctx.val[n])).join(';'),
    clock: ctx.clock || '', media: [ctx.media.title, ctx.media.artist, ctx.media.album, ctx.media.pos, ctx.media.dur].map(x => x || '').join('\n'),
    layers: own.map(s => s + '=' + hex(bits(s, t, picture.layers.find(l => l.src === s), ctx) || new Uint8Array(288))).join(';'),
    calls: res.filter(r => r.call !== 'pic' && r.call !== 'layer' && r.call !== 'layerRaw').map(r => r.call + ' ' + r.result).join(', '),
    frames: res.flatMap(r => AffaBytes.payloads(r.frames)).map(m => m.id + ':' + hex(m.bytes)).join(' '),
  };
});

// ---- files outside the schema: the editor's words ----
const bad = [
  fileOf([{ id: 'x', mode: 'box', lines: [{ text: 'a', stepMs: 100 }], picture: { layers: [{ src: 'oem:block:161' }] }, extra: 1 }]),
  { kind: 'megaopen-screen-profiles', schema: 2, profiles: [] },
  { schema: 1, profiles: {} },
  fileOf([{ id: 'Bad-Id', mode: 'radar', lines: 'x' }]),
  fileOf([{ id: 'x', name: 'n'.repeat(41), mode: 'text', lines: [{ text: 'й'.repeat(97), anim: 'up', blink: 'yes', leadMs: 1.5, blinkMs: 20000 }] }]),
  fileOf([{ id: 'x', mode: 'text', lines: [], options: { icons: ['af', 'af', 'zz'], format: 300, selected: -2, buttons: ['a', 'b', 'c'], cursor: 72 }, popup: { ms: 5 }, timing: { textMs: 100, pictureMs: 70000, refreshMs: 999, extra: true } }]),
  fileOf([{ id: 'x', mode: 'street', lines: [{}], picture: { layers: [{ src: 'raw:00' }, { src: 'icon:moon', blend: 'nor' }, { blend: 'or' }], layout: 'big', number: 0, caption: 5 } }]),
  fileOf(Array.from({ length: 1 }, () => ({ id: 'x', mode: 'list', lines: Array.from({ length: 11 }, () => ({ text: '' })) }))),
  [1, 2],
  fileOf([{ id: 'oem_ok', mode: 'text', lines: [{ text: 'x' }], picture: { layers: [{ src: 'oem:block:160' }, { src: 'oem:block:0' }, { src: 'oem:block:99' }, { src: 'oem:box:7' }, { src: 'oem:block:05' }, { src: 'oem:box:8' }, { src: 'oem:block:1000' }] } }]),
];
bad.push({ kind: 'megaopen-screen-profiles', schema: 3, profiles: [] });
bad.push(fileOf([{ id: 'x', mode: 'box', lines: [], pictures: [{ name: 'n'.repeat(17), layers: [{ src: 'gen:tiles', tiles: [{ icon: 'moon', text: 'x'.repeat(25) }, { text: 'a' }] }, { src: 'scene:Bad' }, { src: 'bmp:' + 'a'.repeat(17) }, { src: 'gen:other' }] }].concat(Array(8).fill({ layers: [] })) }], 2));
bad.push(fileOf([{ id: 'x', mode: 'box', lines: [], picture: { layers: [{ src: 'scene:tape' }] } }], 1));
const errors = bad.map(f => ({ file: JSON.stringify(f), errs: SchemaCheck.check(f && f.schema === 2 ? SCHEMA2 : SCHEMA, f) }));

// ---- the header ----
const lit = s => { if (s.includes(')v"')) throw new Error('delimiter in ' + s); return 'R"v(' + s + ')v"'; };
const lines = [
  '// Generated by tools/screen_vectors.mjs from the screen editor (' + path.basename(ED) + ', AffaDisplay ' + AFFA_TAG + ').',
  '// Do not edit: run it again. The editor\'s own frames for each profile.',
  '#pragma once',
  '#include <stdint.h>',
  'struct ScreenVec { const char* name; uint32_t t; uint8_t pic; const char* file; const char* id; const char* vals; const char* clock;',
  '                   const char* media; const char* layers; const char* calls; const char* frames; };',
  'static const ScreenVec kScreenVecs[] = {',
  ...out.map(v => '  {' + [JSON.stringify(v.name), v.t, v.pic, lit(v.profile), JSON.stringify(v.id), JSON.stringify(v.vals), JSON.stringify(v.clock),
    lit(v.media), JSON.stringify(v.layers), JSON.stringify(v.calls), JSON.stringify(v.frames)].join(', ') + '},'),
  '};',
  'struct SchemaVec { const char* file; const char* errs; };',
  'static const SchemaVec kSchemaVecs[] = {',
  ...errors.map(e => '  {' + lit(e.file) + ', ' + lit(e.errs.join('\n')) + '},'),
  '};',
  '',
];
const dst = path.join(OWN, 'test', 'test_screens', 'vectors.h');
fs.mkdirSync(path.dirname(dst), { recursive: true });
fs.writeFileSync(dst, lines.join('\n'));
console.log(`${out.length} profiles, ${errors.length} bad files -> ${path.relative(OWN, dst)}`);
