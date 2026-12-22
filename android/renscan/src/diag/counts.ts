/** The faults of a car's blocks one after another («Перечитати помилки»). */
import type { EcuInfo } from '../db/types.ts';
import { BoardRefused } from './boardLink.ts';
import { canTarget, isoTarget, type CarEcu, type ScanLink } from './scan.ts';
import { faultCount, type FaultList } from './session.ts';

/** The board's refusals no other block would escape: nothing more is asked. */
const ALL_BLOCKS = ['no_link', 'held', 'obd_quiet', 'obd_fault', 'obd_tx'];

export interface CountsJob {
  link: ScanLink;
  /** The block in the database, undefined: it has no description there and is left as it is. */
  info: (ecu: CarEcu) => EcuInfo | undefined;
  /** The faults of the block now open, as its own page reads them. */
  faults: (ecu: CarEcu, info: EcuInfo) => Promise<FaultList>;
  /** Before each block. */
  onEcu: (ecu: CarEcu) => void;
  /** After each block: what is read is kept whatever comes next. */
  save: () => void;
  failed: (ecu: CarEcu, e: unknown) => void;
}

/**
 * Each block's faults read as its own page reads them (flags too), so the list says what the page
 * shows. One that did not answer or failed is "not read", never "none", and the rest are still asked.
 */
export async function readCounts(ecus: CarEcu[], job: CountsJob): Promise<void> {
  const { link } = job;
  let bus = '';
  for (const ecu of ecus) {
    const info = job.info(ecu);
    if (!info || (link.reaches && !link.reaches(ecu.bus, ecu.tx, ecu.brp))) continue;
    job.onEcu(ecu);
    ecu.dtc = '?';
    delete ecu.dtcNow;
    try {
      if (ecu.bus !== bus) await (ecu.bus === 'can' ? link.initCan() : link.initIso());
      bus = ecu.bus;
      if (ecu.bus === 'can') await link.openCan(canTarget(ecu));
      else if (!(await link.openIso(isoTarget(info)))) continue;
      if (!(await link.startSession(info.startDiagReq)) && info.startDiagReq) continue;
      Object.assign(ecu, faultCount(await job.faults(ecu, info)));
    } catch (e) {
      if (e instanceof BoardRefused && ALL_BLOCKS.includes(e.code)) throw e;
      job.failed(ecu, e);
    } finally {
      job.save();
    }
  }
}
