#pragma once
#include "../Features.h"
#if FEATURE_DISPLAY_CAN || FEATURE_VEHICLE_CAN
#include <Arduino.h>
#include <driver/twai.h>
#include <AffaTwai.h>

// The CAN controller's status, sampled by the one task that owns the TWAI
// driver: the loop (the panel task when there is a panel)
// (docs/design/event-tasks.md, Step 3). The driver is affa::TwaiLink's: the
// panel's bus where there is a panel, else the car's, listen-only. Nothing
// else in this firmware reads it.
//
// The controller's counters are sampled here every 100 ms and published as a
// snapshot, so the heartbeat and other tasks read a copy.
namespace Diag
{
    // One sample of the controller, for readers on any task.
    struct CanStatus {
        bool     installed = false;
        uint8_t  state     = 0;       // twai_state_t
        uint8_t  mode      = 0;       // twai_mode_t the driver runs in
        uint32_t tec = 0, rec = 0;
        uint32_t txFailed = 0, rxMissed = 0, busErr = 0, arbLost = 0;
        uint32_t msgsToTx = 0, msgsToRx = 0;
        // Our own tallies: did we ever call transmit, and did it take. Fail is
        // a frame the link refused (gate shut, bus-off), Busy a full TX queue.
        uint32_t twaiTxOk = 0, twaiTxFail = 0, twaiTxBusy = 0, twaiRx = 0;
        uint32_t installs = 0;
        uint32_t atMs = 0;            // when it was sampled
    };

    namespace CanBench
    {
        struct Setup {
            bool               listenOnly = true;
            const affa::TwaiLink* link = nullptr;
        };

        // setup(), on the task that will own the driver, before httpd starts.
        void begin(const Setup& s);

        // The owner, once a pass: the 100 ms sample.
        void service(uint32_t nowMs);

        // ---- any task ------------------------------------------------------------
        CanStatus status();
        // Whether the node is meant to stay off the bus (one writer: the owner).
        bool listenOnly();
    }
}
#endif
