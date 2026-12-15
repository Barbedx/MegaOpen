#pragma once
#include <stdint.h>

// The boot line's crash counts (src/app/BootLog.cpp, NVS "sys"): since the
// image that runs now, and in all. The car, 2026-12-15: `crashes=1630` on a
// healthy 2.0.1 was the lifetime count (1.23.x's boot loops, cranking
// brown-outs) and read as today's. Pure (test_boot).
namespace Boot
{
    namespace CrashTally
    {
        enum class Kind : uint8_t { Clean, Crash, BrownOut };   // panic and every watchdog: Crash

        struct Tally {
            uint32_t image = 0;      // the image the two "since" counts are of (its ELF sha's first word)
            uint32_t crashes = 0;    // since that image
            uint32_t brownouts = 0;  // since that image
            uint32_t all = 0;        // every abnormal reset ever (the old `crashes` key)
        };

        // This boot, of `image`, after reset `k`: a new image starts its counts at 0.
        inline void onBoot(Tally& t, uint32_t image, Kind k)
        {
            if (t.image != image) { t.image = image; t.crashes = 0; t.brownouts = 0; }
            if (k == Kind::Crash) { ++t.crashes; ++t.all; }
            if (k == Kind::BrownOut) { ++t.brownouts; ++t.all; }
        }
    }
}
