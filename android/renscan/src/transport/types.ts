/** Byte pipe to an ELM327 adapter. Every link type (TCP, BLE, serial) implements this. */
export interface Transport {
  /** Human-readable description for the status line. */
  readonly label: string;
  write(bytes: Uint8Array): Promise<void>;
  close(): Promise<void>;
}

export interface TransportEvents {
  onData(bytes: Uint8Array): void;
  /** Called once when the link drops for any reason other than our own close(). */
  onClose(reason: string): void;
  /** Diagnostic lines (discovered services, etc.). */
  onInfo(line: string): void;
}

/** GATT services used as a transparent UART by BLE ELM327 adapters (full 128-bit, lowercase). */
export const BLE_UART_SERVICES = [
  '0000fff0-0000-1000-8000-00805f9b34fb', // most clones: FFF1 notify, FFF2 write
  '0000ffe0-0000-1000-8000-00805f9b34fb', // HM-10 style: FFE1 notify+write
  '000018f0-0000-1000-8000-00805f9b34fb', // Vgate: 2AF0 notify, 2AF1 write
  '0000abf0-0000-1000-8000-00805f9b34fb',
  '49535343-fe7d-4ae5-8fa9-9fafd205e455', // ISSC / Microchip transparent UART
  '6e400001-b5a3-f393-e0a9-e50e24dcca9e', // Nordic UART
  'e7810a71-73ae-499d-8c15-faa9aef0c3f2', // Vgate iCar Pro BLE
];

export interface CharProps {
  uuid: string;
  notify: boolean;
  indicate: boolean;
  write: boolean;
  writeWithoutResponse: boolean;
}

export interface UartPick {
  service: string;
  notify: CharProps;
  write: CharProps;
}

/**
 * Pick a notify + write characteristic pair from one service.
 * Known UART services win over unknown ones; generic GAP/GATT services are skipped.
 */
export function pickUart(services: { uuid: string; chars: CharProps[] }[]): UartPick | null {
  const rank = (uuid: string) => {
    const i = BLE_UART_SERVICES.indexOf(uuid.toLowerCase());
    return i < 0 ? BLE_UART_SERVICES.length : i;
  };
  const generic = /^0000(1800|1801|180a|180f)-/i;
  const sorted = services.filter((s) => !generic.test(s.uuid)).sort((a, b) => rank(a.uuid) - rank(b.uuid));
  for (const s of sorted) {
    const notify = s.chars.find((c) => c.notify || c.indicate);
    // Prefer a dedicated write characteristic over the notify one when both exist.
    const write =
      s.chars.find((c) => (c.write || c.writeWithoutResponse) && c !== notify) ??
      s.chars.find((c) => c.write || c.writeWithoutResponse);
    if (notify && write) return { service: s.uuid, notify, write };
  }
  return null;
}

export function toHex(bytes: Uint8Array): string {
  let s = '';
  for (const b of bytes) s += b.toString(16).padStart(2, '0');
  return s;
}

export function fromHex(hex: string): Uint8Array {
  const out = new Uint8Array(hex.length >> 1);
  for (let i = 0; i < out.length; i++) out[i] = parseInt(hex.substr(i * 2, 2), 16);
  return out;
}
