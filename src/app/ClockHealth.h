#pragma once
#include <stdint.h>

// Where the panel's clock comes from, and the health chain `clock` built on
// it. Two automatic sources: the phone (CTS, while it is connected) and the
// head unit's 0x9D (once a minute, unprompted; src/app/HuLink.cpp onHuClock). Either
// one alone keeps the panel's clock right. Pure: native-tested (test_media).
namespace App
{
    namespace Ui
    {
        // Who set the panel's clock last (GET /api/media clockSrc).
        enum class ClockSrc : uint8_t { None = 0, Hu, Manual };

        // The head unit sends 0x9D every minute: one missed is fine, three
        // missed is a head unit that stopped (or never was).
        inline constexpr uint32_t HU_CLOCK_FRESH_MS = 150000;

        struct ClockHealth {
            const char* state;   // "off" | "idle" | "ok"
            const char* code;    // stable; the page has the words for it
        };

        // want: autoTime is on. src, sinceSetMs: who set the clock last and how
        // long ago. The head unit counts while its minutes keep coming; a
        // manual set does not. (The phone's clock, BLE CTS, went with 2.0.)
        inline ClockHealth clockHealth(bool want, ClockSrc src, uint32_t sinceSetMs)
        {
            if (!want) return {"off", "clock_off"};
            if (src == ClockSrc::Hu && sinceSetMs <= HU_CLOCK_FRESH_MS)
                return {"ok", "clock_hu"};
            return {"idle", "clock_no_source"};
        }
    }
}
