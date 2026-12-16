import { BleClient } from '@capacitor-community/bluetooth-le';
import { BLE_UART_SERVICES, pickUart, type Transport, type TransportEvents } from './types';

/** Fail a BLE step that never answers, instead of leaving the app waiting forever. */
function step<T>(ev: TransportEvents, name: string, p: Promise<T>, ms: number): Promise<T> {
  ev.onInfo(`BLE: ${name}…`);
  let timer: ReturnType<typeof setTimeout> | undefined;
  const limit = new Promise<never>((_, reject) => {
    timer = setTimeout(() => reject(new Error(`BLE: ${name} — немає відповіді за ${ms / 1000} с`)), ms);
  });
  return Promise.race([p, limit]).finally(() => clearTimeout(timer));
}

/** BLE ELM327 through the native plugin (CoreBluetooth on iOS). */
export async function connectBle(ev: TransportEvents): Promise<Transport> {
  await step(ev, 'initialize', BleClient.initialize(), 10000);
  ev.onInfo('BLE: вибір пристрою…');
  const device = await BleClient.requestDevice({ optionalServices: BLE_UART_SERVICES });
  ev.onInfo(`обрано: ${device.name ?? '(без імені)'} ${device.deviceId}`);

  let closed = false;
  try {
    await step(
      ev,
      'connect',
      BleClient.connect(device.deviceId, () => {
        if (!closed) {
          closed = true;
          ev.onClose('BLE');
        }
      }),
      20000,
    );
    const services = await step(ev, 'getServices', BleClient.getServices(device.deviceId), 15000);
    for (const s of services) {
      ev.onInfo(`service ${s.uuid}`);
      for (const c of s.characteristics) {
        const flags = Object.entries(c.properties)
          .filter(([, v]) => v === true)
          .map(([k]) => k)
          .join(',');
        ev.onInfo(`  char ${c.uuid} [${flags}]`);
      }
    }
    const pick = pickUart(
      services.map((s) => ({
        uuid: s.uuid,
        chars: s.characteristics.map((c) => ({ uuid: c.uuid, ...c.properties })),
      })),
    );
    if (!pick) throw new Error('не знайдено UART-сервіс на цьому BLE-пристрої');
    ev.onInfo(`використовую service=${pick.service} notify=${pick.notify.uuid} write=${pick.write.uuid}`);

    let notes = 0;
    await step(
      ev,
      'startNotifications',
      BleClient.startNotifications(device.deviceId, pick.service, pick.notify.uuid, (v) => {
        if (++notes <= 5) ev.onInfo(`BLE notify #${notes}: ${v.byteLength} байт`);
        ev.onData(new Uint8Array(v.buffer, v.byteOffset, v.byteLength));
      }),
      15000,
    );
    ev.onInfo('BLE: готово');

    const noResp = pick.write.writeWithoutResponse;
    return {
      label: `BLE ${device.name ?? device.deviceId}`,
      async write(bytes) {
        for (let i = 0; i < bytes.length; i += 20) {
          const chunk = bytes.slice(i, i + 20);
          const view = new DataView(chunk.buffer, chunk.byteOffset, chunk.byteLength);
          if (noResp) await BleClient.writeWithoutResponse(device.deviceId, pick.service, pick.write.uuid, view);
          else await BleClient.write(device.deviceId, pick.service, pick.write.uuid, view);
        }
      },
      async close() {
        closed = true;
        await BleClient.disconnect(device.deviceId);
      },
    };
  } catch (e) {
    closed = true;
    await BleClient.disconnect(device.deviceId).catch(() => {});
    throw e;
  }
}
