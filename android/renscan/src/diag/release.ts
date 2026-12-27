/**
 * What this release changes in a block (the owner, 2026-12-27, #661: only the safe): the faults cleared, the engine's
 * learned values reset, the tests of the actuators. Everything else that changes a block (configuration, the VIN,
 * the injectors' codes, cards, the airbag, DDT's buttons, the scenarios) is written but off. The app refuses the same
 * requests by itself (RenScanHost.changeAllowed). Conditions to turn it on: docs/BACKLOG.md, «The writes of «Діагностика»».
 */
import type { EcuDef } from '../db/ecuDef.ts';
import { isActuatorTest } from './offer.ts';
import { TESTS } from './tests.ts';

/** `writes`: the rest of pyren too. Nothing on the page sets it; only the tests of that code do. */
export const release = { writes: false };

export const WRITES_OFF = 'У цій версії вимкнено: застосунок стирає помилки, скидає навчені значення мотора й запускає тести механізмів. Записів і решти скидань він не надсилає.';

/** The engine's «Reset of the learned values»: its request and the engine's address. */
const ENGINE = { tx: '7E0', dst: '7A' };
export const RESET = '11FF';
/** The airbag: only its faults are cleared. */
const AIRBAG = '2C';
const tests = new Map(Object.entries(TESTS).map(([tx, list]) => [tx, new Set(list.split(' '))]));

/**
 * May a request that changes the block at `tx` leave at all. A test is one of the base's, byte for byte: by `30`,
 * `31` and `32` blocks are configured too (the cluster's language, the steering's angle, the engine's memory).
 */
export function changeAllowed(tx: string, req: string): boolean {
  if (release.writes) return true;
  const r = req.replace(/\s/g, '').toUpperCase();
  const at = tx.toUpperCase();
  if (r.startsWith('14')) return true;
  if (r === RESET) return at === ENGINE.tx;
  return tests.get(at)?.has(r) === true;
}

/** Is the command of the base one of those: listed, and sent. */
export function commandAllowed(def: Pick<EcuDef, 'info' | 'commands' | 'services'>, command: string): boolean {
  if (release.writes) return true;
  const c = def.commands[command];
  if (!c || c.scenario || c.serviceIds.length === 0) return false;
  const reqs = c.serviceIds.map((id) => (def.services[id]?.startReq ?? '').toUpperCase());
  const dst = def.info.dst.toUpperCase();
  return reqs.every((r) => r.startsWith('14')) || (dst === ENGINE.dst && reqs.every((r) => r === RESET)) || (dst !== AIRBAG && isActuatorTest(def, command));
}

/** The requests of a block's tests. */
export function testRequests(def: Pick<EcuDef, 'info' | 'commands' | 'services'>): string[] {
  const ids = Object.keys(def.commands).filter((c) => isActuatorTest(def, c) && commandAllowed(def, c)).flatMap((c) => def.commands[c].serviceIds);
  if (ids.some((id) => def.services[id].params.length > 0)) throw new Error(`${def.info.name}: a test with a value to fill in`);
  return ids.flatMap((id) => [def.services[id].startReq, def.services[id].repeatReq]).filter((r) => r).map((r) => r.toUpperCase());
}
