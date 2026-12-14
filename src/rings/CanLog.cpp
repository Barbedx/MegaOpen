#include "CanLog.h"
#include <stdio.h>
#include <string.h>

using namespace CapFormat;

namespace Rings
{
    // ---- CAN ----------------------------------------------------------------
    void CanLog::begin(SegRing& ring, Mem& mem, const Header& base, uint32_t nowMs)
    {
        _ring = ring.ready() ? &ring : nullptr;
        _base = base;
        _enc.begin(&mem.enc);
        _filter.begin(mem.filter, (uint16_t)(sizeof(mem.filter) / sizeof(mem.filter[0])));
        _filter.startStats(nowMs);
        _gapRecs = _frames = _written = 0;
        if (_ring) open(nowMs);
    }

    bool CanLog::open(uint32_t t)
    {
        Header h = _base;
        h.version = 2;
        h.seq = _ring->newest();
        h.part = (uint16_t)h.seq;
        h.t0 = t;
        h.mode = _mode;
        if (!_enc.open(_ring->cur(), _ring->segSize(), h)) return false;
        // Every id written whole first: the segment decodes on its own.
        _filter.rekey();
        if (_gapRecs) {
            _enc.add(u32Rec(GAP, t, 1, _gapRecs));
            _gapRecs = 0;
        }
        _ring->grow((uint32_t)_enc.size(), _enc.records());
        return true;
    }

    void CanLog::append(const Rec& r)
    {
        if (!_ring || !_enc.isOpen()) return;
        if (!_enc.add(r)) {
            _gapRecs += _ring->next();
            if (!open(r.t) || !_enc.add(r)) return;
        }
        ++_written;
        _ring->grow((uint32_t)_enc.size(), _enc.records());
    }

    void CanLog::frame(const Rec& r)
    {
        ++_frames;
        if (_mode == MODE_FULL) { append(r); return; }
        const uint8_t k = _filter.onFrame(r);
        if (k == ChangeFilter::SKIP) return;
        Rec c = r;
        c.kind = k;
        append(c);
    }

    void CanLog::record(const Rec& r) { append(r); }

    void CanLog::tick(uint32_t nowMs)
    {
        if (_mode == MODE_CHANGE && _filter.statsDue(nowMs)) _filter.emitStats(nowMs, statsOut, this);
    }

    void CanLog::setMode(uint8_t mode, uint32_t nowMs)
    {
        mode = mode == MODE_FULL ? MODE_FULL : MODE_CHANGE;
        if (mode == _mode) return;
        _mode = mode;
        _filter.reset();
        _filter.startStats(nowMs);
        append(u32Rec(MODE, nowMs, 0, mode));
    }

    // ---- log ----------------------------------------------------------------
    namespace
    {
        void put32(uint8_t* p, uint32_t v)
        {
            p[0] = (uint8_t)v; p[1] = (uint8_t)(v >> 8); p[2] = (uint8_t)(v >> 16); p[3] = (uint8_t)(v >> 24);
        }
    }

    void TextLog::begin(SegRing& ring, uint32_t boot)
    {
        _ring = ring.ready() && ring.segSize() > HEAD + 32 ? &ring : nullptr;
        _boot = boot;
        _len = _lines = 0;
        _open = false;
    }

    void TextLog::setBoot(uint32_t boot)
    {
        _boot = boot;
        if (_ring && _open) put32(_ring->cur() + 8, boot);
    }

    void TextLog::open(uint32_t ms)
    {
        uint8_t* b = _ring->cur();
        memcpy(b, "MOLG", 4);
        put32(b + 4, _ring->newest());
        put32(b + 8, _boot);
        put32(b + 12, ms);
        _len = HEAD;
        _open = true;
        _ring->grow(_len, 0);
    }

    void TextLog::line(const char* s, size_t n, uint32_t ms)
    {
        if (!_ring) return;
        char pre[12];
        const int p = snprintf(pre, sizeof(pre), "%lu ", (unsigned long)ms);
        const uint32_t room = _ring->segSize() - HEAD;
        if (p + n + 1 > room) n = room - (uint32_t)p - 1;
        if (!_open) open(ms);
        else if (_len + p + n + 1 > _ring->segSize()) {
            _ring->next();
            open(ms);
        }
        uint8_t* b = _ring->cur() + _len;
        memcpy(b, pre, (size_t)p);
        memcpy(b + p, s, n);
        b[p + n] = '\n';
        _len += (uint32_t)(p + n + 1);
        ++_lines;
        _ring->grow(_len, 0);   // the log has no frames to lose
    }
}
