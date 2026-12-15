#pragma once
#include <stddef.h>
#include <stdint.h>
#include "IsoTp.h"
#include "ObdGate.h"

// CAN A's one scheduler (docs/design/can-architecture.md §2.2): every request
// that leaves goes through here, one on the bus at a time, by the clients'
// priority. It owns the one Diag::IsoTp, the token bucket (all our frames),
// the gates (OTA trial, bus fault, quiet bus, a controller that will not
// transmit), normal mode as a lease, and the per-ECU hold of the OBD
// adapter (an ECU the app talks to is skipped by our polls).
//
// A client holds a Port (start / status / reply / clear): the app's (one
// request of Diag::ReqSlot at a time) and the board's stop-frame (2.0,
// src/diag/EngStop.h). start() checks the client's
// policy at once (Diag::allowed for ours, Diag::Obd::check for the app's)
// and queues the request; the scheduler sends it when its turn comes and the
// gates are open, and the reply lands in the port's own room.
//
// Pure (no Arduino): CarDiag.cpp is the glue that owns sendFrame and
// setTransmit (check_rules TX_CALLERS); the host tests use fakes.
namespace Diag
{
    class Scheduler;

    class Port {
    public:
        using Status = IsoTp::Status;

        // The board's own read of one ECU: allowed(tx, ...) first, single frame,
        // the reply in `room` (cap bytes), `timeoutMs` a frame.
        Port(uint32_t tx, uint32_t rx, uint8_t* room, uint16_t cap, uint32_t timeoutMs)
            : _app(false), _tx(tx), _rx(rx), _room(room), _cap(cap), _timeoutMs(timeoutMs) {}
        // The OBD adapter's: the pair, the room and the timeout per request.
        Port() : _app(true) {}
        // An app-path port that does not hold its ECU against our polls (the
        // DDT watch: a read every second would keep the engine's away for good).
        void noHold() { _holds = false; }
        // Ours, never kept waiting by the app's hold on its ECU: the engine
        // stop-frame, whose moment is the fault's. An app polling the engine
        // renews its hold for good (the bench, 2026-12-15: Check Injection with
        // Companion's engine poll on, no 17 FF 00 in 45 s).
        void urgent() { if (!_app) _urgent = true; }
        // Ours, another ECU for the next request (the other blocks share one
        // port); nothing while one waits.
        void setPair(uint32_t tx, uint32_t rx) { if (!_app && _st != Status::Waiting) { _tx = tx; _rx = rx; } }
        // Our port's reply room, given after construction (CarDiag puts it in PSRAM).
        void setRoom(uint8_t* room, uint16_t cap) { if (!_app && _st != Status::Waiting) { _room = room; _cap = cap; } }
        Port(const Port&) = delete;
        Port& operator=(const Port&) = delete;

        // Ours. false (nothing queued) while one waits, or allowed() says no
        // (Refused). true: queued, Waiting until the reply.
        bool start(const uint8_t* req, uint8_t n, uint32_t nowMs);
        // The app's: Obd::check() first, Refused unless Ok. `req` and `room`
        // stay the caller's and must live until the result. Param while one waits.
        Obd::Verdict startObd(uint32_t tx, const uint8_t* req, uint16_t n, uint8_t* room, uint16_t cap,
                              uint32_t nowMs, uint32_t timeoutMs, bool armed, bool standing);
        void clear() { if (_st != Status::Waiting) _st = Status::Idle; }
        // Exchange's callers tick; the scheduler keeps the time.
        void tick(uint32_t) {}

        Status         status() const { return _st; }
        uint8_t        nrc() const { return _nrc; }
        const uint8_t* reply() const { return _room; }
        uint16_t       replyLen() const { return _len; }
        uint32_t       tx() const { return _tx; }
        uint32_t       respId() const { return _respId; }
        bool           queued() const { return _queued; }
        // Why the scheduler did not send it: "quiet", "fault", "trial", "tx"; "" else.
        const char*    gate() const { return _gate; }
        static const char* statusId(Status s) { return IsoTp::statusId(s); }

    private:
        friend class Scheduler;
        void fail(Status s, const char* gate) { _queued = false; _st = s; _gate = gate; }

        bool           _app;
        bool           _holds = true;
        bool           _urgent = false;
        uint32_t       _tx = 0, _rx = 0;
        uint8_t*       _room = nullptr;
        uint16_t       _cap = 0;
        uint32_t       _timeoutMs = 0;
        uint8_t        _own[8] = {};          // our request bytes (single frame)
        const uint8_t* _req = nullptr;
        uint16_t       _n = 0;
        bool           _queued = false;
        Status         _st = Status::Idle;
        uint8_t        _nrc = 0;
        uint16_t       _len = 0;
        uint32_t       _respId = 0;
        const char*    _gate = "";
    };

    class Scheduler {
    public:
        // Normal mode on (the controller ACKs and may send) or back to
        // listen-only; false: refused (rate not locked, a latched fault).
        using TxFn = bool (*)(bool on, uint32_t nowMs, void* ctx);

        static constexpr uint8_t  MAX_PORTS = 8, MAX_HOLDS = 8, MAX_LEASES = 8;
        static constexpr uint32_t QUIET_MS = 2000;          // no frame for this long: the car is off
        static constexpr uint32_t APP_HOLD_MS = 10000;      // the app's ECU, after its last request

        Scheduler(SendFn send, TxFn tx, void* ctx) : _tp(send, ctx, nullptr, 0), _txFn(tx), _ctx(ctx) {}

        // Priority is the order of add(): the first added goes first.
        bool add(Port& p);

        // ---- the car task ----
        // Every frame of CAN A: the bus is alive; the reply's frames to the IsoTp.
        void frame(uint32_t id, const uint8_t* d, uint8_t len, uint32_t nowMs);
        // trial: an OTA image not confirmed; fault: the controller's latch;
        // transmitting: the controller's mode as it is now.
        void tick(uint32_t nowMs, bool trial, bool fault, bool transmitting);

        // A lease keeps normal mode until untilMs (0 drops it). key < MAX_LEASES.
        void lease(uint8_t key, uint32_t untilMs) { if (key < MAX_LEASES) _lease[key] = untilMs; }
        // The app's hold on an ECU (0x7DF holds 0x7E0); our ports to it wait.
        void hold(uint32_t ecu, uint32_t untilMs);
        bool held(uint32_t ecu, uint32_t nowMs) const;

        bool quiet(uint32_t nowMs) const { return !_anyFrame || (uint32_t)(nowMs - _lastFrameMs) >= QUIET_MS; }
        bool anyFrame() const { return _anyFrame; }
        uint32_t lastFrameMs() const { return _lastFrameMs; }
        bool transmitting() const { return _tx; }
        // Normal mode now, before a client's pass (its own "refused" when not):
        // false when the controller will not (rate not locked, a latched fault).
        bool ensureTx(uint32_t nowMs);
        // A request on the bus, or one queued.
        bool busy() const;
        const Port* inFlight() const { return _cur; }
        Obd::Bucket& bucket() { return _bucket; }

        struct Stats { uint32_t sent = 0, gated = 0, txOn = 0, txOff = 0; };
        const Stats& stats() const { return _st; }

    private:
        bool leased(uint32_t now) const;
        void finish(uint32_t now);
        void failQueued(const char* why);

        IsoTp    _tp;
        TxFn     _txFn;
        void*    _ctx;
        Port*    _ports[MAX_PORTS] = {};
        uint8_t  _n = 0;
        Port*    _cur = nullptr;
        uint32_t _curAt = 0;
        bool     _anyFrame = false;
        uint32_t _lastFrameMs = 0;
        bool     _tx = false;
        uint32_t _lease[MAX_LEASES] = {};
        struct Hold { uint32_t ecu = 0, until = 0; };
        Hold     _holds[MAX_HOLDS];
        Obd::Bucket _bucket;
        Stats    _st;
    };
}
