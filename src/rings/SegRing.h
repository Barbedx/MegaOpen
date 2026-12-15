#pragma once
#include <stddef.h>
#include <stdint.h>

// One ring of fixed-size segments in the caller's memory (megaopen-2.0.md
// §13, mo-protocol-2.0.md §8): the CAN ring (64 kB segments) and the log ring
// (16 kB). Pure bookkeeping, no lock (the caller holds one), no allocation:
// host-tested in test/test_rings.
//
// Segments are numbered from 0 at each boot; segment s lives in slot
// s % slots. The newest one grows (grow()); next() closes it and starts the
// one after, overwriting the oldest when every slot is used. An overwritten
// segment the app never acked counts in lost() and its records in
// lostFrames(); next() returns how many records went, for the GAP record the
// writer puts at the start of the new segment.
//
// A closed segment never changes; the newest one may (its header is patched
// as it grows), so a reader copies under the caller's lock.
namespace Rings
{
    enum class Res : uint8_t { Ok, Gone, Range };

    class SegRing {
    public:
        struct Slot { uint32_t len; uint32_t records; };

        // buf holds slots * segSize bytes; meta has `slots` entries. slots >= 2.
        void begin(uint8_t* buf, Slot* meta, uint32_t slots, uint32_t segSize);

        // ---- the writer --------------------------------------------------------
        uint8_t* cur() { return _buf + (size_t)(_newest % _slots) * _seg; }
        uint32_t segSize() const { return _seg; }
        // The newest segment holds len bytes and `records` records now.
        void grow(uint32_t len, uint32_t records);
        // Closes the newest, starts the next (empty). Returns the records of a
        // segment overwritten before its ack (0 when it was acked or none was
        // overwritten).
        uint32_t next();

        // ---- the reader --------------------------------------------------------
        // Up to max bytes of seg from off into out; n = bytes copied (0 at the
        // segment's current end), closed = seg is not the newest.
        // Gone: seg < oldest. Range: seg > newest, or off past its end.
        Res read(uint32_t seg, uint32_t off, uint8_t* out, uint32_t max, uint32_t& n, bool& closed) const;
        // Every segment <= seg is taken. Range: seg > newest.
        Res ack(uint32_t seg);
        // Bytes in seg now (0 when not held).
        uint32_t lenOf(uint32_t seg) const;

        uint32_t oldest() const { return _newest >= _slots ? _newest - _slots + 1 : 0; }
        uint32_t newest() const { return _newest; }
        uint32_t newestLen() const { return _meta ? _meta[_newest % _slots].len : 0; }
        uint32_t lost() const { return _lost; }
        uint32_t lostFrames() const { return _lostFrames; }
        uint32_t ackedUpTo() const { return _acked; }   // highest acked + 1, 0 none
        uint32_t slots() const { return _slots; }
        bool     ready() const { return _buf != nullptr; }

    private:
        uint8_t* _buf = nullptr;
        Slot*    _meta = nullptr;
        uint32_t _slots = 0, _seg = 0;
        uint32_t _newest = 0, _acked = 0;
        uint32_t _lost = 0, _lostFrames = 0;
    };
}
