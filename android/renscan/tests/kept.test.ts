import { describe, expect, it } from 'vitest';
import { blockKey, keepFirst, keptFile, keptStore, loadKept, saidBy, type First } from '../src/diag/kept';

const store = () => {
  const m = new Map<string, string>();
  return { getItem: (k: string) => m.get(k) ?? null, setItem: (k: string, v: string) => void m.set(k, v) };
};
interface W extends First { undo: string }

describe('what was there before the first write', () => {
  it('a second write and the way back leave the first copy; another value of the screen is added', () => {
    const s = store();
    keepFirst<W>(s, 'k', [{ id: 'a', undo: '3B0101' }]);
    keepFirst<W>(s, 'k', [{ id: 'a', undo: '3B0102' }]);                          // the second write
    keepFirst<W>(s, 'k', [{ id: 'a', undo: '3B0103' }, { id: 'b', undo: '3B0201' }]); // the way back, one more value
    expect(loadKept<W>(s, 'k')).toEqual([{ id: 'a', undo: '3B0101' }, { id: 'b', undo: '3B0201' }]);
  });
  it('another car, another address, another block in the same place: none of these values', () => {
    const s = store();
    const key = (car: string, tx: string, said: string) => `before.ddt.${blockKey(car, tx, said)}.F.Settings`;
    keepFirst<W>(s, key('car1', '74B', '6180AA'), [{ id: 'a', undo: '3B0101' }]);
    for (const k of [key('car2', '74B', '6180AA'), key('car1', '745', '6180AA'), key('car1', '74B', '6180BB')]) expect(loadKept(s, k)).toEqual([]);
    expect(loadKept(s, key('car1', '74b', '6180AA'))).toHaveLength(1);
  });
  it('the block says itself by 21 80, or by its serial number', async () => {
    expect(await saidBy(async (r) => (r === '2180' ? '618001' : ''))).toBe('618001');
    expect(await saidBy(async (r) => (r === '2180' ? '7F2112' : '62F18C31'))).toBe('62F18C31');
    expect(await saidBy(async (r) => `7F${r.slice(0, 2)}12`)).toBe('');
    expect(await saidBy(async () => '')).toBeNull(); // silent: nothing would be found by its name later
    let n = 0;
    expect(await saidBy(async () => (n++ ? '618002' : ''))).toBe('618002');
  });
  it('lies in the app\'s file; what did not get there, or cannot be read, stops the write', () => {
    let file = '';
    let room = true;
    keptFile.read = () => file;
    keptFile.write = (json) => room && ((file = json), true);
    keepFirst<W>(keptStore, 'k', [{ id: 'a', undo: '3B0101' }]);
    keepFirst<W>(keptStore, 'n', [{ id: 'a', undo: '3B0201' }]);
    expect(keptStore.keys()).toEqual(['k', 'n']);
    keptStore.removeItem('n');
    expect(JSON.parse(file)).toEqual({ k: '[{"id":"a","undo":"3B0101"}]' });
    room = false;
    expect(() => keepFirst<W>(keptStore, 'k', [{ id: 'b', undo: '3B0301' }])).toThrow('не збереглися');
    expect(keepFirst<W>(keptStore, 'k', [{ id: 'a', undo: '3B0109' }])).toHaveLength(1); // kept already: it is on the disk
    file = '{"k":';
    room = true;
    expect(() => keepFirst<W>(keptStore, 'k', [{ id: 'b', undo: '3B0301' }])).toThrow('пошкоджено');
    expect(file).toBe('{"k":');
  });
  it('a damaged record is nothing kept', () => {
    const s = store();
    s.setItem('k', '{');
    expect(loadKept(s, 'k')).toEqual([]);
  });
});
