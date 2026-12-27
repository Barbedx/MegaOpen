import { beforeAll, describe, expect, it } from 'vitest';
import { Pack } from '../src/db/pack';
import { blindWrite, carriesKeyCode, ddtRisks, fillWrite, isWrite, listOf, wanted, type Now,  identOf2180, isLive, isRead, packRequest, pickDdt, putRaw, rawFrom, rawOf, readerOf, recordOf, textOf, whyNot, writeBack, type DdtData, type DdtFile, type DdtHead } from '../src/diag/ddt';
import { vinWithCrc } from '../src/diag/session';
import { fileSource } from '../tools/node-io';

let pack: Pack;
let heads: DdtHead[];
const files: Record<string, DdtFile> = {};
beforeAll(async () => {
  pack = await Pack.open(fileSource('../app/src/main/assets/renscan/ddt.rsdb'));
  heads = await pack.json('index');
  for (const x of heads) files[x.f] = await pack.json(x.f);
});

describe('the file of a block', () => {
  // The owner's engine and roof as their files name them.
  const rsp = (diag: number, sup: string, soft: string, ver: string) =>
    `6180${'00'.repeat(5)}${diag.toString(16).padStart(2, '0')}${Buffer.from(sup).toString('hex')}${'00'.repeat(5)}${soft}${ver}${'00'.repeat(6)}`.toUpperCase();
  it('21 80 is cut as pyren cuts it, and picks the exact file', () => {
    const id = identOf2180(rsp(68, '213', '00A7', '9000'))!;
    expect(id).toEqual({ diag: '68', supplier: '213', soft: '00A7', version: '9000' });
    expect(pickDdt(heads, '7E0', id)[0]).toMatchObject({ head: { f: 'S3000_A791_Can_1_X84' }, far: 0 });
    expect(pickDdt(heads, '74b', identOf2180(rsp(4, '330', '0005', '0001')))[0]).toMatchObject({ head: { f: 'UCT_E84_SERIE_3' }, far: 0 });
  });
  it('an unknown version takes the nearest and says it is not exact; another address has none', () => {
    const l = pickDdt(heads, '7E0', identOf2180(rsp(68, '213', '00A7', '9999')));
    expect(l[0].head.f).toBe('S3000_A791_Can_1_X84');
    expect(l[0].far).toBeGreaterThan(0);
    expect(pickDdt(heads, '747', null)).toEqual([]);
    expect(pickDdt(heads, '7E0', null)[0].far).toBe(1);
    expect(identOf2180('7F2112')).toBeNull();
  });
});

describe('values', () => {
  const n = (o: Partial<DdtData>): DdtData => ({ bits: 8, k: 'n', ...o });
  it('big-endian bits count from the first byte\'s top, little-endian from the bottom', () => {
    expect(rawOf('6101A5', n({ bits: 3 }), ['x', 3, 0, 0])).toBe(5n);
    expect(rawOf('6101A5', n({ bits: 3 }), ['x', 3, 0, 1])).toBe(5n);
    expect(rawOf('61011234', n({ bits: 16 }), ['x', 3, 0, 1])).toBe(0x3412n);
    expect(rawOf('61011234', n({ bits: 16 }), ['x', 4, 0, 0])).toBeNull();
    expect(putRaw('3B0100', n({ bits: 1 }), ['x', 3, 4, 1], 1n)).toBe('3B0110');
    expect(putRaw('3B01FF', n({ bits: 2 }), ['x', 3, 0, 0], 0n)).toBe('3B013F');
    expect(() => putRaw('3B01', n({}), ['x', 3, 0, 0], 1n)).toThrow('не вміщається');
  });
  it('a typed value is scaled back, not cut short (pyren loses 0.3 at a step of 0.1)', () => {
    const d = n({ st: 0.1, of: -40, sg: 1, bits: 16 });
    expect(textOf(rawFrom('-39.7', d), d)).toBe('-39.7');
    expect(rawFrom('0,3', n({ st: 0.1 }))).toBe(3n);
    expect(() => rawFrom('300', n({}))).toThrow('не вміщається');
    expect(() => rawFrom('x', n({}))).toThrow('число');
    expect(rawFrom('-1', n({ sg: 1 }))).toBe(255n);
    expect(() => rawFrom('ABCDE', { bits: 32, k: 'a' })).toThrow('4');
  });
  it('every value of every write of the base goes in and comes out the same, the rest of the bytes stay', () => {
    let seen = 0;
    for (const f of Object.values(files)) {
      for (const q of Object.values(f.req)) {
        for (const it of q.s) {
          const d = f.data[it[0]];
          const top = (1n << BigInt(d.bits)) - 1n;
          for (const v of [0n, 1n, top, top >> 1n]) {
            const b = putRaw(q.b, d, it, v);
            expect(b).toHaveLength(q.b.length);
            if (rawOf(b, d, it) !== v) throw new Error(`${q.b} ${it}`);
            if (putRaw(b, d, it, rawOf(q.b, d, it)!) !== q.b) throw new Error(`${q.b} ${it}: the rest changed`);
          }
          seen++;
        }
      }
    }
    expect(seen).toBeGreaterThan(3000);
  });
});

describe('requests', () => {
  it('nothing that changes the block is asked by the screen itself', () => {
    for (const f of Object.values(files)) for (const q of Object.values(f.req)) if (isLive(q)) expect(['12', '17', '18', '19', '1A', '21', '22']).toContain(q.b.slice(0, 2));
    expect(isRead('230100006906')).toBe(false);
  });
  it('a write names the record it changes and each value\'s reader', () => {
    let writes = 0;
    let read = 0;
    for (const f of Object.values(files)) {
      for (const q of Object.values(f.req)) {
        if (!/^(3B|2E)/.test(q.b) || !q.s.length) continue;
        writes++;
        if (q.s.every((i) => readerOf(f, i[0]))) read++;
        const rec = recordOf(f, q.b);
        if (rec) expect(rec.slice(2)).toBe(q.b.slice(2, rec.length));
      }
    }
    expect(Math.round((read / writes) * 100)).toBe(58); // of the rest the page says what it could not compare
  });
  it('the key\'s code and the factory sessions do not go, and say why', () => {
    const uch = Object.values(files.UCH_84_J84_05_00.req).filter((q) => carriesKeyCode('745', q));
    expect(uch.length).toBeGreaterThan(0);
    expect(whyNot('745', uch[0])).toContain('APV');
    expect(whyNot('7E0', { b: '1086', s: [], r: [] })).toContain('10 86');
    expect(whyNot('7E0', { b: '1002', s: [], r: [] })).toContain('10 02');
    expect(whyNot('7E0', { b: '3B0100', s: [], r: [] })).toBe('');
  });
  it('a write without fields is put back from the block\'s own record, only of the same length', () => {
    expect(writeBack('3B810000', '6181ABCD')).toBe('3B81ABCD');
    expect(writeBack('3B810000', '6181ABCDEF')).toBeNull();
    expect(writeBack('3B810000', '7F2112')).toBeNull();
    expect(writeBack('2EF1900000', '62F190ABCD')).toBe('2EF190ABCD');
  });
  it('what is not given stays as the base has it', () => {
    const f: DdtFile = { req: {}, scr: [], data: { a: { bits: 8, k: 'n' }, b: { bits: 8, k: 'n' } } };
    expect(packRequest(f, { b: '3B0111FF22', s: [['a', 3, 0, 0], ['b', 5, 0, 0]], r: [] }, { a: 1n, b: undefined })).toBe('3B0101FF22');
  });
});

describe('a write carries only what was read or given', () => {
  // A record `21 01` of three bytes: a, b and one DDT does not name; `c` has no reader.
  const n = { bits: 8, k: 'n' } as const;
  const f: DdtFile = {
    scr: [], data: { a: n, b: n, c: n, bit: { bits: 1, k: 'n' }, which: { bits: 8, k: 'e', e: { 24: 'bit', 25: 'ghost' } }, v: n },
    req: {
      R: { b: '2101', s: [], r: [['a', 3, 0, 0], ['b', 4, 0, 0]] },
      W: { b: '3B01000000', s: [['a', 3, 0, 0], ['b', 4, 0, 0]], r: [] },
      C: { b: '3B0200', s: [['c', 3, 0, 0]], r: [] },
      RB: { b: '2110', s: [], r: [['bit', 3, 7, 0]] },
      L: { b: '3BA00000', s: [['which', 3, 0, 0], ['v', 4, 0, 0]], r: [] },
      VIN: { b: '3B810000', s: [], r: [] }, RV: { b: '2181', s: [], r: [] },
      BARE: { b: '3B030102', s: [], r: [] }, ORDER: { b: '3B92', s: [], r: [] },
    },
  };
  const now = (v: Record<string, bigint | null>, record = ''): Now => ({ values: new Map(Object.entries(v)), record });
  it('a field the person did not set goes as the block has it now, never as the base has it', () => {
    const w = fillWrite(f, '7E0', 'W', { a: 9n, b: undefined }, now({ a: 1n, b: 2n }, '6101010277'));
    expect(w.hex).toBe('3B01090277'); // the byte DDT does not name too
    expect(w).toMatchObject({ undo: '3B01010277', unnamed: 0, items: [{ name: 'a', was: 1n, now: 9n }, { name: 'b', was: 2n, now: 2n }] });
    // the record of another length: the third byte would go from the base
    expect(() => fillWrite(f, '7E0', 'W', { a: 9n }, now({ a: 1n, b: 2n }))).toThrow('8 біт');
  });
  it('a field that was not read stops the write, whether it is on the screen or not', () => {
    expect(() => fillWrite(f, '7E0', 'W', { a: 9n }, now({ a: 1n, b: null }))).toThrow('«b»');
    expect(() => fillWrite(f, '7E0', 'W', { a: 9n, b: 3n }, now({ a: null, b: null }))).toThrow('«a», «b»');
    expect(blindWrite(f, f.req.C)).toContain('«c»');
    expect(() => fillWrite(f, '7E0', 'C', { c: 1n }, now({}))).toThrow('«c»');
    expect(blindWrite(f, f.req.W)).toBe('');
  });
  it('a request without fields: no VIN of zeros, nothing over data that cannot be read, no order without a copy', () => {
    expect(blindWrite(f, f.req.VIN)).toContain('нулі');
    expect(blindWrite(f, f.req.BARE)).toContain('закрито');
    expect(blindWrite(f, f.req.ORDER)).toContain('наказ без даних');
  });
  it('one value of a list: its own present value, «on» is FF for the UCH', () => {
    expect(wanted(f, f.req.L, { which: 24n })).toEqual(['bit']);
    expect(fillWrite(f, '745', 'L', { which: 24n, v: 255n }, now({ bit: 0n }))).toMatchObject({ hex: '3BA018FF', undo: '3BA01800', items: [{ name: 'bit', was: 0n, now: 1n }] });
    expect(() => fillWrite(f, '745', 'L', { which: 24n, v: 255n }, now({ bit: null }))).toThrow('«bit»');
    expect(() => fillWrite(f, '745', 'L', { v: 255n }, now({ bit: 0n }))).toThrow('виберіть');
    expect(() => wanted(f, f.req.L, { which: 25n })).toThrow('не вміє прочитати');
  });
  it('on every file: a VIN goes with its own check bytes, whether DDT names them or not', () => {
    let made = 0;
    for (const x of heads) {
      const file = files[x.f];
      for (const [name, q] of Object.entries(file.req)) {
        if (!/^(3B81|2EF190)/.test(q.b) || whyNot(x.tx, q) || blindWrite(file, q)) continue;
        const rec = recordOf(file, q.b);
        const old = vinWithCrc('VF1EM1G0H12345678');
        const wb = `3B81${old}`;
        const field = q.s.find((i) => file.data[i[0]].bits === 136)![0];
        const values = new Map(q.s.map((i) => [i[0], rawOf(wb, file.data[i[0]], i)]));
        const given = (v: string) => ({ [field]: BigInt(`0x${[...v].map((c) => c.charCodeAt(0).toString(16)).join('')}`) });
        const w = fillWrite(file, x.tx, name, given('VF1BM0C0H87654321'), { values, record: rec ? `6181${old}` : '' });
        expect(w.hex).toBe(`3B81${vinWithCrc('VF1BM0C0H87654321')}`);
        expect(w.crc).toBe('1389');
        expect(w.undo).toBe(wb);
        expect(() => fillWrite(file, x.tx, name, given('VF1BM0C0H8765432 '), { values, record: rec ? `6181${old}` : '' })).toThrow('17 знаків');
        made++;
      }
    }
    expect(made).toBe(60);
  });
  it('on every file: a write of nothing new gives the block its own bytes back, and one with a value unread is not made', () => {
    let made = 0;
    let closed = 0;
    for (const x of heads) {
      const file = files[x.f];
      for (const [name, q] of Object.entries(file.req)) {
        if (!isWrite(q.b) || !q.s.length || whyNot(x.tx, q)) continue;
        if (blindWrite(file, q)) { closed++; continue; }
        if (listOf(file, q)) continue;
        if (/^(3B81|2EF190)/.test(q.b)) continue; // the VIN: its own test
        const rec = recordOf(file, q.b);
        const record = rec ? `6${rec[1]}${q.b.slice(2, rec.length)}${'5A'.repeat((q.b.length - rec.length) / 2)}` : '';
        const wb = record ? writeBack(q.b, record) : null;
        const values = new Map(q.s.map((i) => [i[0], readerOf(file, i[0]) || !wb ? (wb ? rawOf(wb, file.data[i[0]], i) : 0n) : null]));
        const w = fillWrite(file, x.tx, name, {}, { values, record });
        expect(w.items.every((i) => i.was === i.now)).toBe(true);
        expect(w.undo).toBe(w.hex);
        if (wb && w.unnamed === 0) expect(w.hex).toBe(wb);
        expect(() => fillWrite(file, x.tx, name, {}, { values: new Map(), record: '' })).toThrow('не віддав');
        made++;
      }
    }
    expect([made > 300, closed > 0]).toEqual([true, true]);
  });
  it('the warnings: the airbag, the VIN by its request or its field, any write', () => {
    expect(ddtRisks('752', f, [{ name: 'W', hex: '3B01000000' }])).toEqual(['airbag', 'config']);
    expect(ddtRisks('7E0', f, [{ name: 'VIN', hex: '3B810000' }])).toEqual(['vin', 'config']);
    expect(ddtRisks('7E0', f, [{ name: 'R', hex: '2101' }])).toEqual([]);
  });
});
