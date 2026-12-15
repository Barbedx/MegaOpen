#pragma once
#include <stdint.h>
#include <stddef.h>

// The panel bus during a probe session (docs/affa3-protocol.md §4, the
// «Проби дисплея» page on Сервіс): every frame both ways, numbered, kept in a
// ring the page reads with /api/display/probe?since=<seq>, and only while a
// session is armed. Armed = a deadline in the future, so a page that is closed
// or a phone that sleeps cannot leave it on: it lapses by itself.
//
// Pure (no Arduino, no lock, no allocation): the ring is the caller's memory,
// and the caller holds its own lock around onFrame() and read() (LoopTask:
// the panel task writes, httpd reads). Host-tested in test/test_probe.
namespace MegaOpen
{
    class ProbeTrace {
    public:
        struct Rec {
            uint32_t seq;       // 1, 2, 3 ... (0 = empty slot)
            uint32_t ms;        // millis() when the tap saw it
            uint16_t id;
            uint8_t  len;
            uint8_t  tx;        // 1 = ours (accepted for transmit), 0 = received
            uint8_t  data[8];
        };
        static constexpr uint32_t MAX_ARM_MS = 30u * 60u * 1000u;   // 30 min

        void attach(Rec* buf, uint16_t cap) { _r = buf; _cap = cap; clear(); }
        bool attached() const { return _r && _cap; }

        // On for ms from now (clamped to MAX_ARM_MS); 0 = off now.
        void arm(uint32_t now, uint32_t ms)
        {
            if (ms > MAX_ARM_MS) ms = MAX_ARM_MS;
            _on = ms > 0;
            _until = now + ms;
        }
        bool armed(uint32_t now) const { return _on && (int32_t)(_until - now) > 0; }
        uint32_t leftMs(uint32_t now) const { return armed(now) ? _until - now : 0; }

        // The tap: stores the frame when armed. True = stored (the caller
        // also records it in the capture then).
        bool onFrame(uint16_t id, uint8_t len, const uint8_t* d, bool tx, uint32_t now)
        {
            if (!attached() || !armed(now)) return false;
            Rec& r = _r[_seq % _cap];
            r.seq = ++_seq;
            r.ms = now; r.id = id; r.tx = tx ? 1 : 0;
            r.len = len > 8 ? 8 : len;
            for (uint8_t i = 0; i < 8; ++i) r.data[i] = (i < r.len && d) ? d[i] : 0;
            return true;
        }

        // Records with seq > since, oldest first, at most max. next = the seq
        // to ask for next time. lost = how many past `since` the ring already
        // overwrote.
        size_t read(uint32_t since, Rec* out, size_t max, uint32_t& next, uint32_t& lost) const
        {
            next = since; lost = 0;
            if (!attached() || since >= _seq) { next = _seq < since ? _seq : since; return 0; }
            uint32_t first = since + 1;
            const uint32_t oldest = _seq > _cap ? _seq - _cap + 1 : 1;
            if (first < oldest) { lost = oldest - first; first = oldest; }
            size_t n = 0;
            for (uint32_t s = first; s <= _seq && n < max; ++s) out[n++] = _r[(s - 1) % _cap];
            next = n ? out[n - 1].seq : since + lost;
            return n;
        }

        uint32_t seq() const { return _seq; }
        void clear() { _seq = 0; if (_r) for (uint16_t i = 0; i < _cap; ++i) _r[i].seq = 0; }

    private:
        Rec*     _r = nullptr;
        uint16_t _cap = 0;
        uint32_t _seq = 0;
        uint32_t _until = 0;
        bool     _on = false;
    };
}
