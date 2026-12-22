#include "FlashGate.h"
#include <Arduino.h>

namespace FlashGate
{
    namespace
    {
        Quiet s_q;
        std::atomic<uint32_t> s_waited{0}, s_forced{0}, s_maxMs{0};
        constexpr uint32_t STEP_MS = 5;
    }

    void moved() { s_q.moved(millis()); }

    bool wait(uint32_t maxMs)
    {
        const uint32_t t0 = millis();
        if (s_q.open(t0)) return true;
        s_waited.fetch_add(1, std::memory_order_relaxed);
        bool ok = false;
        uint32_t took = 0;
        while (!ok && took < maxMs) {
            vTaskDelay(pdMS_TO_TICKS(STEP_MS));
            const uint32_t now = millis();
            took = now - t0;
            ok = s_q.open(now);
        }
        if (took > s_maxMs.load(std::memory_order_relaxed)) s_maxMs.store(took, std::memory_order_relaxed);
        if (!ok) {
            s_forced.fetch_add(1, std::memory_order_relaxed);
            s_q.forced(millis());
        }
        return ok;
    }

    Stats stats()
    {
        Stats s;
        s.waited = s_waited.load(std::memory_order_relaxed);
        s.forced = s_forced.load(std::memory_order_relaxed);
        s.maxMs = s_maxMs.load(std::memory_order_relaxed);
        return s;
    }
}
