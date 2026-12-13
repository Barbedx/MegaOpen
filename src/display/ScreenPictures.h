#pragma once
#include <stdint.h>

// The layers of a screen profile (docs/screen-profile.md, "The picture") that
// the firmware draws itself and that stand still: icon:* (CarIcon), bmp:*
// (PaneImages, the OEM arrow). The moving ones (scene:*) are the ui task's
// panes. oem:* and raw: are ScreenProfile's.
//
// Pure (no Arduino): native-tested against the editor's bitmaps (test_screens).
namespace MegaOpen
{
    namespace ScreenPictures
    {
        // `src` into `out` (288 bytes). `daySecs`: the time icon:clock and
        // bmp:tryzub_clock draw. False: not a still layer of ours.
        bool still(const char* src, uint32_t daySecs, uint8_t* out);
    }
}
