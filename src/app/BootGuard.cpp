#include "BootGuard.h"
#include <Arduino.h>
#include <driver/gpio.h>
#include <esp_attr.h>
#include <esp_ota_ops.h>
#include <esp_system.h>
#include <esp_timer.h>
#include "../utils/Log.h"
#include "../utils/LogBus.h"

namespace App
{
    namespace BootGuard
    {
        namespace
        {
            namespace G = ::BootGuard;

            // Survives a panic, a watchdog and esp_restart(); garbage after a
            // power-up (G::valid() says so).
            RTC_NOINIT_ATTR G::Mem s_mem;

            G::Verdict s_v;
            bool s_stable = false;
            esp_reset_reason_t s_reason = ESP_RST_UNKNOWN;

            constexpr gpio_num_t BOOT_PIN = GPIO_NUM_0;
            constexpr uint32_t POLL_MS = 100;
            esp_timer_handle_t s_timer = nullptr;
            G::Hold s_hold;

            G::Reset sort(esp_reset_reason_t r)
            {
                switch (r) {
                    case ESP_RST_PANIC:
                    case ESP_RST_INT_WDT:
                    case ESP_RST_TASK_WDT:
                    case ESP_RST_WDT:      return G::Reset::Crash;
                    case ESP_RST_POWERON:
                    case ESP_RST_UNKNOWN:  return G::Reset::PowerOn;
                    default:               return G::Reset::Other;
                }
            }

            // On the esp_timer task: no log, no wait. The next boot says why.
            void poll(void*)
            {
                if (!s_hold.sample(gpio_get_level(BOOT_PIN) == 0, POLL_MS)) return;
                if (s_v.start != G::Start::Safe) G::requestSafe(s_mem);
                else                             G::onStable(s_mem);   // out of safe mode: a normal boot
                esp_restart();
            }
        }

        void begin()
        {
            s_reason = esp_reset_reason();
            const esp_partition_t* run = esp_ota_get_running_partition();
            const uint32_t slot = run ? run->address : 0;
            s_v = G::onBoot(s_mem, sort(s_reason), slot, [] { return esp_ota_check_rollback_is_possible(); });
            if (s_v.start == G::Start::Rollback) {
                // Before anything starts: an image that dies in setup() is
                // caught too. The other image says it (report(), BootGuard's
                // record), or, if it is older than the guard, OtaTrial's
                // "the last update did not stay".
                esp_ota_mark_app_invalid_rollback_and_reboot();
                // Not reached unless the rollback failed: safe mode instead.
                s_mem.rolledBack = 0;
                s_v.start = G::Start::Safe;
                s_v.safe = G::Safe::Loop;
                G::seal(s_mem);
            }
        }

        void startButton()
        {
            gpio_reset_pin(BOOT_PIN);
            gpio_set_direction(BOOT_PIN, GPIO_MODE_INPUT);
            gpio_set_pull_mode(BOOT_PIN, GPIO_PULLUP_ONLY);
            esp_timer_create_args_t a = {};
            a.callback = poll;
            a.name = "bootkey";
            if (esp_timer_create(&a, &s_timer) == ESP_OK) esp_timer_start_periodic(s_timer, POLL_MS * 1000);
        }

        void report()
        {
            if (s_v.rolledBack)
                LOGW("boot", "boot-loop guard: the image at 0x%06lx crashed %u times in its first %us; "
                             "went back to this one",
                     (unsigned long)s_v.fromSlot, (unsigned)G::FAST_ROLLBACK, (unsigned)(G::STABLE_MS / 1000));
            if (s_v.start == G::Start::Safe)
                LOGW("boot", "SAFE MODE (%s): only the USB link, OTA and /api/status; the WiFi AP if no app "
                             "comes over USB in 10 s. Hold BOOT 3 s or restart for a normal boot",
                     G::safeName(s_v.safe));
            else if (s_v.fast)
                LOGW("boot", "boot-loop guard: %u fast crash(es) in a row (reset %d); at %u it goes back to "
                             "the other image",
                     (unsigned)s_v.fast, (int)s_reason, (unsigned)G::FAST_ROLLBACK);
        }

        void tick(uint32_t nowMs, bool started)
        {
            if (s_stable || nowMs < G::STABLE_MS || !started) return;
            s_stable = true;
            G::onStable(s_mem);
            if (s_v.fast) LOGI("boot", "boot-loop guard: up %us, the crash count is cleared", (unsigned)(nowMs / 1000));
        }

        bool safe() { return s_v.start == G::Start::Safe; }
        G::Safe safeWhy() { return s_v.safe; }
        uint8_t fast() { return s_v.fast; }
        bool rolledBack() { return s_v.rolledBack; }
    }
}
