import { describe, expect, it } from 'vitest';
import { ecuMatches } from '../src/db/identify';
import type { EcuInfo } from '../src/db/types';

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
