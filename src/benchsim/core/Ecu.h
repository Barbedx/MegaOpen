#pragma once
#include "Bench.h"

// The three ECUs MegaOpen reads on CAN A (src/diag/ClimDiag.h), as servers:
//   clim  0x744 -> 0x764  10 C0 / 10 81 / 3E, 21 C1, 21 90 (only in the 10 C0
//                         session, as the car's), 21 80 / C0 / C2 / A0
//   uch   0x745 -> 0x765  10 C0 / 10 81, 21 14 (indicator faults), 21 15
//   eng   0x7E0 -> 0x7E8  17 FF 00 (the fault codes) and every 21 xx of
//                         src/diag/S3000.h, in the default session
// Real ISO-TP: a reply over 7 bytes goes as a first frame, then waits for the
// tester's flow control (BS, STmin honoured; FS wait / overflow too) before
// its consecutive frames. Per ECU a mode: ok, pending (`7F sid 78` first, the
// reply PENDING_MS later), timeout (no answer at all), negative (`7F sid 22`).
namespace Bsim
{
    class CarSim;

    enum class EcuMode : uint8_t { Ok, Pending, Timeout, Negative };
    const char* ecuModeName(EcuMode m);
    bool        ecuModeByName(const char* s, EcuMode& out);

    // The transport of one ECU (server side).
    class IsoTpServer {
    public:
        static constexpr uint32_t FC_TIMEOUT_MS = 1000;
        IsoTpServer(uint32_t rx, uint32_t tx) : _rx(rx), _tx(tx) {}

        enum class In : uint8_t { None, Request, FlowControl, Bad };
        // A frame from the bus; Request: req()/reqLen() hold a whole single-frame request.
        In onFrame(const Msg& m, uint32_t now);
        const uint8_t* req() const { return _req; }
        uint8_t        reqLen() const { return _reqLen; }

        // Starts a reply (drops one still going). false: too long.
        bool send(const uint8_t* p, uint16_t n, uint32_t now, Port& out);
        // Consecutive frames due; true when the reply just ended with a flow-control timeout.
        bool tick(uint32_t now, Port& out);
        bool busy() const { return _st != St::Idle; }
        uint32_t rxId() const { return _rx; }
        uint32_t txId() const { return _tx; }

        uint32_t fcSeen = 0, fcTimeouts = 0, cfSent = 0, sendFails = 0, aborted = 0;
        uint8_t  lastFc[3] = {0, 0, 0};

    private:
        enum class St : uint8_t { Idle, WaitFc, Sending };
        void sendCf(uint32_t now, Port& out);

        uint32_t _rx, _tx;
        St       _st = St::Idle;
        uint8_t  _buf[256];
        uint16_t _n = 0, _pos = 0;
        uint8_t  _seq = 0, _bs = 0, _bsLeft = 0, _stMin = 0;
        uint32_t _deadline = 0, _nextCf = 0;
        uint8_t  _req[8];
        uint8_t  _reqLen = 0;
    };

    class Ecu {
    public:
        enum class Kind : uint8_t { Clim, Uch, Eng };
        static constexpr uint32_t PENDING_MS = 1500;      // `7F sid 78`, then the reply
        static constexpr uint32_t SESSION_MS = 5000;      // 10 C0 lapses without a request

        Ecu(Kind k, uint32_t rx, uint32_t tx) : _kind(k), _tp(rx, tx) {}
        const char* name() const;
        Kind        kind() const { return _kind; }
        void        setMode(EcuMode m) { _mode = m; }
        EcuMode     mode() const { return _mode; }

        // true: the frame was this ECU's (its request id).
        bool onFrame(const Msg& m, uint32_t now, const CarSim& car, Port& out, Log& log);
        void tick(uint32_t now, const CarSim& car, Port& out, Log& log);

        // The answer to a request, as the ECU would give it (no transport).
        uint16_t answer(const uint8_t* q, uint8_t n, const CarSim& car, uint32_t now, uint8_t* r, uint16_t cap);

        // UCH faults: bit 0 left, bit 1 right (DF013 / DF012 open circuit, present).
        void     setUchFaults(uint8_t f) { _uchFaults = f; }
        bool     extended() const { return _session; }

        uint32_t requests = 0, replies = 0, negatives = 0, pendings = 0, silent = 0;
        IsoTpServer& tp() { return _tp; }
        const IsoTpServer& tp() const { return _tp; }

    private:
        void reply(const uint8_t* r, uint16_t n, uint32_t now, Port& out, Log& log);

        Kind        _kind;
        IsoTpServer _tp;
        EcuMode     _mode = EcuMode::Ok;
        bool        _session = false;
        uint32_t    _sessionAt = 0;
        uint8_t     _uchFaults = 0;
        // A reply held back by pending mode.
        bool        _held = false;
        uint32_t    _heldAt = 0;
        uint8_t     _heldReq[8];
        uint8_t     _heldLen = 0;
    };
}
