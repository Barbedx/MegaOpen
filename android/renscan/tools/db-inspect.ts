// Usage: node tools/db-inspect.ts <pack.rsdb> [vehicle name filter]
// Prints the vehicle list, or for matching vehicles their networks and candidate ECUs.
import { Pack } from '../src/db/pack.ts';
import type { DbIndex, VehicleModel } from '../src/db/types.ts';
import { fileSource } from './node-io.ts';

const [file, filter] = process.argv.slice(2);
if (file) {
  const pack = await Pack.open(fileSource(file));
  const index = await pack.json<DbIndex>('index');
  if (!filter) {
    for (const v of index.vehicles) console.log(`${v.file}  ${v.code.padEnd(5)} ${v.name}`);
  } else {
    for (const ref of index.vehicles.filter((v) => `${v.code} ${v.name}`.toLowerCase().includes(filter.toLowerCase()))) {
      const v = await pack.json<VehicleModel>(`veh/${ref.file}`);
      console.log(`\n== ${v.file} ${v.code} ${v.name}`);
      const show = (label: string, ecus: VehicleModel['can'][0]['ecus'], ids?: VehicleModel['can'][0]['ids']) => {
        console.log(label);
        for (const e of ecus) {
          const u = index.ecus[e.name];
          const can = u && ids?.[u.dst];
          const files = u ? `${pack.has('fg/' + u.modelId.replace(/\.\w+$/, '').toUpperCase()) ? 'fg' : '--'} ${pack.has('sg/' + u.optimizerId.replace(/\.\w+$/, '').toUpperCase()) ? 'sg' : '--'}` : 'not in Uces';
          console.log(`  fam ${e.idf.padStart(2)}  ${e.name}  dst=${u?.dst ?? '?'} ${can ? `tx=${can.tx} rx=${can.rx}` : ''} start=${u?.startDiagReq ?? ''} [${files}] ${e.doc}`);
        }
      };
      v.can.forEach((n) => show(`CAN pins ${n.canH}/${n.canL} brp=${n.brp}`, n.ecus, n.ids));
      v.iso.forEach((n) => show(`ISO K=${n.pinK} L=${n.pinL}`, n.ecus));
    }
  }
}
