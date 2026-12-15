#pragma once
#include <stddef.h>
#include <stdint.h>
#include "CarIcon.h"

// The box screens (Cfg::ScreenMode Box*): what each page says. A page is
// the OEM firmware's `21 05` box in its picture variant (FUN_090f76d8, seen on
// glass in v1.20.0-rc2, probes P1/P2): three rows of COLS, the first drawn as a
// title with a line under it, and the 48x48 picture beside them. The ui task
// sends one with showTextBesidePicture; the right knob turned while held pages
// through them (Knobs::Source, Keys::Action::PageNext/PagePrev).
//
//   Media    the track's title / artist / album (or the position)
//   ENGINE   coolant, battery                       (thermometer)
//   TRIP     average consumption, range             (gauge)
//   FUEL     fuel left, consumption now             (fuel pump)
//   CLIMATE  outside, cabin                         (thermometer)
//   DRIVE    speed, engine speed                    (gauge)
//
// A car page is offered only while the car has a value for one of its rows.
// Titles are English: the panel draws Latin only.
//
// Pure (no Arduino): host-tested in test/test_pane.
namespace MegaOpen
{
    namespace BoxPages
    {
        static constexpr uint8_t COLS = 17;   // MediaScreen::COLS_PICTURE: the slot
        // What a row may fill: the cells at the right reach the picture's frame line
        // (glass, 1.20.1: at 17 "80C" read "80(", the V of "12.43V" under the line;
        // the preview agent (task 338), from the photo: the 16th touches it too).
        static constexpr uint8_t TEXT = 15;

        enum class Page : uint8_t { Media = 0, Engine, Trip, Fuel, Climate, Drive, _Count };
        static constexpr uint8_t COUNT = (uint8_t)Page::_Count;

        // The car as the pages read it; `fresh` = recent enough to show.
        struct Car {
            bool    (*has)(void* ctx, uint8_t sig) = nullptr;
            int32_t (*get)(void* ctx, uint8_t sig) = nullptr;
            bool    (*fresh)(void* ctx, uint8_t sig) = nullptr;
            void*   ctx = nullptr;
        };

        const char* title(Page p);          // "ENGINE"; "" for Media
        CarIcon::Icon icon(Page p);         // a car page's picture
        // Media always; a car page while `car` has one of its signals.
        bool shown(Page p, const Car* car);
        // The next page shown from `p`, `dir` +1 or -1, wrapping; `p` when no
        // other is shown (Media when `p` itself is not).
        Page step(Page p, int8_t dir, const Car* car);
        // The first car page shown; Media when none.
        Page firstCar(const Car* car);

        typedef char Rows[3][COLS + 1];
        // A car page: its title, then "Label   value" on COLS.
        void carRows(Page p, const Car& car, Rows out);
        // Now-playing: the title, the artist, then the album or else `position`
        // ("1:23 / 3:45", "" for none). Each longer than COLS goes in pages at
        // words (PaneText), the page `elapsedMs` after the track came.
        void mediaRows(const char* title, const char* artist, const char* album,
                       const char* position, uint32_t elapsedMs, Rows out);
    }
}
