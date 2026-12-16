import { describe, expect, it } from 'vitest';
import { cleanResponse, Elm, ElmClosed, ElmTimeout } from '../src/elm/elm';
import { fromHex, pickUart, toHex, type Transport } from '../src/transport/types';
import { responseHex } from '../src/elm/frames';
import { ecuMatches } from '../src/db/identify';
import type { EcuInfo } from '../src/db/types';

const enc = new TextEncoder();
const dec = new TextDecoder();

/** Fake adapter: answers each written command via `reply`, optionally split into chunks. */
function fake(reply: (cmd: string) => string[] | null) {
  const sent: string[] = [];
  let elm!: Elm;
  const transport: Transport = {
    label: 'fake',
    async write(bytes) {
      const cmd = dec.decode(bytes).replace(/\r$/, '');
      sent.push(cmd);
      const chunks = reply(cmd);
      if (chunks) queueMicrotask(() => chunks.forEach((c) => elm.feed(enc.encode(c))));
    },
    async close() {},
  };
  elm = new Elm(transport);
  return { elm, sent };
}

describe('Elm', () => {
  it('returns the response up to the prompt', async () => {
    const { elm } = fake(() => ['ELM327 v1.5\r\r>']);
    expect(await elm.send('ATI')).toBe('ELM327 v1.5');
  });

  it('joins a response split across chunks and strips the echo', async () => {
    const { elm } = fake(() => ['AT', 'I\rELM3', '27 v1.5\r', '\r>']);
    expect(await elm.send('ATI')).toBe('ELM327 v1.5');
  });

  it('keeps multi-line responses', async () => {
    const { elm } = fake(() => ['61 80 01\r61 80 02\r\r>']);
    expect(await elm.send('2180')).toBe('61 80 01\n61 80 02');
  });

  it('queues commands strictly one at a time', async () => {
    const { elm, sent } = fake((cmd) => [`${cmd}-OK\r>`]);
    const [a, b, c] = await Promise.all([elm.send('A'), elm.send('B'), elm.send('C')]);
    expect([a, b, c]).toEqual(['A-OK', 'B-OK', 'C-OK']);
    expect(sent).toEqual(['A', 'B', 'C']);
  });

  it('times out with the partial buffer and recovers on the next command', async () => {
    const { elm } = fake((cmd) => (cmd === 'SLOW' ? ['SEARCHING...'] : ['OK\r>']));
    const err = await elm.send('SLOW', 30).catch((e) => e);
    expect(err).toBeInstanceOf(ElmTimeout);
    expect((err as ElmTimeout).partial).toBe('SEARCHING...');
    expect(await elm.send('ATE0')).toBe('OK');
  });

  it('rejects a pending command when the link closes', async () => {
    const { elm } = fake(() => null);
    const p = elm.send('ATZ', 1000);
    await Promise.resolve();
    await Promise.resolve();
    elm.closed();
    await expect(p).rejects.toBeInstanceOf(ElmClosed);
    await expect(elm.send('ATI')).rejects.toBeInstanceOf(ElmClosed);
  });
});

describe('cleanResponse', () => {
  it('does not strip a first line that merely resembles the command', () => {
    expect(cleanResponse('41 00 BE 1F\r', '0100')).toBe('41 00 BE 1F');
  });
  it('strips an echo that differs only in spacing/case', () => {
    expect(cleanResponse('atsh745\rOK\r', 'ATSH 745')).toBe('OK');
  });
});

describe('transport helpers', () => {
  it('round-trips hex', () => {
    const bytes = new Uint8Array([0, 1, 0x0d, 0xff, 0x41]);
    expect(toHex(bytes)).toBe('00010dff41');
    expect(fromHex('00010dff41')).toEqual(bytes);
  });

  const ch = (uuid: string, p: Partial<Record<'notify' | 'indicate' | 'write' | 'writeWithoutResponse', boolean>>) => ({
    uuid,
    notify: false,
    indicate: false,
    write: false,
    writeWithoutResponse: false,
    ...p,
  });

  it('picks FFF1/FFF2 on a typical clone and ignores generic services', () => {
    const pick = pickUart([
      { uuid: '00001800-0000-1000-8000-00805f9b34fb', chars: [ch('2a00', { notify: true, write: true })] },
      {
        uuid: '0000fff0-0000-1000-8000-00805f9b34fb',
        chars: [ch('fff1', { notify: true }), ch('fff2', { write: true, writeWithoutResponse: true })],
      },
    ]);
    expect(pick?.notify.uuid).toBe('fff1');
    expect(pick?.write.uuid).toBe('fff2');
  });

  it('uses one characteristic for both directions when that is all there is (HM-10)', () => {
    const pick = pickUart([
      { uuid: '0000ffe0-0000-1000-8000-00805f9b34fb', chars: [ch('ffe1', { notify: true, writeWithoutResponse: true })] },
    ]);
    expect(pick?.notify.uuid).toBe('ffe1');
    expect(pick?.write.uuid).toBe('ffe1');
  });

  it('prefers a known UART service over an unknown vendor one', () => {
    const pick = pickUart([
      { uuid: '12345678-0000-1000-8000-00805f9b34fb', chars: [ch('x1', { notify: true, write: true })] },
      { uuid: '000018f0-0000-1000-8000-00805f9b34fb', chars: [ch('2af0', { notify: true }), ch('2af1', { write: true })] },
    ]);
    expect(pick?.service).toBe('000018f0-0000-1000-8000-00805f9b34fb');
  });

  it('returns null when no service has both directions', () => {
    expect(pickUart([{ uuid: 'aaaa', chars: [ch('a1', { notify: true })] }])).toBeNull();
  });
});

describe('responseHex', () => {
  it('joins a multi-frame answer and cuts the padding of the last frame', () => {
    const text = '01A\n0:618082003096\n1:914C3030310000\n2:32040203220460\n3:00002D32140060';
    expect(responseHex(text)).toBe('618082003096914C30303100003204020322046000002D321400');
  });
  it('accepts single-frame answers with or without spaces', () => {
    expect(responseHex('50C0')).toBe('50C0');
    expect(responseHex('SEARCHING...\n41 00 9E 3E B8 11')).toBe('41009E3EB811');
  });
  it('skips "response pending" and returns null for non-data', () => {
    expect(responseHex('7F2178\n6101AA')).toBe('6101AA');
    expect(responseHex('NO DATA')).toBeNull();
    expect(responseHex('CAN ERROR')).toBeNull();
    expect(responseHex('?')).toBeNull();
    expect(responseHex('014\n0:6181564631')).toBeNull();
  });
});

describe('ecuMatches', () => {
  const ecu = (value: string) =>
    ({ ids: [{ req: '2180', rsp: '6180', len: '26', rank: '6', mask: 'FF', value }] }) as EcuInfo;
  const rsp = () => '618082003096914C3030';
  it('counts rank after the first response byte, as pyren does', () => {
    expect(ecuMatches(ecu('4C'), rsp)).toBe(true);
    expect(ecuMatches(ecu('44'), rsp)).toBe(false);
  });
  it('fails without a response or without checks', () => {
    expect(ecuMatches(ecu('4C'), () => undefined)).toBe(false);
    expect(ecuMatches({ ids: [] } as unknown as EcuInfo, rsp)).toBe(false);
  });
});
