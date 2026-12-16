/** Schema of the converted database (see tools/convert.ts). Field meanings follow pyren3's mod_scan_ecus. */

export interface DbIndex {
  version: 1;
  /** Name of the source archive/folder, for display. */
  source: string;
  vehicles: VehicleRef[];
  /** Every ECU from Uces.xml, by its numeric name ("10102"). */
  ecus: Record<string, EcuInfo>;
  /** Language codes that have a lang/<code> entry ("RU", "GB", ...). */
  langs: string[];
}

export interface VehicleRef {
  name: string;
  /** vehTypeCode, e.g. "XGF". */
  code: string;
  tcom: number;
  indexTopo: number;
  /** Pack entry: veh/<file>. */
  file: string;
}

export interface EcuRef {
  name: string;
  doc: string;
  /** idFamily: functional family of the ECU (1 = injection, 2 = ABS, ...). */
  idf: string;
}

export interface CanNet {
  canH: string;
  canL: string;
  brp: string;
  /** targetAddress -> CAN ids (hex, 3 digits for 11-bit). */
  ids: Record<string, { tx: string; rx: string }>;
  ecus: EcuRef[];
}

export interface IsoNet {
  pinK: string;
  pinL: string;
  ecus: EcuRef[];
}

export interface VehicleModel extends VehicleRef {
  can: CanNet[];
  iso: IsoNet[];
}

export interface IdCheck {
  req: string;
  rsp: string;
  len: string;
  rank: string;
  mask: string;
  value: string;
}

export interface EcuInfo {
  name: string;
  stdType: string;
  /** File name of the screen/model description; pack entry fg/<base>. */
  modelId: string;
  /** File name of the optimizer dictionary; pack entry sg/<base>. */
  optimizerId: string;
  /** Diagnostic target address (hex). */
  dst: string;
  /** Tool address (hex), normally F1. */
  src: string;
  fastInit: string;
  slowInit: string;
  errorDelay: string;
  replyToRequestDelay: string;
  commRetry: string;
  programmable: string;
  baudRate: string;
  kw1: string;
  kw2: string;
  timings: string;
  protocol: string;
  canConfig: string;
  startDiagReq: string;
  startDiagRsp: string;
  stopDiagReq: string;
  stopDiagRsp: string;
  keepAliveReq: string;
  keepAlivePeriod: string;
  ids: IdCheck[];
}

/** Optimizer dictionary of one ECU: key ("Service\1", "Mnemonic\_X", ...) -> XML fragment. */
export type SgDict = Record<string, string>;
