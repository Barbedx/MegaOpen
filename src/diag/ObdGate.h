#pragma once
#include <stddef.h>
#include <stdint.h>

// The board as an OBD adapter (docs/design/obd-adapter.md, the owner's
// decisions of 2026-12-13): any request a diagnostic app asks for, to any ECU
// of the pair table, checked here before a single frame leaves. CarDiag owns
// the bus and runs one of these at a time beside its own reads (one queue);
// nothing here touches the hardware.
//
// The policy (owner, form #325):
//   * read tier, allowed whenever the adapter is switched on: `10 C0`,
//     `10 81` (and UDS `10 01` / `10 03`), `3E`, `21`, `22`, `17`, `18`, `19`,
//     `1A`, `12`, OBD-II modes 01 02 03 05 06 07 09 0A;
//   * modify tier, only armed (10 minutes) and standing: `14` and mode 04
//     (clear), `2E`, `3B`, `30`, `2F`, `31`, `32`, `33`, `27`, `11`, mode
//     08, and `23` (read memory by address: a read, but of any address,
//     RAM and calibration included; review 2026-12-13, under the arm);
//   * never: everything else, by name 34-37 (flashing), programming sessions
//     (`10 02` / `10 85` / `10 86` / `10 FA` ...), `28`, `85`, `11 40`;
//   * functional 0x7DF only for modes 01, 03, 07, 09.
// Addresses: 11-bit physical pairs of the Mégane II (X84) only, from the DDT
// files (`../ddt-db/x84`, send_id/recv_id); never 29-bit, never an id under
// 0x700 (pyren's table has some: broadcast ids on this car).
//
// ISO-TP both ways, up to 4095 bytes: a single frame or first frame plus
// consecutive frames out (paced by the ECU's flow control: block size and
// STmin), the reply reassembled with our flow control `30 00 00`. Frames are
// sent as the bytes given, no padding, as ClimDiag sends them.
//
// Pure (no Arduino): the host tests drive it with a fake send and clock.
namespace Diag
{
    namespace Obd
    {
        constexpr uint32_t FUNCTIONAL = 0x7DF;
        constexpr uint16_t MSG_MAX = 4095;
        constexpr uint32_t TIMEOUT_MIN_MS = 100, TIMEOUT_MAX_MS = 5000, TIMEOUT_DEFAULT_MS = 1000;
        constexpr uint32_t PENDING_MS = 5000;   // after `7F xx 78`

        // The reply id of a request id; 0: not in the table. 0x7DF -> 0x7E8
        // (the first of 0x7E8..0x7EF that answers is taken).
        uint32_t replyId(uint32_t tx);
        // The table, for /api/obd: count and the i-th request id.
        size_t   pairCount();
        uint32_t pairTx(size_t i);

        enum class Tier : uint8_t { Read, Modify, Never };
        Tier tierOf(const uint8_t* req, uint16_t n);

        enum class Verdict : uint8_t {
            Ok,
            Param,    // empty or longer than MSG_MAX
            Addr,     // the request id is not in the table
            Never,    // never sent (or not a mode 0x7DF may carry)
            Arm,      // the modify tier, not armed
            Moving,   // the modify tier, armed, but the car is not standing
        };
        Verdict check(uint32_t tx, const uint8_t* req, uint16_t n, bool armed, bool standing);
        // "obd_param", "obd_addr", ... ; "" for Ok.
        const char* code(Verdict v);

        // Frames a second for our own traffic: `rate` sustained, `burst` at
        // most at once.
        class Bucket {
        public:
            Bucket(uint16_t rate = 100, uint16_t burst = 200) : _rate(rate), _burst(burst), _tokens(burst) {}
            // Take `n` frames' worth; false (nothing taken) if not there yet.
            bool take(uint16_t n, uint32_t nowMs);
            uint16_t tokens(uint32_t nowMs);
        private:
            void refill(uint32_t nowMs);
            uint16_t _rate, _burst;
            uint32_t _tokens;
            uint32_t _at = 0;
            bool     _started = false;
        };

        // Standing, for the modify tier: a speed CAN decoded (never a value
        // pinned in the web UI), under 1 km/h (speedX100 < 100, km/h x100 as
        // SIG_SPEED), set within SPEED_MAX_AGE_MS, and the bus alive within
        // that time too (State::busSilent writes a fresh 0 when the bus stops:
        // the bus's own last frame tells it apart). stampMs / lastFrameMs 0:
        // never.
        constexpr uint32_t SPEED_MAX_AGE_MS = 1500;
        constexpr int32_t  STANDING_BELOW_X100 = 100;
        bool standing(bool pinned, uint32_t stampMs, int32_t speedX100, uint32_t lastFrameMs, uint32_t nowMs);

        // Frames a request of n bytes takes on the bus (FF + CFs, or one SF).
        uint16_t framesFor(uint16_t n);

        using SendFn = bool (*)(uint32_t id, const uint8_t* data, uint8_t len, void* ctx);

        class Transfer {
        public:
            enum class Status : uint8_t {
                Idle, Waiting, Ok, Negative, Timeout, Refused, SendFailed, Bad,
            };

            // buf: the reply's room (cap bytes, MSG_MAX for any reply).
            Transfer(SendFn send, void* ctx, uint8_t* buf, uint16_t cap)
                : _send(send), _ctx(ctx), _buf(buf), _cap(cap) {}

            // The one way out: check() first; anything but Ok sends nothing
            // (status Refused). One request at a time: Param while one waits.
            Verdict start(uint32_t tx, const uint8_t* req, uint16_t n, uint32_t nowMs,
                          uint32_t timeoutMs, bool armed, bool standing);
            void onFrame(uint32_t id, const uint8_t* d, uint8_t len, uint32_t nowMs);
            // Timeouts, and the consecutive frames of a long request.
            void tick(uint32_t nowMs);
            void clear() { _st = Status::Idle; }

            Status         status() const { return _st; }
            uint8_t        nrc() const { return _nrc; }
            const uint8_t* reply() const { return _buf; }
            uint16_t       replyLen() const { return _have; }
            uint32_t       tx() const { return _tx; }
            uint32_t       respId() const { return _rx; }
            // Our frames since start (for the bucket's bookkeeping).
            uint16_t       framesSent() const { return _sentFrames; }
            // The reply's own id is the one to watch now (0x7E8..0x7EF under 0x7DF).
            bool           wants(uint32_t id) const;
            static const char* statusId(Status s);

        private:
            enum class Out : uint8_t { Done, WaitFc, Sending };
            bool sendRaw(uint32_t id, const uint8_t* f, uint8_t n);
            void sendCfs(uint32_t nowMs);
            void finish(uint32_t nowMs);

            SendFn   _send;
            void*    _ctx;
            uint8_t* _buf;
            uint16_t _cap;
            Status   _st = Status::Idle;
            uint32_t _tx = 0, _rx = 0;
            bool     _functional = false;
            uint8_t  _sid = 0, _nrc = 0;
            // The request going out.
            const uint8_t* _req = nullptr;    // the caller's bytes, held until Out::Done
            uint16_t _reqN = 0, _reqOff = 0;
            uint8_t  _reqSeq = 0;
            Out      _out = Out::Done;
            uint8_t  _bs = 0, _bsLeft = 0;
            uint32_t _stminMs = 0, _nextCfAt = 0;
            uint16_t _sentFrames = 0;
            // The reply coming in.
            uint16_t _want = 0, _have = 0;
            uint8_t  _seq = 0;
            uint32_t _lastMs = 0, _limitMs = TIMEOUT_DEFAULT_MS, _timeoutMs = TIMEOUT_DEFAULT_MS;
        };
    }
}
