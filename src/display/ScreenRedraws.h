#pragma once
#include <string.h>

// Of the built-in screen file (ScreenDefaults.inc), the firmware's screens it
// redraws (docs/screen-profile-2.md); its other firmware-screen ids (music,
// car ...) are references. Every box page the file defines must be here: one
// left out sends the knob's turn onto it to the firmware's own renderer and
// back, so the pages look different and the switch flickers (the car, boot
// 2151). test_screens checks the file against this list.
namespace ScreenRedraws
{
    constexpr const char* const IDS[] = {"street", "box", "box_climate", "box_fuel", "box_engine", "box_trip", "box_drive"};
    inline bool has(const char* id)
    {
        for (const char* r : IDS) if (id && !strcmp(r, id)) return true;
        return false;
    }
}
