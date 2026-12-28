#include "MoData.h"
#include "LinkFrame.h"
#include <string.h>
#include "../vehicle/Signals.h"

namespace Link
{
    bool LiveQueue::push(const LiveRec& r)
    {
        if (!_b || _n == _cap) { ++_dropped; return false; }
        uint32_t at = _head + _n;
        if (at >= _cap) at -= _cap;
        _b[at] = r;
        ++_n;
        return true;
    }

    bool parseCanStart(const uint8_t* p, size_t n, LiveCfg& out)
    {
        if (n < 4) return false;
        const uint8_t buses = p[0], flags = p[1];
        uint16_t ms = (uint16_t)(p[2] | (p[3] << 8));
        if (!buses || (buses & ~0x03) || (flags & ~0x01)) return false;
        if (ms == 0) ms = 20;
        if (ms < 5 || ms > 100) return false;
        out.buses = buses;
        out.flags = flags;
        out.batchMs = ms;
        return true;
    }

    bool liveDue(uint32_t count, uint64_t firstUs, uint64_t lastSentUs, uint64_t nowUs, uint16_t batchMs)
    {
        if (count >= LIVE_MAX) return true;
        if (count) return nowUs - firstUs >= (uint64_t)batchMs * 1000;
        return nowUs - lastSentUs >= (uint64_t)LIVE_IDLE_MS * 1000;
    }

    size_t liveBatch(LiveQueue& q, uint64_t nowUs, uint32_t dropped, uint8_t* out)
    {
        const uint16_t count = (uint16_t)(q.size() < LIVE_MAX ? q.size() : LIVE_MAX);
        const uint64_t base = count ? q.front().us : nowUs;
        put32(out, (uint32_t)base);
        put32(out + 4, (uint32_t)(base >> 32));
        put32(out + 8, dropped);
        put16(out + 12, count);
        put16(out + 14, 0);
        uint8_t* r = out + LIVE_HEAD;
        for (uint16_t i = 0; i < count; ++i, r += LIVE_REC) {
            const LiveRec& e = q.front();
            const uint64_t dt = e.us - base;
            put32(r, dt > 0xFFFFFFFFull ? 0xFFFFFFFFu : (uint32_t)dt);
            put32(r + 4, e.w & ~(1u << 30));
            r[8] = e.len > 8 ? 8 : e.len;
            r[9] = e.flags & (LIVE_TX | LIVE_RTR);
            memset(r + 10, 0, 8);
            memcpy(r + 10, e.data, r[8]);
            q.pop();
        }
        return LIVE_HEAD + (size_t)count * LIVE_REC;
    }

    bool parseRingPull(const uint8_t* p, size_t n, RingPull& out)
    {
        if (n < 16 || p[0] > 1) return false;
        out.ring = p[0];
        out.seg = u32le(p + 4);
        out.offset = u32le(p + 8);
        out.maxBytes = u32le(p + 12);
        return true;
    }

    bool parseRingAck(const uint8_t* p, size_t n, uint8_t& ring, uint32_t& seg)
    {
        if (n < 8 || p[0] > 1) return false;
        ring = p[0];
        seg = u32le(p + 4);
        return true;
    }

    void ringInfoPayload(const RingInfo& i, uint8_t out[RING_INFO_LEN])
    {
        out[0] = i.ring;
        out[1] = i.flags;
        put16(out + 2, 0);
        put32(out + 4, i.oldest);
        put32(out + 8, i.newest);
        put32(out + 12, i.newestLen);
        put32(out + 16, i.lost);
        put32(out + 20, i.lostFrames);
        put32(out + 24, i.ackedUpTo);
    }

    bool parseBbPull(const uint8_t* p, size_t n, BbPull& out)
    {
        if (n < 16) return false;
        out.slot = p[0];
        out.seq = u32le(p + 4);
        out.offset = u32le(p + 8);
        out.maxBytes = u32le(p + 12);
        return true;
    }

    bool parseBbAck(const uint8_t* p, size_t n, uint8_t& slot, uint32_t& seq)
    {
        if (n < 8) return false;
        slot = p[0];
        seq = u32le(p + 4);
        return true;
    }

    void bbInfoHead(uint8_t n, uint8_t out[BB_INFO_HEAD])
    {
        out[0] = n;
        out[1] = 0;
        put16(out + 2, 0);
    }

    void bbEntryPayload(const BbEntry& e, uint8_t out[BB_ENTRY_LEN])
    {
        out[0] = e.slot;
        out[1] = e.state;
        out[2] = e.event;
        out[3] = 0;
        put32(out + 4, e.seq);
        put32(out + 8, e.boot);
        put32(out + 12, e.wall);
        put32(out + 16, e.upMs);
        put32(out + 20, e.dataLen);
        put32(out + 24, e.crc32);
    }

    void bbDataHead(uint8_t slot, uint32_t offset, uint8_t out[BB_DATA_HEAD])
    {
        out[0] = slot;
        out[1] = 0;
        put16(out + 2, 0);
        put32(out + 4, offset);
    }

    void ringDataHead(uint8_t ring, uint8_t flags, uint32_t seg, uint32_t offset, uint8_t out[RING_DATA_HEAD])
    {
        out[0] = ring;
        out[1] = flags;
        put16(out + 2, 0);
        put32(out + 4, seg);
        put32(out + 8, offset);
    }
    void fogStatPayload(const FogStat& s, uint8_t out[FOG_STAT_LEN])
    {
        out[0] = s.state;
        out[1] = s.why;
        out[2] = s.period;
        out[3] = s.tecNow;
        out[4] = s.tec;
        out[5] = s.rec;
        put16(out + 6, s.leftMs);
        put32(out + 8, s.sent);
        put16(out + 12, s.uch);
        put16(out + 14, s.upc);
        put16(out + 16, s.upcOn);
        put16(out + 18, s.changes);
    }

    bool parseDiagReq(const uint8_t* p, size_t n, DiagReq& out)
    {
        if (n < DIAG_REQ_HEAD) return false;
        out.tx = u32le(p);
        out.rx = u32le(p + 4);
        out.timeoutMs = (uint16_t)(p[8] | (p[9] << 8));
        out.n = (uint16_t)(p[10] | (p[11] << 8));
        if (n < DIAG_REQ_HEAD + out.n) return false;
        out.req = p + DIAG_REQ_HEAD;
        return true;
    }

    size_t diagRespFrame(uint8_t st, uint8_t code, uint16_t total, uint16_t offset, uint32_t respId,
                         const uint8_t* bytes, uint8_t* out, bool& last)
    {
        const uint16_t left = offset < total ? (uint16_t)(total - offset) : 0;
        const uint16_t k = left < DIAG_RESP_MAX ? left : (uint16_t)DIAG_RESP_MAX;
        out[0] = st;
        out[1] = code;
        put16(out + 2, total);
        put16(out + 4, offset);
        put16(out + 6, 0);
        put32(out + 8, respId);
        if (k && bytes) memcpy(out + DIAG_RESP_HEAD, bytes + offset, k);
        last = offset + k >= total;
        return DIAG_RESP_HEAD + k;
    }

    void ElmLines::feed(const uint8_t* d, size_t n, LineFn fn, void* ctx)
    {
        for (size_t i = 0; i < n; ++i) {
            const char c = (char)d[i];
            if (c == '\n') continue;
            if (c == '\r') {
                _buf[_n] = 0;
                fn(_over ? "" : _buf, _over, ctx);
                _n = 0;
                _over = false;
                continue;
            }
            if (_n >= ELM_LINE_MAX) { _over = true; continue; }
            _buf[_n++] = c;
        }
    }

    bool elmPrompt(const uint8_t* d, size_t n)
    {
        return d && memchr(d, '>', n) != nullptr;
    }

    SigSetParse parseSigSet(const uint8_t* p, size_t len, SigEntry out[SIG_SET_MAX])
    {
        SigSetParse r;
        if (!p || !len) return r;
        size_t at = 0;
        bool unknown = false, range = false;
        uint8_t n = 0;
        while (at < len) {
            if (n == SIG_SET_MAX) return r;
            const uint8_t nl = p[at++];
            if (nl < 1 || nl > 31 || at + nl + 5 > len) return r;
            char name[32];
            memcpy(name, p + at, nl);
            name[nl] = 0;
            at += nl;
            const uint8_t op = p[at++];
            if (op > 1) return r;
            const int32_t v = (int32_t)((uint32_t)p[at] | (uint32_t)p[at + 1] << 8 | (uint32_t)p[at + 2] << 16 | (uint32_t)p[at + 3] << 24);
            at += 4;
            SigEntry& e = out[n];
            e = SigEntry{};
            e.sig = Vehicle::sigByName(name);
            e.clear = op == 1;
            e.value = v;
            if (e.sig >= Vehicle::SIG_COUNT || !Vehicle::exists(e.sig)) {
                unknown = true;
                r.mask |= 1u << n;
            } else if (!e.clear && (v < Vehicle::meta(e.sig).min || v > Vehicle::meta(e.sig).max)) {
                range = true;
                r.mask |= 1u << n;
            } else {
                e.taken = true;
            }
            ++n;
        }
        r.n = n;
        r.code = unknown ? Result::SigUnknown : range ? Result::Range : Result::Ok;
        return r;
    }
}
