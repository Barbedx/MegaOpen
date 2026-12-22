#include "FlashGate.h"
#ifndef NATIVE
#include <Arduino.h>
#endif

namespace FlashGate
{
    bool Gate::wait(uint32_t maxMs, uint32_t* took)
    {
        if (took) *took = 0;
        const uint32_t t0 = _clock();
        if (_q.open(t0)) return true;
        _waited.fetch_add(1, std::memory_order_relaxed);
        bool ok = false;
        uint32_t ms = 0;
        while (!ok && ms < maxMs) {
            _nap(STEP_MS);
            const uint32_t now = _clock();
            ms = now - t0;
            ok = _q.open(now);
        }
        if (ms > _maxMs.load(std::memory_order_relaxed)) _maxMs.store(ms, std::memory_order_relaxed);
        if (!ok) {
            _forced.fetch_add(1, std::memory_order_relaxed);
            _q.forced(_clock());
        }
        if (took) *took = ms;
        return ok;
    }

    Stats Gate::stats() const
    {
        Stats s;
        s.waited = _waited.load(std::memory_order_relaxed);
        s.forced = _forced.load(std::memory_order_relaxed);
        s.maxMs = _maxMs.load(std::memory_order_relaxed);
        return s;
    }

#ifndef NATIVE
    namespace
    {
        Gate s_gate([]() -> uint32_t { return millis(); }, [](uint32_t ms) { vTaskDelay(pdMS_TO_TICKS(ms)); });
    }

    Gate& gate() { return s_gate; }
    void  moved() { s_gate.moved(); }
    bool  wait(uint32_t maxMs) { return s_gate.wait(maxMs); }
    Stats stats() { return s_gate.stats(); }
#endif
}
