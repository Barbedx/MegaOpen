import { TcpSocket, DataEncoding } from 'capacitor-tcp-socket';
import { fromHex, toHex, type Transport, type TransportEvents } from './types';

function decode(result: string, encoding: DataEncoding): Uint8Array {
  if (encoding === DataEncoding.HEX) return fromHex(result);
  if (encoding === DataEncoding.BASE64) return Uint8Array.from(atob(result), (c) => c.charCodeAt(0));
  return new TextEncoder().encode(result);
}

/** WiFi ELM327: raw TCP, usually 192.168.0.10:35000. Native only (no raw sockets in a browser). */
export async function connectTcp(host: string, port: number, ev: TransportEvents): Promise<Transport> {
  const { client } = await TcpSocket.connect({ ipAddress: host, port, timeout: 8 });
  let closed = false;

  void (async () => {
    while (!closed) {
      try {
        const r = await TcpSocket.read({ client, expectLen: 4096, timeout: 0, encoding: DataEncoding.HEX });
        if (r.result) ev.onData(decode(r.result, r.encoding));
      } catch (e) {
        const code = (e as { code?: string }).code;
        if (code === 'TIMEOUT') continue;
        if (!closed) {
          closed = true;
          ev.onClose(`TCP ${code ?? ''} ${(e as Error).message ?? ''}`.trim());
        }
        return;
      }
    }
  })();

  return {
    label: `WiFi ${host}:${port}`,
    async write(bytes) {
      await TcpSocket.send({ client, data: toHex(bytes), encoding: DataEncoding.HEX });
    },
    async close() {
      closed = true;
      await TcpSocket.disconnect({ client });
    },
  };
}
