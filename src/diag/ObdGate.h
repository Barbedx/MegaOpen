#pragma once
#include <stddef.h>
#include <stdint.h>
#include "IsoTp.h"

// The board as an OBD adapter (docs/design/obd-adapter.md, the owner's
// decisions of 2026-12-13): any request a diagnostic app asks for, to any ECU
// of the pair table, checked here before a single frame leaves. CarDiag owns
// the bus and runs one of these at a time beside its own stop-frame (one queue);
// nothing here touches the hardware.
//
// The policy (owner, form #325; decision 9b of megaopen-2.0.md §14):
//   * read tier, allowed whenever the adapter is switched on: `10 C0`,
//     `10 81` (and UDS `10 01` / `10 03`), `3E`, `21`, `22`, `17`, `18`, `19`,
//     `1A`, `12`, OBD-II modes 01 02 03 05 06 07 09 0A;
//   * modify tier, only armed (10 minutes) and standing: `14` and mode 04
//     (clear), `2E`, `3B`, `30`, `2F`, `31`, `32`, `33`, `27`, `11`, mode
//     08, and `23` (read memory by address: a read, but of any address,
//     RAM and calibration included);
//   * never: everything else, by name 34-37 (flashing), programming sessions
//     (`10 02` / `10 85` / `10 86` / `10 FA` ...), `28`, `85`, `11 40`;
//   * functional 0x7DF only for modes 01, 03, 07, 09.
// The app's own polls (DIAG_REQ, decision 9: the app owns what and when, its
// per-block switches the opt-ins) need no adapter switch for the read tier
// on a physical pair (appRead()); everything else of theirs, and every ELM
// session (an external app), only with the adapter on, as above.
// Addresses: 11-bit physical pairs of the Mégane II (X84) only, from the DDT
// files (`../ddt-db/ecu.zip`, send_id/recv_id); never 29-bit, never an id under
// 0x700 (pyren's table has some: broadcast ids on this car).
//
// ISO-TP both ways, up to 4095 bytes: a single frame or first frame plus
// consecutive frames out (paced by the ECU's flow control: block size and
// STmin), the reply reassembled with our flow control `30 00 00`. Frames are
// padded to 8 bytes with 00 (Diag::IsoTp).
//
// Pure (no Arduino): the host tests drive it with a fake send and clock.
namespace Diag
{
    namespace Obd
    {
        constexpr uint32_t FUNCTIONAL = 0x7DF;
        constexpr uint16_t MSG_MAX = 4095;
        constexpr uint32_t TIMEOUT_MIN_MS = 100, TIMEOUT_MAX_MS = 5000, TIMEOUT_DEFAULT_MS = 1000;
        constexpr uint32_t PENDING_MS = IsoTp::PENDING_MS;   // after `7F xx 78`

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
        // `30 83 11` to the UPC (0x74D): the front fogs' test output let go (DDT
        // UPC_84_(v4.1), «Output Control», 0x83 «Fog Lamps», 0x11 «Stop»). It only
        // ends what `30 83 00 TT` began, so it goes always: not armed, moving, the
        // adapter off, the key off (owner, 2026-12-28, form #688).
        bool fogStop(uint32_t tx, const uint8_t* req, uint16_t n);
        // The app's DIAG_REQ that goes with the adapter switched off: the
        // read tier, to a physical pair of the table (not 0x7DF).
        bool appRead(uint32_t tx, const uint8_t* req, uint16_t n);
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

        // Standing, for the modify tier: a speed the car said (fromCar: its
        // origin is a CAN A frame or a diagnostic read; never a pinned value, nor
        // one the app set over SIG_SET or a formula: the party that sends the modify request
        // must not certify standing), under 1 km/h (speedX100 < 100, km/h x100 as
        // SIG_SPEED), set within SPEED_MAX_AGE_MS, and the bus alive within
        // that time too (State::busSilent writes a fresh 0 when the bus stops:
        // the bus's own last frame tells it apart). stampMs / lastFrameMs 0:
        // never.
        constexpr uint32_t SPEED_MAX_AGE_MS = 1500;
        constexpr int32_t  STANDING_BELOW_X100 = 100;
        bool standing(bool pinned, bool fromCar, uint32_t stampMs, int32_t speedX100, uint32_t lastFrameMs, uint32_t nowMs);

        // Frames a request of n bytes takes on the bus (FF + CFs, or one SF).
        uint16_t framesFor(uint16_t n);

        using SendFn = Diag::SendFn;

        // The adapter's requests go through the scheduler's app port
        // (Diag::Port::startObd, src/diag/Scheduler.h): check() first.
    }
}
