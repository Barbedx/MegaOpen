/**
 * Tests pyren runs by the block's DDT file and its own base has no command for. Each request is the file's, byte for byte;
 * they go into the block's commands, so the exact lists of tests (tools/gen_tests.ts) and the four doors take them as any other.
 */
import type { Command, EcuDef, Service } from './ecuDef.ts';

interface Extra {
  name: string;
  code: string;
  label: string;
  request: string;
  /** The start of a positive reply. */
  reply: string;
  /** ms before the next request to the block. */
  delay: string;
}

const EXTRA: Record<string, Extra[]> = {
  // `S3000_A791_Can_1_X84`, «SRBLID OBDSAV»: 2 the catalyst, 3 the oxygen sensors. The scenarios SC006 / SC007 of 10088 name
  // these two commands and its base lacks them; the base's 10016 has them with the same bytes, reply and pause.
  '10088': [
    { name: 'A022', code: 'AC022', label: 'OBD: каталізатор', request: '31080002', reply: '710801', delay: '1000' },
    { name: 'A023', code: 'AC023', label: 'OBD: датчики кисню', request: '31080003', reply: '710801', delay: '1000' },
  ],
};

export function addDdtCommands(def: EcuDef): EcuDef {
  for (const x of EXTRA[def.info.name] ?? []) {
    const id = `ddt:${x.request}`;
    const service: Service = {
      id, delay: x.delay, mode: '1', startReq: x.request, startNextDelay: '', repeatReq: '', repeatNextDelay: '', simpleRsp: x.reply,
      params: [], responses: {}, startRepeat: [], repeatRepeat: [],
    };
    const command: Command = {
      name: x.name, agcdRef: x.code, codeMR: x.code, mask: '', label: x.label, helps: [], type: 'AC', prerequisite: '',
      scenario: '', datarefs: [], inputs: {}, statuses: {}, serviceIds: [id],
    };
    def.services[id] = service;
    def.commands[x.name] = command;
  }
  return def;
}
