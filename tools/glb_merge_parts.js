#!/usr/bin/env node
// Merges a car .glb's meshes per (part, material name), for fewer draw calls.
//
//   node tools/glb_merge_parts.js in.glb out.glb
//
// The layout it expects (BoardLauncher's megane.glb): the scene's roots are the
// parts (body, FL, FR, RL, RR, TG, wFL ...), each with child mesh nodes named
// "<part>[_N]|<material>" (body|black, body_2|black ...). The car page and the
// car view take the part from the root and the material from the name after
// "|", and set their own materials: children with the same part and material
// name become one node "<part>|<material>", one primitive. Child transforms
// must be identity (they are); vertex positions stay in the part's space (the
// page's lamp shaders read them). Attributes missing in some primitive of a
// group are filled with zeros. Images, textures and materials are kept; each
// merged primitive takes the first one's material.
'use strict';
const fs = require('fs');

const [, , inPath, outPath] = process.argv;
if (!inPath || !outPath) { console.error('usage: glb_merge_parts.js in.glb out.glb'); process.exit(2); }

const glb = fs.readFileSync(inPath);
if (glb.readUInt32LE(0) !== 0x46546C67) throw new Error('not a glb');
const jsonLen = glb.readUInt32LE(12);
const j = JSON.parse(glb.slice(20, 20 + jsonLen).toString('utf8'));
const binStart = 20 + jsonLen + 8;
const bin = glb.slice(binStart, binStart + glb.readUInt32LE(20 + jsonLen));

const COMP = { 5120: Int8Array, 5121: Uint8Array, 5122: Int16Array, 5123: Uint16Array, 5125: Uint32Array, 5126: Float32Array };
const SIZE = { SCALAR: 1, VEC2: 2, VEC3: 3, VEC4: 4 };

function read(ai) {
  const a = j.accessors[ai];
  if (a.sparse) throw new Error('sparse accessor ' + ai);
  const v = j.bufferViews[a.bufferView];
  const T = COMP[a.componentType], n = SIZE[a.type];
  const stride = v.byteStride || T.BYTES_PER_ELEMENT * n;
  const base = bin.byteOffset + (v.byteOffset || 0) + (a.byteOffset || 0);
  const out = new Float64Array(a.count * n);
  const dv = new DataView(bin.buffer);
  const get = {
    5120: o => dv.getInt8(o), 5121: o => dv.getUint8(o), 5122: o => dv.getInt16(o, true),
    5123: o => dv.getUint16(o, true), 5125: o => dv.getUint32(o, true), 5126: o => dv.getFloat32(o, true),
  }[a.componentType];
  for (let i = 0; i < a.count; i++)
    for (let k = 0; k < n; k++) out[i * n + k] = get(base + i * stride + k * T.BYTES_PER_ELEMENT);
  return { data: out, n, type: a.type, normalized: !!a.normalized, componentType: a.componentType };
}

function isIdentity(node) {
  return !node.matrix && !node.translation && !node.rotation && !node.scale;
}

// --- group ---
const scene = j.scenes[j.scene || 0];
const groups = [];   // {root, name, prims: [primitive]}
for (const ri of scene.nodes) {
  const root = j.nodes[ri];
  const byMat = new Map();
  for (const ci of root.children || []) {
    const c = j.nodes[ci];
    if (c.mesh === undefined && !(c.children && c.children.length)) continue;   // a mesh cut away to nothing
    if (c.mesh === undefined || (c.children && c.children.length)) throw new Error('unexpected child ' + c.name);
    if (!isIdentity(c)) throw new Error('child with a transform: ' + c.name);
    const mat = ((c.name.split('|')[1]) || 'mesh').replace(/\.\d+$/, '');   // Blender's name.001
    if (!byMat.has(mat)) byMat.set(mat, []);
    for (const p of j.meshes[c.mesh].primitives) {
      if ((p.mode ?? 4) !== 4) throw new Error('not triangles: ' + c.name);
      if (p.targets) throw new Error('morph targets: ' + c.name);
      byMat.get(mat).push(p);
    }
  }
  groups.push({ ri, byMat });
}

// --- rebuild buffers ---
const chunks = [];
let off = 0;
const views = [], accessors = [];
function addView(buf, target) {
  const pad = (4 - (off % 4)) % 4;
  if (pad) { chunks.push(Buffer.alloc(pad)); off += pad; }
  views.push({ buffer: 0, byteOffset: off, byteLength: buf.length, ...(target ? { target } : {}) });
  chunks.push(buf); off += buf.length;
  return views.length - 1;
}
// images keep their bytes
for (const im of j.images || []) {
  if (im.bufferView === undefined) continue;
  const v = j.bufferViews[im.bufferView];
  im.bufferView = addView(Buffer.from(bin.slice(v.byteOffset || 0, (v.byteOffset || 0) + v.byteLength)));
}

const nodes = [], meshes = [];
let before = 0;
for (const g of groups) {
  const root = j.nodes[g.ri];
  const children = [];
  for (const [mat, prims] of g.byMat) {
    before += prims.length;
    const attrs = [...new Set(prims.flatMap(p => Object.keys(p.attributes)))].sort();
    const merged = {}; const counts = prims.map(p => j.accessors[p.attributes.POSITION].count);
    const total = counts.reduce((a, b) => a + b, 0);
    for (const at of attrs) {
      const first = read(prims.find(p => p.attributes[at] !== undefined).attributes[at]);
      const n = first.n;
      const out = new Float32Array(total * n);
      let vbase = 0;
      prims.forEach((p, i) => {
        if (p.attributes[at] !== undefined) {
          const r = read(p.attributes[at]);
          if (r.n !== n) throw new Error(`attribute ${at} size differs in ${root.name}|${mat}`);
          out.set(r.data, vbase * n);
        }
        vbase += counts[i];
      });
      const normalizedInt = first.componentType !== 5126 && first.normalized;
      const acc = { componentType: 5126, count: total, type: first.type };
      if (normalizedInt) {   // keep it float: values are already in [0,1] / [-1,1]
        const T = COMP[first.componentType]; const m = T === Uint8Array ? 255 : T === Uint16Array ? 65535 : T === Int8Array ? 127 : 32767;
        for (let i = 0; i < out.length; i++) out[i] = Math.max(out[i] / m, -1);
      }
      if (at === 'POSITION') {
        const mn = [Infinity, Infinity, Infinity], mx = [-Infinity, -Infinity, -Infinity];
        for (let i = 0; i < total; i++) for (let k = 0; k < 3; k++) { const x = out[i * 3 + k]; if (x < mn[k]) mn[k] = x; if (x > mx[k]) mx[k] = x; }
        acc.min = mn; acc.max = mx;
      }
      acc.bufferView = addView(Buffer.from(out.buffer), 34962);
      accessors.push(acc); merged[at] = accessors.length - 1;
    }
    // indices (non-indexed primitives get 0..n-1)
    const idx = []; let vbase = 0;
    prims.forEach((p, i) => {
      if (p.indices !== undefined) { const r = read(p.indices).data; for (const x of r) idx.push(x + vbase); }
      else for (let k = 0; k < counts[i]; k++) idx.push(k + vbase);
      vbase += counts[i];
    });
    const big = total > 65535;
    const ib = big ? new Uint32Array(idx) : new Uint16Array(idx);
    accessors.push({ bufferView: addView(Buffer.from(ib.buffer), 34963), componentType: big ? 5125 : 5123, count: idx.length, type: 'SCALAR' });
    const prim = { attributes: merged, indices: accessors.length - 1 };
    if (prims[0].material !== undefined) prim.material = prims[0].material;
    meshes.push({ name: `${root.name}|${mat}`, primitives: [prim] });
    nodes.push({ name: `${root.name}|${mat}`, mesh: meshes.length - 1 });
    children.push(nodes.length - 1);
  }
  const r = { ...root }; delete r.mesh; r.children = children;
  nodes.push(r);
  g.newRoot = nodes.length - 1;
}

const out = { ...j };
out.nodes = nodes; out.meshes = meshes; out.accessors = accessors; out.bufferViews = views;
out.buffers = [{ byteLength: off }];
out.scenes = j.scenes.map((s, i) => i === (j.scene || 0) ? { ...s, nodes: groups.map(g => g.newRoot) } : s);
if ((j.scenes || []).length > 1) console.warn('only the default scene is rebuilt');
delete out.animations; if (j.animations && j.animations.length) throw new Error('animations not supported');
out.asset = { ...j.asset, generator: (j.asset.generator || '') + ' + glb_merge_parts' };

let json = Buffer.from(JSON.stringify(out), 'utf8');
json = Buffer.concat([json, Buffer.alloc((4 - json.length % 4) % 4, 0x20)]);
let body = Buffer.concat(chunks);
body = Buffer.concat([body, Buffer.alloc((4 - body.length % 4) % 4)]);
const head = Buffer.alloc(12); head.writeUInt32LE(0x46546C67, 0); head.writeUInt32LE(2, 4);
head.writeUInt32LE(12 + 8 + json.length + 8 + body.length, 8);
const jh = Buffer.alloc(8); jh.writeUInt32LE(json.length, 0); jh.writeUInt32LE(0x4E4F534A, 4);
const bh = Buffer.alloc(8); bh.writeUInt32LE(body.length, 0); bh.writeUInt32LE(0x004E4942, 4);
fs.writeFileSync(outPath, Buffer.concat([head, jh, json, bh, body]));
console.log(`${inPath}: ${before} primitives -> ${meshes.length} meshes; ${glb.length} -> ${12 + 16 + json.length + body.length} bytes`);
