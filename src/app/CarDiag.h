#pragma once
#include "../Features.h"
#if FEATURE_DIAG
#include <stdint.h>
#include "../bus/Frame.h"

namespace Vehicle { class State; }

// The climate ECU read on CAN A (src/diag/ClimDiag.h): `21 C1`, the cabin
// temperature and the sun sensor, then `21 90`, the panel's own state (the
// setpoint, blower, distribution, recirculation, A/C, «voir clair»: the
// clim_* signals, which the factory formulas turn into the head unit's
// climate panel). Neither is in a broadcast frame.
//
// OFF UNLESS THE OWNER SWITCHES IT ON (NVS "diag": on, interval). Two ways in:
//   * a probe: one pass now (21 C1, then 21 90), its replies in the log
//     ([diag]), then back to listen-only;
//   * polling: one pass every `interval` seconds while the car's bus is
//     alive; the controller stays in normal mode while it runs. A refused
//     21 90 is dropped from the pass for the run (the ECU does not have it,
//     or wants the session); a refused 21 C1 stops the polling.
// Never while the rate is being searched, never on a quiet bus (no frame for
// BUS_QUIET_MS: the car is off, and nobody would ACK), never after a bus fault
// (Mcp2518Source::txFault(), cleared by switching the read on again). A
// negative reply stops the polling: the ECU says no, and asking again changes
// nothing. Three timeouts in a row back off for BACKOFF_MS.
//
// The indicators (owner's opt-in 2026-12-13, NVS "diag/uch", off by default):
// the UCH's indicator faults DF012 (right) / DF013 (left), read from 0x745 once
// every UCH_INTERVAL_MS while the bus is alive: `10 C0`, `21 14` (the faults),
// `21 15` (the indicator currents), `10 81`, one request at a time, never while
// a climate request waits. Reads only: no clear, no write. A refused 21 14
// stops it until switched on again. [diag] uch lines carry the raw replies.
// The belts (0x651 byte 2) are only watched here, passively: the raw byte for
// the view and a [diag] belts line on each change.
//
// Everything that touches the bus runs on the car task (frame(), loop()); the
// switches are atomics any task may set.
namespace App
{
    namespace CarDiag
    {
        constexpr uint32_t BUS_QUIET_MS = 2000;
        constexpr uint32_t BACKOFF_MS   = 60000;
        constexpr uint8_t  INTERVAL_MIN_S = 2, INTERVAL_MAX_S = 60, INTERVAL_DEFAULT_S = 5;

        // setup(): the switches from NVS. Before the car task starts.
        void begin(Vehicle::State* state);

        // ---- the car task ---------------------------------------------------------
        void frame(const Frame& f, uint32_t nowMs);
        void loop(uint32_t nowMs);

        // ---- any task ---------------------------------------------------------------
        // Saved to NVS; switching on also clears a latched bus fault and a stop.
        // nullptr or a refusal code.
        const char* set(bool on, uint8_t intervalS);
        void probe();
        // The owner's one-shot check of every variant, each step logged with
        // its reply and the bus around it ([diag] sweep): the reads 21 80, C0,
        // C1, C2, 90, A0 without a session; 10 C0; the same reads in it with
        // 3E 01 between; 10 81 (always, last). About 20 s.
        // The bus line (frames and distinct ids a second) shows a cluster
        // that reboots: its ids go missing. Polling waits meanwhile.
        void sweep();
        // diag.session (NVS "diag/ses", off by default): the polling read in a
        // 10 C0 session kept with 3E 01 every 2 s, closed with 10 81 when the
        // read is switched off. A refused session: polling goes on without.
        const char* setSession(bool on);
        // The indicators' read (NVS "diag/uch"); on also clears a latched bus
        // fault and a stop. uchProbe(): one pass now, its replies in the log.
        constexpr uint32_t UCH_INTERVAL_MS = 30000;
        const char* setUch(bool on);
        void uchProbe();

        struct View {
            bool     on = false;
            bool     session = false, inSession = false;
            uint8_t  intervalS = INTERVAL_DEFAULT_S;
            const char* state = "off";    // off | idle | waiting | quiet | backoff | stopped | fault | refused | sweep
            const char* last = "";        // Exchange::statusId of the last result
            uint8_t  nrc = 0;
            uint8_t  reply[24] = {};      // the last reply's first bytes
            uint8_t  replyLen = 0;
            uint32_t lastAgoMs = 0;       // 0: none
            uint32_t ok = 0, timeouts = 0, negatives = 0, bad = 0, sent = 0;
            bool     tx = false;          // the controller is in normal mode
            int16_t  cabinX10 = 0;        // the last good values
            uint16_t sunWm2 = 0;
            bool     haveValues = false;
            bool     have90 = false;      // 21 90 answered this run
            uint16_t setX10 = 0;          // the panel's setpoint, °C x10
            uint8_t  blower = 0, dist = 0, recirc = 0, ac = 0, clear = 0;   // its codes (Diag::Clim2190)
            // The indicators (UCH 0x745).
            bool     uchOn = false;
            const char* uchState = "off"; // off | idle | pass | quiet | fault | refused | stopped
            const char* uchLast = "";     // Exchange::statusId of the last 21 14
            uint8_t  uchNrc = 0;
            uint32_t uchAgoMs = 0;        // since the last 21 14 answer; 0: none
            uint32_t uchOk = 0, uchFail = 0;
            bool     have14 = false, have15 = false;
            uint8_t  r14[40] = {}, r14Len = 0;   // the last 61 14 as it came
            uint8_t  r15[16] = {}, r15Len = 0;   // the last 61 15
            bool     rOpen = false, rLamp = false, lOpen = false, lLamp = false;   // now
            bool     rOpenMem = false, lOpenMem = false;                            // stored
            uint16_t curL = 0, curR = 0;  // 21 15 raw
            uint16_t vbatX100 = 0;        // 21 15 bytes 11-12 x 0.01955 V
            // The belts as the bus carries them (0x651 byte 2, passive).
            bool     haveBelt = false;
            uint8_t  belt = 0;
            uint32_t beltAgoMs = 0;
        };
        void view(View& out);
    }
}
#endif
