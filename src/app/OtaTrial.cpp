#include <Preferences.h>
#include <string.h>
#include "OtaTrial.h"
#include "OtaVerdict.h"
#include "BootGuard.h"
#include "../utils/LogBus.h"
#include <Arduino.h>
#include <esp_ota_ops.h>
#include <esp_system.h>

// Stops the core marking every image valid at boot (esp32-hal-misc.c); the
// verdict is tick()'s.
extern "C" bool verifyRollbackLater() { return true; }

namespace App
{
    namespace OtaTrial
    {
        namespace
        {
            OtaVerdict s_v;
            // The last rollback (NVS "ota" rbBuilt/rbWhy), read once at begin().
            char s_rbBuilt[32] = "", s_rbWhy[16] = "";
        }

        // The reset that ended a trial image, as a short code for the app and the page.
        static const char* rollbackWhy(esp_reset_reason_t r)
        {
            switch (r) {
                case ESP_RST_TASK_WDT:
                case ESP_RST_INT_WDT:
                case ESP_RST_WDT:      return "hung";        // a watchdog
                case ESP_RST_PANIC:    return "crashed";
                case ESP_RST_POWERON:  return "power_cut";   // the key off in its first seconds
                case ESP_RST_BROWNOUT: return "low_voltage";
                case ESP_RST_SW:       return "no_start";    // our own revert: not started in time
                default:               return "reset";
            }
        }

        // An update that did not stay: the bootloader went back to this image
        // because the new one never started (a crash or a hang in its first
        // seconds). Said once per such image, as a warning, so it reaches the
        // flash log and the push.
        static void saidRollback()
        {
            const esp_partition_t* bad = esp_ota_get_last_invalid_partition();
            esp_app_desc_t d;
            if (!bad || esp_ota_get_partition_description(bad, &d) != ESP_OK) return;
            uint32_t id;
            memcpy(&id, d.app_elf_sha256, sizeof(id));
            // Why it did not stay: the reset that ended its trial is this boot's reason.
            // The boot-loop guard left it (BootGuard.h): its crashes are the why, not our restart.
            const char* why = BootGuard::rolledBack() ? "boot_loop" : rollbackWhy(esp_reset_reason());
            Preferences p;
            p.begin("ota", false);
            const bool known = p.getUInt("rbSeen", 0) == id;
            if (!known) p.putUInt("rbSeen", id);
            if (!known) {
                char built[32];
                snprintf(built, sizeof(built), "%s %s", d.date, d.time);
                p.putString("rbBuilt", built);
                p.putString("rbWhy", why);
            }
            p.end();
            if (known) return;
            LOGW("ota", "the last update did not stay: the image in %s (built %s %s) did not start "
                        "(%s). Running the previous one",
                 bad->label, d.date, d.time, why);
        }

        void begin()
        {
            const esp_partition_t* run = esp_ota_get_running_partition();
            esp_ota_img_states_t st;
            const bool pending = run && esp_ota_get_state_partition(run, &st) == ESP_OK &&
                                 st == ESP_OTA_IMG_PENDING_VERIFY;
            s_v.begin(pending);
            if (pending)
                LOGI("ota", "on trial: confirmed after %us with every task running, rolled back if not started within %us",
                               (unsigned)(OtaVerdict::CONFIRM_MS / 1000),
                               (unsigned)(OtaVerdict::START_MS / 1000));
            saidRollback();
            Preferences p;
            if (p.begin("ota", true)) {
                if (p.isKey("rbWhy")) {
                    snprintf(s_rbBuilt, sizeof(s_rbBuilt), "%s", p.getString("rbBuilt", "").c_str());
                    snprintf(s_rbWhy, sizeof(s_rbWhy), "%s", p.getString("rbWhy", "").c_str());
                }
                p.end();
            }
        }

        bool onTrial() { return s_v.onTrial(); }

        bool lastRollback(char* built, size_t bcap, char* why, size_t wcap)
        {
            if (!s_rbWhy[0]) return false;
            snprintf(built, bcap, "%s", s_rbBuilt);
            snprintf(why, wcap, "%s", s_rbWhy);
            return true;
        }

        void tick(uint32_t nowMs, bool started)
        {
            switch (s_v.tick(nowMs, started)) {
                case OtaVerdict::Act::Confirm:
                    esp_ota_mark_app_valid_cancel_rollback();
                    {
                        // A new image stayed: an older rollback is no longer the news.
                        Preferences p;
                        p.begin("ota", false);
                        if (p.isKey("rbWhy")) { p.remove("rbWhy"); p.remove("rbBuilt"); }
                        p.end();
                        s_rbWhy[0] = 0;
                        s_rbBuilt[0] = 0;
                    }
                    LOGI("ota", "CONFIRMED (up %lu ms, every task running)", (unsigned long)nowMs);
                    break;
                case OtaVerdict::Act::Revert:
                    LOGW("ota", "never started (a critical task did not run in %us) - rolling back",
                         (unsigned)(OtaVerdict::START_MS / 1000));
                    // The line has to reach the flash log before the reboot.
                    LogBus::flushAndWait(300);
                    esp_ota_mark_app_invalid_rollback_and_reboot();
                    break;
                case OtaVerdict::Act::None:
                    break;
            }
        }
    }
}
