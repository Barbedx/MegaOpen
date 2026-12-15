#pragma once
#include <stddef.h>
#include <stdint.h>
#include "../vehicle/Signals.h"

// One car signal as the panel prints it: its label on the left (label()), the
// value with its unit flush right, "?" after a value whose decode no car has
// confirmed yet (the caller says; the car screen does not ask for it), "--"
// for one too old to trust. The panel menu's Live data rows and the car
// screen both use it, so they never disagree.
//
// Pure (no Arduino): native-tested.
namespace MenuUi
{
    // A decoded value older than this is shown as "--".
    inline constexpr uint32_t STALE_MS = 5000;

    // The driver's word for a signal ("Coolant" for eng_temp), at most
    // LABEL_MAX ASCII characters; its name when it has none.
    inline constexpr uint8_t LABEL_MAX = 8;
    const char* label(const Vehicle::Meta& m);

    // The value alone: "92C", "14.12V", "on", "--" when !fresh, then "?" when
    // !verified. `out` gets at most cap-1 characters; a number too long for it
    // with its unit loses decimals (rounded), the unit stays: "13.6V" in five.
    void signalValue(char* out, size_t cap, const Vehicle::Meta& m, int32_t v, bool fresh, bool verified);

    // "name ... value" laid out on exactly `width` columns (cut to cap-1).
    void signalRow(char* out, size_t cap, size_t width, const Vehicle::Meta& m, int32_t v,
                   bool fresh, bool verified);

    // The car screen's «Поїздка» preset (Cfg::CarPreset::Trip), three rows on
    // `width` columns from the derived trip signals:
    //   "L/100km    7.2/6.8"   cons_inst / cons_avg ("--" for either one missing)
    //   "Range        420km"   range_calc
    //   "Trip       123.4km"   trip_km
    // "--" with no data; "?" after a value not yet verified, as everywhere else.
    // trip_km is a total: once `seen` it keeps its last value after it goes
    // stale (the engine off), with "?".
    struct TripVal { int32_t v; bool fresh, verified, seen = false; };
    void tripRows(char* const rows[3], size_t cap, size_t width, const TripVal& inst,
                  const TripVal& avg, const TripVal& range, const TripVal& km);

    // The car rows for a screen that also shows the panel's own cells (the
    // street screen: its clock and the outside temperature under our rows):
    // `in` without the outside temperature, the rest moved up, SIG_COUNT
    // after. The glass, 1.20.4: «Outside -3C» above the panel's own -3°C.
    void withoutPanelCells(const uint8_t* in, uint8_t n, uint8_t* out);
}
