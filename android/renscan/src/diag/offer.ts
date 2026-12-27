/**
 * What of an ECU is offered on the screen. The host (MegaOpen Companion) says whether it wants the
 * commands (`MODiag.commands()`); without them the page only reads and clears faults, and a command is
 * not listed anywhere, no menu item and no button.
 */
import type { DataRef, EcuDef, Screen, SubFunction } from '../db/ecuDef.ts';

/** Is the command of this name offered. */
export type Offer = (command: string) => boolean;

/**
 * `AC` commands that set the engine's block up: the compressor's work forbidden / allowed again (AC255, AC256), the
 * electrical consumers held off / let go (AC099, AC100; the same `31 06 00` is a setting, `VP`, in other engines).
 */
const SETTINGS = ['316B0001', '316B0000', '310600', '320600'];

/**
 * An actuator test: pyren's type `AC`, and every request of it drives an output or a routine
 * (30, 2F, 31, 32). A few `AC` commands of the base write (3B), reset (11) or set up: they are not tests.
 */
export function isActuatorTest(def: Pick<EcuDef, 'info' | 'commands' | 'services'>, command: string): boolean {
  const c = def.commands[command];
  if (!c || c.type !== 'AC' || c.scenario || c.serviceIds.length === 0) return false;
  const reqs = c.serviceIds.map((id) => (def.services[id]?.startReq ?? '').toUpperCase());
  return reqs.every((r) => /^(30|2F|31|32)/.test(r)) && !(def.info.dst.toUpperCase() === '7A' && reqs.some((r) => SETTINGS.includes(r)));
}

/**
 * The engine's OBD tests (the catalyst, the oxygen sensors) start only from their scenario, SC006 / SC007: it says that the
 * engine is started right after the command and holds its own revs, what the block wants before it, and how it ends.
 */
export const onlyInScenario = (def: Pick<EcuDef, 'info' | 'commands' | 'services'>, command: string): boolean =>
  def.info.dst.toUpperCase() === '7A' && (def.commands[command]?.serviceIds ?? []).some((id) => /^3108000[23]$/.test(def.services[id]?.startReq ?? ''));

/** The base has no other request to the output this test drives: nothing there could stop it. */
export function hasNoStop(def: Pick<EcuDef, 'commands' | 'services'>, command: string): boolean {
  const ids = def.commands[command]?.serviceIds ?? [];
  const req = def.services[ids[0]]?.startReq.toUpperCase() ?? '';
  return ids.length === 1 && /^30/.test(req) && Object.values(def.services).every((s) => !s.startReq.toUpperCase().startsWith(req.slice(0, 4)) || s.startReq.toUpperCase() === req);
}

export const offerOf = (commands: boolean): Offer => () => commands;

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
