#pragma once
#include <stdint.h>

// The main image's crash guard and its way into recovery (docs/design/
// megaopen-2.0.md §14, decisions 1-3; the decisions are BootLogic.h's).
//
//   begin()   the first line of setup(): reads the RTC record and counts the
//             last run if it was a crash reset (panic, task or interrupt WDT)
//             before a minute up. The third in a row: restart into recovery
//             at once (Why::Crashes), before anything else can crash again.
//   report()  says what begin() saw, once the log is up.
//   tick()    net_svc, every pass: a minute up clears the count; QUICK_MS
//             up clears the quick power-on count (BootLogic.h onPowerUp: the
//             third power-on in a row under QUICK_MS goes to recovery).
//   restartRecovery()  "Recovery mode" (the panel menu, MO REBOOT 1): the
//             recovery image with Why::Manual; the next power-on is main again.
//
// The main image never writes a flash image: an update is the recovery
// image's (src/recovery/). Leaving for recovery writes otadata (factory boots
// next) and one NVS byte ("boot"/"why"); nothing else.
namespace Boot
{
    namespace CrashGuard
    {
        void begin();
        void report();
        void tick(uint32_t nowMs);
        // Does not return unless the table has no recovery image (then false).
        bool restartRecovery();

        uint8_t count();         // crash resets in a row this run started with
        int     resetReason();   // esp_reset_reason() of this run
    }
}
