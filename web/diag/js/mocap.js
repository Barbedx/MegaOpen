// The board's CAN capture (src/capture/CapFormat.h), read in the browser: the third reader
// after the board's and tools/can_dump.py, whose read_segment this follows line by line.
// v1 (MOCAP1, 18-byte records) and v2 (MOCAP2, segments of variable-length records).

export const FRAME = 0, KEYFRAME = 1, MARKER = 2, STATS = 3, GAP = 4, BITRATE = 5, MODE = 6;
const HEADER_SIZE = 64, HEADER2_SIZE = 80, REC_SIZE = 18, SEG_IDS = 255, IDX_ESC = 0xFF, F_FULL = 0x08, DT_ESC = 15;
const ID_MASK = 0x1FFFFFFF;
const MAGIC2 = [0x4D, 0x4F, 0x43, 0x41, 0x50, 0x32];      // "MOCAP2"

class Short extends Error {}

function magicAt(b, off) {
    if (off + 6 > b.length) return 0;
    for (let i = 0; i < 5; i++) if (b[off + i] !== MAGIC2[i]) return 0;
    return b[off + 5] === 0x31 ? 1 : b[off + 5] === 0x32 ? 2 : 0;
}

function findMagic2(b, from) {
    for (let i = from; i + 6 <= b.length; i++) if (b[i] === 0x4D && magicAt(b, i) === 2) return i;
    return -1;
}

/** The 64 (v1) or 80 (v2) byte header at off; throws on anything else. */
export function readHeader(b, off = 0) {
    if (b.length - off < HEADER_SIZE) throw new Error("short header");
    const dv = new DataView(b.buffer, b.byteOffset + off, Math.min(HEADER2_SIZE, b.length - off));
    const version = magicAt(b, off);
    if (!version) throw new Error("not a MegaOpen capture");
    const h = {
        version, headerLen: dv.getUint16(6, true), session: dv.getUint32(8, true), part: dv.getUint16(12, true),
        mode: dv.getUint8(14), recSize: dv.getUint8(15), bitrate: [dv.getUint32(16, true), dv.getUint32(20, true)],
        boot: dv.getUint32(24, true), wallSec: dv.getUint32(28, true), wallAtMs: dv.getUint32(32, true),
        keyframeMs: dv.getUint16(36, true), statsMs: dv.getUint16(38, true), build: "",
        t0: 0, segLen: 0, seq: 0, records: 0,
    };
    for (let i = 40; i < 64 && b[off + i]; i++) h.build += String.fromCharCode(b[off + i]);
    if (version === 2) {
        if (h.recSize !== 0 || h.headerLen < HEADER2_SIZE || dv.byteLength < HEADER2_SIZE) throw new Error("not a v2 segment header");
        h.t0 = dv.getUint32(64, true); h.segLen = dv.getUint32(68, true);
        h.seq = dv.getUint32(72, true); h.records = dv.getUint32(76, true);
    } else if (h.recSize !== REC_SIZE) throw new Error("record size " + h.recSize);
    return h;
}

// A copy taken while the segment grew keeps the header's segLen of that moment: when no
// segment starts at off + segLen, it runs to the next MOCAP2 header or the end (can_dump.seg_span).
function segSpan(b, off, segLen) {
    const nxt = findMagic2(b, off + HEADER2_SIZE);
    const span = (nxt >= 0 ? nxt : b.length) - off;
    if (segLen && segLen < span && magicAt(b, off + segLen) !== 2) return span;
    return segLen;
}

/**
 * One v2 segment at b[off]: {header, whole} and each record given to emit(t, word, len, kind, data).
 * `data` is a view that is only valid during the call (copy it to keep it).
 */
export function readSegment(b, off, emit) {
    const h = readHeader(b, off);
    if (h.version !== 2) throw new Error("not a v2 segment");
    h.segLen = segSpan(b, off, h.segLen);
    const avail = b.length - off;
    const end = off + (h.segLen && h.segLen <= avail ? h.segLen : avail);
    let whole = !!h.segLen && h.segLen <= avail;
    let q = off + h.headerLen;
    if (q >= end) return { header: h, whole: false };
    const n = b[q];
    if (q + 1 + 4 * n > end) return { header: h, whole: false };
    q++;
    const idw = [], idlen = [], iddata = [];
    for (let i = 0; i < n; i++, q += 4) {
        idw.push((b[q] | b[q + 1] << 8 | b[q + 2] << 16 | b[q + 3] << 24) >>> 0);
        idlen.push(0); iddata.push(new Uint8Array(8));
    }
    const getVar = () => {
        let v = 0, s = 0;
        for (;;) {
            if (q >= end || s >= 35) throw new Short();
            const x = b[q++];
            v += (x & 0x7F) * 2 ** s;
            if (!(x & 0x80)) return v;
            s += 7;
        }
    };
    const unzig = z => (z % 2 ? -(z + 1) / 2 : z / 2);
    const tmp = new Uint8Array(8);
    let t = h.t0, statsMs = 0;
    try {
        while (q < end) {
            const b0 = b[q++];
            const kind = b0 & 7, full = !!(b0 & F_FULL);
            let z = b0 >> 4;
            if (z === DT_ESC) z = getVar();
            const rt = (t + unzig(z)) >>> 0;
            if (kind === FRAME || kind === KEYFRAME || kind === STATS) {
                if (q >= end) throw new Short();
                let idx, w, esc = false;
                if (b[q] === IDX_ESC) {
                    if (q + 5 > end) throw new Short();
                    w = (b[q + 1] | b[q + 2] << 8 | b[q + 3] << 16 | b[q + 4] << 24) >>> 0;
                    q += 5;
                    idx = idw.indexOf(w);
                    esc = idx < 0;
                } else {
                    idx = b[q++];
                    if (idx >= idw.length) throw new Short();
                    w = idw[idx];
                }
                if (kind === STATS) {
                    const cnt = getVar(), ch = getVar();
                    let ms = statsMs;
                    if (full) ms = getVar();
                    if (esc && idw.length < SEG_IDS) { idw.push(w); idlen.push(0); iddata.push(new Uint8Array(8)); }
                    statsMs = ms;
                    tmp.fill(0);
                    new DataView(tmp.buffer).setUint32(0, cnt >>> 0, true);
                    tmp[4] = ms & 0xFF; tmp[5] = ms >> 8 & 0xFF; tmp[6] = ch & 0xFF; tmp[7] = ch >> 8 & 0xFF;
                    emit(rt, w, 8, STATS, tmp);
                } else {
                    if (q >= end) throw new Short();
                    let ln, data;
                    if (full) {
                        ln = b[q++];
                        if (ln > 8 || q + ln > end) throw new Short();
                        data = new Uint8Array(8);
                        data.set(b.subarray(q, q + ln));
                        q += ln;
                    } else {
                        const mask = b[q++];
                        let c = 0;
                        for (let i = 0; i < 8; i++) c += mask >> i & 1;
                        if (q + c > end) throw new Short();
                        data = new Uint8Array(8);
                        ln = 0;
                        if (idx >= 0) { data.set(iddata[idx]); ln = idlen[idx]; }
                        for (let i = 0; i < 8; i++) if (mask >> i & 1) data[i] = b[q++];
                    }
                    if (esc && idw.length < SEG_IDS) { idw.push(w); idlen.push(0); iddata.push(new Uint8Array(8)); idx = idw.length - 1; }
                    if (idx >= 0) { idlen[idx] = ln; iddata[idx] = data; }
                    emit(rt, w, ln, kind, data);
                }
            } else if (kind === MARKER) {
                const no = getVar();
                if (q + 3 > end) throw new Short();
                const total = b[q], piece = b[q + 1], ln = b[q + 2];
                q += 3;
                if (ln > 8 || q + ln > end) throw new Short();
                tmp.fill(0); tmp.set(b.subarray(q, q + ln));
                emit(rt, ((no & 0xFFFF) | total << 16 | piece << 24) >>> 0, ln, MARKER, tmp);
                q += ln;
            } else if (kind === GAP || kind === BITRATE) {
                let bus = 0;
                if (kind === BITRATE) { if (q >= end) throw new Short(); bus = b[q++]; }
                const v = getVar();
                tmp.fill(0); new DataView(tmp.buffer).setUint32(0, v >>> 0, true);
                emit(rt, kind === GAP ? (full ? 1 : 0) : ((bus & 3) << 29) >>> 0, 4, kind, tmp);
            } else if (kind === MODE) {
                if (q >= end) throw new Short();
                tmp.fill(0); tmp[0] = b[q++];
                emit(rt, 0, 1, MODE, tmp);
            } else throw new Short();
            t = rt;
        }
    } catch (e) {
        if (!(e instanceof Short)) throw e;
        whole = false;
    }
    return { header: h, whole };
}

/**
 * A whole file (v1 records, or v2 segments back to back). Returns {headers}; each record goes to
 * emit(t, word, len, kind, data, header). Stops at a segment cut short.
 */
export function readFile(b, emit) {
    const first = readHeader(b, 0);
    const headers = [];
    if (first.version === 1) {
        headers.push(first);
        const dv = new DataView(b.buffer, b.byteOffset, b.length);
        for (let off = first.headerLen; off + REC_SIZE <= b.length; off += REC_SIZE)
            emit(dv.getUint32(off, true), dv.getUint32(off + 4, true), b[off + 8], b[off + 9], b.subarray(off + 10, off + 18), first);
        return { headers };
    }
    let off = 0;
    while (off + HEADER2_SIZE <= b.length) {
        let hdr = null;
        try { hdr = readHeader(b, off); } catch (e) { break; }
        const r = readSegment(b, off, (t, w, ln, kind, data) => emit(t, w, ln, kind, data, hdr));
        headers.push(r.header);
        if (!r.whole) break;
        off += r.header.segLen;
    }
    return { headers };
}

export const idOf = w => w & ID_MASK;
export const busOf = w => (w >>> 29) & 3;
export const extOf = w => (w >>> 31) === 1;

/** Marker pieces (8 bytes each) put back into their text. */
export class Markers {
    constructor() { this.list = []; this._cur = null; }
    add(t, w, ln, data) {
        const no = w & 0xFFFF, total = (w >>> 16) & 0xFF, piece = (w >>> 24) & 0xFF;
        if (piece === 0) this._cur = { no, total, t, text: "", next: 0 };
        const c = this._cur;
        if (!c || c.no !== no || c.next !== piece) { this._cur = null; return; }
        for (let i = 0; i < ln; i++) c.text += String.fromCharCode(data[i]);
        c.next++;
        if (c.next >= (total === 0 ? 1 : Math.ceil(total / 8))) {
            this.list.push({ no, t: c.t, text: c.text.replace(/\0+$/, "") });
            this._cur = null;
        }
    }
}
