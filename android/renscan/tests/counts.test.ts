import { describe, expect, it } from 'vitest';
import type { EcuInfo } from '../src/db/types';
import { BoardRefused } from '../src/diag/boardLink';
import { readCounts } from '../src/diag/counts';
import type { CarEcu, ScanLink } from '../src/diag/scan';
import type { FaultList } from '../src/diag/session';
import appViews from '../src/app/appViews.ts?raw';

const ecu = (tx: string, dtc = '7'): CarEcu => ({ name: tx, doc: tx, idf: '1', bus: 'can', dst: '01', tx, rx: '', brp: '0', stdType: 'STD_A', dtc, dtcNow: 3 });
const hit = (code: string) => ({ fault: { code }, present: false, note: '' });
const list = (...codes: string[]) => ({ hits: codes.map(hit), warning: '', withheld: [], same: [] }) as unknown as FaultList;

/** A pass over 740, 742, 745, 74D; [fail] throws in the step named `<step> <tx>`. What was saved, and after which block. */
async function run(fail: Record<string, Error> = {}, silent: string[] = []) {
  const ecus = ['740', '742', '745', '74D'].map((t) => ecu(t));
  const asked: string[] = [];
  const saved: string[] = [];
  const failed: string[] = [];
  let tx = '';
  const step = (name: string) => {
    const e = fail[`${name} ${tx}`];
    if (e) throw e;
  };
  const link = {
    initCan: async () => {},
    openCan: async (t: { tx: string }) => { tx = t.tx; step('open'); },
    startSession: async () => { asked.push(tx); step('session'); return silent.includes(tx) ? '' : '50C0'; },
  } as unknown as ScanLink;
  const error = await readCounts(ecus, {
    link,
    info: () => ({ startDiagReq: '10C0' }) as EcuInfo,
    faults: async (e) => { step('faults'); return e.tx === '745' ? list('DF027') : list(); },
    onEcu: () => {},
    save: () => saved.push(ecus.map((e) => e.dtc).join(' ')),
    failed: (e) => failed.push(e.tx),
  }).then(() => null, (e: unknown) => e);
  return { asked, saved, failed, error, dtc: ecus.map((e) => e.dtc) };
}

describe('«Перечитати помилки»', () => {
  it('reads every block, and a silent one is not "none"', async () => {
    expect((await run({}, ['742'])).dtc).toEqual(['0', '?', '1', '0']);
  });

  it('one block that fails anywhere (opening, its session, its faults) does not stop the others', async () => {
    for (const at of ['open', 'session', 'faults']) {
      for (const e of [new Error('боком'), new BoardRefused('obd_addr'), new BoardRefused('obd_param')]) {
        const r = await run({ [`${at} 742`]: e });
        expect(r.error).toBeNull();
        expect(r.failed).toEqual(['742']);
        expect(r.dtc).toEqual(['0', '?', '1', '0']);
        expect(r.saved.at(-1)).toBe('0 ? 1 0');
      }
    }
  });

  it('a board that asks nobody any more ends the pass; what was read is saved, the rest keep their numbers', async () => {
    const r = await run({ 'session 745': new BoardRefused('no_link') });
    expect(r.error).toBeInstanceOf(BoardRefused);
    expect(r.saved.at(-1)).toBe('0 0 ? 7');
    expect(r.asked).toEqual(['740', '742', '745']);
  });

  it('starts by its button only: never after a scan', () => {
    const calls = appViews.split('\n').filter((l) => /\brecountFaults\(/.test(l) && !l.includes('function '));
    expect(calls).toHaveLength(1);
    expect(appViews.slice(appViews.indexOf('const recount = h('), appViews.indexOf("'Перечитати помилки'"))).toContain(calls[0].trim());
  });
});
