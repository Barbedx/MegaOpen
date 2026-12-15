#include "CrashGuard.h"
#include <Arduino.h>
#include <esp_attr.h>
#include <esp_ota_ops.h>
#include <esp_partition.h>
#include <esp_system.h>
#include <string.h>
#include "BootLogic.h"
#include "ImageMark.h"
#include "RecoveryMark.h"
#include "../utils/Log.h"

// BootLogic.h numbers the reasons as the IDF does.
static_assert(ESP_RST_POWERON == 1 && ESP_RST_SW == 3 && ESP_RST_PANIC == 4 && ESP_RST_INT_WDT == 5 &&
              ESP_RST_TASK_WDT == 6 && ESP_RST_WDT == 7 && ESP_RST_BROWNOUT == 9,
              "esp_reset_reason_t moved: BootLogic.h sortReset/resetName");

// The 2.0 main image's mark (ImageMark.h): first after esp_app_desc_t. The
// recovery image does not link this file.
extern "C" const char mo_main_image_mark[Boot::ImageMark::LEN]
    __attribute__((section(".rodata_custom_desc"), used, aligned(4))) = "MegaOpen-2-main";   // = ImageMark::TEXT

namespace Boot
{
    namespace CrashGuard
    {
        namespace
        {
            // Survives a panic, a watchdog and esp_restart(); garbage after a
            // power-up (valid() says so). The recovery image never reads it:
            // its own RTC variables may overwrite it, which only resets it.
            RTC_NOINIT_ATTR CrashMem s_mem;

            CrashVerdict s_v;
            int  s_reason = 0;
            bool s_stable = false;
            bool s_leaveFailed = false;

            uint32_t imageId()
            {
                uint32_t id = 0;
                memcpy(&id, esp_ota_get_app_description()->app_elf_sha256, sizeof(id));
                return id;
            }

            bool s_markFailed = false;
            QuickVerdict s_q;
            bool s_quickDone = false;    // cleared (or nothing to clear) this run

            // otadata to factory, the mark, the restart. False when the table
            // has no recovery image (an old table: keep running) or otadata
            // cannot be set. The mark is best effort: without it the recovery
            // image stays (BootLogic.h onRecoveryStart, Why::None), which is
            // what a crash loop needs, so a full or broken NVS (perhaps the
            // crash's own cause) never keeps the board in main.
            bool leave(Why why)
            {
                const esp_partition_t* f =
                    esp_partition_find_first(ESP_PARTITION_TYPE_APP, ESP_PARTITION_SUBTYPE_APP_FACTORY, nullptr);
                if (!f) return false;
                s_markFailed = !Mark::write(why);
                if (esp_ota_set_boot_partition(f) != ESP_OK) {
                    Mark::write(Why::None);
                    return false;
                }
                onLeave(s_mem);
                esp_restart();
                return true;   // not reached
            }
        }

        void begin()
        {
            // Keeps the mark through --gc-sections (the linker script has no KEEP for it).
            __asm__ __volatile__("" ::"r"(mo_main_image_mark));
            s_reason = (int)esp_reset_reason();
            s_v = onMainBoot(s_mem, sortReset(s_reason), imageId());
            if (s_v.act == Act::Recovery) s_leaveFailed = !leave(Why::Crashes);
            // Quick power cycles (BootLogic.h onPowerUp): the third goes to
            // recovery as "Recovery mode" does.
            s_q = onPowerUp(Mark::readQuick(), sortReset(s_reason));
            if (s_q.write) Mark::writeQuick(s_q.store);
            if (s_q.recovery) s_leaveFailed = !leave(Why::Manual);
        }

        void report()
        {
            if (s_leaveFailed)
                LOGW("boot", "crash guard: %u fast crashes in a row, but no recovery image to go to "
                             "(no factory partition: the table is older than 2.0, or otadata not written); running on",
                     (unsigned)s_v.count);
            else if (s_v.count)
                LOGW("boot", "crash guard: %u fast crash(es) in a row (reset %s); at %u the board starts "
                             "the recovery image",
                     (unsigned)s_v.count, resetName(s_reason), (unsigned)CRASH_LIMIT);
            if (s_q.store)
                LOGW("boot", "quick power-on %u of %u (each under %u s up): at %u the board starts the recovery image "
                             "(WiFi AP); %u s up clears it",
                     (unsigned)s_q.store, (unsigned)QUICK_LIMIT, (unsigned)(QUICK_MS / 1000), (unsigned)QUICK_LIMIT,
                     (unsigned)(QUICK_MS / 1000));
        }

        void tick(uint32_t nowMs)
        {
            if (!s_quickDone && nowMs >= QUICK_MS) {
                s_quickDone = true;
                if (quickClear(s_q.store, nowMs) && Mark::writeQuick(0))
                    LOGI("boot", "quick power-on count cleared (up %us)", (unsigned)(nowMs / 1000));
            }
            if (s_stable || nowMs < STABLE_MS) return;
            s_stable = true;
            onStable(s_mem);
            if (s_v.count) LOGI("boot", "crash guard: up %us, the crash count is cleared", (unsigned)(nowMs / 1000));
        }

        bool restartRecovery()
        {
            LOGW("boot", "restarting into the recovery image (asked)");
            delay(100);   // the line to the log's sinks
            if (leave(Why::Manual)) return true;   // not reached
            if (s_markFailed) LOGW("boot", "the recovery mark could not be written (NVS)");
            LOGW("boot", "no recovery image in this partition table: not restarting");
            return false;
        }

        uint8_t count() { return s_v.count; }
        int resetReason() { return s_reason; }
    }
}
