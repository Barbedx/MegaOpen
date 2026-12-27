/** What a command puts at stake, for the warnings before it. Nothing is hidden for it. */
import type { Command, EcuDef } from '../db/ecuDef.ts';

export type Risk = 'airbag' | 'vin' | 'config';

/** The dst of the airbag's block in pyren's base. */
const AIRBAG = '2C';

export function risksOf(def: Pick<EcuDef, 'info' | 'services'>, c: Pick<Command, 'type' | 'scenario' | 'serviceIds'>): Risk[] {
  const reqs = c.serviceIds.map((id) => def.services[id]?.startReq.toUpperCase() ?? '');
  const vin = /scen_ecri_codevin#/i.test(c.scenario) || reqs.some((r) => r.startsWith('3B81') || r.startsWith('2EF190'));
  const writes = c.type === 'CF' || reqs.some((r) => /^(3B|2E)/.test(r)) || (/scen_ecri_/i.test(c.scenario) && !vin);
  return [...(def.info.dst.toUpperCase() === AIRBAG ? ['airbag' as const] : []), ...(vin ? ['vin' as const] : writes ? ['config' as const] : [])];
}

/** Of a reset sent by a DDT screen or a macro: DDT ties no values to it. */
export const RESET_TEXT = 'Це скидання блока. Стерте ним назад не записати: старих значень не збережено, копії немає.';
export const NO_COPY = 'Це не запис значень: копії старого стану немає, повернути його кнопкою не вийде.';

export const RISK_TEXT: Record<Risk, string> = {
  airbag: 'Це блок подушок безпеки. Неправильне налаштування може залишити подушку або натягувач паска вимкненими. Поки йде запис, тримайтеся подалі від подушок.',
  vin: 'Це замінює VIN у блоці. Він має збігатися з VIN авто: перевірте кожен знак.',
  config: 'Це змінює налаштування блока. Неправильне значення може вимкнути функцію авто, доки його не повернуть.',
};
