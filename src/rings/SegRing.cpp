#include "SegRing.h"
#include <string.h>

namespace Rings
{
    void SegRing::begin(uint8_t* buf, Slot* meta, uint32_t slots, uint32_t segSize)
    {
        _buf = slots >= 2 && segSize ? buf : nullptr;
        _meta = meta;
        _slots = slots;
        _seg = segSize;
        _newest = _acked = _lost = _lostFrames = 0;
        if (_meta) for (uint32_t i = 0; i < slots; ++i) _meta[i] = Slot{0, 0};
    }

    void SegRing::grow(uint32_t len, uint32_t records)
    {
        if (!_buf) return;
        Slot& s = _meta[_newest % _slots];
        s.len = len > _seg ? _seg : len;
        s.records = records;
    }

    uint32_t SegRing::next()
    {
        if (!_buf) return 0;
        ++_newest;
        Slot& s = _meta[_newest % _slots];
        uint32_t gone = 0;
        // The slot held _newest - _slots: overwritten now.
        if (_newest >= _slots && _newest - _slots >= _acked) {
            ++_lost;
            _lostFrames += s.records;
            gone = s.records;
        }
        s = Slot{0, 0};
        return gone;
    }

    uint32_t SegRing::lenOf(uint32_t seg) const
    {
        if (!_buf || seg > _newest || seg < oldest()) return 0;
        return _meta[seg % _slots].len;
    }

    Res SegRing::read(uint32_t seg, uint32_t off, uint8_t* out, uint32_t max, uint32_t& n, bool& closed) const
    {
        n = 0;
        closed = false;
        if (!_buf || seg > _newest) return Res::Range;
        if (seg < oldest()) return Res::Gone;
        const uint32_t len = _meta[seg % _slots].len;
        if (off > len) return Res::Range;
        closed = seg < _newest;
        n = len - off < max ? len - off : max;
        if (n) memcpy(out, _buf + (size_t)(seg % _slots) * _seg + off, n);
        return Res::Ok;
    }

    Res SegRing::ack(uint32_t seg)
    {
        if (!_buf || seg > _newest) return Res::Range;
        if (seg + 1 > _acked) _acked = seg + 1;
        return Res::Ok;
    }
}
