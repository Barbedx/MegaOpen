#pragma once
#include <stdint.h>
#include <stddef.h>
#include <string.h>

// BENCH-ONLY (env:t2can_canprobe, env:benchsim): a classic CAN 2.0 decoder for
// a captured RX pin. Pure (the host test test/test_canwire drives it): it takes
// the pin's level runs ("segments": a level and how long it lasted) and gives
// back frames, so a capture of a transceiver's RXD shows what is on the wire:
// the bit time, the polarity, the stuffing, the id and the CRC.
//
// A run of L ns at bit time T is round(L / T) bits of that level; a frame
// starts with a dominant bit after at least IDLE_BITS recessive ones. `dom`
// is the pin level that means dominant: 0 at a transceiver's RXD (dominant =
// low). Decoding the same capture with dom = 1 is the "inverted" reading.
namespace CanWire
{
    struct Seg {
        uint32_t ns;    // how long the level lasted
        uint8_t  lvl;   // the pin's level, 0 or 1
    };

    struct Frame {
        uint32_t id = 0;
        uint8_t  dlc = 0, len = 0;
        uint8_t  data[8] = {0};
        bool     ide = false, rtr = false;
        bool     crcOk = false;
        uint16_t crc = 0, crcCalc = 0;
        int8_t   ack = -1;          // the ACK slot: 0 dominant (someone ACKed), 1 recessive, -1 not seen
        int8_t   crcDelim = -1;     // the CRC delimiter (must be 1)
        uint16_t nraw = 0;          // raw bits from SOF to the CRC's end, stuff bits included
        char     raw[200] = {0};    // those bits as '0'/'1' (0 = dominant), stuff bits included
    };

    struct Stats {
        uint32_t segs = 0, bits = 0, glitches = 0;   // glitch: a run shorter than half a bit
        uint32_t sofs = 0, frames = 0, crcOk = 0;
        uint32_t stuffErr = 0, shortEnd = 0;          // a 6th equal bit; the capture ended inside a frame
    };

    static constexpr int IDLE_BITS = 10;

    // CAN's CRC-15 (x^15 + x^14 + x^10 + x^8 + x^7 + x^4 + x^3 + 1) over destuffed bits.
    inline uint16_t crc15(const uint8_t* bits, int n)
    {
        uint16_t crc = 0;
        for (int i = 0; i < n; ++i) {
            const uint16_t next = (uint16_t)(bits[i] ^ ((crc >> 14) & 1));
            crc = (uint16_t)((crc << 1) & 0x7FFF);
            if (next) crc ^= 0x4599;
        }
        return crc;
    }

    // The logical bit stream (0 = dominant) of a capture, at bit time bitNs.
    // A recessive run is capped at 16 bits (idle). Returns the number of bits.
    inline int toBits(const Seg* s, int n, uint32_t bitNs, uint8_t dom, uint8_t* out, int maxOut, Stats* st)
    {
        int k = 0;
        for (int i = 0; i < n && k < maxOut; ++i) {
            uint32_t nb = (s[i].ns + bitNs / 2) / bitNs;
            if (nb == 0) {
                if (st) ++st->glitches;
                continue;
            }
            const uint8_t b = s[i].lvl == dom ? 0 : 1;
            if (b && nb > 16) nb = 16;
            if (!b && nb > 64) nb = 64;
            for (uint32_t j = 0; j < nb && k < maxOut; ++j) out[k++] = b;
        }
        if (st) { st->segs += (uint32_t)n; st->bits += (uint32_t)k; }
        return k;
    }

    namespace detail
    {
        // Reads destuffed bits from a stuffed stream, from position p (just past SOF).
        struct Reader {
            const uint8_t* b;
            int            n, p;
            int            same;     // equal raw bits in a row, SOF counted
            uint8_t        last;
            bool           err = false, end = false;
            Frame*         f;
            uint8_t        d[160];   // destuffed bits from SOF
            int            nd = 0;

            void rawPut(uint8_t v)
            {
                if ((size_t)f->nraw + 1 < sizeof(f->raw)) { f->raw[f->nraw] = (char)('0' + v); f->raw[f->nraw + 1] = 0; }
                ++f->nraw;
            }
            int bit()
            {
                if (err || end) return 0;
                if (same == 5) {   // a stuff bit is due: it must be the other level
                    if (p >= n) { end = true; return 0; }
                    const uint8_t s = b[p++];
                    rawPut(s);
                    if (s == last) { err = true; return 0; }
                    last = s;
                    same = 1;
                }
                if (p >= n) { end = true; return 0; }
                const uint8_t v = b[p++];
                rawPut(v);
                if (v == last) ++same;
                else { same = 1; last = v; }
                if (nd < (int)sizeof(d)) d[nd++] = v;
                return v;
            }
            uint32_t bitsN(int k)
            {
                uint32_t v = 0;
                for (int i = 0; i < k; ++i) v = (v << 1) | (uint32_t)bit();
                return v;
            }
        };
    }

    // Decodes the frames in a bit stream (toBits). Returns how many were put in
    // out[] (at most maxOut); st counts every SOF, frame and CRC match.
    inline int decodeBits(const uint8_t* b, int n, Frame* out, int maxOut, Stats* st)
    {
        int got = 0, rec = 0, i = 0;
        while (i < n) {
            if (b[i]) { ++rec; ++i; continue; }
            if (rec < IDLE_BITS) { rec = 0; ++i; continue; }   // not after idle: inside something
            rec = 0;
            if (st) ++st->sofs;
            Frame tmp;
            Frame& f = got < maxOut ? out[got] : tmp;
            f = Frame();
            detail::Reader r{b, n, i + 1, 1, 0};
            r.f = &f;
            r.rawPut(0);
            r.d[r.nd++] = 0;   // SOF
            uint32_t id = r.bitsN(11);
            const uint8_t srrOrRtr = (uint8_t)r.bit();
            f.ide = r.bit();
            if (f.ide) {
                const uint32_t ext = r.bitsN(18);
                id = (id << 18) | ext;
                f.rtr = r.bit();
                r.bitsN(2);   // r1 r0
            } else {
                f.rtr = srrOrRtr;
                r.bit();      // r0
            }
            f.id = id;
            f.dlc = (uint8_t)r.bitsN(4);
            f.len = f.rtr ? 0 : (f.dlc > 8 ? 8 : f.dlc);
            for (int k = 0; k < f.len; ++k) f.data[k] = (uint8_t)r.bitsN(8);
            const int crcFrom = r.nd;
            f.crc = (uint16_t)r.bitsN(15);
            if (r.err || r.end) {
                if (st) { if (r.err) ++st->stuffErr; else ++st->shortEnd; }
                i = r.p;
                continue;
            }
            f.crcCalc = crc15(r.d, crcFrom);
            f.crcOk = f.crc == f.crcCalc;
            // Stuffing covers the CRC's last bit too: a stuff bit may follow it.
            if (r.same == 5 && r.p < n) { r.rawPut(b[r.p]); ++r.p; }
            // After the CRC: no stuffing. Delimiter, ACK slot.
            if (r.p < n) f.crcDelim = (int8_t)b[r.p];
            if (r.p + 1 < n) f.ack = (int8_t)b[r.p + 1];
            if (st) { ++st->frames; if (f.crcOk) ++st->crcOk; }
            if (got < maxOut) ++got;
            i = r.p + 2;
        }
        return got;
    }

    // ---- the other way: a frame to the bits a transmitter puts on the wire (tests, and the expected pattern) ----
    // Writes SOF..CRC stuffed, then CRC delimiter, ACK slot (ack: 0 = ACKed), ACK delimiter, EOF and 3 IFS bits.
    inline int encode(uint16_t id, const uint8_t* data, uint8_t len, uint8_t ack, uint8_t* out, int maxOut)
    {
        uint8_t d[128];
        int nd = 0;
        d[nd++] = 0;
        for (int k = 10; k >= 0; --k) d[nd++] = (id >> k) & 1;
        d[nd++] = 0; d[nd++] = 0; d[nd++] = 0;   // RTR IDE r0
        for (int k = 3; k >= 0; --k) d[nd++] = (len >> k) & 1;
        for (int j = 0; j < len; ++j)
            for (int k = 7; k >= 0; --k) d[nd++] = (data[j] >> k) & 1;
        const uint16_t crc = crc15(d, nd);
        for (int k = 14; k >= 0; --k) d[nd++] = (crc >> k) & 1;
        int o = 0, same = 0;
        uint8_t last = 2;
        for (int i = 0; i < nd && o < maxOut; ++i) {
            out[o++] = d[i];
            if (d[i] == last) ++same;
            else { same = 1; last = d[i]; }
            if (same == 5 && o < maxOut) {
                last = (uint8_t)!last;
                out[o++] = last;
                same = 1;
            }
        }
        const uint8_t tail[] = {1, ack, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1};
        for (uint8_t t : tail)
            if (o < maxOut) out[o++] = t;
        return o;
    }

    // The MCP2518FD's CiBDIAG1 in words (DS20005678 §4.6, register 4-20): bits
    // 15:0 are EFMSGCNT, the error-free message count, NOT flags; the flags are
    // 16 NBIT0ERR, 17 NBIT1ERR, 18 NACKERR, 19 NFORMERR, 20 NSTUFERR,
    // 21 NCRCERR, 23 TXBOERR, 24 DBIT0ERR, 25 DBIT1ERR, 27 DFORMERR,
    // 28 DSTUFERR, 29 DCRCERR, 30 ESI, 31 DLCMM. The 1.23.7 cantest read bits
    // 0-7 as the flags (BACKLOG 2026-12-15): its "NBIT0" was a message count.
    // "EFMSG=682 NBIT1 NFORM NSTUFF NCRC"; returns `out`.
    inline const char* bdiag1Text(uint32_t v, char* out, size_t cap)
    {
        static const struct { uint8_t bit; const char* name; } kFlags[] = {
            {16, "NBIT0"}, {17, "NBIT1"}, {18, "NACK"}, {19, "NFORM"}, {20, "NSTUFF"}, {21, "NCRC"},
            {23, "TXBO"}, {24, "DBIT0"}, {25, "DBIT1"}, {27, "DFORM"}, {28, "DSTUFF"}, {29, "DCRC"},
            {30, "ESI"}, {31, "DLCMM"},
        };
        if (!out || !cap) return out;
        size_t n = 0;
        auto put = [&](const char* t) {
            while (*t && n + 1 < cap) out[n++] = *t++;
            out[n] = 0;
        };
        char num[12];
        uint32_t c = v & 0xFFFFu, k = 0;
        char rev[6];
        do { rev[k++] = (char)('0' + c % 10); c /= 10; } while (c);
        for (uint32_t j = 0; j < k; ++j) num[j] = rev[k - 1 - j];
        num[k] = 0;
        out[0] = 0;
        put("EFMSG=");
        put(num);
        for (const auto& f : kFlags)
            if (v & (1u << f.bit)) { put(" "); put(f.name); }
        return out;
    }
}
