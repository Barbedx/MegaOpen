#pragma once
#include "../Features.h"
#if FEATURE_DIAG
#include <stdint.h>
#include "../bus/Frame.h"
#include "../bus/TxGate.h"
#include "../diag/DdtWatch.h"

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
// every diag/uiv seconds (30 by default) while the bus is alive: `10 C0`, `21 14` (the faults),
// `21 15` (the indicator currents), `10 81`, one request at a time, never while
// a climate request waits. Reads only: no clear, no write. A refused 21 14
// stops it until switched on again. [diag] uch lines carry the raw replies.
// The belts (0x651 byte 2) are only watched here, passively: the raw byte for
// the view and a [diag] belts line on each change.
//
// The engine ECU's stop-frame (owner's decision 2026-12-13, after a Check
// Injection with limp mode; NVS "diag/eng", ON by default): the S3000 on
// 0x7E0 -> 0x7E8, reads only, no session: `17 FF 00` (the fault codes), then
// every read DDT lists for it (src/diag/S3000.h: identification 21 80/81/82
// and the trames 21 A0..D1, 18 in all), one request at a time, each reply
// written to the log raw and field by field with DDT's names. A pass runs
//   * once per boot, ENG_BOOT_DELAY_MS after the engine ECU's first frame;
//   * at once when the ECU raises its fault flags: 0x181 byte 5 bit 7 or
//     0x551 byte 3 bit 2 with the engine running (both seen only in the
//     Check Injection drive of 2026-12-13, docs/BACKLOG.md), at most one per
//     ENG_FLAG_GAP_MS and ENG_FLAG_MAX a boot;
//   * on engProbe().
// Never while another read owns the bus. No answer to 17 FF 00 three passes in
// a row stops it until switched on again.
//
// The watch (owner, 2026-12-13; NVS "diag/engw", ON by default since 1.23.7): the same
// reads in a loop, one every diag/ewiv/3 s (333 ms by default): 21 A0, 21 A2, then the next of
// the rest in turn (17 FF 00 among them, the identification left out), so A0
// and A2 come about once a second and each of the rest every ~15 s. No
// session, no tester present. Every reply raw in the log ([diag] engw), A0
// and A2 by name every WATCH_LOG_MS, the codes when they change; the last
// reply of each read for /api/diag?live=1. While it runs the controller stays
// in normal mode (no switch to listen-only between reads). Three unanswered
// reads in a row stop it until switched on again; a refused read is left out. The replies, raw and decoded, go
// to the log ([diag] engine). The engine's start, stop and stall
// (0x551 byte 5) and the two flags are logged passively, with no request.
//
// Everything that touches the bus runs on the car task (frame(), loop()); the
// switches are atomics any task may set.
namespace App
{
    namespace CarDiag
    {
        constexpr uint32_t BUS_QUIET_MS = Bus::TxGate::QUIET_MS;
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
        // How often (NVS "diag/uiv", seconds; owner 2026-12-14: every block's
        // own pace in «Моніторинг»).
        constexpr uint16_t UCH_IV_MIN_S = 5, UCH_IV_MAX_S = 600, UCH_IV_DEFAULT_S = 30;
        const char* setUch(bool on);
        // The other blocks (src/diag/Blocks.h; NVS "diag/b_<key>", "diag/bi_<key>"; all off).
        struct BlockView { bool on = false; uint16_t intervalS = 0; const char* state = "off"; uint32_t agoMs = 0; int dtcN = -1; };
        const char* setBlock(uint8_t i, bool on);
        const char* setBlockInterval(uint8_t i, uint16_t s);
        void blockView(uint8_t i, BlockView& out);
        const char* setUchInterval(uint16_t s);
        void uchProbe();

        // The engine's stop-frame (NVS "diag/eng", on by default); on also
        // clears a latched bus fault and a stop. engProbe(): one pass now.
        constexpr uint32_t ENG_BOOT_DELAY_MS = 5000;    // after the ECU's first frame
        constexpr uint32_t ENG_FLAG_GAP_MS = 60000;     // between two flag passes
        constexpr uint8_t  ENG_FLAG_MAX = 8;            // flag passes a boot
        constexpr uint8_t  ENG_DTC_VIEW = 8;
        const char* setEng(bool on);
        void engProbe();
        // The watch's pace (NVS "diag/ewiv"): A0 comes every `s` seconds, one
        // read every s/3 (A0, A2, one of the rest); 1 s = a read every 333 ms.
        constexpr uint8_t  WATCH_IV_MIN_S = 1, WATCH_IV_MAX_S = 60, WATCH_IV_DEFAULT_S = 1;
        constexpr uint32_t WATCH_LOG_MS = 10000;        // A0 / A2 by name in the log
        const char* setWatch(bool on);
        const char* setWatchInterval(uint8_t s);
        // The last reply of S3k request `idx` (any task): false when none.
        bool live(uint8_t idx, uint8_t* out, uint8_t& len, uint32_t& agoMs);

        // ---- the DDT watch (CAN architecture §2.5, steps 8-9) -----------------------
        // Its own switch (owner 2026-12-14): read tier only, and switching it
        // on does not open the ELM's TCP 35000. NVS "diag/ddtw", off by default.
        const char* setDdt(bool on);
        bool        ddtOn();
        const char* ddtState();           // off | idle (no rows) | polling | parked (every row)
        // The car file's watch rows (CarStore "watch"); any task: staged for
        // the car task, which loads them and names the SIG_DDT_* slots.
        void setWatchRows(const Diag::Ddt::RowSet& set);
        void watchRows(Diag::Ddt::RowSet& out);
        struct WatchView {
            uint8_t n = 0;
            struct R { const char* state; bool have; int32_t v; uint32_t agoMs; } r[Diag::Ddt::ROWS] = {};
        };
        void watchView(WatchView& out);

        // ---- the OBD adapter (docs/design/obd-adapter.md, src/diag/ObdGate.h) --------
        // NVS "diag/obd", off by default. While on, an app's request (obdCall)
        // goes out through the same queue as the reads above, one request on
        // the bus at a time; an ECU the app asked within OBD_HOLD_MS is left
        // alone by the polls (no read, no session of ours, no 10 81 that would
        // close the app's), and normal mode is kept OBD_TX_HOLD_MS after the
        // app's last request. The modify tier needs obdArm(): OBD_ARM_MS, and
        // the car standing, both when arming and on each request.
        constexpr uint32_t OBD_HOLD_MS = 10000;
        constexpr uint32_t OBD_TX_HOLD_MS = 30000;
        constexpr uint32_t OBD_ARM_MS = 600000;
        const char* setObd(bool on);
        bool obdOn();
        // nullptr, or why not: "obd_off", "obd_moving".
        const char* obdArm(bool on);

        struct ObdReq {
            uint32_t       tx = 0;
            uint32_t       rx = 0;            // 0: the pair table's; else must match it
            const uint8_t* req = nullptr;
            uint16_t       n = 0;
            uint32_t       timeoutMs = 1000;
        };
        struct ObdRes {
            const char* code = "";            // a refusal (obd_*), "" when the exchange ran
            const char* st = "";              // Port::statusId: ok | negative | timeout | bad | send_failed
            uint8_t     nrc = 0;
            uint16_t    len = 0;              // reply bytes in `out`
            uint32_t    ms = 0;
            uint32_t    respId = 0;
        };
        // httpd (any task but the car task): blocks the caller until the reply
        // or a refusal. out: room for the reply (Diag::Obd::MSG_MAX for any).
        void obdCall(const ObdReq& in, ObdRes& res, uint8_t* out, uint16_t cap);
        // The same, never waiting (httpd, step 5): a ticket id, or a refusal code.
        const char* obdSubmit(const ObdReq& in, uint32_t& id);
        enum class ObdPoll : uint8_t { Pending, Done, Gone };
        // Done: res (and the reply in out) filled, the ticket freed. Gone:
        // an id never issued, or freed after RR::RECLAIM_MS uncollected.
        ObdPoll obdPoll(uint32_t id, ObdRes& res, uint8_t* out, uint16_t cap);
        // The caller will not ask again.
        void obdDrop(uint32_t id);

        struct ObdView {
            bool     on = false, armed = false;
            uint32_t armLeftS = 0;
            int8_t   standing = -1;           // -1: no speed on the bus
            const char* state = "off";        // off | idle | busy
            uint32_t ok = 0, neg = 0, timeouts = 0, refused = 0, bad = 0;
            uint32_t lastTx = 0, lastAgoMs = 0;
        };
        void obdView(ObdView& out);

        struct View {
            bool     on = false;
            bool     session = false, inSession = false;
            uint8_t  intervalS = INTERVAL_DEFAULT_S;
            const char* state = "off";    // off | idle | waiting | quiet | backoff | stopped | fault | refused | sweep
            const char* last = "";        // Port::statusId of the last result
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
            uint16_t uchIntervalS = UCH_IV_DEFAULT_S;
            const char* uchState = "off"; // off | idle | pass | quiet | fault | refused | stopped
            const char* uchLast = "";     // Port::statusId of the last 21 14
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
            // The engine ECU (0x7E0).
            bool     engOn = false;
            const char* engState = "off"; // off | idle | pass | quiet | fault | refused | stopped
            const char* engWhy = "";      // what started the last pass: boot | flag 181 | flag 551 | probe
            uint32_t engAgoMs = 0;        // since the last pass ended; 0: none
            uint32_t engPasses = 0, engNoAnswer = 0;
            int8_t   engDtcN = -1;        // -1: not read
            uint16_t engDtc[ENG_DTC_VIEW] = {};
            uint8_t  engDtcSt[ENG_DTC_VIEW] = {};
            uint16_t engBattMv = 0;       // 21 A0; 0: none
            bool     engFlag181 = false, engFlag551 = false;   // the flags now (passive)
            uint8_t  engRun = 0xFF;       // 0x551 byte 5 & 3; 0xFF: not seen
            bool     watchOn = false;
            uint8_t  watchIntervalS = WATCH_IV_DEFAULT_S;
            const char* watchState = "off"; // off | idle | waiting | stopped
            uint32_t watchOk = 0, watchTimeouts = 0;
            // The belts as the bus carries them (0x651 byte 2, passive).
            bool     haveBelt = false;
            uint8_t  belt = 0;
            uint32_t beltAgoMs = 0;
        };
        void view(View& out);
    }
}
#endif
