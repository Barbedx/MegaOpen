import type { DbIndex, EcuInfo } from './types';
import type { Responses } from './values.ts';

/**
 * Does the identification answer belong to this ECU? Same rule as pyren's compare_ecu:
 * every IdByte must match, where rank counts bytes after the echoed request
 * (1 byte for "2180" -> "61 80...", 2 bytes for three-byte requests like "22F1A0").
 */
export function ecuMatches(ecu: EcuInfo, responses: Responses): boolean {
  if (ecu.ids.length === 0) return false;
  for (const c of ecu.ids) {
    const rsp = responses(c.req)?.replace(/\s/g, '');
    if (!rsp || !/^[0-9a-fA-F]+$/.test(rsp)) return false;
    const at = (parseInt(c.rank, 10) + (c.req.length === 6 ? 2 : 1)) * 2;
    if (at + 2 > rsp.length) return false;
    if ((parseInt(rsp.slice(at, at + 2), 16) & parseInt(c.mask, 16)) !== parseInt(c.value, 16)) return false;
  }
  return true;
}

/** ECUs among the candidates whose identification checks all pass. */
export function identifyEcus(index: DbIndex, candidates: Iterable<string>, responses: Responses): EcuInfo[] {
  const out: EcuInfo[] = [];
  for (const name of candidates) {
    const ecu = index.ecus[name];
    if (ecu && ecuMatches(ecu, responses)) out.push(ecu);
  }
  return out;
}
