/**
 * Keeps the database pack between launches. The file the user picks is copied into IndexedDB
 * as a Blob; WebKit stores it on disk and hands back a Blob that is read by slices, so the
 * 55 MB are never held in memory.
 */
const DB_NAME = 'renscan';
const STORE = 'files';
const KEY = 'pack';

function open(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const req = indexedDB.open(DB_NAME, 1);
    req.onupgradeneeded = () => req.result.createObjectStore(STORE);
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error ?? new Error('IndexedDB недоступна'));
  });
}

async function run<T>(mode: IDBTransactionMode, fn: (s: IDBObjectStore) => IDBRequest<T>): Promise<T> {
  const db = await open();
  try {
    return await new Promise<T>((resolve, reject) => {
      const tx = db.transaction(STORE, mode);
      const req = fn(tx.objectStore(STORE));
      tx.oncomplete = () => resolve(req.result);
      tx.onerror = () => reject(tx.error ?? new Error('помилка сховища'));
      tx.onabort = () => reject(tx.error ?? new Error('не вистачило місця у сховищі'));
    });
  } finally {
    db.close();
  }
}

export async function savePack(blob: Blob): Promise<void> {
  await run('readwrite', (s) => s.put(blob, KEY));
  // Ask the system not to evict the data when the phone is low on space (best effort).
  await navigator.storage?.persist?.().catch(() => false);
}

export async function loadPack(): Promise<Blob | null> {
  const v = await run<unknown>('readonly', (s) => s.get(KEY));
  return v instanceof Blob ? v : null;
}

export async function deletePack(): Promise<void> {
  await run('readwrite', (s) => s.delete(KEY));
}
