import zlib from 'node:zlib';
import { describe, expect, it } from 'vitest';
import { Pack, PACK_MAGIC, type RandomAccess } from '../src/db/pack';
import { decodeText, parseUces, parseVehicle } from '../tools/convert';
import { unpickle } from '../tools/pickle.mjs';

function makePack(entries: Record<string, string>): RandomAccess {
  const dir: Record<string, [number, number]> = {};
  const blobs: Buffer[] = [];
  let off = 0;
  for (const [name, text] of Object.entries(entries)) {
    const gz = zlib.gzipSync(Buffer.from(text, 'utf8'));
    dir[name] = [off, gz.length];
    off += gz.length;
    blobs.push(gz);
  }
  const dirGz = zlib.gzipSync(Buffer.from(JSON.stringify(dir)));
  const head = Buffer.alloc(12);
  head.write(PACK_MAGIC, 0, 'latin1');
  head.writeUInt32LE(dirGz.length, 8);
  const all = Buffer.concat([head, dirGz, ...blobs]);
  return { size: all.length, read: async (o, l) => new Uint8Array(all.subarray(o, o + l)) };
}

const hexBytes = (hex: string) => Uint8Array.from(hex.match(/../g)!.map((h) => parseInt(h, 16)));

describe('Pack', () => {
  it('reads entries by name', async () => {
    const pack = await Pack.open(makePack({ index: '{"a":1}', 'lang/RU': '{"1":"Привіт"}' }));
    expect(await pack.json('index')).toEqual({ a: 1 });
    expect(await pack.json('lang/RU')).toEqual({ '1': 'Привіт' });
    expect(pack.names('lang/')).toEqual(['lang/RU']);
    expect(pack.has('nope')).toBe(false);
    await expect(pack.text('nope')).rejects.toThrow();
  });

  it('rejects a file that is not a pack', async () => {
    const junk = new Uint8Array(64);
    await expect(Pack.open({ size: 64, read: async (o, l) => junk.subarray(o, o + l) })).rejects.toThrow();
  });
});

describe('unpickle', () => {
  it('reads a protocol 2 dict of strings', () => {
    // pickle.dumps({'a': 'b', 'k': 'вода'}, 2)
    const d = unpickle(
      hexBytes('80027d7100285801000000617101580100000062710258010000006b71035808000000d0b2d0bed0b4d0b07104752e'),
    ) as Map<string, string>;
    expect([...d]).toEqual([
      ['a', 'b'],
      ['k', 'вода'],
    ]);
  });

  it('reads a protocol 0 dict with an escaped backslash', () => {
    const text = '(dp0\nVDoCDB\\u005ctype\np1\nVGenericSession\np2\ns.';
    const d = unpickle(new TextEncoder().encode(text)) as Map<string, string>;
    expect([...d]).toEqual([['DoCDB\\type', 'GenericSession']]);
  });

  it('refuses pickles that would build Python objects', () => {
    expect(() => unpickle(new TextEncoder().encode('cos\nsystem\n.'))).toThrow(/unsupported/);
  });
});

describe('decodeText', () => {
  it('strips a UTF-8 BOM', () => {
    expect(decodeText(new Uint8Array([0xef, 0xbb, 0xbf, 0x3c, 0x61, 0x2f, 0x3e]))).toBe('<a/>');
  });
  it('honours the declared encoding', () => {
    const bytes = Buffer.from('<?xml version="1.0" encoding="ISO-8859-1"?><a t="\xe9"/>', 'latin1');
    expect(decodeText(bytes)).toContain('t="é"');
  });
  it('falls back to cp1252 for invalid UTF-8 without a declaration', () => {
    expect(decodeText(Buffer.from('<a t="\xe9"/>', 'latin1'))).toBe('<a t="é"/>');
  });
});

const TCOM = `<?xml version="1.0"?>
<Vehicle TCOM="086" defaultText=" MEGANE II " indexTopo="1" vehTypeCode="X84">
  <Connector name="OBD">
    <CANNetwork canH="6" canL="14">
      <CANNetworkParams brp="0"/>
      <CanId targetAddress="26" idTx="0745" idRx="0765"/>
      <CanId targetAddress="7A" idTx="7E0" idRx="7E8"/>
      <EcuList>
        <EcuKind idFamily="4"><EcuRef name="10019" doc="UCH_X84"/></EcuKind>
        <EcuKind idFamily="1"><EcuRef name="10102" doc="INJ"/><EcuRef name="10103" doc="INJ2"/></EcuKind>
      </EcuList>
    </CANNetwork>
    <ISONetwork pinK="7" pinL="15">
      <EcuList><EcuKind idFamily="9"><EcuRef name="20001" doc="BVA"/></EcuKind></EcuList>
    </ISONetwork>
  </Connector>
</Vehicle>`;

describe('parseVehicle', () => {
  it('reads networks, CAN ids and ECU candidates', () => {
    const v = parseVehicle(TCOM, 'TCOM_086')!;
    expect(v).toMatchObject({ name: 'MEGANE II', code: 'X84', tcom: 86, indexTopo: 1, file: 'TCOM_086' });
    expect(v.can[0].ids['26']).toEqual({ tx: '745', rx: '765' });
    expect(v.can[0].ids['7A']).toEqual({ tx: '7E0', rx: '7E8' });
    expect(v.can[0].ecus.map((e) => `${e.idf}:${e.name}`)).toEqual(['4:10019', '1:10102', '1:10103']);
    expect(v.iso[0]).toEqual({ pinK: '7', pinL: '15', ecus: [{ name: '20001', doc: 'BVA', idf: '9' }] });
  });
  it('returns null for a file without a model name', () => {
    expect(parseVehicle('<Vehicle TCOM="1"/>', 'x')).toBeNull();
  });
});

const UCES = `<Ecus>
  <EcuData name="10019" stdType="STD_A">
    <ModelId>FG0110019.XML</ModelId><OptimizerId>SG0110019.XML</OptimizerId>
    <ECUInformations>
      <Address targetAddress="26" toolAddress="F1"/>
      <Frames>
        <StartDiagSession request="10C0" response="50C0"/>
        <KeepAlive request="3E" period="3000"/>
      </Frames>
      <Ids><IdFrame request="2180" response="6180" length="26"/>
        <IdByte rank="17" mask="FF" value="04"/><IdByte rank="18" mask="FF" value="48"/></Ids>
      <ErrorDelay value="1000"/><CommRetry value="3"/>
    </ECUInformations>
  </EcuData>
  <EcuData name="20001" stdType="STD_A">
    <ModelId></ModelId><OptimizerId></OptimizerId>
    <ECUInformations><FastInitAddress value="6E"/><Protocol value="KWP2000 FastInit MonoPoint"/></ECUInformations>
  </EcuData>
</Ecus>`;

describe('parseUces', () => {
  const ecus = parseUces(UCES);
  it('reads a CAN ECU', () => {
    expect(ecus['10019']).toMatchObject({
      stdType: 'STD_A',
      modelId: 'FG0110019.XML',
      optimizerId: 'SG0110019.XML',
      dst: '26',
      src: 'F1',
      startDiagReq: '10C0',
      startDiagRsp: '50C0',
      stopDiagReq: '',
      keepAliveReq: '3E',
      keepAlivePeriod: '3000',
      errorDelay: '1000',
      commRetry: '3',
      fastInit: '',
    });
    expect(ecus['10019'].ids).toEqual([
      { req: '2180', rsp: '6180', len: '26', rank: '17', mask: 'FF', value: '04' },
      { req: '2180', rsp: '6180', len: '26', rank: '18', mask: 'FF', value: '48' },
    ]);
  });
  it('falls back to the fast-init address and the ECU name', () => {
    expect(ecus['20001']).toMatchObject({
      dst: '6E',
      src: 'F1',
      fastInit: '6E',
      modelId: '20001',
      optimizerId: '',
      protocol: 'KWP2000 FastInit MonoPoint',
      ids: [],
    });
  });
});
