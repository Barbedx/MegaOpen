// What the ECUs answered, read back from the CAN ring: the app's diagnostic reads (Companion's
// poller, RenScan) go over the same bus, so their replies are in the ring as ISO-TP frames.
// Reassembled here and decoded where the layout is known: the climate ECU's `61 C1` and `61 90`
// (0x744 -> 0x764), by the same bytes as Companion's diag/poll/CarReads.kt (DDT's byte k = r[k-1]).
// The layout is DDT2000's for the X84 climate ECU, both of its files («Clim X84 SERIE» and
// «Climatisation régulée Redesign P0 X84 SERIE»), request 21C1 «Informations Système n°1», where
// byte 1 is the reply's 0x61:
//   byte 4  Température extérieure  x-40     byte 8   Température évaporateur  x*0.5-40
//   byte 6  Température d'eau       x-40     byte 9   Température intérieure   x*0.5-40   -> r[8]
//                                            byte 10  Sonde d'ensoleillement   x*3 W/m²   -> r[9]
// and 2190 «trame déportée LDB vers LDA»: byte 3 recirculation (3 bits) and the setpoint (5 bits,
// (x+30)/2), byte 4 distribution and blower, byte 5 «Voir Clair» and the A/C request.
// pyren's database has no parameters for this ECU in the copy read (faults only).
// On the car's rings of 15..16.12 the evaporator byte (r[7]) equals the broadcast clim_evap
// sample for sample, which fixes the offsets independently of the file.

/** One response id's ISO-TP stream: feed(data, len) gives a whole payload (Uint8Array) or null. */
export class IsoTp {
    constructor() { this.buf = null; this.need = 0; this.have = 0; this.seq = 0; }
    feed(d, len) {
        if (len < 2) return null;
        const pci = d[0] >> 4;
        if (pci === 0) {                                                       // single frame
            const n = d[0] & 15;
            this.buf = null;
            return n >= 1 && n <= 7 && n < len ? d.slice(1, 1 + n) : null;
        }
        if (pci === 1) {                                                       // first frame
            this.need = ((d[0] & 15) << 8) | d[1];
            if (this.need < 7 || this.need > 4095) { this.buf = null; return null; }
            this.buf = new Uint8Array(this.need);
            this.have = Math.min(len - 2, this.need);
            this.buf.set(d.subarray(2, 2 + this.have));
            this.seq = 1;
            return null;
        }
        if (pci === 2 && this.buf) {                                           // consecutive frame
            if ((d[0] & 15) !== (this.seq & 15)) { this.buf = null; return null; }   // one was lost: drop the reply
            const n = Math.min(len - 1, this.need - this.have);
            this.buf.set(d.subarray(1, 1 + n), this.have);
            this.have += n; this.seq++;
            if (this.have >= this.need) { const out = this.buf; this.buf = null; return out; }
        }
        return null;                                                           // flow control, or a stray frame
    }
}

const half = x => (x === 0xFF ? null : x * 0.5 - 40);      // 0xFF: the ECU has no value (seen with the ignition just on)
const CLIMATE = 4;

/** Replies with a known layout: the response id, the reply's first bytes, its least length, the signals. */
export const REPLIES = [
    { id: 0x764, head: [0x61, 0xC1], min: 10, what: "блок клімату, читання 21 C1", out: [
        { name: "cabin_temp", f: r => half(r[8]), unit: "C", dec: 1, label: "Клімат: температура в салоні",
          src: "DDT «Clim X84 SERIE», 21C1 байт 9 «Température intérieure», x*0.5-40 °C" },
        { name: "clim_sun", f: r => r[9] * 3, unit: "W/m2", dec: 0, label: "Клімат: сонце",
          src: "DDT «Clim X84 SERIE», 21C1 байт 10 «Sonde d'ensoleillement», x*3 W/m²" },
    ] },
    { id: 0x764, head: [0x61, 0x90], min: 5, what: "блок клімату, читання 21 90", out: [
        { name: "clim_set", f: r => ((r[2] & 0x1F) + 30) / 2, unit: "C", dec: 1, label: "Клімат: задана температура" },
        { name: "clim_blower", f: r => r[3] & 0x0F, unit: "0-9", dec: 0, label: "Клімат: вентилятор (код панелі)" },
        { name: "clim_dist", f: r => r[3] >> 4, unit: "0-5", dec: 0, label: "Клімат: розподіл (код)" },
        { name: "clim_recirc", f: r => r[2] >> 5, unit: "0-2", dec: 0, label: "Клімат: рециркуляція (код)" },
        { name: "clim_ac_req", f: r => r[4] & 0x0F, unit: "0-2", dec: 0, label: "Клімат: запит кондиціонера (код)" },
        { name: "clim_clear", f: r => (r[4] >> 4) & 1, unit: "", dec: 0, bool: true, label: "Клімат: чисте скло" },
    ] },
];

export const DIAG_GAP_MS = 30000;      // the poller asks every few seconds; longer: it stopped or was refused

/** Feeds a decoder's frames of the response ids; push(name, meta, t, value) gets each decoded value. */
export class DiagRing {
    constructor() {
        this.streams = new Map();
        this.byId = new Map();
        for (const r of REPLIES) { if (!this.byId.has(r.id)) this.byId.set(r.id, []); this.byId.get(r.id).push(r); }
        this.count = new Map();        // "764 61 C1" -> replies seen
    }
    frame(t, id, data, len, push) {
        const defs = this.byId.get(id);
        if (!defs) return;
        let s = this.streams.get(id);
        if (!s) { s = new IsoTp(); this.streams.set(id, s); }
        const r = s.feed(data, len);
        if (!r) return;
        for (const d of defs) {
            if (r.length < d.min || d.head.some((b, i) => r[i] !== b)) continue;
            const key = id.toString(16) + " " + d.head.map(b => b.toString(16).toUpperCase()).join(" ");
            this.count.set(key, (this.count.get(key) || 0) + 1);
            for (const o of d.out) {
                const v = o.f(r);                                              // null: the ECU has no value now
                push(o.name, { unit: o.unit, dec: o.dec, bool: !!o.bool, group: CLIMATE, label: o.label, source: "diag", id,
                               note: `${d.what}; відповідь з кільця CAN, а не широкомовний кадр` + (o.src ? `\n${o.src}` : "") }, t, v);
            }
        }
    }
}
