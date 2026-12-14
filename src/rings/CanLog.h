#pragma once
#include <stddef.h>
#include <stdint.h>
#include "SegRing.h"
#include "../capture/CapFormat.h"

// What goes into the two rings (megaopen-2.0.md §13, mo-protocol-2.0.md §8).
// Pure, no lock, no allocation (the edge, src/app/Rings.cpp, owns the memory
// and the lock): host-tested in test/test_rings.
namespace Rings
{
    // The CAN ring: frames through the capture's change-only filter (or all
    // of them, full mode) into v2 segments (CapFormat.h), one SegRing slot
    // each. Each segment is self-contained; one that follows an overwritten
    // unacked segment starts with a GAP (F_FULL) of its records.
    class CanLog {
    public:
        struct Mem {
            CapFormat::SegEncoder::Mem enc;
            CapFormat::ChangeFilter::Entry filter[512];
        };
        // base: the header fields every segment repeats (boot, build, bitrates).
        void begin(SegRing& ring, Mem& mem, const CapFormat::Header& base, uint32_t nowMs);
        // A frame (kind FRAME); w = CapFormat::idWord. Filtered in change mode.
        void frame(const CapFormat::Rec& r);
        // Any other record (GAP of dropped frames, MODE ...), written as is.
        void record(const CapFormat::Rec& r);
        // Once in a while (the car task's pass): STATS when due.
        void tick(uint32_t nowMs);
        // CapFormat::Mode; a MODE record says the switch.
        void setMode(uint8_t mode, uint32_t nowMs);
        uint8_t mode() const { return _mode; }
        // The wall clock for the next segments' headers: unix seconds at atMs.
        void setWall(uint32_t sec, uint32_t atMs) { _base.wallSec = sec; _base.wallAtMs = atMs; }

        uint32_t frames() const { return _frames; }     // frames offered
        uint32_t written() const { return _written; }   // records in the ring
        bool     ready() const { return _ring != nullptr; }

    private:
        bool open(uint32_t t);
        void append(const CapFormat::Rec& r);
        static void statsOut(const CapFormat::Rec& r, void* ctx) { static_cast<CanLog*>(ctx)->append(r); }

        SegRing*                  _ring = nullptr;
        CapFormat::SegEncoder     _enc;
        CapFormat::ChangeFilter   _filter;
        CapFormat::Header         _base;
        uint32_t                  _gapRecs = 0;      // records of overwritten segments, for the next GAP
        uint32_t                  _frames = 0, _written = 0;
        uint8_t                   _mode = CapFormat::MODE_CHANGE;
    };

    // The log ring: text segments, each a 16-byte header ("MOLG", u32 seq,
    // u32 boot, u32 t0Ms) and then lines "<uptime ms> <line>\n".
    class TextLog {
    public:
        static constexpr uint32_t HEAD = 16;
        void begin(SegRing& ring, uint32_t boot);
        // The boot number once known (it is read after the first lines):
        // also into the open segment's header.
        void setBoot(uint32_t boot);
        // A line (no newline in it; one is added), its uptime. A line longer
        // than a segment is cut.
        void line(const char* s, size_t n, uint32_t ms);
        uint32_t lines() const { return _lines; }
        bool     ready() const { return _ring != nullptr; }

    private:
        void open(uint32_t ms);
        SegRing* _ring = nullptr;
        uint32_t _boot = 0, _len = 0, _lines = 0;
        bool     _open = false;
    };
}
