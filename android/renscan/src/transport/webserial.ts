import type { Transport, TransportEvents } from './types';

/** Desktop Chrome/Edge only: USB ELM or a classic-Bluetooth COM port. Used for development on a PC. */
export async function connectWebSerial(baudRate: number, ev: TransportEvents): Promise<Transport> {
  if (!navigator.serial) throw new Error('Web Serial недоступний у цьому браузері');
  const port = await navigator.serial.requestPort();
  await port.open({ baudRate });
  const reader = port.readable!.getReader();
  const writer = port.writable!.getWriter();
  let closed = false;

  void (async () => {
    try {
      for (;;) {
        const { value, done } = await reader.read();
        if (done) break;
        if (value) ev.onData(value);
      }
    } catch (e) {
      if (!closed) ev.onInfo(`serial read: ${(e as Error).message}`);
    }
    if (!closed) {
      closed = true;
      ev.onClose('Serial');
    }
  })();

  return {
    label: `Serial @ ${baudRate}`,
    async write(bytes) {
      await writer.write(bytes);
    },
    async close() {
      closed = true;
      await reader.cancel().catch(() => {});
      writer.releaseLock();
      await port.close().catch(() => {});
    },
  };
}
