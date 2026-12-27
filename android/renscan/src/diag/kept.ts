/**
 * What a block had before the first write, in the page's storage: for one car and one block of it, never
 * written over. A second write, or a way back, leaves it; the owner forgets it by a button.
 */
export type Store = Pick<Storage, 'getItem' | 'setItem'>;

/**
 * The block a value belongs to: the car's own record, the address, and what the block says of itself, so another
 * block put in the same place (or another car plugged in) has none of these values.
 */
export const blockKey = (car: string, tx: string, said: string): string => `${car}.${tx.toUpperCase()}.${said}`;

/** The block's own word: `21 80`, or a UDS block's `22 F1 8C` (its serial number); '' it gives neither. */
export async function saidBy(ask: (req: string) => Promise<string>): Promise<string> {
  for (const [req, good] of [['2180', '6180'], ['22F18C', '62F18C']]) {
    const rsp = await ask(req);
    if (rsp.startsWith(good)) return rsp;
  }
  return '';
}

export interface First {
  /** What the item is of: a write's name, a record. */
  id: string;
}

export function loadKept<T extends First>(store: Store, key: string): T[] {
  try {
    const v: unknown = JSON.parse(store.getItem(key) ?? '[]');
    return Array.isArray(v) ? (v as T[]) : [];
  } catch {
    return [];
  }
}

/** `items` added to what is kept; an item kept already stays as it was. Gives all of them. */
export function keepFirst<T extends First>(store: Store, key: string, items: T[]): T[] {
  const all = loadKept<T>(store, key);
  for (const i of items) if (!all.some((x) => x.id === i.id)) all.push(i);
  store.setItem(key, JSON.stringify(all));
  return all;
}
