#pragma once
#include <stddef.h>
#include <stdint.h>

// The OTA trial (APP_ROLLBACK): an OTA image boots PENDING_VERIFY and is
// marked valid once it has run a minute with its tasks alive (OtaVerdict.h,
// CONFIRM_MS): net_svc runs only after setup(), and its first pass at
// CONFIRM_MS with every critical task in the registry running confirms it.
// Not started within OtaVerdict::START_MS: marked invalid, back to the
// previous image. A crash before the confirmation reverts too (the
// bootloader's rule); a crash after it is the boot-loop guard's (BootGuard.h).
// USB-flashed images are never PENDING_VERIFY and get no verdict.
namespace App
{
    namespace OtaTrial
    {

        // setup(): reads the running image's state and says whether it is on trial.
        void begin();
        bool onTrial();
        // The last update that did not stay, until a newer image is confirmed:
        // its build date and why (hung, crashed, power_cut, low_voltage, boot_loop,
        // no_start, reset). False when none.
        bool lastRollback(char* built, size_t bcap, char* why, size_t wcap);

        // net_svc, every pass; started: every critical task is running.
        void tick(uint32_t nowMs, bool started);
    }
}
