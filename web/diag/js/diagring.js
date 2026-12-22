// What the ECUs answered, read back from the CAN ring: the app's diagnostic reads (Companion's
// poller, RenScan) go over the same bus, so their requests and replies are in the ring as ISO-TP
// frames, at the rate they were asked (docs/web-diag/LOG-AUDIT.md W8: the one copy of them;
// Companion writes no values). Reassembled here and cut by DDT as Companion's ddt/DdtDecode.kt
// does: data/ddt.json (tools/gen_webdiag_ddt.py) holds each of the car's ECUs (Companion's
// DdtIdent.CAR) with its file's `21 xx` reads. Byte 1 is the reply's 0x61; a big-endian item's
// bit 0 is its first byte's MSB, a little-endian one's the LSB of its bytes taken in reverse;
// value = (raw * step + offset) / divideby, two's complement when signed. A number is a value, an
// enum its raw number with the file's words as states, a single bit a flag; text and hex items
// are not series. The climate ECU's byte of all ones is its "no value" (seen with the ignition
// just on): a break, not 87.5 C. The UCH's key-secret replies are blanked by the board and are
// not in the file.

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

export const DIAG_GAP_MS = 30000;      // a read comes round every few seconds; longer: it stopped or was refused
const GROUP = { engine: 9, climate: 4 };
const NONE_ALL_ONES = new Set(["climate"]);

const hex2 = x => x.toString(16).toUpperCase().padStart(2, "0");

/** An item's raw unsigned value (BigInt, up to 56 bits), or null: the reply is too short. */
export function rawOf(r, byte, bit, little, bits) {
    if (bits < 1 || bits > 56 || byte < 1 || bit < 0) return null;
    const n = Math.floor((bit + bits + 7) / 8), start = byte - 1;
    if (n > 8 || start + n > r.length) return null;
    let v = 0n;
    for (let k = 0; k < n; k++) v = (v << 8n) | BigInt(r[little ? start + n - 1 - k : start + k]);
    const shift = little ? bit : 8 * n - bit - bits;
    return (v >> BigInt(shift)) & ((1n << BigInt(bits)) - 1n);
}

/** The decimals a number is shown with: the file's, or what its step needs (0..3), as DdtDecode.decimals. */
function decimals(d) {
    if (d.dec !== undefined && d.dec !== null) return Math.max(0, Math.min(6, d.dec));
    const q = Math.abs((d.st ?? 1) / (d.dv ?? 1)), off = (d.of ?? 0) / (d.dv ?? 1);
    const isInt = x => Math.abs(x - Math.round(x)) < 1e-9;
    if (isInt(q) && isInt(off)) return 0;
    if (q >= 1 || q === 0) return 1;
    return Math.max(1, Math.min(3, Math.ceil(-Math.log10(q) - 1e-9)));
}

/** The item's states for the chart: the enum's words by raw value (0..63), or null. */
function statesOf(d, texts) {
    if (d.k !== "e" || !d.e) return null;
    const keys = Object.keys(d.e).map(Number);
    if (!keys.length || keys.some(k => !Number.isInteger(k) || k < 0 || k > 63)) return null;
    const a = new Array(Math.max(...keys) + 1).fill("");
    for (const k of keys) a[k] = texts.get(d.e[k]) ?? d.e[k];
    return a;
}

/**
 * Item [it] ([name, byte, bit, little]) of DATA [d] in reply [r]: {v} a number, {none} the ECU's
 * "no value", or null when it is no series (text, hex, too wide, too short).
 */
export function valueOf(r, it, d, noneAllOnes = false) {
    const [, byte, bit, little] = it;
    const bits = d.bits ?? 8;
    if (d.k === "a" || d.k === "h" || (d.k === "B" && bits > 1) || bits > 32) return null;
    const raw = rawOf(r, byte, bit, !!little, bits);
    if (raw === null) return null;
    if (noneAllOnes && bits === 8 && raw === 0xFFn) return { none: true };
    let x = Number(raw);
    if (d.sg && bits < 64 && (x >= 2 ** (bits - 1))) x -= 2 ** bits;
    if (d.k === "n") return { v: (x * (d.st ?? 1) + (d.of ?? 0)) / (d.dv ?? 1) };
    return { v: x };
}

/** Feeds a decoder's frames; push(name, meta, t, value) gets each decoded value (null: no value). */
/** The reply ids of the blocks whose `17 FF 00` Companion reads (diag/poll/PollConfig.kt, Blocks), by name. */
const CODE_ECUS = { 0x760: "ABS / ESP", 0x762: "Підсилювач керма", 0x763: "Щиток", 0x764: "Клімат", 0x765: "UCH", 0x76B: "Дах",
                    0x76D: "UPC", 0x772: "Подушки" };

export class DiagRing {
    /** [ddt]: data/ddt.json; none: nothing is decoded. */
    constructor(ddt) {
        this.texts = new Map(Object.entries(ddt?.states || {}));
        this.byRx = new Map();
        for (const e of ddt?.ecus || []) {
            const reqs = new Map();
            for (const q of e.req) reqs.set(q.b, q);
            this.byRx.set(parseInt(e.rx, 16), { e, reqs, meta: new Map() });
        }
        this.reads = [];
        this.streams = new Map();
        this.count = new Map();        // "764 61 C1" -> replies seen
    }
    frame(t, id, data, len, push) {
        const ecu = this.byRx.get(id);
        if (!ecu && id !== 0x7E8 && !CODE_ECUS[id]) return;
        let s = this.streams.get(id);
        if (!s) { s = new IsoTp(); this.streams.set(id, s); }
        const r = s.feed(data, len);
        if (!r || r.length < 2) return;
        // S3000 17 FF 00 (EngStop::decodeEngDtc): count, then code high/low and KWP status.
        if (id === 0x7E8 && r[0] === 0x57 && r.length >= 2 + 3 * r[1]) {
            const records = [];
            for (let i = 2; i < 2 + 3 * r[1]; i += 3)
                records.push({ code: hex2(r[i]) + hex2(r[i + 1]), status: hex2(r[i + 2]) });
            const list = records.map(x => x.code + " (" + x.status + ")").join(", ");
            this.reads.push({ t, lane: "dtc", kind: records.length ? "dtc" : "dtc0", records,
                              text: "S3000: " + (list || "кодів немає") });
        }
        // the other blocks' 17 FF 00 (Companion reads them by event; the climate's and the UCH's on an interval): a read each, no `records`
        // (the health card's codes are the engine's)
        if (CODE_ECUS[id] && r[0] === 0x57 && r.length >= 2 + 3 * r[1]) {
            const list = [];
            for (let i = 2; i < 2 + 3 * r[1]; i += 3) list.push(hex2(r[i]) + hex2(r[i + 1]) + " (" + hex2(r[i + 2]) + ")");
            this.reads.push({ t, lane: "dtc", kind: list.length ? "dtc" : "dtc0", ecu: CODE_ECUS[id],
                              text: CODE_ECUS[id] + ": " + (list.join(", ") || "кодів немає") });
        }
        if (!ecu || r[0] !== 0x61) return;
        const b = "21" + hex2(r[1]), q = ecu.reqs.get(b);
        if (!q) return;
        const key = id.toString(16).toUpperCase() + " 61 " + hex2(r[1]);
        this.count.set(key, (this.count.get(key) || 0) + 1);
        const e = ecu.e, none = NONE_ALL_ONES.has(e.id);
        for (const it of q.it) {
            const d = e.data[it[0]];
            if (!d) continue;
            const x = valueOf(r, it, d, none);
            if (!x) continue;
            const name = `d.${e.id}.${b}.${it[0]}`;
            let meta = ecu.meta.get(name);
            if (!meta) {
                const states = statesOf(d, this.texts), bool = d.k !== "n" && (d.bits ?? 8) === 1 && !states;
                meta = { unit: d.k === "n" ? (d.u || "") : "", dec: d.k === "n" ? decimals(d) : 0, bool, states: states || undefined,
                         group: GROUP[e.id] ?? 15, label: d.uk || it[0], source: "diag", ecu: e.id, id,
                         request: b, file: q.file, tx: e.tx, original: it[0],
                         note: `${b} «${q.n}», байт ${it[1]}, біт ${it[2]} (${d.bits ?? 8} біт) · DDT ${q.file}` };
                ecu.meta.set(name, meta);
            }
            push(name, meta, t, x.none ? null : x.v);
        }
    }
}
