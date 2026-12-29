/**
 * `npm run dev` in a browser has no MegaOpen Companion around it: a stand-in `window.MODiag` with no
 * board, a car kept in the browser's storage and the values to read constantly in memory, so the
 * screens can be looked at (with the demo mode on, the blocks answer from dumps or zeros). Not in
 * the build the app packs: `import.meta.env.DEV` is false there and this is dropped.
 */
import type { MODiag } from './transport/companionBridge';

if (import.meta.env.DEV && !window.MODiag) {
  const watched: Record<string, unknown>[] = [];
  const bridge: MODiag = {
    version: () => 7,
    request: (id) => setTimeout(() => window.__moDiag?.(id, '{"st":"lost","code":"no_link"}')),
    lockSigns: (id) => setTimeout(() => window.__moDiag?.(id, '{"st":"lost","code":"no_link"}')),
    arm: (id) => setTimeout(() => window.__moDiag?.(id, '{"st":"lost","code":"no_link"}')),
    status: () => '{"link":false,"armed":false,"armLeftS":0,"standing":true,"holder":""}',
    scan: () => {},
    kick: () => {},
    loadCar: () => localStorage.getItem('cars') ?? '',
    saveCar: (json) => localStorage.setItem('cars', json),
    loadKept: () => localStorage.getItem('kept') ?? '',
    saveKept: (json) => (localStorage.setItem('kept', json), true),
    log: (line) => console.log(line),
    theme: () => '{}',
    target: () => '',
    commands: () => true,
    nav: () => {},
    watch: (json) => {
      const o = JSON.parse(json) as Record<string, unknown>;
      if (watched.length >= 6) return '{"st":"full"}';
      const name = `rs_${String(o.tx).toLowerCase()}_${String(o.code).toLowerCase()}`;
      watched.push({ ...o, name });
      return JSON.stringify({ st: 'ok', name });
    },
    unwatch: (name) => {
      const i = watched.findIndex((w) => w.name === name);
      if (i >= 0) watched.splice(i, 1);
      return i >= 0;
    },
    codes: () => '[]',
    codesRequest: () => '',
    watched: () => JSON.stringify(watched),
  };
  window.MODiag = bridge;
}
