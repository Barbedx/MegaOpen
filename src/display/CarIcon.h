#pragma once
#include <stdint.h>

// The picture beside the car rows (Cfg::ScreenMode::CarIcon): one 48x48
// image in the pane, what the first row is. The shapes are AffaDisplay's
// bench icons (tools/gen_navicons.js at d4583fd^: battery(), thermo(), the
// clock face; on glass in ebbdda3), drawn larger: the value is in the row
// beside it, not under the picture.
//
// Pure (no Arduino): host-tested in test/test_pane.
namespace MegaOpen
{
    namespace CarIcon
    {
        // Fuel and Gauge: the box screens' car pages; Play and Pause: their
        // now-playing page with no scene in the pane (BoxPages).
        enum class Icon : uint8_t { Battery, Thermometer, Clock, Fuel, Gauge, Play, Pause };

        // By the first row's unit: volts = the battery, degrees = the
        // thermometer, anything else (or no signal) = the clock, the time now.
        Icon forUnit(const char* unit);

        // Into `out` (MediaPane::BYTES). `daySecs` is read by the clock only.
        void draw(Icon icon, uint32_t daySecs, uint8_t* out);
    }
}
