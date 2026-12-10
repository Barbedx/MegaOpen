#!/usr/bin/env node
// Writes the car view's helper models (android/carview/src/main/assets/carview):
//
//   node tools/carview_assets.js
//
//   road.glb          the ground and the lane marks (dash_L_00.., dash_R_00..),
//                     moved by CarScene each frame
//   megane_lamps.glb  the lamp glows of the Mégane II Grand Tour (megane.glb),
//                     in the car's own space: x forward, y up, z right; one node
//                     per lamp, shown and hidden by CarScene (names in CarModel)
//
// Lamp positions are read off megane.glb (body|lens: x 1.03..2.14, y .65-.82,
// |z| .40-.86; body|red: x -2.06..-1.73, y .72-1.19, |z| .61-.78). Another car
// model gets its own lamps file from the same function.
'use strict';
const fs = require('fs');
const path = require('path');

const OUT = path.join(__dirname, '..', 'android', 'carview', 'src', 'main', 'assets', 'carview');

class Glb {
  constructor() {
    this.j = { asset: { version: '2.0', generator: 'MegaOpen carview_assets.js' }, scene: 0, scenes: [{ nodes: [] }],
      nodes: [], meshes: [], materials: [], accessors: [], bufferViews: [], buffers: [], extensionsUsed: [] };
    this.chunks = []; this.off = 0; this.meshByKey = new Map();
  }
  ext(name) { if (!this.j.extensionsUsed.includes(name)) this.j.extensionsUsed.push(name); }
  view(buf, target) {
    const pad = (4 - this.off % 4) % 4; if (pad) { this.chunks.push(Buffer.alloc(pad)); this.off += pad; }
    this.j.bufferViews.push({ buffer: 0, byteOffset: this.off, byteLength: buf.length, target });
    this.chunks.push(buf); this.off += buf.length; return this.j.bufferViews.length - 1;
  }
  acc(arr, type, target, minmax) {
    const isIdx = arr instanceof Uint16Array;
    const a = { bufferView: this.view(Buffer.from(arr.buffer), target), componentType: isIdx ? 5123 : 5126,
      count: arr.length / ({ SCALAR: 1, VEC2: 2, VEC3: 3 }[type]), type };
    if (minmax) { a.min = minmax[0]; a.max = minmax[1]; }
    this.j.accessors.push(a); return this.j.accessors.length - 1;
  }
  material(m) { this.j.materials.push(m); return this.j.materials.length - 1; }
  // a PNG as a texture (linear filtering, clamped)
  texture(png) {
    (this.j.images = this.j.images || []).push({ bufferView: this.view(png), mimeType: "image/png" });
    (this.j.samplers = this.j.samplers || []).push({ magFilter: 9729, minFilter: 9987, wrapS: 33071, wrapT: 33071 });
    (this.j.textures = this.j.textures || []).push({ source: this.j.images.length - 1, sampler: this.j.samplers.length - 1 });
    return this.j.textures.length - 1;
  }
  // a mesh from positions/normals/indices, shared by key
  mesh(key, pos, nrm, idx, material, uv) {
    if (this.meshByKey.has(key)) return this.meshByKey.get(key);
    const mn = [Infinity, Infinity, Infinity], mx = [-Infinity, -Infinity, -Infinity];
    for (let i = 0; i < pos.length; i += 3) for (let k = 0; k < 3; k++) { mn[k] = Math.min(mn[k], pos[i + k]); mx[k] = Math.max(mx[k], pos[i + k]); }
    const prim = { attributes: { POSITION: this.acc(new Float32Array(pos), 'VEC3', 34962, [mn, mx]),
      NORMAL: this.acc(new Float32Array(nrm), 'VEC3', 34962), ...(uv ? { TEXCOORD_0: this.acc(new Float32Array(uv), 'VEC2', 34962) } : {}) }, indices: this.acc(new Uint16Array(idx), 'SCALAR', 34963), material };
    this.j.meshes.push({ name: key, primitives: [prim] });
    const i = this.j.meshes.length - 1; this.meshByKey.set(key, i); return i;
  }
  node(name, mesh, t) {
    const n = { name, mesh }; if (t) n.translation = t;
    this.j.nodes.push(n); this.j.scenes[0].nodes.push(this.j.nodes.length - 1);
  }
  write(file) {
    this.j.buffers = [{ byteLength: this.off }];
    if (!this.j.extensionsUsed.length) delete this.j.extensionsUsed;
    let json = Buffer.from(JSON.stringify(this.j)); json = Buffer.concat([json, Buffer.alloc((4 - json.length % 4) % 4, 0x20)]);
    let body = Buffer.concat(this.chunks); body = Buffer.concat([body, Buffer.alloc((4 - body.length % 4) % 4)]);
    const h = Buffer.alloc(12); h.writeUInt32LE(0x46546C67, 0); h.writeUInt32LE(2, 4); h.writeUInt32LE(28 + json.length + body.length, 8);
    const jh = Buffer.alloc(8); jh.writeUInt32LE(json.length, 0); jh.writeUInt32LE(0x4E4F534A, 4);
    const bh = Buffer.alloc(8); bh.writeUInt32LE(body.length, 0); bh.writeUInt32LE(0x004E4942, 4);
    fs.writeFileSync(file, Buffer.concat([h, jh, json, bh, body]));
    console.log(file, fs.statSync(file).size, 'bytes,', this.j.nodes.length, 'nodes');
  }
}

// an axis-aligned box centred on the origin, size [sx, sy, sz]
function box(sx, sy, sz) {
  const x = sx / 2, y = sy / 2, z = sz / 2, pos = [], nrm = [], idx = [];
  const faces = [[[1, 0, 0], [[x, -y, -z], [x, y, -z], [x, y, z], [x, -y, z]]], [[-1, 0, 0], [[-x, -y, z], [-x, y, z], [-x, y, -z], [-x, -y, -z]]],
    [[0, 1, 0], [[-x, y, -z], [-x, y, z], [x, y, z], [x, y, -z]]], [[0, -1, 0], [[-x, -y, z], [-x, -y, -z], [x, -y, -z], [x, -y, z]]],
    [[0, 0, 1], [[x, -y, z], [x, y, z], [-x, y, z], [-x, -y, z]]], [[0, 0, -1], [[-x, -y, -z], [-x, y, -z], [x, y, -z], [x, -y, -z]]]];
  for (const [n, vs] of faces) {
    const b = pos.length / 3;
    for (const v of vs) { pos.push(...v); nrm.push(...n); }
    idx.push(b, b + 1, b + 2, b, b + 2, b + 3);
  }
  return { pos, nrm, idx };
}
// a flat quad on y = 0 from x0..x1, half widths w0 (at x0) and w1 (at x1), facing up
function trap(x0, x1, w0, w1) {
  return { pos: [x0, 0, -w0, x1, 0, -w1, x1, 0, w1, x0, 0, w0], nrm: [0, 1, 0, 0, 1, 0, 0, 1, 0, 0, 1, 0], idx: [0, 2, 1, 0, 3, 2] };
}

// --- road ---
// A city skyline as a PNG: dark blocks of random height, a few lit windows,
// transparent sky above. Seeded, so the file is the same each run.
function skylinePng(w, h) {
  const zlib = require('zlib');
  let seed = 7;
  const rnd = () => { seed = (seed * 16807) % 2147483647; return seed / 2147483647; };
  const px = new Uint8Array(w * h * 4);
  let x = 0;
  while (x < w) {
    const bw = 10 + Math.floor(rnd() * 34), bh = Math.floor(h * (0.25 + rnd() * 0.7));
    const shade = 34 + Math.floor(rnd() * 20);
    for (let i = x; i < Math.min(w, x + bw); i++) for (let y = h - bh; y < h; y++) {
      const o = (y * w + i) * 4;
      let r = shade, g = shade + 4, bl = shade + 12;
      // windows: a 3 x 4 grid, some lit warm
      const wx = (i - x) % 6, wy = (y - (h - bh)) % 7;
      if (wx >= 2 && wx <= 3 && wy >= 2 && wy <= 4 && i - x > 1 && x + bw - i > 2 && rnd() < 0.5) {
        if (((i - x) * 31 + (y >> 3) * 17 + x) % 5 === 0) { r = 210; g = 170; bl = 110; }
      }
      px[o] = r; px[o + 1] = g; px[o + 2] = bl; px[o + 3] = 255;
    }
    x += bw + Math.floor(rnd() * 4);
  }
  const raw = Buffer.alloc((w * 4 + 1) * h);
  for (let y = 0; y < h; y++) { raw[y * (w * 4 + 1)] = 0; Buffer.from(px.buffer, y * w * 4, w * 4).copy(raw, y * (w * 4 + 1) + 1); }
  const table = [];
  for (let k = 0; k < 256; k++) { let c = k; for (let j = 0; j < 8; j++) c = c & 1 ? 0xEDB88320 ^ (c >>> 1) : c >>> 1; table[k] = c >>> 0; }
  const crc = (buf) => { let c = 0xFFFFFFFF; for (const v of buf) c = table[(c ^ v) & 255] ^ (c >>> 8); return (c ^ 0xFFFFFFFF) >>> 0; };
  const chunk = (type, data) => { const l = Buffer.alloc(4); l.writeUInt32BE(data.length); const td = Buffer.concat([Buffer.from(type), data]);
    const c = Buffer.alloc(4); c.writeUInt32BE(crc(td)); return Buffer.concat([l, td, c]); };
  const ih = Buffer.alloc(13); ih.writeUInt32BE(w, 0); ih.writeUInt32BE(h, 4); ih[8] = 8; ih[9] = 6;
  return Buffer.concat([Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]), chunk('IHDR', ih), chunk('IDAT', zlib.deflateSync(raw)), chunk('IEND', Buffer.alloc(0))]);
}

function road() {
  const g = new Glb();
  // see-through: the mirrored car under it is the floor's reflection (car.js uses a Reflector)
  const asphalt = g.material({ name: 'asphalt', alphaMode: 'BLEND', pbrMetallicRoughness: { baseColorFactor: [0.010, 0.011, 0.013, 0.90], metallicFactor: 0, roughnessFactor: 0.9 } });
  g.ext('KHR_materials_unlit');
  const line = g.material({ name: 'line', pbrMetallicRoughness: { baseColorFactor: [0.55, 0.56, 0.58, 1], metallicFactor: 0, roughnessFactor: 1 },
    extensions: { KHR_materials_unlit: {} } });
  const gr = trap(-60, 60, 60, 60);
  g.node('ground', g.mesh('ground', gr.pos, gr.nrm, gr.idx, asphalt));
  const flat = (m, y) => { m.pos = m.pos.map((v, i) => i % 3 === 1 ? y : v); return m; };
  const d = flat(trap(-0.8, 0.8, 0.06, 0.06), 0.004);   // a dash: 1.6 m by 0.12 m
  const dash = g.mesh('dash', d.pos, d.nrm, d.idx, line);
  for (const side of ['L', 'R']) for (let i = 0; i < 16; i++)
    g.node(`dash_${side}_${String(i).padStart(2, '0')}`, dash, [i * 4 - 32, 0, side === 'L' ? -1.75 : 1.75]);
  // the road's solid edges: 4 m pieces end to end, bent like the dashes
  const e = flat(trap(-1.02, 1.02, 0.08, 0.08), 0.004);   // 2 m pieces: a smooth curve
  const edge = g.mesh('edge', e.pos, e.nrm, e.idx, line);
  for (const side of ['L', 'R']) for (let i = 0; i < 32; i++)
    g.node(`edge_${side}_${String(i).padStart(2, '0')}`, edge, [i * 2 - 32, 0, side === 'L' ? -5.25 : 5.25]);
  // the city: an arc of skyline 140 m ahead, 160° wide, shown while driving
  const tex = g.texture(skylinePng(1024, 128));
  const city = g.material({ name: 'city', alphaMode: 'MASK', alphaCutoff: 0.5, doubleSided: true,
    pbrMetallicRoughness: { baseColorFactor: [1, 1, 1, 1], baseColorTexture: { index: tex }, metallicFactor: 0, roughnessFactor: 1 },
    extensions: { KHR_materials_unlit: {} } });
  const pos = [], nrm = [], uv = [], idx = [];
  const N = 48, R = 140, H = 34, from = -80, to = 80;
  for (let i = 0; i <= N; i++) {
    const a = (from + (to - from) * i / N) * Math.PI / 180, x = Math.cos(a) * R, z = Math.sin(a) * R;
    pos.push(x, -2, z, x, H, z); nrm.push(-Math.cos(a), 0, -Math.sin(a), -Math.cos(a), 0, -Math.sin(a));
    uv.push(i / N * 3, 1, i / N * 3, 0);
    if (i < N) { const o = i * 2; idx.push(o, o + 2, o + 1, o + 1, o + 2, o + 3); }
  }
  g.samplerRepeat = true;
  g.node('city', g.mesh('city', pos, nrm, idx, city, uv));
  // the skyline repeats 3 times around the arc
  g.j.samplers[g.j.samplers.length - 1].wrapS = 10497;
  g.write(path.join(OUT, 'road.glb'));
}

// --- soft glows ---
// A radial gradient as a PNG (white, alpha falling off smoothly): the halo texture.
function glowPng(n) {
  const zlib = require('zlib');
  const raw = Buffer.alloc((n * 4 + 1) * n);
  for (let y = 0; y < n; y++) {
    raw[y * (n * 4 + 1)] = 0;
    for (let x = 0; x < n; x++) {
      const dx = (x + 0.5) / n * 2 - 1, dy = (y + 0.5) / n * 2 - 1;
      const r = Math.min(1, Math.sqrt(dx * dx + dy * dy));
      const a = Math.pow(1 - r, 2.2) * (1 - r * r);          // a bright core, a long soft tail
      const o = y * (n * 4 + 1) + 1 + x * 4;
      raw[o] = raw[o + 1] = raw[o + 2] = 255; raw[o + 3] = Math.round(255 * a);
    }
  }
  const table = [];
  for (let k = 0; k < 256; k++) { let c = k; for (let j = 0; j < 8; j++) c = c & 1 ? 0xEDB88320 ^ (c >>> 1) : c >>> 1; table[k] = c >>> 0; }
  const crc = (b) => { let c = 0xFFFFFFFF; for (const v of b) c = table[(c ^ v) & 255] ^ (c >>> 8); return (c ^ 0xFFFFFFFF) >>> 0; };
  const chunk = (type, data) => {
    const l = Buffer.alloc(4); l.writeUInt32BE(data.length);
    const td = Buffer.concat([Buffer.from(type), data]);
    const c = Buffer.alloc(4); c.writeUInt32BE(crc(td));
    return Buffer.concat([l, td, c]);
  };
  const ih = Buffer.alloc(13); ih.writeUInt32BE(n, 0); ih.writeUInt32BE(n, 4); ih[8] = 8; ih[9] = 6;
  return Buffer.concat([Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]), chunk('IHDR', ih),
    chunk('IDAT', zlib.deflateSync(raw)), chunk('IEND', Buffer.alloc(0))]);
}
// three crossed quads (facing x, y and z) with UVs: a soft puff from any angle
function puff(sx, sy, sz) {
  const pos = [], nrm = [], uv = [], idx = [];
  const quad = (a, b, n) => {
    const o = pos.length / 3;
    for (const [u, v] of [[-1, -1], [1, -1], [1, 1], [-1, 1]]) {
      pos.push(a[0] * u + b[0] * v, a[1] * u + b[1] * v, a[2] * u + b[2] * v); nrm.push(...n); uv.push((u + 1) / 2, (v + 1) / 2);
    }
    idx.push(o, o + 1, o + 2, o, o + 2, o + 3);
  };
  quad([0, 0, sz / 2], [0, sy / 2, 0], [1, 0, 0]);
  quad([sx / 2, 0, 0], [0, 0, sz / 2], [0, 1, 0]);
  quad([sx / 2, 0, 0], [0, sy / 2, 0], [0, 0, 1]);
  return { pos, nrm, uv, idx };
}

// --- lamps of the Mégane II Grand Tour ---
// The lamps' own glass glows (CarScene sets the emissive of body|lens, body|red
// and TG|red); this file holds only the soft halos around them.
function meganeLamps() {
  const g = new Glb();
  g.ext('KHR_materials_unlit');
  const tex = g.texture(glowPng(64));
  const halo = (name, rgb) => g.material({ name, alphaMode: 'BLEND', doubleSided: true,
    pbrMetallicRoughness: { baseColorFactor: [...rgb, 1], baseColorTexture: { index: tex }, metallicFactor: 0, roughnessFactor: 1 },
    extensions: { KHR_materials_unlit: {} } });
  const white = halo('halo_white', [1, 0.92, 0.80]);
  const amber = halo('halo_amber', [1, 0.42, 0.02]);
  const red = halo('halo_red', [1, 0.05, 0.03]);
  const rev = halo('halo_reverse', [0.95, 0.97, 1]);
  const lamp = (name, mat, size, at) => { const p = puff(...size); g.node(name, g.mesh(name.replace(/_[LR]$/, '') + mat, p.pos, p.nrm, p.idx, mat, p.uv), at); };
  for (const [s, z] of [['L', -1], ['R', 1]]) {
    lamp(`head_low_${s}`, white, [0.30, 0.22, 0.42], [2.04, 0.73, z * 0.62]);
    lamp(`head_main_${s}`, white, [0.42, 0.30, 0.50], [2.08, 0.74, z * 0.50]);
    lamp(`ind_F_${s}`, amber, [0.20, 0.16, 0.20], [1.80, 0.73, z * 0.80]);
    lamp(`ind_S_${s}`, amber, [0.16, 0.10, 0.12], [1.30, 0.74, z * 0.90]);
    lamp(`fog_F_${s}`, white, [0.24, 0.16, 0.24], [2.17, 0.38, z * 0.60]);
    lamp(`ind_R_${s}`, amber, [0.08, 0.10, 0.10], [-2.05, 0.88, z * 0.68]);   // inside the tail lamp: its glass glows red by itself
    lamp(`rev_${s}`, rev, [0.08, 0.08, 0.10], [-2.05, 0.78, z * 0.68]);
  }
  lamp('fog_R_L', red, [0.20, 0.16, 0.24], [-2.24, 0.42, -0.50]);
  g.write(path.join(OUT, 'megane_lamps.glb'));
}

fs.mkdirSync(OUT, { recursive: true });
road();
meganeLamps();
