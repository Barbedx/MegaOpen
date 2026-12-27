/** Which blocks of a model the board cannot reach at all. */
import type { DbIndex, VehicleModel } from '../db/types.ts';
import { DEFAULT_TX } from './addr.ts';
import { BOARD_TX } from './boardLink.ts';

/** Families (idFamily) with no variant within reach: on CAN at an address the board does not know, and on K-line only. */
export function outOfReach(model: VehicleModel, index: DbIndex): { address: string[]; kline: string[] } {
  const reached = new Set<string>();
  const address = new Set<string>();
  const kline = new Set<string>();
  for (const net of model.can) {
    for (const e of net.ecus) {
      const dst = index.ecus[e.name]?.dst;
      if (!dst) continue;
      const tx = (net.ids[dst]?.tx ?? DEFAULT_TX[dst] ?? '').toUpperCase();
      (BOARD_TX.includes(tx) && net.brp.includes('0') ? reached : address).add(e.idf);
    }
  }
  for (const net of model.iso) for (const e of net.ecus) kline.add(e.idf);
  const left = (s: Set<string>) => [...s].filter((i) => !reached.has(i)).sort((a, b) => Number(a) - Number(b));
  return { address: left(address), kline: left(kline).filter((i) => !address.has(i)) };
}
