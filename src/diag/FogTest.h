#pragma once
#include <stddef.h>
#include <stdint.h>
#include "IsoTp.h"

// «Тест протитуманок», the one broadcast frame the board ever sends on CAN A
// (the owner's exception, 2026-12-28, form #688, for this frame and this test
// only; CLAUDE.md «Rules»): does the UPC switch the front fogs on when the
// UCH's 0x60D is followed by ours?
//
// Not a "send a frame" command. The board takes the LAST 0x60D heard from the
// UCH and sets two bits in it, everything else (key, doors, locks, indicators,
// dipped) as the UCH said it (X84 matrix v84.05, `UCH_GeneralStatus`; our logs:
// boot 2151, can-000225, `06 16` -> `06 17`):
//   byte 0 0x04  «Demande feux de position»
//   byte 1 0x01  «Demande feux de brouillard avant»
// A controller in normal mode never receives its own frames, so every 0x60D
// that comes in frame() is the UCH's.
//
// The rate. The UCH sends every 100 ms, plus one frame at a change; ours goes
// right after each of them and then every 10 ms, so the UCH's "off" stands for
// a millisecond or two. 5 s in, if the UPC does not hold the fogs, every 5 ms.
// A frame of 8 bytes is at most 135 bits = 0.27 ms at 500k: 2.7 % of the bus
// at 10 ms, 5.4 % at 5 ms, over the car's own ~20 %.
//
// Two nodes with one id: both starting at the same moment is a bit error for
// both. So nothing of ours goes while the UCH's next frame is due (GUARD_MS
// round 100 ms after either of its last two frames: the last may be the extra
// one of a change), and the controller sends each frame once, never repeated
// (Mcp2518Source, `once`): a clash is one error and the UCH's repeat goes
// alone. Any transmit error ends the test.
//
// It ends by itself: 20 s, the car moves, the key off, no 0x60D for 300 ms, a CAN
// error, a diagnostic request that must go (the engine's stop-frame),
// the app silent for 3 s or gone. Nothing starts it but the app's FOG_TEST.
//
// Pure (no Arduino): CarDiag.cpp runs it on the car task; test_fogtest.
namespace Diag
{
    class FogTest {
    public:
        static constexpr uint32_t ID = 0x60D, UPC_ID = 0x625;
        static constexpr uint8_t  POSITION = 0x04, FOG_FRONT = 0x01;   // 0x60D byte 0, byte 1
        static constexpr uint8_t  UPC_FOG = 0x08;                      // 0x625 byte 1, «Etat feux de brouillard avant»
        static constexpr uint32_t RUN_MS = 20000;
        static constexpr uint32_t STALE_MS = 300;      // no 0x60D of the UCH's
        static constexpr uint32_t KEEP_MS = 3000;      // no word from the app
        static constexpr uint32_t UCH_MS = 100, GUARD_MS = 6;
        static constexpr uint32_t PERIOD_MS = 10, FAST_MS = 5;
        static constexpr uint32_t FAST_AT_MS = 5000, STEADY_MS = 2000;
        static constexpr uint32_t REFUSED_MS = 100;    // the controller takes nothing this long

        enum class Why : uint8_t {
            None = 0,    // running, or never run
            Time,        // the 20 s are over
            Stopped,     // the app's stop
            Link,        // the app silent or gone
            Moving,      // not standing (or the speed not known)
            Asleep,      // no fresh 0x60D
            CanError,    // a transmit error, a latched fault
            TxRefused,   // the controller takes no frame, no normal mode
            Busy,        // a diagnostic request on the bus
            AlreadyOn,   // the driver has the fogs on: nothing to see
            KeyOff,      // the UCH says acc and ignition off
        };
        static const char* whyName(Why w);

        // sendFrame of CarDiag.cpp; ctx its own.
        FogTest(SendFn send, void* ctx) : _send(send), _ctx(ctx) {}

        // Every frame of CAN A.
        void frame(uint32_t id, const uint8_t* d, uint8_t len, uint32_t nowMs);

        // May it start now: None, or why not (nothing changes).
        Why  ready(uint32_t nowMs, bool standing) const;
        // ready() was None and the controller is in normal mode, one shot.
        void start(uint32_t nowMs);
        // The app's word: it is still there.
        void keep(uint32_t nowMs) { _keepAt = nowMs; }
        void stop(Why w);

        // One pass: the ends, then at most one frame. canError: the transmit
        // error counter is not 0, or a fault is latched. busy: a diagnostic request
        // waits for the bus (the engine's stop-frame): the test gives way.
        void tick(uint32_t nowMs, bool standing, bool canError, bool busy = false);

        // The frame of ours from the UCH's.
        static void compose(const uint8_t uch[8], uint8_t out[8]);

        bool     running() const { return _on; }
        Why      why() const { return _why; }
        uint32_t leftMs(uint32_t nowMs) const;
        uint8_t  period() const { return (uint8_t)_period; }

        struct Stats {
            uint32_t sent = 0;        // ours, taken by the controller
            uint32_t refused = 0;     // not taken (its queue full): tried again on the next pass
            uint16_t uch = 0;         // the UCH's 0x60D during the test
            uint16_t upc = 0;         // the UPC's 0x625 during the test
            uint16_t upcOn = 0;       // ... with the front fogs on
            uint16_t changes = 0;     // the UPC's fog bit changed
        };
        const Stats& stats() const { return _st; }

    private:
        bool guarded(uint32_t nowMs) const;
        // 0x60D byte 1: 0x02 acc, 0x04 ignition (SIG_KEY_ACC, SIG_KEY_ON), as CarDiag's keyOff().
        bool keyOff() const { return (_uch[1] & 0x06) == 0; }

        SendFn   _send;
        void*    _ctx;
        uint8_t  _uch[8] = {};
        bool     _have = false;
        uint32_t _at = 0, _prevAt = 0;     // the UCH's last two frames
        bool     _on = false;
        Why      _why = Why::None;
        uint32_t _startAt = 0, _keepAt = 0, _nextAt = 0, _refusedAt = 0;
        uint32_t _period = PERIOD_MS;
        bool     _judged = false, _refusing = false;
        bool     _upcKnown = false, _upcFog = false;
        uint32_t _changeAt = 0;
        Stats    _st;
    };
}
