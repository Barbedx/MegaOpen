#!/usr/bin/env node
// Gives a merged car .glb (tools/glb_merge_parts.js) BoardLauncher's materials,
// for the Filament view: one material per kind instead of the source's
// duplicates, the author's values (car.js s_(): MeshPhysicalMaterial roughness,
// metalness, clearcoat, opacity), as glTF (KHR_materials_clearcoat), colours
// converted from sRGB to linear. Every material is double-sided, as the
// author's are (the doors' inner panels, the mirrored reflection).
//
//   node tools/glb_author_materials.js in.glb out.glb
'use strict';
const fs = require('fs');
const [, , inPath, outPath] = process.argv;
if (!inPath || !outPath) { console.error('usage: glb_author_materials.js in.glb out.glb'); process.exit(2); }

const glb = fs.readFileSync(inPath);
const jl = glb.readUInt32LE(12);
const j = JSON.parse(glb.slice(20, 20 + jl).toString('utf8'));
let binChunk = glb.slice(20 + jl);   // bin header + data (a plate's placeholder image is appended)

const lin = (hex) => [16, 8, 0].map(s => { const c = ((hex >> s) & 255) / 255; return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4); });
// name: [colour, roughness, metalness, clearcoat, clearcoatRoughness, opacity]
const AUTHOR = {
  paint:  [0x20407a, 0.33, 0.6, 1.0, 0.03, 1],
  black:  [921361,   0.5,  0.1, 0.3, 0.1,  1],
  metal:  [13028047, 0.22, 0.92, 0.5, 0.1, 1],
  tire:   [1447705,  0.9,  0.0, 0,   0,    1],
  glass:  [658705,   0.04, 0.1, 1.0, 0.03, 0.8],
  chrome: [16777215, 0.2,  1.0, 0,   0,    1],   // 0.07 read as a mirror (owner, 2026-12-11)
  lens:   [16777215, 0.04, 0.0, 0,   0,    0.3],
  red:    [10226966, 0.12, 0.1, 1.0, 0.03, 0.9],
  red3:   [9047058,  0.15, 0.0, 0,   0,    1],
  dash:   [1974050,  0.85, 0.0, 0,   0,    1],
  grey:   [7171955,  0.6,  0.0, 0,   0,    1],
  disc:   [6185318,  0.4,  0.85, 0,  0,    1],
  amber:  [16744448, 0.08, 0.0, 0,   0,    0.7],
};
// node "<part>|<kind>" → author material (car.js: rim → metal, the tailgate's red → red3)
const kindOf = (part, kind) => kind === 'rim' ? 'metal' : (part === 'TG' && kind === 'red') ? 'red3' : (AUTHOR[kind] ? kind : 'grey');

const mats = [], index = {};
// One 4x4 white PNG for every plate, in the bin chunk.
const plateTex = [];
function plateTexture() {
  if (plateTex.length) return plateTex[0];
  const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAQAAAAECAIAAAAmkwkpAAAAD0lEQVR4nGP4jwQYiOMAANuQL9FuRbCyAAAAAElFTkSuQmCC', 'base64');
  const dataLen = binChunk.readUInt32LE(0), data = binChunk.slice(8, 8 + dataLen);
  const offset = data.length, padded = Buffer.concat([data, png, Buffer.alloc((4 - (data.length + png.length) % 4) % 4)]);
  const head = Buffer.alloc(8); head.writeUInt32LE(padded.length, 0); head.writeUInt32LE(0x004E4942, 4);
  binChunk = Buffer.concat([head, padded]);
  j.buffers[0].byteLength = padded.length;
  j.bufferViews.push({ buffer: 0, byteOffset: offset, byteLength: png.length });
  j.images = [{ bufferView: j.bufferViews.length - 1, mimeType: 'image/png', name: 'plate' }];
  j.samplers = [{ magFilter: 9729, minFilter: 9987, wrapS: 33071, wrapT: 33071 }];
  j.textures = [{ source: 0, sampler: 0, name: 'plate' }];
  plateTex.push(0);
  return 0;
}
// a lamp node ("lamp_<what>_<side>|<kind>", tools/blender_rig_cc.py) gets a material of its own:
// the view sets each lamp's glow alone, and gltfio shares an instance per glTF material
const matFor = (k, own) => {
  const key = own || k;
  if (index[key] !== undefined) return index[key];
  const [c, r, m, cc, ccr, op] = AUTHOR[k];
  const mat = { name: k, doubleSided: true,
    pbrMetallicRoughness: { baseColorFactor: [...lin(c), op], metallicFactor: m, roughnessFactor: r } };
  if (op < 1) mat.alphaMode = 'BLEND';
  if (cc > 0) mat.extensions = { KHR_materials_clearcoat: { clearcoatFactor: cc, clearcoatRoughnessFactor: ccr } };
  if (k === 'lens' || k === 'red' || k === 'red3') mat.emissiveFactor = [0, 0, 0];
  if (k === 'amber') mat.emissiveFactor = [0, 0, 0];
  if (own && own.startsWith('plate_')) {
    // a number plate: white, opaque, with a texture the view replaces with the owner's text (Filament's
    // ubershader only takes a texture at run time when the glTF material has one)
    mat.name = own; mat.pbrMetallicRoughness = { baseColorFactor: [1, 1, 1, 1], metallicFactor: 0, roughnessFactor: 0.45,
      baseColorTexture: { index: plateTexture() } };
    delete mat.alphaMode; delete mat.extensions;
    mats.push(mat); index[key] = mats.length - 1; return index[key];
  }
  if (own) {
    mat.name = own; mat.emissiveFactor = [0, 0, 0];
    // a bulb or reflector inside the lamp is opaque: a blended glass's glow is scaled by its alpha;
    // only the outer covers (headlamp, tail lamp glass) stay see-through
    if (!/^lamp_(head|tailglass)_/.test(own)) { mat.pbrMetallicRoughness.baseColorFactor[3] = 1; delete mat.alphaMode; }
  }
  mats.push(mat); index[key] = mats.length - 1; return index[key];
};

// each mesh node's part is its scene root
const parent = {};
for (const [i, n] of j.nodes.entries()) for (const c of n.children || []) parent[c] = i;
const root = (i) => { while (parent[i] !== undefined) i = parent[i]; return i; };
for (const [i, n] of j.nodes.entries()) {
  if (n.mesh === undefined) continue;
  const part = j.nodes[root(i)].name, kind = (n.name.split('|')[1] || '');
  const k = kindOf(part, kind);
  for (const p of j.meshes[n.mesh].primitives) p.material = matFor(k, /^(lamp|plate)_/.test(n.name) ? n.name : null);
}
j.materials = mats;
// the source's textures are not used (the author drops them too); only the plates' placeholder stays
if (!plateTex.length) { delete j.textures; delete j.images; delete j.samplers; }
j.extensionsUsed = [...new Set([...(j.extensionsUsed || []), 'KHR_materials_clearcoat'])];
j.asset.generator = (j.asset.generator || '') + ' + glb_author_materials';

let json = Buffer.from(JSON.stringify(j)); json = Buffer.concat([json, Buffer.alloc((4 - json.length % 4) % 4, 0x20)]);
const head = Buffer.alloc(12); head.writeUInt32LE(0x46546C67, 0); head.writeUInt32LE(2, 4); head.writeUInt32LE(12 + 8 + json.length + binChunk.length, 8);
const jh = Buffer.alloc(8); jh.writeUInt32LE(json.length, 0); jh.writeUInt32LE(0x4E4F534A, 4);
fs.writeFileSync(outPath, Buffer.concat([head, jh, json, binChunk]));
console.log(`${outPath}: ${mats.length} materials (${mats.map(m => m.name).join(', ')})`);
