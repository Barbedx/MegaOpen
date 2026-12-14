#pragma once
#include <stddef.h>
#include <stdint.h>

// The MO link's data channels of protocol 3 (mo-protocol-2.0.md §7, §8):
// the live CAN stream's queue and batches, the ring messages' payloads, the
// pacing of ring data. Pure, no lock (the callers hold theirs): host-tested
// in test/test_rings.
namespace Link
{
    // ---- live CAN (§7) ---------------------------------------------------------
    struct LiveRec {
        uint64_t us;          // uptime µs
        uint32_t w;           // id | bus<<29 | ext<<31 (CapFormat::idWord)
        uint8_t  len;         // 0..8
        uint8_t  flags;       // bit 0 TX, bit 1 RTR
        uint8_t  data[8];
    };
    constexpr uint8_t LIVE_TX = 0x01, LIVE_RTR = 0x02;

    // A fixed queue of records in the caller's memory: the producers push,
    // the link task takes. Full: the record is dropped and counted.
    class LiveQueue {
    public:
        void begin(LiveRec* buf, uint32_t cap) { _b = buf; _cap = cap; clear(); }
        void clear() { _head = _n = 0; _dropped = 0; }
        bool push(const LiveRec& r);
        uint32_t size() const { return _n; }
        const LiveRec& front() const { return _b[_head]; }
        void pop() { if (_n) { _head = _head + 1 == _cap ? 0 : _head + 1; --_n; } }
        uint32_t dropped() const { return _dropped; }
    private:
        LiveRec* _b = nullptr;
        uint32_t _cap = 0, _head = 0, _n = 0, _dropped = 0;
    };

    // CAN_START's payload: buses (bit 0 CAN A, bit 1 panel), flags (bit 0
    // the board's own TX), batchMs (5..100; 0 = 20). False: bad.
    struct LiveCfg { uint8_t buses = 0, flags = 0; uint16_t batchMs = 20; };
    bool parseCanStart(const uint8_t* p, size_t n, LiveCfg& out);

    constexpr size_t   LIVE_HEAD = 16;
    constexpr size_t   LIVE_REC = 18;
    constexpr uint16_t LIVE_MAX = 56;
    constexpr uint32_t LIVE_IDLE_MS = 1000;   // an empty batch this often on a silent bus

    // When a batch is due: 56 records, batchMs since its first, or an empty one a second.
    bool liveDue(uint32_t count, uint64_t firstUs, uint64_t lastSentUs, uint64_t nowUs, uint16_t batchMs);
    // The CAN_FRAMES payload from the front of q (up to 56 records, taken
    // off q) into out (LIVE_HEAD + 56 * LIVE_REC bytes); its length.
    size_t liveBatch(LiveQueue& q, uint64_t nowUs, uint32_t dropped, uint8_t* out);

    // ---- rings (§8) ------------------------------------------------------------
    struct RingPull { uint8_t ring; uint32_t seg, offset, maxBytes; };
    bool parseRingPull(const uint8_t* p, size_t n, RingPull& out);
    // RING_ACK: ring, seg. RING_STAT: ring.
    bool parseRingAck(const uint8_t* p, size_t n, uint8_t& ring, uint32_t& seg);

    struct RingInfo {
        uint8_t  ring, flags;
        uint32_t oldest, newest, newestLen, lost, lostFrames, ackedUpTo;
    };
    constexpr size_t RING_INFO_LEN = 28;
    void ringInfoPayload(const RingInfo& i, uint8_t out[RING_INFO_LEN]);

    constexpr size_t RING_DATA_HEAD = 12;
    constexpr size_t RING_DATA_MAX = 1012;
    constexpr uint8_t RING_CLOSED = 0x01;
    void ringDataHead(uint8_t ring, uint8_t flags, uint32_t seg, uint32_t offset, uint8_t out[RING_DATA_HEAD]);

    // At most `rate` bytes a second, counted over 100 ms windows: the rings'
    // and the blackbox's data, last on the link (§16).
    class Pacer {
    public:
        explicit Pacer(uint32_t bytesPerSec = 200000) : _per(bytesPerSec / 10) {}
        bool may(uint32_t nowMs) { roll(nowMs); return _used < _per; }
        void spent(uint32_t nowMs, uint32_t n) { roll(nowMs); _used += n; }
    private:
        void roll(uint32_t nowMs) { if (nowMs - _at >= 100) { _at = nowMs; _used = 0; } }
        uint32_t _per, _at = 0, _used = 0;
    };

    inline void put16(uint8_t* p, uint16_t v) { p[0] = (uint8_t)v; p[1] = (uint8_t)(v >> 8); }
    inline void put32(uint8_t* p, uint32_t v) { put16(p, (uint16_t)v); put16(p + 2, (uint16_t)(v >> 16)); }
}
