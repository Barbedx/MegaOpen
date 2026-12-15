// The recovery image's own watchdogs (docs/design/megaopen-2.0.md §14, 1b;
// the rules in src/boot/RecoveryGuard.h). The frozen image must never hang:
// on 2026-12-15 an interrupted USB OTA left it enumerated but deaf, its AP
// gone and no watchdog firing, because nothing watched the loop (the link,
// the OTA timeout), IDLE1, TinyUSB's task or httpd. Now:
//  - the task WDT (TWDT_S, panic) on the loop task and on IDLE0 and IDLE1;
//  - a probe through TinyUSB's own event queue (usbd_defer_func) and through
//    httpd's work queue; one that is not answered in time restarts the image;
//  - the AP: the WiFi driver must still say AP and answer.
// Every restart lands in this image again (RecoveryGuard.h says why).
#include <Arduino.h>
#include <atomic>
#include <esp_task_wdt.h>
#include <esp_wifi.h>
#include "Recovery.h"
#include "device/usbd_pvt.h"
#include "../boot/RecoveryGuard.h"
#include "../utils/Log.h"

namespace Rec
{
    namespace
    {
        using namespace Boot::RecoveryGuard;
        using Do = Liveness::Do;

        // Written by the probed task only (its answer), read by the loop.
        std::atomic<uint32_t> s_usbAnswers{0};
        std::atomic<uint32_t> s_webAnswers{0};

        Liveness s_usb(USB_STALE_MS, 0);   // an in-process queue: never lost
        Liveness s_web(WEB_STALE_MS, WEB_RESEND_MS);
        ApWatch  s_ap;
        bool     s_webOn = false;   // httpd started: watched
        bool     s_on = false;
        uint32_t s_yieldAt = 0;
        uint32_t s_apAt = 0;

        // On the usbd task, between its USB events.
        void usbPong(void*) { s_usbAnswers.fetch_add(1, std::memory_order_release); }
        // On the httpd task, between its requests.
        void webPong(void*) { s_webAnswers.fetch_add(1, std::memory_order_release); }

        bool apUp()
        {
            wifi_mode_t m = WIFI_MODE_NULL;
            if (esp_wifi_get_mode(&m) != ESP_OK || (m != WIFI_MODE_AP && m != WIFI_MODE_APSTA)) return false;
            wifi_sta_list_t l;
            return esp_wifi_ap_get_sta_list(&l) == ESP_OK;
        }

        void stale(const char* who, uint32_t silentMs, bool transferOpen)
        {
            if (!restartNow(true, transferOpen) || restartPending()) return;
            LOGW("wdt", "%s answered no probe for %lu ms: restarting the recovery image", who,
                 (unsigned long)silentMs);
            noteRestart("%s: no probe answer for %lu ms at up %lu s, transfer %s", who, (unsigned long)silentMs,
                        (unsigned long)(millis() / 1000), transferOpen ? "open" : "closed");
            restartSoon(Restart::Same);
        }
    }

    void watchBegin(bool apOk)
    {
        // The prebuilt SDK already runs the task WDT with panic and IDLE0;
        // set here so the frozen image does not lean on that.
        const esp_err_t init = esp_task_wdt_init(TWDT_S, true);
        // Arduino's loop task feeds it around every loop() (loopTaskWDTEnabled).
        enableLoopWDT();
        int idles = 0;
        for (int c = 0; c < 2; ++c) {
            TaskHandle_t idle = xTaskGetIdleTaskHandleForCPU(c);
            // INVALID_ARG: already watched (IDLE0 by the SDK's config).
            if (idle) {
                const esp_err_t e = esp_task_wdt_add(idle);
                if (e == ESP_OK || e == ESP_ERR_INVALID_ARG) ++idles;
            }
        }
        const uint32_t now = millis();
        s_usb.begin(now, s_usbAnswers.load(std::memory_order_acquire));
        s_web.begin(now, s_webAnswers.load(std::memory_order_acquire));
        s_webOn = webQueue(webPong);
        s_ap.begin(apOk);
        s_yieldAt = s_apAt = now;
        s_on = true;
        LOGI("wdt", "task WDT %lu s (%s), loop + %d idle task(s); probes: usbd, %s; AP %s",
             (unsigned long)TWDT_S, init == ESP_OK ? "panic" : "init FAILED", idles,
             s_webOn ? "httpd" : "no httpd", apOk ? "watched" : "not up, not watched");
    }

    void watchPass(uint32_t now)
    {
        if (!s_on) return;
        bool open = false, page = false;
        {
            Locked l;
            open = l.ota().open();
            page = l.ota().openBy(Boot::OtaSession::Who::Page);
        }

        switch (s_usb.pass(now, s_usbAnswers.load(std::memory_order_acquire), false)) {
            // Blocks only if usbd's queue is full: usbd is stuck, and the
            // loop's WDT then fires.
            case Do::Probe: usbd_defer_func(usbPong, nullptr, false); break;
            case Do::Stale: stale("usbd", s_usb.silentMs(now), open); break;
            default: break;
        }
        if (s_webOn) {
            switch (s_web.pass(now, s_webAnswers.load(std::memory_order_acquire), page)) {
                case Do::Probe: webQueue(webPong); break;
                case Do::Stale: stale("httpd", s_web.silentMs(now), open); break;
                default: break;
            }
        }
        if ((uint32_t)(now - s_apAt) >= AP_CHECK_MS) {
            s_apAt = now;
            if (s_ap.check(apUp()) && restartNow(true, open) && !restartPending()) {
                LOGW("wdt", "the AP is gone: restarting the recovery image");
                noteRestart("ap: gone at up %lu s, transfer %s", (unsigned long)(now / 1000), open ? "open" : "closed");
                restartSoon(Restart::Same);
            }
        }
        // IDLE1 is watched; a transfer can keep the loop notified, never
        // blocking, for the whole image.
        if ((uint32_t)(now - s_yieldAt) >= YIELD_MS) {
            s_yieldAt = now;
            vTaskDelay(1);
        }
    }
}
