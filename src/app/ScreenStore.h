#pragma once
#include "../Features.h"
#if FEATURE_DISPLAY_CAN
#include <stddef.h>
#include <stdint.h>
#include "../display/ScreenProfile.h"
#include "../utils/Staged.h"

// The screen profiles on the board (docs/screen-profile.md, schema 1 and 2).
//
//   /cfg/screens.json   the owner's file as it came (the editor's export, or by hand)
//   /cfg/screen.sel     the owner's choice: an id, empty = none
//   no file             the built-in screens, docs/screen-profiles.default.json
//
// What goes on the glass: the choice; else, the firmware's screen up
// (Cfg::ScreenMode) redrawn by the profile of its id (docs/screen-profile.md:
// an uploaded file redraws every screen it names; the built-in one only
// #368's: street, box, box_climate, box_fuel, box_engine); else the
// firmware's own. httpd and net_svc work out which and stage it, parsed; the
// ui task draws it through staged() (UiProfile.cpp).
namespace App
{
    namespace Screens
    {
        static constexpr const char* PATH = "/cfg/screens.json";
        static constexpr size_t FILE_MAX = 96 * 1024;
        // «Test: text offset» (ScreenTestOffset.inc): chosen by id as any
        // profile, but not of the file and not on the knob's list.
        static constexpr const char* TEST_ID = "test_offset";

        // What the ui task draws. `seq` moves with every new choice or file.
        struct Active {
            bool     on = false;
            uint32_t seq = 0;
            MegaOpen::Screen::Profile p;
        };

        // setup(), after the flash log mounted littlefs: the choice of the last boot.
        void begin();
        bool ready();
        // staged() has its buffers (begin() found the memory): before that,
        // and without, there is no profile.
        bool placed();
        // The ui task's: applyIfDirty() and live().
        Staged<Active, true>& staged();

        // ---- httpd --------------------------------------------------------------
        // A new file, `json` of `n` bytes. nullptr = saved; else a code
        // (bad_json, schema with `e` filled, too_big, no_memory, no_fs,
        // file_failed). The choice stays if its id is still in the file,
        // else it is cleared. `count`: the file's profiles.
        const char* save(const char* json, size_t n, MegaOpen::Screen::Errors& e, uint16_t& count);
        // The profile on the glass, by id; "" = none (the firmware's own
        // screens). nullptr = done; else no_file, no_profile, no_fs, file_failed.
        const char* select(const char* id);
        // The choice, "" none.
        void active(char* out, size_t cap);
        // No file of the owner's: the built-in screens (GET /api/screens?file=1 serves them).
        bool builtin();
        const char* defaultText();

        // ---- the knob (#371): the left one held and turned steps the displays,
        // the firmware's screens and then these profiles (the file's own
        // screens: not a firmware screen's id, not the built-in oem_*) ---------
        static constexpr uint8_t LIST_MAX = 16;
        using Id = char[25];
        // The file's ids in its order (the first LIST_MAX), and the one wanted:
        // a choice asked for and not yet made, else the choice. The ui task's:
        // never waits; false = busy (the step is dropped).
        bool list(Id* ids, uint8_t& n, Id& wanted);
        // Asked from the ui task, made on net_svc (applyPending): the file is
        // read and the choice written there, never on the ui task.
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
