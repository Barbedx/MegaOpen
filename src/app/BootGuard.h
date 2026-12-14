#pragma once
#include <stdint.h>
#include "BootGuardLogic.h"

// The boot-loop guard and safe mode (docs/design/megaopen-2.0.md §3, variant
// A; the decision is BootGuardLogic.h's).
//
//   begin()   the first line of setup(): reads the RTC record, counts the
//             previous boot if it crashed under a minute. The third fast
//             crash in a row on one slot: the other slot at once (before
//             anything else starts, so an image that dies in setup() is
//             caught too). No other slot to go to, or the fourth: safe mode.
//   tick()    net_svc, every pass: a minute up with every critical task
//             alive clears the count.
//   BOOT      held 3 s while the board runs: restart in safe mode (an
//             esp_timer reads GPIO0 every 100 ms). In safe mode the same hold
//             restarts normally. At power-up BOOT is the ROM's download mode,
//             which is the floor under all of this.
//
// Safe mode is this image with almost nothing started (main.cpp, App::SafeMode):
// no CAN, panel, knobs, keys, head unit, capture, cloud; the USB link to
// Companion, the web server with the OTA routes and /api/status only, and the
// WiFi AP when no app has come over USB in 10 s. It lasts one boot.
namespace App
{
    namespace BootGuard
    {
        void begin();
        // Starts the BOOT button's timer. After the log is up.
        void startButton();
        // Says what begin() decided (the log is up by now).
        void report();
        void tick(uint32_t nowMs, bool started);

        bool safe();
        ::BootGuard::Safe safeWhy();
        uint8_t fast();   // fast crashes in a row this boot started with
        // This boot is the guard having left the other slot (OtaTrial says
        // "boot_loop" as the rollback's why).
        bool rolledBack();
    }
}
