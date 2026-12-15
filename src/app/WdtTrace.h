#pragma once
#include <stdint.h>

// Who held the CPU when the task watchdog fired (1.20.6; BACKLOG «Findings»,
// the car's boot 365 → 366). The IDF watches IDLE0 only
// (CONFIG_ESP_TASK_WDT_CHECK_IDLE_TASK_CPU0): reason=task_wdt means core 0
// ran tasks above idle for 5 s without a break. The IDF names the starved
// task on the USB console alone, so the board keeps its own trace:
//
//   - an idle hook on each core stamps when that core last idled;
//   - the watchdog's user hook (esp_task_wdt_isr_user_handler, in its ISR,
//     just before the panic) writes into RTC memory, which survives the
//     reset: the uptime, each core's idle age and the task running on it, and
//     every registered task's age, its passes since the last snapshot and its
//     longest pass;
//   - the next boot logs it as `W [wdt]` lines (flash log, log push) and
//     clears it.
namespace App::WdtTrace
{
    // At boot, once (Boot::logReason): log a trace the last reset left, then arm.
    void begin(bool wasTaskWdt);
    // Any cadence (the supervisor's tick): the passes' baseline, at most once a second.
    void tick(uint32_t nowMs);
}
