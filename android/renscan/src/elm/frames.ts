/**
 * ELM327 answer to a diagnostic request -> payload as compact upper-case hex, or null when
 * the answer is not data ("NO DATA", "CAN ERROR", "?", ...).
 *
 * With ATCAF1 a multi-frame CAN answer is printed as
 *     01A            total length, hex
 *     0:618082003096
 *     1:914C3030310000
 * and the last frame carries padding, often leftovers of the previous frame, so the payload
 * has to be cut to the announced length.
 */
export function responseHex(text: string): string | null {
  const lines = text
    .split(/[\r\n]+/)
    .map((l) => l.replace(/\s/g, '').toUpperCase())
    .filter((l) => l.length > 0 && l !== 'SEARCHING...');
  if (lines.length === 0) return null;

  const numbered = lines.filter((l) => /^[0-9A-F]:[0-9A-F]+$/.test(l));
  if (numbered.length > 0) {
    const payload = numbered.map((l) => l.slice(2)).join('');
    const len = /^[0-9A-F]{3}$/.test(lines[0]) ? parseInt(lines[0], 16) : NaN;
    if (Number.isNaN(len)) return payload;
    return payload.length >= len * 2 ? payload.slice(0, len * 2) : null;
  }

  const hex = lines.filter((l) => /^([0-9A-F]{2})+$/.test(l));
  // Several plain lines are several answers (K-line, or more than one ECU); take the last non-pending one.
  const final = hex.filter((l) => !/^7F..78/.test(l)).pop() ?? hex.pop();
  return final ?? null;
}
