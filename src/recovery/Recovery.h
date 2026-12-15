#pragma once
#include <stddef.h>
#include <stdint.h>
#include "../boot/BootLogic.h"
#include "../boot/OtaSession.h"

// The recovery image (env:recovery, docs/design/megaopen-2.0.md §14,
// decisions 1-3): the MO link over USB (RecoveryLink.cpp), the WiFi AP with
// one page (RecoveryWeb.cpp), and writing ota_0 (OtaFlash.*). No CAN, no
// panel, no knobs, no UART. Frozen: only a full USB flash changes it.
//
// Two writers of one transfer (the link's OTA_*, the page's upload) share
// one Boot::OtaSession under one lock; whoever opens it owns it until it
// ends (the other gets `busy`, and its abort, HELLO or link drop leaves
// it alone; a page upload whose client went quiet is dropped by the
// session's timeout). Restarts are asked here and done by the loop
// a moment later, after the answer went out.
namespace Rec
{
    // Facts fixed at start.
    struct Facts {
        Boot::Why why = Boot::Why::None;
        int       reset = 0;          // esp_reset_reason()
        uint32_t  boot = 0;           // NVS sys/boots
        char      ssid[40] = "";
    };
    const Facts& facts();

    // ota_0 holds an image the bootloader would run (checked at start; false
    // from the first write of a transfer on).
    bool mainValid();

    // The transfer, under the lock.
    class Locked {
    public:
        Locked();
        ~Locked();
        Locked(const Locked&) = delete;
        Locked& operator=(const Locked&) = delete;
        Boot::OtaSession& ota();
    };

    enum class Restart : uint8_t { Same, Main };
    // Done RESTART_MS from now by the loop. Main: the mark cleared, ota_0 set
    // to boot.
    static constexpr uint32_t RESTART_MS = 300;
    void restartSoon(Restart r);
    bool restartPending();
    // A watchdog's restart of this image (RecoveryWatch.cpp, the OTA timeout
    // in RecoveryLink.cpp): the reason kept in RTC RAM over the restart, said
    // at the next start (`[wdt] the last restart: ...`) and in HELLO / the
    // page (`wdt`). The recovery writes no log of its own: without this the
    // reason was gone with the restart (the 2.0.0 USB OTA hangs). A task WDT
    // panic leaves none (HELLO `reset` says task_wdt).
    void noteRestart(const char* fmt, ...) __attribute__((format(printf, 1, 2)));
    const char* lastRestart();   // "" none

    // The page's HELLO-like facts, as JSON.
    size_t statusJson(char* out, size_t cap);

    // RecoveryLink.cpp
    void linkBegin();
    void linkPass(uint32_t now);
    // RecoveryWeb.cpp
    void webBegin();
    // Runs `fn` on the httpd task (its work queue); false with no httpd.
    bool webQueue(void (*fn)(void*));
    // RecoveryWatch.cpp: the image's own watchdogs (Boot::RecoveryGuard).
    // After the AP and httpd started; `apUp`: the AP came up.
    void watchBegin(bool apUp);
    // The loop, every pass.
    void watchPass(uint32_t now);
}
