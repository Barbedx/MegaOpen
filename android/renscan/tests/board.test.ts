import { afterEach, describe, expect, it, vi } from 'vitest';
import { BOARD_REFUSALS, BoardLink, BoardRefused, needsArm, type BoardPort, type BoardStatus, type Outcome } from '../src/diag/boardLink';
import { BRIDGE_VERSION, companionPort, type MODiag } from '../src/transport/companionBridge';
import { release } from '../src/diag/release';

release.writes = true; // the code that waits, off in this release (tests/release.test.ts)

type Answer = Outcome | { refuse: string } | null;

const STATUS: BoardStatus = { link: true, armed: false, armLeftS: 0, standing: true, holder: '' };

/** A board as the port sees it: `ecu` answers each request (an outcome, a refusal, or null: nothing). */
function fakeBoard(ecu: (req: string, tx: string, timeoutMs: number) => Answer, opts: { arm?: string; status?: BoardStatus } = {}) {
  const calls: { tx: string; req: string; timeoutMs: number }[] = [];
  let arms = 0;
  const port: BoardPort = {
    async request(tx, req, timeoutMs) {
      calls.push({ tx, req, timeoutMs });
      const a = ecu(req, tx, timeoutMs);
      if (a && 'refuse' in a) throw new BoardRefused(a.refuse);
      return a;
    },
    lockSigns: async () => null,
    async status() {
      return opts.status ?? STATUS;
    },
    async arm() {
      arms++;
      if (opts.arm) throw new BoardRefused(opts.arm);
    },
  };
  return { port, calls, reqs: () => calls.map((c) => c.req), arms: () => arms };
}

const ok = (resp: string): Outcome => ({ st: 'ok', resp });
const neg = (req: string, nrc: string): Outcome => ({ st: 'negative', nrc, resp: `7F${req.slice(0, 2)}${nrc}` });

async function open(port: BoardPort, tx = '745', rx = '765') {
  const link = new BoardLink(port);
  await link.initCan();
  await link.openCan({ dst: '26', tx, rx, brp: '0' });
  return link;
}

describe('BoardLink', () => {
  it('sends whole requests to the ECU and returns the answer', async () => {
    const b = fakeBoard((r) => (r === '10C0' ? ok('50c0') : ok('6180AA')));
    const link = await open(b.port);
    expect(await link.startSession('10C0')).toBe('50C0');
    expect(await link.request('21 80')).toBe('6180AA');
    expect(b.calls).toEqual([
      { tx: '745', req: '10C0', timeoutMs: 1000 },
      { tx: '745', req: '2180', timeoutMs: 1000 },
    ]);
  });

  it('returns negative answers as 7F hex: retries 21, re-asks 78 with a long timeout, remembers 12', async () => {
    let busy = 2;
    let unsupported = 0;
    const b = fakeBoard((r, _tx, timeoutMs) => {
      if (r === '2101') return busy-- > 0 ? neg(r, '21') : ok('6101AA');
      if (r === '2102') return timeoutMs === 5000 ? ok('6102BB') : neg(r, '78');
      if (r === '2103') {
        unsupported++;
        return neg(r, '12');
      }
      return { st: 'negative', nrc: '31' }; // no resp field: built from the nrc
    });
    const link = await open(b.port);
    expect(await link.request('2101')).toBe('6101AA');
    expect(busy).toBe(-1);
    expect(await link.request('2102')).toBe('6102BB');
    expect(await link.request('2103')).toBe('7F2112');
    expect(await link.request('2103')).toBe('7F2112');
    expect(unsupported).toBe(1);
    expect(await link.modify({ none: 'a test' }, (to) => to.request('3B0101'))).toBe('7F3B31');
    expect(await link.request('114001')).toBe('7F1111');
    expect(b.reqs()).not.toContain('114001');
  }, 10000);

  it('answers a timeout, no answer or a malformed reply with "", like an ELM that heard nothing', async () => {
    const b = fakeBoard((r) => (r === '2180' ? { st: 'timeout' } : r === '2181' ? { st: 'bad' } : null));
    const link = await open(b.port);
    expect(await link.request('2180')).toBe('');
    expect(await link.request('2181')).toBe('');
    expect(await link.request('2182')).toBe('');
    expect(link.badReplies).toBe(1);
  });

  it('uses the long timeout inside slow()', async () => {
    const b = fakeBoard(() => ok('5701'));
    const link = await open(b.port);
    await link.slow(() => link.request('17FF00', { cache: false }));
    await link.request('2180');
    expect(b.calls.map((c) => c.timeoutMs)).toEqual([5000, 1000]);
  });

  it('re-sends the session request after 4 s of silence', async () => {
    const b = fakeBoard((r) => (r === '10C0' ? ok('50C0') : ok('6180')));
    const link = await open(b.port);
    await link.startSession('10C0');
    (link as unknown as { target: { last: number } }).target.last = performance.now() - 5000;
    await link.request('2180');
    expect(b.reqs()).toEqual(['10C0', '10C0', '2180']);
  });

  it('no block is opened, closed or put in its place while one is being written', async () => {
    for (const turn of ['initCan', 'openCan', 'closeProtocol'] as const) {
      const b = fakeBoard(() => ok('7B01'));
      const link = await open(b.port);
      let went = false;
      let done = Promise.resolve();
      await link.modify({ none: 'a test' }, async (to) => {
        done = link[turn]({ dst: '7A', tx: '7E0', rx: '7E8', brp: '0' }).then(() => void (went = true));
        await to.request('3B0101');
        await to.request('3B0102');
        expect(went, turn).toBe(false);
        expect(b.calls.map((s) => s.tx)).toEqual(['745', '745']);
      });
      await done;
      expect(went, turn).toBe(true);
    }
  });

  for (const code of Object.keys(BOARD_REFUSALS)) {
    it(`surfaces the refusal ${code}`, async () => {
      const b = fakeBoard(() => ({ refuse: code }));
      const link = await open(b.port);
      const err = await link.modify({ none: 'a test' }, (to) => to.request('2E0101AA')).catch((e: unknown) => e);
      expect(err).toBeInstanceOf(BoardRefused);
      expect((err as BoardRefused).code).toBe(code);
      expect((err as BoardRefused).message).toContain(BOARD_REFUSALS[code]);
      expect((err as BoardRefused).message).toContain(code);
      if (code === 'obd_addr') expect((err as BoardRefused).message).toContain('745');
      // obd_busy is retried a few times before giving up
      expect(b.reqs().length).toBe(code === 'obd_busy' ? 4 : 1);
    }, 5000);
  }

  it('gets through when the board is busy only for a moment', async () => {
    let busy = 1;
    const b = fakeBoard(() => (busy-- > 0 ? { refuse: 'obd_busy' } : ok('6180')));
    const link = await open(b.port);
    expect(await link.request('2180')).toBe('6180');
    expect(b.reqs()).toEqual(['2180', '2180']);
  });

  it('refuses K-line, 29-bit ids and 250 kbit/s clearly', async () => {
    const link = new BoardLink(fakeBoard(() => ok('')).port);
    await expect(link.initIso()).rejects.toThrow(/K-line/);
    await expect(link.openIso({ dst: '7A', protocol: 'KWP2000', fastInit: '', slowInit: '' })).rejects.toThrow(/K-line/);
    await expect(link.openCan({ dst: '12', tx: '18DA12F1', rx: '18DAF112', brp: '0' })).rejects.toThrow(/29-біт/);
    await expect(link.openCan({ dst: '26', tx: '745', rx: '765', brp: '1' })).rejects.toThrow(/500/);
    expect(link.reaches('can', '745', '01')).toBe(true);
    expect(link.reaches('iso', '')).toBe(false);
    await expect(link.request('2180')).rejects.toThrow(/не відкрито/);
  });

  it('reads the board state and arms writes', async () => {
    const b = fakeBoard(() => ok(''));
    const link = new BoardLink(b.port);
    expect(await link.status()).toEqual(STATUS);
    await link.arm();
    expect(b.arms()).toBe(1);
    const moving = new BoardLink(fakeBoard(() => ok(''), { arm: 'obd_moving' }).port);
    await expect(moving.arm()).rejects.toMatchObject({ code: 'obd_moving' });
  });

  it('knows which services need the arm', () => {
    expect(['14FF00', '04', '2E0101', '3B01', '3001', '31B0', '2F', '2701', '1101'].every(needsArm)).toBe(true);
    expect(['2180', '22F190', '10C0', '3E01', '17FF00', '1902AF'].some(needsArm)).toBe(false);
  });
});

/** Companion's side of the bridge: `answer` gives the JSON it calls back with (undefined: it never does). */
function fakeBridge(answer: (what: string, tx: string, hex: string) => Record<string, unknown> | undefined) {
  const host: { __moDiag?: (id: number, json: string) => void } = {};
  const seen: string[] = [];
  const reply = (id: number, what: string, tx = '', hex = '') => {
    seen.push(`${what} ${tx} ${hex}`.trim());
    const a = answer(what, tx, hex);
    if (a) setTimeout(() => host.__moDiag!(id, JSON.stringify(a)), 1);
  };
  const bridge: MODiag = {
    version: () => BRIDGE_VERSION,
    request: (id, tx, hex) => reply(id, 'request', tx, hex),
    arm: (id) => reply(id, 'arm'),
    lockSigns: (id) => reply(id, 'lockSigns'),
    status: () => JSON.stringify({ ...STATUS, holder: 'elm' }),
    scan: () => {},
    kick: () => {},
    loadCar: () => '',
    saveCar: () => {},
    loadKept: () => '',
    saveKept: () => true,
    log: () => {},
    nav: () => {},
    commands: () => false,
    theme: () => '{}',
    target: () => '',
    watch: () => '{"st":"ok","name":"x"}',
    unwatch: () => true,
    watched: () => '[]',
    codes: () => '[]',
    codesRequest: () => '',
  };
  return { port: companionPort(bridge, host), seen, host };
}

describe('the Companion bridge', () => {
  afterEach(() => {
    vi.useRealTimers();
  });

  it('carries a request and its answer by id', async () => {
    const b = fakeBridge((_w, _tx, hex) => (hex === '2180' ? { st: 'ok', resp: '6180AA' } : { st: 'negative', resp: '7F2112' }));
    const [a, n] = await Promise.all([b.port.request('745', '2180', 1000), b.port.request('745', '2101', 1000)]);
    expect(a).toEqual({ st: 'ok', resp: '6180AA' });
    expect(n).toEqual({ st: 'negative', resp: '7F2112' });
    expect(b.seen).toEqual(['request 745 2180', 'request 745 2101']);
  });

  it('turns a refusal and a lost link into BoardRefused, a timeout into no answer', async () => {
    const b = fakeBridge((_w, _tx, hex) =>
      hex === '14FF00' ? { st: 'refused', code: 'obd_arm' } : hex === '2180' ? { st: 'lost', code: 'no_link' } : { st: 'timeout' });
    await expect(b.port.request('745', '14FF00', 1000)).rejects.toMatchObject({ code: 'obd_arm' });
    await expect(b.port.request('745', '2180', 1000)).rejects.toMatchObject({ code: 'no_link' });
    expect(await b.port.request('745', '2181', 1000)).toBeNull();
  });

  it('gives up when the app never answers, and ignores an answer that comes after', async () => {
    vi.useFakeTimers();
    const b = fakeBridge(() => undefined);
    let got: unknown = 'pending';
    const p = b.port.request('745', '2180', 1000).then((r) => (got = r));
    await vi.advanceTimersByTimeAsync(9900);
    expect(got).toBe('pending');
    await vi.advanceTimersByTimeAsync(200);
    await p;
    expect(got).toBeNull();
    b.host.__moDiag!(1, '{"st":"ok","resp":"6180"}');
  });

  it('carries the lock\'s signs, and says when there are none to show', async () => {
    const signs = [{ name: 'a', on: true }, { name: 'b', on: false }];
    const b = fakeBridge(() => ({ st: 'ok', length: 26, signs }));
    expect(await b.port.lockSigns()).toEqual({ length: 26, signs });
    expect(b.seen).toEqual(['lockSigns']);
    expect(await fakeBridge(() => ({ st: 'ok', length: 30 })).port.lockSigns()).toEqual({ length: 30, signs: undefined });
    expect(await fakeBridge(() => ({ st: 'timeout' })).port.lockSigns()).toBeNull();
    await expect(fakeBridge(() => ({ st: 'refused', code: 'old_board' })).port.lockSigns()).rejects.toThrow('онови плату');
  });

  it('asks the lock\'s signs in the block\'s queue and wakes its session first', async () => {
    const order: string[] = [];
    const b = fakeBoard((r) => (order.push(r), ok(r === '10C0' ? '50C0' : `61${r.slice(2)}`)));
    b.port.lockSigns = async () => (order.push('lock'), { length: 26, signs: [] });
    const link = await open(b.port);
    await link.startSession('10C0');
    const now = vi.spyOn(performance, 'now').mockReturnValue(performance.now() + 5000);
    await Promise.all([link.lockSigns(), link.request('2180')]);
    now.mockRestore();
    expect(order).toEqual(['10C0', '10C0', 'lock', '2180']);
  });

  it('reads the status and arms', async () => {
    const b = fakeBridge((w) => (w === 'arm' ? { st: 'refused', code: 'obd_moving' } : undefined));
    expect((await b.port.status()).holder).toBe('elm');
    await expect(b.port.arm()).rejects.toMatchObject({ code: 'obd_moving' });
    const fine = fakeBridge(() => ({ st: 'ok' }));
    await fine.port.arm();
  });

  it('works under BoardLink end to end', async () => {
    const b = fakeBridge((_w, _tx, hex) => ({ st: 'ok', resp: hex === '10C0' ? '50C0' : '5702' }));
    const link = await open(b.port);
    expect(await link.startSession('10C0')).toBe('50C0');
    expect(await link.request('17FF00', { cache: false })).toBe('5702');
  });
});
