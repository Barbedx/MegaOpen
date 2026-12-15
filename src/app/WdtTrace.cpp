#include "WdtTrace.h"

#include <Arduino.h>
#include <esp_attr.h>
#include <esp_freertos_hooks.h>
#include <esp_timer.h>
#include <string.h>
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "TaskRegistry.h"
#include "../utils/Log.h"

namespace App::WdtTrace
{
    namespace
    {
        constexpr uint32_t MAGIC = 0x57445431;   // "WDT1"
        constexpr uint8_t  NAME = 12;

        struct Task {
            char     name[NAME];
            uint32_t ageMs;       // since its last pass
            uint32_t passes;      // since the snapshot
            uint32_t busyMaxUs;   // its longest pass this window
        };
        struct Trace {
            uint32_t magic;
            uint32_t upMs;
            uint32_t snapAgeMs;            // the passes' baseline, this old
            uint32_t idleAgeMs[2];         // since each core last idled
            char     running[2][NAME];     // the task on each core at the ISR
            uint8_t  n;
            Task     t[Tasks::MAX];
        };
        RTC_NOINIT_ATTR Trace s_trace;

        volatile uint32_t s_idleTick[2] = {0, 0};
        uint32_t s_snapWakes[Tasks::MAX] = {0};
        volatile uint32_t s_snapMs = 0;
        bool s_armed = false;

        uint32_t nowMs() { return (uint32_t)(esp_timer_get_time() / 1000); }   // millis(), ISR-safe
        bool idle0() { s_idleTick[0] = nowMs(); return true; }
        bool idle1() { s_idleTick[1] = nowMs(); return true; }

        void name(char* out, const char* in)
        {
            strncpy(out, in ? in : "?", NAME - 1);
            out[NAME - 1] = 0;
        }
    }

    void begin(bool wasTaskWdt)
    {
        if (s_trace.magic == MAGIC && wasTaskWdt) {
            Trace& t = s_trace;
            LOGW("wdt", "task watchdog at %lu ms: core0 idle %lu ms ago, ran %s; core1 idle %lu ms ago, ran %s",
                 (unsigned long)t.upMs, (unsigned long)t.idleAgeMs[0], t.running[0],
                 (unsigned long)t.idleAgeMs[1], t.running[1]);
            // Passes since the baseline (snapAge ago): a task that ran and never
            // blocked has many, or one with a stale age and a long pass.
            char line[200];
            size_t at = 0;
            for (uint8_t i = 0; i < t.n && i < Tasks::MAX; ++i) {
                const Task& k = t.t[i];
                char one[64];
                const int w = snprintf(one, sizeof(one), " %.*s:age=%lu,n=%lu,max=%luus", NAME, k.name,
                                       (unsigned long)k.ageMs, (unsigned long)k.passes, (unsigned long)k.busyMaxUs);
                if (at + (size_t)w >= sizeof(line)) {
                    LOGW("wdt", "tasks (passes in the last %lu ms):%s", (unsigned long)t.snapAgeMs, line);
                    at = 0;
                }
                memcpy(line + at, one, (size_t)w + 1);
                at += (size_t)w;
            }
            if (at) LOGW("wdt", "tasks (passes in the last %lu ms):%s", (unsigned long)t.snapAgeMs, line);
        }
        s_trace.magic = 0;
        esp_register_freertos_idle_hook_for_cpu(idle0, 0);
        esp_register_freertos_idle_hook_for_cpu(idle1, 1);
        s_armed = true;
    }

    void tick(uint32_t ms)
    {
        if ((uint32_t)(ms - s_snapMs) < 1000) return;
        const int n = Tasks::count();
        for (int i = 0; i < n && i < Tasks::MAX; ++i) {
            const TaskEntry* e = Tasks::at(i);
            s_snapWakes[i] = e ? e->wakes : 0;
        }
        s_snapMs = ms;
    }

    // In the watchdog's ISR, before the panic: plain memory only.
    void record()
    {
        if (!s_armed) return;
        Trace& t = s_trace;
        const uint32_t now = nowMs();
        t.upMs = now;
        t.snapAgeMs = now - s_snapMs;
        for (int c = 0; c < 2; ++c) {
            t.idleAgeMs[c] = now - s_idleTick[c];
            TaskHandle_t h = xTaskGetCurrentTaskHandleForCPU(c);
            name(t.running[c], h ? pcTaskGetName(h) : "-");
        }
        const int n = Tasks::count();
        t.n = 0;
        for (int i = 0; i < n && i < Tasks::MAX; ++i) {
            const TaskEntry* e = Tasks::at(i);
            if (!e) continue;
            Task& k = t.t[t.n++];
            name(k.name, e->name);
            k.ageMs = now - e->lastAliveMs;
            k.passes = e->wakes - s_snapWakes[i];
            k.busyMaxUs = e->busyMaxUs;
        }
        t.magic = MAGIC;
    }
}

// The IDF's weak hook, called from task_wdt_isr when the watchdog fires.
extern "C" void esp_task_wdt_isr_user_handler(void) { App::WdtTrace::record(); }
