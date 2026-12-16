/**
 * What of an ECU is offered on the screen. Inside a host app on a car's screen (MegaOpen
 * Companion) only reading and the clearing of faults are: commands (actuator tests, resets,
 * configuration, the VIN write) are not listed anywhere, no menu item and no button, unless the
 * host says it wants them (`MODiag.commands()`: the one switch, the host's own). The code behind
 * them stays.
 */
import type { DataRef, Screen, SubFunction } from '../db/ecuDef.ts';

/** Are commands offered at all: always outside a host; inside one, only when the host asks for them. */
export const commandsOffered = (inHost: boolean, hostWantsCommands: boolean): boolean => !inHost || hostWantsCommands;

/** `refs` without what is not offered. */
export const offeredRefs = (refs: DataRef[], commands: boolean): DataRef[] =>
  commands ? refs : refs.filter((r) => r.type !== 'Command');

/** Does a (sub)function still show something: a value, a text, or (when offered) a command. */
const hasRefs = (f: SubFunction, commands: boolean): boolean => offeredRefs(f.datarefs, commands).some((r) => r.type !== 'Text');

/** Is anything left to show under `f`, its subfunctions included. */
export const functionOffered = (f: SubFunction & { subfunctions?: SubFunction[] }, commands: boolean): boolean =>
  hasRefs(f, commands) || (f.subfunctions ?? []).some((s) => hasRefs(s, commands));

/** Is anything left to show on `screen`: a screen made of commands only is not listed. */
export const screenOffered = (screen: Screen, commands: boolean): boolean =>
  hasRefs(screen, commands) || screen.functions.some((f) => functionOffered(f, commands));
