#pragma once
#include "../Features.h"
#if FEATURE_DIAG
#include <stdint.h>
#include "../bus/Frame.h"
#include "../bus/TxGate.h"
#include "../diag/EngStop.h"
#include "../diag/ReqSlot.h"

namespace Vehicle { class State; }

// CAN A's transmit side in 2.0 (megaopen-2.0.md §14 decision 9, §2.3): the
// glue between the car task and the pure parts, and the one caller of
// Mcp2518Source::send / setTransmit (tools/check_rules.py TX_CALLERS).
//
// Two clients on the one scheduler (src/diag/Scheduler.h: one ISO-TP, one
// request on the bus at a time, the token bucket, the quiet-bus and fault
// gates, normal mode as a lease):
//   * the app, first: ONE request in flight (Diag::ReqSlot), from DIAG_REQ
//     on the link or from the ELM channel's engine (App::ObdElm); each checked
//     by the firewall, Diag::Obd::check (the X84 pair table, 0x7DF modes
//     01/03/07/09 only, the read tier; the modify tier only armed and
//     standing; never 34-37, programming sessions, 28, 85, `11 40`), the arm
//     and the standing read again at the send. The app's DIAG_REQ of the read
//     tier on a pair goes whatever the adapter switch (decision 9b: its polls'
//     opt-ins are the app's per-block switches); anything else, and every ELM
//     session, only while the adapter is on (NVS "diag/obd", off by default);
//     else refused obd_off. An ECU the app
//     asked within OBD_HOLD_MS is left alone by our read; normal mode is kept
//     OBD_TX_HOLD_MS after its last request.
//   * the engine stop-frame (NVS "diag/eng", on by default): `17 FF 00` to
//     0x7E0 when the engine ECU raises its fault flags (src/diag/EngStop.h),
//     its reply goes first in the blackbox event (decision 6a, App::Blackbox),
//     and stays in HELLO and /api/diag until the next read. A flag that is
//     not read (switched off, a quiet bus, a fault) still makes the event.
// Every poll of 1.x (climate, UCH, the engine watch, the other blocks, the
// DDT watch, the sweep) is the app's now (decision 4).
//
// Everything that touches the bus runs on the car task (frame(), loop()).
namespace App
{
    namespace CarDiag
    {
        constexpr uint32_t BUS_QUIET_MS = Bus::TxGate::QUIET_MS;

        // setup(): the switches from NVS, the slot's memory. Before the car task.
        void begin(Vehicle::State* state);

        // ---- the car task ---------------------------------------------------------
        void frame(const Frame& f, uint32_t nowMs);
        void loop(uint32_t nowMs);

        // ---- any task: the switches (saved to NVS; nullptr or a refusal code) ------
        // The stop-frame; on also clears a latched bus fault.
        const char* setEng(bool on);
        bool engOn();
        // The adapter. The modify tier needs obdArm(): OBD_ARM_MS, and the
        // car standing, both when arming and on each request.
        constexpr uint32_t OBD_HOLD_MS = 10000;
        constexpr uint32_t OBD_TX_HOLD_MS = 30000;
        constexpr uint32_t OBD_ARM_MS = 600000;
        const char* setObd(bool on);
        bool obdOn();
        const char* obdArm(bool on);           // nullptr, or "obd_off", "obd_moving"

        // ---- the app's one request (the link task, the ELM task) --------------------
        using Who = Diag::ReqSlot::Who;
        // None: queued, poll() it. Else the refusal (nothing to poll): Off,
        // Busy (one in flight), Param, Addr, Mem.
        Diag::Refusal submit(Who who, uint32_t tx, uint32_t rx, const uint8_t* req, uint16_t n, uint32_t timeoutMs);
        // true: done; res and the reply's bytes (res.len), valid until release().
        bool poll(Who who, Diag::DiagResult& res, const uint8_t*& reply);
        // Done with it, or gone before it was done (the result is dropped).
        void release(Who who);

        // The battery for the ELM's ATRV, V x100 (the bus's); 0 unknown.
        uint16_t battX100();

        struct ObdView {
            bool     on = false, armed = false;
            uint32_t armLeftS = 0;
            int8_t   standing = -1;           // -1: no speed on the bus
            const char* state = "off";        // off | idle | busy
            uint32_t ok = 0, neg = 0, timeouts = 0, refused = 0, bad = 0;
            uint32_t lastTx = 0, lastAgoMs = 0;
        };
        void obdView(ObdView& out);

        // The stop-frame, for HELLO and /api/diag.
        constexpr uint8_t STOP_DTC_VIEW = 8;
        struct StopView {
            bool     on = false;
            const char* state = "off";        // off | idle | waiting | fault
            uint8_t  reads = 0;               // this boot (Diag::Eng::MAX at most)
            uint8_t  event = 0;               // the last read's Diag::Eng::Event; 0 none
            uint32_t upMs = 0;                // when it started
            const char* st = "";              // its result: Port::statusId
            uint16_t len = 0;                 // its reply's bytes (stopReply)
            int8_t   dtcN = -1;               // -1: none decoded
            uint16_t dtc[STOP_DTC_VIEW] = {};
            uint8_t  dtcSt[STOP_DTC_VIEW] = {};
            uint8_t  run = Diag::Eng::RUN_UNKNOWN;
            bool     flag181 = false, flag551 = false;
            // The ECU's MIL (0x551 byte 4, Diag::Eng::MIL_*) at its last change, and
            // its blinking this boot as of then: how many times, for how long (#452).
            uint8_t  mil = Diag::Eng::MIL_UNKNOWN;
            uint16_t milBlinks = 0;
            uint32_t milBlinkMs = 0;
        };
        void stopView(StopView& out);
        // The last stop-frame's reply as the ECU gave it (the blackbox's
        // stopLen bytes, mo-protocol-2.0.md §9); its length.
        uint16_t stopReply(uint8_t* out, uint16_t cap);
    }
}
#endif
