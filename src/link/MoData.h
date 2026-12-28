#pragma once
#include <stddef.h>
#include <stdint.h>
#include "LinkFrame.h"

// The MO link's data channels of protocol 3 (mo-protocol-2.0.md §7-§9):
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

    // ---- the blackbox (§9) ---------------------------------------------------------
    // BB_PULL: u8 slot, 0, u16 0, u32 seq, u32 offset, u32 maxBytes.
    struct BbPull { uint8_t slot; uint32_t seq, offset, maxBytes; };
    bool parseBbPull(const uint8_t* p, size_t n, BbPull& out);
    // BB_ACK: u8 slot, 0, u16 0, u32 seq.
    bool parseBbAck(const uint8_t* p, size_t n, uint8_t& slot, uint32_t& seq);

    // BB_INFO: u8 n, 0, u16 0, then n entries of BB_ENTRY_LEN.
    struct BbEntry {
        uint8_t  slot = 0, state = 0, event = 0;
        uint32_t seq = 0, boot = 0, wall = 0, upMs = 0, dataLen = 0, crc32 = 0;
    };
    constexpr size_t BB_INFO_HEAD = 4;
    constexpr size_t BB_ENTRY_LEN = 28;
    void bbInfoHead(uint8_t n, uint8_t out[BB_INFO_HEAD]);
    void bbEntryPayload(const BbEntry& e, uint8_t out[BB_ENTRY_LEN]);

    // BB_DATA: u8 slot, 0, u16 0, u32 offset, then up to BB_DATA_MAX bytes.
    constexpr size_t BB_DATA_HEAD = 8;
    constexpr size_t BB_DATA_MAX = 1016;
    void bbDataHead(uint8_t slot, uint32_t offset, uint8_t out[BB_DATA_HEAD]);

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

    // ---- diagnostic request (§10) -------------------------------------------------
    // DIAG_REQ: u32 tx, u32 rx, u16 timeoutMs, u16 n, n request bytes. Bad:
    // shorter than its layout (RESULT bad). n and the timeout's range are the
    // request slot's (Diag::ReqSlot::submit, refused obd_param).
    struct DiagReq { uint32_t tx = 0, rx = 0; uint16_t timeoutMs = 0, n = 0; const uint8_t* req = nullptr; };
    constexpr size_t DIAG_REQ_HEAD = 12;
    constexpr uint16_t DIAG_REQ_MAX = 1012;
    bool parseDiagReq(const uint8_t* p, size_t n, DiagReq& out);

    // DIAG_RESP: u8 status, u8 code, u16 total, u16 offset, u16 0, u32
    // respId, then up to DIAG_RESP_MAX of the reply's bytes from `offset`.
    // The payload's length; the frame is the last (FIN) when offset + what
    // it carries reaches total.
    constexpr size_t DIAG_RESP_HEAD = 12;
    constexpr size_t DIAG_RESP_MAX = 1012;
    size_t diagRespFrame(uint8_t st, uint8_t code, uint16_t total, uint16_t offset, uint32_t respId,
                         const uint8_t* bytes, uint8_t* out, bool& last);

    // ---- the ELM channel (§11) -------------------------------------------------------
    // ELM_IN's bytes into lines: `\r` ends one, `\n` is ignored; a line over
    // ELM_LINE_MAX is dropped and said as `tooLong` at its `\r`.
    constexpr size_t ELM_LINE_MAX = 128;
    class ElmLines {
    public:
        using LineFn = void (*)(const char* line, bool tooLong, void* ctx);
        void feed(const uint8_t* d, size_t n, LineFn fn, void* ctx);
        void reset() { _n = 0; _over = false; }
    private:
        char   _buf[ELM_LINE_MAX + 1] = {};
        size_t _n = 0;
        bool   _over = false;
    };
    // ELM_OUT's FIN: the prompt `>` is in these bytes.
    bool elmPrompt(const uint8_t* d, size_t n);

    // ---- the fog test (§14b) -----------------------------------------------------
    // FOG_STAT: u8 state (0 not running, 1 running, 2 starting), u8 why
    // (Diag::FogTest::Why), u8 period ms, u8 tecNow (once a second, a test or not:
    // the other test's errors), u8 tec, u8 rec (the test's largest), u16 leftMs,
    // u32 sent, u16 uch, u16 upc, u16 upcOn, u16 changes.
    struct FogStat {
        uint8_t  state = 0, why = 0, period = 0, tecNow = 0, tec = 0, rec = 0;
        uint16_t leftMs = 0;
        uint32_t sent = 0;
        uint16_t uch = 0, upc = 0, upcOn = 0, changes = 0;
    };
    constexpr size_t FOG_STAT_LEN = 20;
    void fogStatPayload(const FogStat& s, uint8_t out[FOG_STAT_LEN]);

    inline void put16(uint8_t* p, uint16_t v) { p[0] = (uint8_t)v; p[1] = (uint8_t)(v >> 8); }
    inline void put32(uint8_t* p, uint32_t v) { put16(p, (uint16_t)v); put16(p + 2, (uint16_t)(v >> 16)); }

    // ---- the app's signals (§13) ---------------------------------------------------
    // SIG_SET: 1..SIG_SET_MAX entries of u8 nameLen (1..31), the name, u8 op
    // (0 set, 1 clear), i32 value. Every entry is judged on its own: `taken`
    // entries are to be applied; a refused one's bit is in `mask`.
    constexpr uint8_t SIG_SET_MAX = 32;
    struct SigEntry { uint8_t sig = 0; bool clear = false; bool taken = false; int32_t value = 0; };
    struct SigSetParse {
        Result   code = Result::Bad;   // Ok, SigUnknown, Range (unknown first), Bad: the payload is malformed
        uint32_t mask = 0;             // bit i = entry i refused
        uint8_t  n = 0;
    };
    SigSetParse parseSigSet(const uint8_t* p, size_t len, SigEntry out[SIG_SET_MAX]);
}
