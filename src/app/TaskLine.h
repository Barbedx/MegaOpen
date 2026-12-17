#pragma once
#include <stdint.h>

// When the `[task]` line is written (#458, LOG-AUDIT R7/F7: every task every
// window was 11-12 % of the board's log, the largest tag, read only when
// something is wrong). Once a boot (the first window: the baseline), then only
// in a window where a task is near a limit; every window at DBG for the tag.
// Pure: test/test_taskline.
namespace App
{
    namespace TaskLine
    {
        constexpr uint32_t STACK_NEAR = 1280;     // bytes never touched (W [stk] low is at 1024; applink idles at 1432)
        constexpr uint32_t BUSY_NEAR_US = 100000; // a pass this long in the window
        constexpr uint32_t AGE_NEAR_MS = 2000;    // a critical task not alive for this long

        inline bool notable(uint32_t stackFree, uint32_t busyMaxUs, int32_t ageMs, bool critical)
        {
            return stackFree < STACK_NEAR || busyMaxUs >= BUSY_NEAR_US || (critical && ageMs >= (int32_t)AGE_NEAR_MS);
        }
    }
}
