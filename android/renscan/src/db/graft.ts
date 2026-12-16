/**
 * Makes `old` equal to `fresh` without replacing any object or array inside it: whatever holds a
 * part of `old` (a screen, a fault, a command) sees the new content. For two values of one shape.
 */
export function graft(old: unknown, fresh: unknown): void {
  if (Array.isArray(old) && Array.isArray(fresh)) {
    const keep = old.length === fresh.length && old.every((x, i) => typeof x === 'object' && x !== null && typeof fresh[i] === 'object' && fresh[i] !== null);
    if (keep) old.forEach((x, i) => graft(x, fresh[i]));
    else old.splice(0, old.length, ...fresh);
    return;
  }
  const o = old as Record<string, unknown>;
  const f = fresh as Record<string, unknown>;
  for (const k of Object.keys(o)) if (!(k in f)) delete o[k];
  for (const [k, v] of Object.entries(f)) {
    const mine = o[k];
    if (typeof mine === 'object' && mine !== null && typeof v === 'object' && v !== null && Array.isArray(mine) === Array.isArray(v)) graft(mine, v);
    else o[k] = v;
  }
}
