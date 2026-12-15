#pragma once
#include "../Features.h"
#if FEATURE_DISPLAY_CAN
#include <stddef.h>
#include <stdint.h>
#include "../display/ScreenProfile.h"
#include "../utils/Staged.h"

// The screen profiles on the board (docs/screen-profile.md, schema 1 and 2),
// built into the image (docs/design/megaopen-2.0.md §14, decision 7):
// docs/screen-profiles.default.json as display/ScreenDefaults.inc. No file
// on the board: a changed profile is a rebuild and a flash.
//
// What goes on the glass: the choice (the knob, the panel menu; for this
// run); else, the firmware's screen up (Cfg::ScreenMode) redrawn by the
// built-in profile of its id (#368's: street, box, box_climate, box_fuel,
// box_engine); else the firmware's own. net_svc works out which and stages
// it, parsed; the ui task draws it through staged() (UiProfile.cpp).
namespace App
{
    namespace Screens
    {
        // «Test: text offset» (ScreenTestOffset.inc): chosen by id as any
        // profile, but not of the built-in file and not on the knob's list.
        static constexpr const char* TEST_ID = "test_offset";

        // What the ui task draws. `seq` moves with every new choice or file.
        struct Active {
            bool     on = false;
            uint32_t seq = 0;
            MegaOpen::Screen::Profile p;
        };

        // setup(): parses the built-in screens and stages the first.
        void begin();
        // staged() has its buffers (begin() found the memory): before that,
        // and without, there is no profile.
        bool placed();
        // The ui task's: applyIfDirty() and live().
        Staged<Active, true>& staged();

        // The profile on the glass, by id; "" = none (the firmware's own
        // screens). nullptr = done; else no_file, no_profile, busy.
        const char* select(const char* id);

        // ---- the knob (#371): the left one held and turned steps the displays,
        // the firmware's screens and then these profiles (the built-in file's
        // own screens: not a firmware screen's id, not oem_*) -----------------
        static constexpr uint8_t LIST_MAX = 16;
        using Id = char[25];
        // The file's ids in its order (the first LIST_MAX), and the one wanted:
        // a choice asked for and not yet made, else the choice. The ui task's:
        // never waits; false = busy (the step is dropped).
        bool list(Id* ids, uint8_t& n, Id& wanted);
        // Asked from the ui task, made on net_svc (applyPending): the file is
        // parsed there, never on the ui task.
        void requestSelect(const char* id);
        // The panel menu's «Test: text offset»: on; chosen already, off. The
        // ui task's, as requestSelect(); false = busy.
        bool toggleTest();
        // The firmware's screen on the glass (Cfg::screenModeId), from the ui
        // task: a profile of that id redraws it.
        void setMode(const char* id);
        void applyPending();
    }
}
#endif
