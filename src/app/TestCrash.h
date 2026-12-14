#pragma once

// Bench-only test images for the boot-loop guard (docs/design/megaopen-2.0.md
// §6 stage 0). Built only with -D MO_TEST_CRASH=n through PLATFORMIO_BUILD_FLAGS;
// never in a release (tools/check_rules.py has no say: nothing here is
// compiled without the flag).
//
//   1  every boot: IDLE0 starved from 30 s on, so the task watchdog resets
//      it (1.23.5's way). On OTA trial it is rolled back by the bootloader.
//   2  the first boot runs 2 min (it is confirmed at 60 s) and then starves
//      IDLE0; every later boot of the same image does it 5 s after start,
//      as 1.23.5 did once its /cap had grown. The guard must leave it after
//      the third.
#if defined(MO_TEST_CRASH)
#include <Arduino.h>
#include <Preferences.h>
#include <esp_timer.h>
#include <esp_ota_ops.h>
#include <string.h>
#include "../utils/Log.h"

namespace App
{
    namespace TestCrash
    {
        inline void hog(void*)
        {
            for (;;) {}   // core 0, above IDLE0, never yields
        }

        inline void fire(void*)
        {
            xTaskCreatePinnedToCore(hog, "testhog", 2048, nullptr, configMAX_PRIORITIES - 2, nullptr, 0);
        }

        inline void arm()
        {
            uint32_t afterMs = 30000;
            if (MO_TEST_CRASH == 2) {
                Preferences p;
                p.begin("motest", false);
                // Per image (its ELF sha), so a rebuilt test image starts at 2 min again.
                uint32_t id = 0;
                memcpy(&id, esp_ota_get_app_description()->app_elf_sha256, sizeof(id));
                const bool grown = p.getUInt("grown", 0) == id;
                p.putUInt("grown", id);
                p.end();
                afterMs = grown ? 5000 : 120000;
            }
            LOGW("test", "MO_TEST_CRASH=%d: IDLE0 starved at %lu ms", MO_TEST_CRASH, (unsigned long)afterMs);
            esp_timer_create_args_t a = {};
            a.callback = fire;
            a.name = "testcrash";
            esp_timer_handle_t t;
            if (esp_timer_create(&a, &t) == ESP_OK) esp_timer_start_once(t, (uint64_t)afterMs * 1000);
        }
    }
}
#endif
