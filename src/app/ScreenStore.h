#pragma once
#include "../Features.h"
#if FEATURE_DISPLAY_CAN
#include <stddef.h>
#include <stdint.h>
#include "../display/ScreenProfile.h"
#include "../utils/Staged.h"

// The screen editor's profiles on the board (docs/screen-profile.md, schema 1).
//
//   /cfg/screens.json   the editor's file as it came (export / save there)
//   /cfg/screen.sel     the profile on the glass: its id, empty = none
//
// httpd writes both (POST /api/screens) after Screen::check(); the ui task
// takes the chosen profile, parsed, through staged() and draws it in place
// of the firmware's own screens (UiProfile.cpp). No file, no choice, a file
// that no longer parses or a choice that is not in it: nothing changes on
// the glass.
namespace App
{
    namespace Screens
    {
        static constexpr const char* PATH = "/cfg/screens.json";
        static constexpr size_t FILE_MAX = 96 * 1024;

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

        // ---- the knob (#371): the left one held and turned steps the displays,
        // the firmware's screens and then these profiles --------------------------
        static constexpr uint8_t LIST_MAX = 16;
        using Id = char[25];
        // The file's ids in its order (the first LIST_MAX), and the one wanted:
        // a choice asked for and not yet made, else the choice. The ui task's:
        // never waits; false = busy (the step is dropped).
        bool list(Id* ids, uint8_t& n, Id& wanted);
        // Asked from the ui task, made on net_svc (applyPending): the file is
        // read and the choice written there, never on the ui task.
        void requestSelect(const char* id);
        void applyPending();
    }
}
#endif
