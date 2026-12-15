#include "BootLog.h"
#include "WdtTrace.h"
#include "../boot/CrashTally.h"
#include "../Features.h"
#include "../Version.h"
#include "../board/BoardProfile.h"
#include "../utils/Log.h"
#include <Preferences.h>
#include <esp_system.h>
#include <esp_ota_ops.h>
#include <string.h>
#include <esp_heap_caps.h>
#include <esp_core_dump.h>
#include <esp_flash.h>

namespace App
{
    namespace Boot
    {
        // Free heap at each setup() stage, with the delta since the last mark.
        void memMark(const char* what)
        {
            static uint32_t s_last = 0;
            const uint32_t now = ESP.getFreeHeap();
            LOGI("mem", "%-12s free=%6u big=%6u %+d", what, (unsigned)now,
                 (unsigned)ESP.getMaxAllocHeap(), s_last ? (int)now - (int)s_last : 0);
            s_last = now;
        }

        namespace
        {
            // The last crash, from the coredump partition (the prebuilt SDK writes an ELF
            // coredump there on every panic): which task, where, why, and the backtrace,
            // as one warning line, so the log ring and the last words carry it. Decode
            // with the ELF of that build (`elf=`):
            //   xtensa-esp32s3-elf-addr2line -pfiaC -e firmware.elf <pc> <bt...>
            // The image itself stays on flash for the app to take over the link
            // (GET /api/coredump, every task's stack) and erase (POST
            // /api/coredump/erase); the line is said only on the boot right after
            // the crash, not again for an image the app has not taken yet.
            static void logCrash(bool crashed)
            {
                if (!crashed || esp_core_dump_image_check() != ESP_OK) return;
                auto* s = (esp_core_dump_summary_t*)heap_caps_malloc(sizeof(esp_core_dump_summary_t),
                                                                     MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
                if (!s) return;
                if (esp_core_dump_get_summary(s) == ESP_OK) {
                    char bt[16 * 11 + 1];
                    size_t n = 0;
                    const uint32_t depth = s->exc_bt_info.depth < 16 ? s->exc_bt_info.depth : 16;
                    bt[0] = 0;
                    for (uint32_t i = 0; i < depth && n < sizeof(bt) - 12; ++i)
                        n += snprintf(bt + n, sizeof(bt) - n, " 0x%08x", (unsigned)s->exc_bt_info.bt[i]);
                    s->exc_task[sizeof(s->exc_task) - 1] = 0;
                    LOGW("crash", "task=%s pc=0x%08x cause=%u vaddr=0x%08x elf=%.16s bt%s:%s", s->exc_task,
                         (unsigned)s->exc_pc, (unsigned)s->ex_info.exc_cause, (unsigned)s->ex_info.exc_vaddr,
                         (const char*)s->app_elf_sha256, s->exc_bt_info.corrupted ? "(corrupted)" : "", bt);
                } else {
                    LOGW("crash", "a coredump is on flash but its summary did not read");
                }
                heap_caps_free(s);
            }
        }

        void logReason()
        {
            const esp_reset_reason_t r = esp_reset_reason();
            // One token each, so the [boot] line splits on spaces (and a grep for
            // reason=task_wdt finds a watchdog reboot).
            const char* why;
            switch (r) {
                case ESP_RST_POWERON:   why = "poweron";   break;
                case ESP_RST_EXT:       why = "ext";       break;   // the EN/reset pin
                case ESP_RST_SW:        why = "sw";        break;   // esp_restart(), OTA
                case ESP_RST_PANIC:     why = "panic";     break;   // a crash
                case ESP_RST_INT_WDT:   why = "int_wdt";   break;
                case ESP_RST_TASK_WDT:  why = "task_wdt";  break;
                case ESP_RST_WDT:       why = "wdt";       break;   // any other watchdog
                case ESP_RST_DEEPSLEEP: why = "deepsleep"; break;
                case ESP_RST_BROWNOUT:  why = "brownout";  break;   // the supply sagged
                case ESP_RST_SDIO:      why = "sdio";      break;
                default:                why = "unknown";   break;
            }
            Preferences p;
            p.begin("sys", false);
            const uint32_t boots = p.getUInt("boots", 0) + 1;
            p.putUInt("boots", boots);
            MegaOpen::setBootNo(boots);
            // Abnormal resets: since this image (a number that should stay at
            // zero) and in all (the `crashes` key, every one since the board's
            // first run). ::Boot::CrashTally.
            using namespace ::Boot::CrashTally;
            const Kind k = (r == ESP_RST_PANIC || r == ESP_RST_INT_WDT || r == ESP_RST_TASK_WDT || r == ESP_RST_WDT)
                               ? Kind::Crash : r == ESP_RST_BROWNOUT ? Kind::BrownOut : Kind::Clean;
            Tally t;
            t.image = p.getUInt("crImg", 0);
            t.crashes = p.getUInt("crNow", 0);
            t.brownouts = p.getUInt("boNow", 0);
            t.all = p.getUInt("crashes", 0);
            const Tally was = t;
            uint32_t image = 0;
            memcpy(&image, esp_ota_get_app_description()->app_elf_sha256, sizeof(image));
            onBoot(t, image, k);
            if (t.image != was.image) p.putUInt("crImg", t.image);
            if (t.crashes != was.crashes) p.putUInt("crNow", t.crashes);
            if (t.brownouts != was.brownouts) p.putUInt("boNow", t.brownouts);
            if (t.all != was.all) p.putUInt("crashes", t.all);
            p.end();
            // key=value, one line, the build first: the flash log keeps a file per
            // boot, and this is the line that says which image wrote it and why the
            // board came up. psram=0 on a board that should have it is a wrong image.
            LOGI("boot", "build=%s fw=" MEGAOPEN_VERSION " board=%s reason=%s boots=%u crashes=%u brownouts=%u "
                         "(since this image) abnormal=%u (in all) psram=%u",
                 MegaOpen::buildId(), Board::NAME, why, (unsigned)boots, (unsigned)t.crashes, (unsigned)t.brownouts,
                 (unsigned)t.all, (unsigned)ESP.getPsramSize());
            logCrash(r == ESP_RST_PANIC || r == ESP_RST_INT_WDT || r == ESP_RST_TASK_WDT || r == ESP_RST_WDT);
            App::WdtTrace::begin(r == ESP_RST_TASK_WDT);
        }
    }
}
