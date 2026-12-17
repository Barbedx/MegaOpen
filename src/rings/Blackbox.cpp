#include "Blackbox.h"
#include <string.h>

namespace Rings
{
    namespace Bb
    {
        namespace
        {
            void put16(uint8_t* p, uint16_t v) { p[0] = (uint8_t)v; p[1] = (uint8_t)(v >> 8); }
            void put32(uint8_t* p, uint32_t v) { put16(p, (uint16_t)v); put16(p + 2, (uint16_t)(v >> 16)); }
            uint16_t get16(const uint8_t* p) { return (uint16_t)(p[0] | (p[1] << 8)); }
            uint32_t get32(const uint8_t* p) { return (uint32_t)get16(p) | ((uint32_t)get16(p + 2) << 16); }
            bool allFF(const uint8_t* p, size_t n)
            {
                for (size_t i = 0; i < n; ++i) if (p[i] != 0xFF) return false;
                return true;
            }
            bool allZero(const uint8_t* p, size_t n)
            {
                for (size_t i = 0; i < n; ++i) if (p[i] != 0) return false;
                return true;
            }
        }

        const char* eventName(Event e)
        {
            switch (e) {
                case Event::Eng181: return "eng181";
                case Event::Eng551: return "eng551";
                case Event::Menu:   return "menu";
                case Event::App:    return "app";
                case Event::Sleep:  return "sleep";
                default:            return "";
            }
        }

        const char* stateName(State s)
        {
            switch (s) {
                case State::Empty:   return "empty";
                case State::Erasing: return "erasing";
                case State::Writing: return "writing";
                case State::Dumped:  return "dumped";
                case State::Taken:   return "taken";
            }
            return "?";
        }

        // Layout (mo-protocol-2.0.md §9): 0 magic[8], 8 u32 seq, 12 u8 event,
        // 13 u8 slot, 14 u16 hdrLen, 16 u32 boot, 20 u32 wall, 24 u32 upMs |
        // 28 u32 dataLen, 32 u32 crc32, 36 u16 stopLen, 38..59 zeros | 60 u32
        // the ack mark.
        void encodeHead(const Header& h, uint8_t out[HDR])
        {
            memset(out, 0, HDR);
            memcpy(out, MAGIC, sizeof(MAGIC));
            put32(out + 8, h.seq);
            out[12] = h.event;
            out[13] = h.slot;
            put16(out + 14, (uint16_t)HDR);
            put32(out + 16, h.boot);
            put32(out + 20, h.wall);
            put32(out + 24, h.upMs);
            put32(out + 28, h.dataLen);
            put32(out + 32, h.crc32);
            put16(out + 36, h.stopLen);
            put32(out + ACK_OFF, h.taken ? 0 : 0xFFFFFFFFu);
        }

        Head parseHead(const uint8_t in[HDR], Header& o)
        {
            o = Header();
            if (allFF(in, HDR)) return Head::Blank;
            if (memcmp(in, MAGIC, sizeof(MAGIC)) != 0 || get16(in + 14) != HDR) return Head::Garbage;
            o.seq = get32(in + 8);
            o.event = in[12];
            o.slot = in[13];
            o.boot = get32(in + 16);
            o.wall = get32(in + 20);
            o.upMs = get32(in + 24);
            // The end part: all FF while the dump runs (a power cut then).
            if (allFF(in + HEAD_START, ACK_OFF - HEAD_START)) return Head::Partial;
            if (!allZero(in + 38, ACK_OFF - 38)) return Head::Garbage;
            o.dataLen = get32(in + 28);
            o.crc32 = get32(in + 32);
            o.stopLen = get16(in + 36);
            const uint32_t mark = get32(in + ACK_OFF);
            if (mark != 0 && mark != 0xFFFFFFFFu) return Head::Garbage;
            o.taken = mark == 0;
            if (o.stopLen > o.dataLen) return Head::Garbage;
            return Head::Valid;
        }

        uint32_t crc32(const uint8_t* d, size_t n, uint32_t crc)
        {
            crc = ~crc;
            for (size_t i = 0; i < n; ++i) {
                crc ^= d[i];
                for (int k = 0; k < 8; ++k) crc = (crc >> 1) ^ (0xEDB88320u & (0u - (crc & 1u)));
            }
            return ~crc;
        }

        // ---- PageBuf -------------------------------------------------------------
        void PageBuf::begin(uint32_t at, uint32_t skip)
        {
            _at = at;
            _crc = 0;
            _total = 0;
            _fill = skip < PAGE ? skip : 0;
            memset(_page, 0xFF, _fill);
        }

        size_t PageBuf::put(const uint8_t* d, size_t n)
        {
            const size_t k = n < PAGE - _fill ? n : PAGE - _fill;
            if (!k) return 0;
            memcpy(_page + _fill, d, k);
            _crc = crc32(d, k, _crc);
            _fill += (uint32_t)k;
            _total += (uint32_t)k;
            return k;
        }

        void PageBuf::flush()
        {
            if (_fill && _fill < PAGE) memset(_page + _fill, 0xFF, PAGE - _fill);
            if (_fill) _fill = PAGE;
        }

        // ---- Slots ----------------------------------------------------------------
        void Slots::begin(uint8_t n, uint32_t slotBytes)
        {
            _n = n > MAX_SLOTS ? MAX_SLOTS : n;
            _bytes = slotBytes - slotBytes % SECTOR;
            _next = 1;
            _noSlot = 0;
            _erasedSectors = 0;
            for (S& s : _s) s = S();
            // Until load() says otherwise: unknown content, erased first.
            for (uint8_t i = 0; i < _n; ++i) { _s[i].h.slot = i; toErase(_s[i], false); }
        }

        void Slots::toErase(S& s, bool needMark, uint32_t sectors)
        {
            const uint32_t all = _bytes / SECTOR;
            s.st = needMark ? State::Taken : State::Erasing;
            s.marked = !needMark;
            s.eraseTotal = sectors && sectors < all ? sectors : all;
            s.eraseNext = s.eraseTotal;
        }

        uint32_t Slots::dumpSectors(const Header& h) const
        {
            const uint64_t used = (uint64_t)HDR + h.dataLen;
            return (uint32_t)((used + SECTOR - 1) / SECTOR);
        }

        void Slots::load(uint8_t slot, Head k, const Header& h)
        {
            if (slot >= _n) return;
            S& s = _s[slot];
            if (k == Head::Valid || k == Head::Partial) {
                if (h.seq + 1 > _next) _next = h.seq + 1;
            }
            switch (k) {
                case Head::Blank:
                    s = S();
                    s.h.slot = slot;
                    return;
                case Head::Valid:
                    s.h = h;
                    s.h.slot = slot;
                    if (h.dataLen > _bytes - HDR) { s.h = Header(); s.h.slot = slot; toErase(s, false); return; }
                    if (h.taken) { toErase(s, false, dumpSectors(h)); s.st = State::Taken; return; }
                    s.st = State::Dumped;
                    s.marked = false;
                    s.eraseNext = 0;
                    return;
                case Head::Partial:
                case Head::Garbage:
                    s.h = Header();
                    s.h.slot = slot;
                    toErase(s, false);
                    return;
            }
        }

        Head blankTrust(Head k, bool erasedBefore, bool sectorBlank)
        {
            if (k == Head::Blank && !(erasedBefore && sectorBlank)) return Head::Garbage;
            return k;
        }

        Slots::Start Slots::start(Event e, uint32_t boot, uint32_t wall, uint32_t upMs, uint8_t& slotOut, uint32_t& seqOut)
        {
            if (writing()) return Start::Busy;
            for (uint8_t i = 0; i < _n; ++i) {
                S& s = _s[i];
                if (s.st != State::Empty) continue;
                s.st = State::Writing;
                s.h = Header();
                s.h.seq = _next++;
                s.h.event = (uint8_t)e;
                s.h.slot = i;
                s.h.boot = boot;
                s.h.wall = wall;
                s.h.upMs = upMs;
                slotOut = i;
                seqOut = s.h.seq;
                return Start::Ok;
            }
            ++_noSlot;
            return Start::NoSlot;
        }

        void Slots::written(uint8_t slot, uint32_t dataLen, uint32_t crc, uint16_t stopLen)
        {
            if (slot >= _n || _s[slot].st != State::Writing) return;
            S& s = _s[slot];
            s.h.dataLen = dataLen;
            s.h.crc32 = crc;
            s.h.stopLen = stopLen;
            s.st = State::Dumped;
        }

        void Slots::failed(uint8_t slot)
        {
            if (slot >= _n || _s[slot].st != State::Writing) return;
            toErase(_s[slot], false);
        }

        bool Slots::writing() const
        {
            for (uint8_t i = 0; i < _n; ++i) if (_s[i].st == State::Writing) return true;
            return false;
        }

        bool Slots::ack(uint8_t slot, uint32_t seq)
        {
            if (!pullable(slot, seq)) return false;
            S& s = _s[slot];
            if (s.st == State::Dumped) toErase(s, true, dumpSectors(s.h));
            return true;
        }

        bool Slots::pullable(uint8_t slot, uint32_t seq) const
        {
            if (slot >= _n) return false;
            const S& s = _s[slot];
            if (s.h.seq != seq) return false;
            // A taken slot whose erase has begun is gone.
            if (s.st == State::Taken) return s.eraseNext == s.eraseTotal;
            return s.st == State::Dumped;
        }

        int Slots::markDue() const
        {
            for (uint8_t i = 0; i < _n; ++i)
                if (_s[i].st == State::Taken && !_s[i].marked) return i;
            return -1;
        }

        void Slots::marked(uint8_t slot)
        {
            if (slot < _n && _s[slot].st == State::Taken) _s[slot].marked = true;
        }

        bool Slots::eraseDue(uint8_t& slot, uint32_t& offset) const
        {
            // One slot at a time: the one already under way, else the first due.
            int pick = -1;
            for (uint8_t i = 0; i < _n && pick < 0; ++i) {
                const S& s = _s[i];
                if (s.st == State::Erasing && s.eraseNext && s.eraseNext < s.eraseTotal) pick = i;
            }
            for (uint8_t i = 0; i < _n && pick < 0; ++i) {
                const S& s = _s[i];
                if ((s.st == State::Erasing || (s.st == State::Taken && s.marked)) && s.eraseNext) pick = i;
            }
            if (pick < 0) return false;
            slot = (uint8_t)pick;
            offset = (_s[pick].eraseNext - 1) * SECTOR;
            return true;
        }

        bool Slots::eraseNow(bool busBusy) const
        {
            if (!busBusy) return true;
            for (uint8_t i = 0; i < _n; ++i) if (_s[i].st == State::Empty) return false;
            return true;
        }

        void Slots::eraseBegins(uint8_t slot)
        {
            if (slot >= _n) return;
            S& s = _s[slot];
            if (s.st == State::Taken && s.eraseNext) s.st = State::Erasing;
        }

        void Slots::erased(uint8_t slot)
        {
            if (slot >= _n) return;
            S& s = _s[slot];
            if ((s.st != State::Erasing && s.st != State::Taken) || !s.eraseNext) return;
            s.st = State::Erasing;
            --s.eraseNext;
            ++_erasedSectors;
            if (!s.eraseNext) {
                s = S();
                s.h.slot = slot;
            }
        }
    }
}
