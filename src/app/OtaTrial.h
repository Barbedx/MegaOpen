#pragma once
#include <stdint.h>

// The OTA trial (APP_ROLLBACK): an OTA image boots PENDING_VERIFY and is
// marked valid as soon as it has started (OtaVerdict.h): net_svc runs only
// after setup(), and its first pass with every critical task in the registry
// running confirms it, a few seconds after boot. Not started within
// OtaVerdict::START_MS: marked invalid, back to the previous image. A crash
// before that reverts too (the bootloader's rule); a crash after it does not.
// USB-flashed images are never PENDING_VERIFY and get no verdict.
namespace App
{
    namespace OtaTrial
    {

        // setup(): reads the running image's state and says whether it is on trial.
        void begin();
        bool onTrial();

        // net_svc, every pass; started: every critical task is running.
        void tick(uint32_t nowMs, bool started);
    }
}
