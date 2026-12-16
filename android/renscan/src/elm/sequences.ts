import { Elm, ElmClosed } from './elm';

export type Step = string | [cmd: string, timeoutMs: number];

/**
 * Adapter capability check. The ATFC* / ATCAF / ATAL commands are the ones pyren depends on;
 * a "?" answer to them means a clone without working flow control, unusable for Renault.
 */
export const ADAPTER_TEST: Step[] = [
  ['ATZ', 8000],
  'ATE0',
  'ATL0',
  'ATI',
  'AT@1',
  'ATRV',
  'ATFCSH 745',
  'ATFCSD 300000',
  'ATFCSM1',
  'ATCAF0',
  'ATCAF1',
  'ATAL',
  'ATST FF',
  'ATAT1',
  'ATSP0',
  ['0100', 12000],
  'ATDP',
];

/**
 * Mégane II UCH on diagnostic CAN (500k, 11-bit; request 0x745, response 0x765). Ignition ON.
 * Addresses confirmed by the CLIP database (TCOM_086: dst 26, 745/765, session 10C0).
 */
export const RENAULT_UCH_TEST: Step[] = [
  'ATE0',
  'ATS0',
  'ATH0',
  'ATAL',
  'ATCAF1',
  'ATSP6',
  'ATSH 745',
  'ATCRA 765',
  'ATFCSH 745',
  'ATFCSD 300000',
  'ATFCSM1',
  ['10C0', 8000],
  ['2180', 8000],
  ['2181', 8000],
  'ATDP',
];

/**
 * Run steps in order. A timeout on one step does not stop the run; a closed link does.
 * Returns the answers by command (the last one if a command repeats).
 */
export async function runSteps(elm: Elm, steps: Step[]): Promise<Record<string, string>> {
  const answers: Record<string, string> = {};
  for (const s of steps) {
    const [cmd, timeout] = typeof s === 'string' ? [s, 6000] : s;
    try {
      answers[cmd] = await elm.send(cmd, timeout);
    } catch (e) {
      if (e instanceof ElmClosed) throw e;
    }
  }
  return answers;
}
