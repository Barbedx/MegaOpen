// Thins a car .glb (scene roots = parts, meshes "<part>|<material>") to a triangle budget per
// mesh, keeping nodes, pivots and materials byte-for-byte as they are (only the index/vertex
// buffers of the meshes change). meshopt's simplifier measures the geometric error, so the
// silhouette (fenders, the roof line, wheel arches) stays; flat panels give up most triangles.
//
//   npm i @gltf-transform/core @gltf-transform/functions @gltf-transform/extensions meshoptimizer   (in a scratch dir)
//   node tools/glb_decimate.mjs in.glb out.glb [budget.json]
//
// Budget: triangles to keep, by the mesh's name (regex → count); a mesh with fewer is left alone.
// Both roof states (megane_sedan, megane_cc_open) use the same table so the shared parts
// (wheels, boot lid, lamps) come out identical.
import fs from 'fs';
import { NodeIO } from '@gltf-transform/core';
import { compactPrimitive, weld } from '@gltf-transform/functions';
import { ALL_EXTENSIONS } from '@gltf-transform/extensions';
import { MeshoptSimplifier } from 'meshoptimizer';

const [inp, out, budgetFile] = process.argv.slice(2);
// [name regex, triangles to keep, allowed error (× mesh size), sloppy fallback, only if the quality pass ends >1.7× over budget]
const BUDGET = budgetFile ? JSON.parse(fs.readFileSync(budgetFile, 'utf8')) : [
  ['^body\\|paint$', 14000, 0.03, false], ['^body\\|black$', 9000, 0.12, false], ['^body\\|dash$', 16000, 0.12, true],
  ['^body\\|lens$', 2000, 0.1, false], ['^body\\|red$', 2600, 0.1, false],
  ['^(FL|FR|RL|RR)\\|paint$', 1100, 0.03, false], ['^(FL|FR|RL|RR)\\|dash$', 900, 0.12, true],
  ['^TG\\|paint$', 1800, 0.03, false], ['^TG\\|red$', 1800, 0.1, false],
  ['^w(FL|FR|RL|RR)\\|tire$', 1400, 0.1, false], ['^w(FL|FR|RL|RR)\\|rim$', 1100, 0.15, false],
];

await MeshoptSimplifier.ready;
const io = new NodeIO().registerExtensions(ALL_EXTENSIONS);   // KHR_materials_clearcoat must survive
const doc = await io.read(inp);
await doc.transform(weld({ tolerance: 0 }));
let before = 0, after = 0;
for (const node of doc.getRoot().listNodes()) {
  const mesh = node.getMesh(); if (!mesh) continue;
  for (const prim of mesh.listPrimitives()) {
    const n0 = prim.getIndices().getCount() / 3; before += n0;
    const rule = BUDGET.find(([re]) => new RegExp(re).test(node.getName()));
    if (rule && n0 > rule[1]) {
      const S = MeshoptSimplifier;
      const pos = prim.getAttribute('POSITION').getArray(), nrm = prim.getAttribute('NORMAL')?.getArray();
      const idx = Uint32Array.from(prim.getIndices().getArray()), target = rule[1] * 3;
      let res = nrm ? S.simplifyWithAttributes(idx, pos, 3, nrm, 3, [0.5, 0.5, 0.5], null, target, rule[2], ['Permissive', 'Prune'])[0]
                    : S.simplify(idx, pos, 3, target, rule[2], ['Permissive', 'Prune'])[0];
      if (rule[3] && res.length > target * 1.7) res = S.simplifySloppy(idx, pos, 3, null, target, rule[2])[0];
      prim.getIndices().setArray(res.length / 3 < 65536 * 3 && prim.getAttribute('POSITION').getCount() < 65536 ? Uint16Array.from(res) : res);
      compactPrimitive(prim);
    }
    const n1 = prim.getIndices().getCount() / 3; after += n1;
    if (n1 !== n0) console.log(node.getName().padEnd(12), n0, '→', n1);
  }
}
await io.write(out, doc);
console.log('total', before, '→', after, ' file', (fs.statSync(inp).size / 1e6).toFixed(2), '→', (fs.statSync(out).size / 1e6).toFixed(2), 'MB');
