#pragma once
#include <stddef.h>
#include <stdint.h>

// ISO-TP on CAN A, the one implementation (docs/design/can-architecture.md
// §2.1, step 1): a request out as a single frame, or a first frame and
// consecutive frames paced by the ECU's flow control (block size, STmin);
// the reply reassembled into the caller's room, with our flow control
// `30 00 00` to its first frame; `7F xx 78` (response pending) waited out for
// PENDING_MS; every frame padded to 8 bytes with 00 (ISO 15765-4).
//
// NO POLICY HERE. Whoever starts a request has checked it first: the board's
// stop-frame and the app's requests, through Diag::Scheduler (src/diag/Scheduler.h):
// its ports check Diag::allowed (src/diag/EngStop.h) or Diag::Obd::check
// (src/diag/ObdGate.h) before a request is queued.
// Nothing else may call start().
//
// Pure (no Arduino): the host tests drive it with a fake send and clock.
namespace Diag
{
    // false: not sent (the controller refused, is listen-only, or its queue is full).
    using SendFn = bool (*)(uint32_t id, const uint8_t* data, uint8_t len, void* ctx);

    class IsoTp {
    public:
        enum class Status : uint8_t {
            Idle,        // nothing asked
            Waiting,     // the request is out, the reply not complete
            Ok,          // a positive reply (SID + 0x40) is in reply()
            Negative,    // `7F SID NRC`: nrc()
            Timeout,     // no frame for the limit
            Refused,     // the caller's policy said no: nothing was sent
            SendFailed,  // the controller did not take the frame
            Bad,         // a reply that is not ISO-TP sense (sequence, length)
        };
        static constexpr uint32_t PENDING_MS = 5000;   // after `7F xx 78`

        // buf: the reply's room, cap bytes.
        IsoTp(SendFn send, void* ctx, uint8_t* buf, uint16_t cap)
            : _send(send), _ctx(ctx), _buf(buf), _cap(cap) {}
        IsoTp(const IsoTp&) = delete;
        IsoTp& operator=(const IsoTp&) = delete;

        // One request at a time: false, nothing changed, while one waits.
        // rx 0: functional, the first of 0x7E8..0x7EF that answers (our flow
        // control to its id - 8). `req` must stay valid while Waiting (its
        // consecutive frames go out later). false also when the first frame
        // was not taken (SendFailed).
        bool start(uint32_t tx, uint32_t rx, const uint8_t* req, uint16_t n, uint32_t nowMs, uint32_t timeoutMs);
        // The reply's room for the next request (the scheduler gives each
        // client's own); ignored while one waits.
        void setRoom(uint8_t* buf, uint16_t cap) { if (_st != Status::Waiting) { _buf = buf; _cap = cap; } }
        // The caller's policy refused: Refused, no reply.
        void refuse();
        // Every frame of the bus may come here; only the reply's id is read.
        void onFrame(uint32_t id, const uint8_t* d, uint8_t len, uint32_t nowMs);
        // Timeouts, and the consecutive frames of a long request.
        void tick(uint32_t nowMs);
        // Back to Idle after a result was read.
        void clear() { _st = Status::Idle; }

        Status         status() const { return _st; }
        uint8_t        nrc() const { return _nrc; }
        const uint8_t* reply() const { return _buf; }
        uint16_t       replyLen() const { return _have; }
        uint32_t       tx() const { return _tx; }
        uint32_t       respId() const { return _rx; }
        uint16_t       framesSent() const { return _sentFrames; }
        bool           wants(uint32_t id) const;
        static const char* statusId(Status s);

    private:
        enum class Out : uint8_t { Done, WaitFc, Sending };
        void reset();
        bool sendRaw(uint32_t id, const uint8_t* f, uint8_t n);
        void sendCfs(uint32_t nowMs);
        void finish();

        SendFn   _send;
        void*    _ctx;
        uint8_t* _buf;
        uint16_t _cap;
        Status   _st = Status::Idle;
        uint32_t _tx = 0, _rx = 0;
        bool     _functional = false;
        uint8_t  _sid = 0, _nrc = 0;
        // The request going out.
        const uint8_t* _req = nullptr;
        uint16_t _reqN = 0, _reqOff = 0;
        uint8_t  _reqSeq = 0;
        Out      _out = Out::Done;
        uint8_t  _bs = 0, _bsLeft = 0;
        uint32_t _stminMs = 0, _nextCfAt = 0;
        uint16_t _sentFrames = 0;
        // The reply coming in.
        uint16_t _want = 0, _have = 0;
        uint8_t  _seq = 0;
        uint32_t _lastMs = 0, _limitMs = 0;
    };
}
