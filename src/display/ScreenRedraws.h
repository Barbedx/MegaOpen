#pragma once
#include <string.h>

// Of the built-in screen file (ScreenDefaults.inc), the firmware's screens it
// redraws (#368's table, docs/screen-profile-2.md); its other firmware-screen
// ids (music, car ...) are references. Every box page the file defines is
// here: the car, 2026-12-15 (boot 2151): box_trip and box_drive were in the
// file but not in this list, so the knob's turn onto box_drive left the
// profiles for the firmware's own renderer ("profile: off") and back on the
// next turn: the box pages looked different and the switch flickered.
// test_screens checks the file against this list.
namespace ScreenRedraws
{
    constexpr const char* const IDS[] = {"street", "box", "box_climate", "box_fuel", "box_engine", "box_trip", "box_drive"};
    inline bool has(const char* id)
    {
        for (const char* r : IDS) if (id && !strcmp(r, id)) return true;
        return false;
    }
}
