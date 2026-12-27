/**
 * What a block had before the first write: for one car and one block of it, never
 * written over. A second write, or a way back, leaves it; the owner forgets it by a button.
 */
export type Store = Pick<Storage, 'getItem' | 'setItem'>;

/**
 * Where the copies lie: the app's file, on the disk before the write goes. Not the page's own storage: after a
 * power cut WebView may start it empty, and the next write would keep the changed values as the first ones.
 */
export const keptFile = {
  read: (): string => localStorage.getItem('kept') ?? '',
  /** false: not written. */
  write: (json: string): boolean => (localStorage.setItem('kept', json), true),
};
const all = (): Record<string, string> => {
  const text = keptFile.read();
  try {
    return JSON.parse(text || '{}') as Record<string, string>;
  } catch {
    throw new Error('збережені старі значення не читаються: файл пошкоджено');
  }
};
const save = (v: Record<string, string>): void => {
  if (!keptFile.write(JSON.stringify(v))) throw new Error('старі значення не збереглися, перевірте вільне місце');
};
export const keptStore = {
  getItem: (key: string): string | null => all()[key] ?? null,
  setItem: (key: string, value: string): void => save({ ...all(), [key]: value }),
  removeItem: (key: string): void => save(Object.fromEntries(Object.entries(all()).filter(([k]) => k !== key))),
  keys: (): string[] => Object.keys(all()),
};

const demo = new Map<string, string>();
/** Of the demo, for as long as the page lives: its values are a dump's or invented, and never stand for a block's. */
export const demoStore: typeof keptStore = {
  getItem: (key) => demo.get(key) ?? null,
  setItem: (key, value) => void demo.set(key, value),
  removeItem: (key) => void demo.delete(key),
  keys: () => [...demo.keys()],
};
export const storeOf = (link: { demo: boolean }): typeof keptStore => (link.demo ? demoStore : keptStore);

/**
 * The block a value belongs to: the car's own record, the address, and what the block says of itself, so another
 * block put in the same place (or another car plugged in) has none of these values.
 */
export const blockKey = (car: string, tx: string, said: string): string => `${car}.${tx.toUpperCase()}.${said}`;

/**
 * The block's own word: `21 80`, or a UDS block's `22 F1 8C` (its serial number); '' it says it has neither. null: it
 * was silent, so what is kept now would not be found by its name later (nothing is written to it then).
 */
export async function saidBy(ask: (req: string) => Promise<string>): Promise<string | null> {
  const first = (await ask('2180')) || (await ask('2180'));
  if (first.startsWith('6180')) return first;
  const serial = await ask('22F18C');
  if (serial.startsWith('62F18C')) return serial;
  return first ? '' : null;
}
export const UNNAMED = 'Запис не зроблено: блок не назвав себе (21 80), тож старі значення було б не знайти наступного разу. Відкрийте блок ще раз.';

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

/** `items` added to what is kept; an item kept already stays as it was, and lies on the disk. Throws when a new one did not get there. */
export function keepFirst<T extends First>(store: Store, key: string, items: T[]): T[] {
  const all = loadKept<T>(store, key);
  const fresh = items.filter((i, n) => !all.some((x) => x.id === i.id) && items.findIndex((x) => x.id === i.id) === n);
  if (fresh.length) store.setItem(key, JSON.stringify([...all, ...fresh]));
  return [...all, ...fresh];
}
