/**
 * What of an ECU is offered on the screen. The host (MegaOpen Companion) says which commands it
 * wants: all of them (`MODiag.commands()`), or the actuator tests and the engine's resets
 * (`MODiag.actuators()`). What it does not want (configuration, the VIN write, the other blocks'
 * resets) is not listed anywhere, no menu item and no button. The code behind it stays.
 */
import type { DataRef, EcuDef, Screen, SubFunction } from '../db/ecuDef.ts';

/** Is the command of this name offered. */
export type Offer = (command: string) => boolean;

/**
 * An actuator test: pyren's type `AC`, and every request of it drives an output or a routine
 * (30, 2F, 31, 32). A few `AC` commands of the base write (3B) or reset (11): they are not tests.
 */
export function isActuatorTest(def: Pick<EcuDef, 'commands' | 'services'>, command: string): boolean {
  const c = def.commands[command];
  if (!c || c.type !== 'AC' || c.scenario || c.serviceIds.length === 0) return false;
  return c.serviceIds.every((id) => /^(30|2F|31|32)/i.test(def.services[id]?.startReq ?? ''));
}

/** A reset of the engine's block (pyren's type `RZ`): the fault memory, what it learned. */
export function isEngineReset(def: Pick<EcuDef, 'info' | 'commands'>, command: string): boolean {
  const c = def.commands[command];
  return def.info.dst.toUpperCase() === '7A' && c?.type === 'RZ' && !c.scenario && c.serviceIds.length > 0;
}

/** The base has no other request to the output this test drives: nothing there could stop it. */
export function hasNoStop(def: Pick<EcuDef, 'commands' | 'services'>, command: string): boolean {
  const ids = def.commands[command]?.serviceIds ?? [];
  const req = def.services[ids[0]]?.startReq.toUpperCase() ?? '';
  return ids.length === 1 && /^30/.test(req) && Object.values(def.services).every((s) => !s.startReq.toUpperCase().startsWith(req.slice(0, 4)) || s.startReq.toUpperCase() === req);
}

export const offerOf = (def: Pick<EcuDef, 'info' | 'commands' | 'services'>, allCommands: boolean, actuators: boolean): Offer => (command) =>
  allCommands || (actuators && (isActuatorTest(def, command) || isEngineReset(def, command)));

/** `refs` without what is not offered. */
export const offeredRefs = (refs: DataRef[], offer: Offer): DataRef[] => refs.filter((r) => r.type !== 'Command' || offer(r.name));

/** Does a (sub)function still show something: a value, or a command that is offered. */
const hasRefs = (f: SubFunction, offer: Offer): boolean => offeredRefs(f.datarefs, offer).some((r) => r.type !== 'Text');

/** Is anything left to show under `f`, its subfunctions included. */
export const functionOffered = (f: SubFunction & { subfunctions?: SubFunction[] }, offer: Offer): boolean =>
  hasRefs(f, offer) || (f.subfunctions ?? []).some((s) => hasRefs(s, offer));

/** Is anything left to show on `screen`: a screen with nothing offered is not listed. */
export const screenOffered = (screen: Screen, offer: Offer): boolean =>
  hasRefs(screen, offer) || screen.functions.some((f) => functionOffered(f, offer));
