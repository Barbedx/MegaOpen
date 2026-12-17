#pragma once
#include <stddef.h>
#include <stdint.h>

// The blackbox (megaopen-2.0.md §14 decision 6a, mo-protocol-2.0.md §9): on
// an event the PSRAM CAN ring is copied once into a raw flash slot, so it
// survives a power cut. Pure: the slot states, the header, the page buffer
// and the CRC; no flash, no lock (the edge, src/app/Blackbox.cpp, holds both).
// Host-tested in test/test_rings.
//
// A slot on flash: a 64-byte header, then the data (the engine's `17 FF 00`
// reply, stopLen bytes, then capture v2 segments back to back).
//
// What the flash says about a slot, read from its header alone at start
// (never the data, so start time does not depend on what is stored):
//   * all 0xFF             -> empty, but only when this scheme erased the
//                             slot before (an NVS bit a slot, set when its
//                             erase-ahead finished) and the header's whole
//                             sector reads 0xFF (blankTrust()). The erase-ahead
//                             clears the header's sector LAST, so then the
//                             whole slot is erased. A blank header on content
//                             from before 2.0 (the 1.x littlefs lay here) or a
//                             power cut in the header sector's own erase is
//                             erased like garbage.
//   * magic, the end part
//     not yet written       -> a dump a power cut stopped: erased again.
//   * magic, whole, ack
//     mark 0xFFFFFFFF       -> dumped (the app has not taken it).
//   * magic, whole, ack 0   -> taken: erased ahead.
//   * anything else         -> garbage (what the partition held before 2.0):
//                             erased.
// The header is programmed in two parts on erased flash (bits only go 1->0):
// HEAD_START bytes at the event's start, the rest when the data is written;
// the ack mark is programmed to 0 when the app acks. Nothing is erased at an
// event; the erase-ahead clears a taken slot one sector at a time, the last
// sector first and the header's sector last.
// A taken dump is erased only over the sectors it wrote (header + dataLen): a
// dump starts only in an empty, whole-erased slot, so the rest is still 0xFF
// (a 200 kB dump frees its slot in ~50 s, not the whole 4 MB's ~17 min).
// Garbage, a partial and a failed dump are erased whole.
namespace Rings
{
    namespace Bb
    {
        constexpr uint32_t HDR = 64;
        constexpr uint32_t PAGE = 256;            // one page program
        constexpr uint32_t SECTOR = 4096;         // one erase
        constexpr uint8_t  MAX_SLOTS = 4;
        constexpr uint32_t HEAD_START = 28;       // magic .. upMs: written at the event
        constexpr uint32_t ACK_OFF = 60;          // u32 ack mark: FF.. until acked, then 0
        constexpr char     MAGIC[8] = {'M', 'O', 'B', 'B', '1', 0, 0, 0};

        // mo-protocol-2.0.md §9's numbers.
        enum class State : uint8_t { Empty = 0, Erasing = 1, Writing = 2, Dumped = 3, Taken = 4 };
        // Sleep (#470): the accessories and the ignition off, then the bus quiet (Rings::BodyMarks).
        enum class Event : uint8_t { None = 0, Eng181 = 1, Eng551 = 2, Menu = 3, App = 4, Sleep = 5 };
        const char* eventName(Event e);           // "eng181", "eng551", "menu", "app", "sleep", ""
        const char* stateName(State s);           // "empty", "erasing", ...

        struct Header {
            uint32_t seq = 0;
            uint8_t  event = 0, slot = 0;
            uint32_t boot = 0, wall = 0, upMs = 0;
            uint32_t dataLen = 0, crc32 = 0;
            uint16_t stopLen = 0;
            bool     taken = false;               // the ack mark is programmed
        };
        // The whole 64 bytes as a finished dump writes them: the ack mark
        // 0xFFFFFFFF (or 0 when h.taken).
        void encodeHead(const Header& h, uint8_t out[HDR]);

        enum class Head : uint8_t { Blank, Valid, Partial, Garbage };
        Head parseHead(const uint8_t in[HDR], Header& out);
        // A Blank header counts as Blank only when the slot was erased by this
        // scheme before (erasedBefore) and its header's sector is all 0xFF
        // (sectorBlank); else it is Garbage (erased before use).
        Head blankTrust(Head k, bool erasedBefore, bool sectorBlank);

        // CRC-32/IEEE (as java.util.zip.CRC32), incremental: start at 0.
        uint32_t crc32(const uint8_t* d, size_t n, uint32_t crc = 0);

        // The data's bytes into whole pages: put() takes what fits the page,
        // counts the CRC; a full page (or the last, flush()) is programmed by
        // the caller at `at()`, which then calls programmed().
        class PageBuf {
        public:
            // at: the first page's flash offset; its first `skip` bytes are
            // not data (the slot's header, programmed apart) and go as 0xFF.
            void begin(uint32_t at, uint32_t skip = 0);
            size_t put(const uint8_t* d, size_t n);
            bool full() const { return _fill == PAGE; }
            bool empty() const { return _fill == 0; }
            // The last page: the rest stays 0xFF (as erased; no bit programmed).
            void flush();
            const uint8_t* page() const { return _page; }
            uint32_t at() const { return _at; }
            void programmed() { _at += PAGE; _fill = 0; }
            uint32_t crc() const { return _crc; }
            uint32_t total() const { return _total; }   // data bytes put

        private:
            uint8_t  _page[PAGE];
            uint32_t _at = 0, _fill = 0, _crc = 0, _total = 0;
        };

        // The slots' states. Every flash step is the edge's; this says which.
        class Slots {
        public:
            // n slots of slotBytes each (a multiple of SECTOR), at start.
            void begin(uint8_t n, uint32_t slotBytes);
            // A slot's header as read at start. The next seq is past every
            // valid header's and at least seqFloor (NVS: never reused even
            // when every slot was erased).
            void load(uint8_t slot, Head k, const Header& h);
            void seqFloor(uint32_t floor) { if (floor > _next) _next = floor; }

            // ---- an event -------------------------------------------------
            enum class Start : uint8_t { Ok, NoSlot, Busy };
            // An empty slot becomes Writing with the next seq; its header
            // gets these fields. slotOut, seqOut: which.
            Start start(Event e, uint32_t boot, uint32_t wall, uint32_t upMs, uint8_t& slotOut, uint32_t& seqOut);
            // The dump is on flash: dataLen bytes, crc, stopLen.
            void written(uint8_t slot, uint32_t dataLen, uint32_t crc, uint16_t stopLen);
            // The dump failed (a flash error): the slot is erased again.
            void failed(uint8_t slot);
            bool writing() const;

            // ---- the app ----------------------------------------------------
            // BB_ACK: Dumped or Taken with this seq -> Taken. False: gone.
            bool ack(uint8_t slot, uint32_t seq);
            // BB_PULL may read it: Dumped or Taken with this seq.
            bool pullable(uint8_t slot, uint32_t seq) const;

            // ---- the erase-ahead (the edge's worker) -------------------------
            // The ack mark to program first (a taken slot's), -1 none.
            int markDue() const;
            void marked(uint8_t slot);
            // The next sector to erase: its slot and its offset in the slot;
            // false when none is due. The last sector first, the header's last.
            bool eraseDue(uint8_t& slot, uint32_t& offset) const;
            // Whether the erase-ahead runs now. A sector erase stalls the flash
            // cache on both cores (tens of ms, no auto-suspend in this IDF), and
            // with it the CAN A drain: while the bus is busy it runs only when
            // no slot is empty (the next event would have nowhere to go).
            bool eraseNow(bool busBusy) const;
            // The edge is about to erase that slot's sector (before the flash
            // erase, under the same lock as pullable()): a taken slot is gone
            // from here on, so a read racing the erase never passes.
            void eraseBegins(uint8_t slot);
            // That sector is erased; the slot is Empty after its sector 0.
            void erased(uint8_t slot);
            // The next seq would pass this once the slot being erased drops
            // its header: what the edge keeps in NVS before that erase.
            uint32_t nextSeq() const { return _next; }

            // ---- the view (BB_INFO) ---------------------------------------------
            uint8_t count() const { return _n; }
            uint32_t slotBytes() const { return _bytes; }
            State state(uint8_t slot) const { return slot < _n ? _s[slot].st : State::Empty; }
            const Header& header(uint8_t slot) const { return _s[slot < _n ? slot : 0].h; }
            uint32_t noSlot() const { return _noSlot; }   // events with no empty slot
            uint32_t erasedSectors() const { return _erasedSectors; }

        private:
            struct S {
                State    st = State::Empty;
                Header   h;
                bool     marked = false;          // Taken: the ack mark is on flash
                uint32_t eraseNext = 0;           // Erasing / Taken: sectors left (the next is eraseNext - 1)
                uint32_t eraseTotal = 0;          // the sectors this erase clears (eraseNext's start)
            };
            // sectors: how many from the slot's start; 0 = the whole slot.
            void toErase(S& s, bool needMark, uint32_t sectors = 0);
            // The sectors a whole dump wrote (header + dataLen): only those
            // need an erase, the rest of the slot was erased before the dump.
            uint32_t dumpSectors(const Header& h) const;
            S        _s[MAX_SLOTS];
            uint8_t  _n = 0;
            uint32_t _bytes = 0, _next = 1, _noSlot = 0, _erasedSectors = 0;
        };
    }
}
