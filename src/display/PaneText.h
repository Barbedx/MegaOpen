#pragma once
#include <stddef.h>
#include <stdint.h>

// The text that goes with the picture on the OEM navigation screen
// (AffaDisplay 2.0, read from the Carminat 5000 firmware): a line beside it
// (`B3 52`, LINE characters, which the panel wraps over two rows) and a short
// field on the picture itself (its header; `29 0B` changes it alone). What
// goes in them is Cfg::PaneLine / Cfg::PaneValue; the ui task decides.
//
// Pure (no Arduino): host-tested in test/test_pane. Text in is the panel's
// ASCII already (MediaScreen holds it folded).
namespace MegaOpen
{
    namespace PaneText
    {
        static constexpr uint8_t  LINE    = 15;     // carminat::kNavStreetChars (the Becker cut)
        // The long street (Cfg::Settings::paneLongStreet): what the panel takes
        // in one `B3 52`, which wraps it at a word (carminat::kNavStreetMax).
        static constexpr uint8_t  LINE_LONG = 63;
        static constexpr uint8_t  VALUE   = 5;      // carminat::kNavTextChars
        // One page of a long line this long: the panel re-wraps each new
        // text, so a marquee would move the wrap; pages read better.
        static constexpr uint32_t PAGE_MS = 3000;

        // "Artist - Title", or whichever is set; "" with neither (or the
        // head unit's "---" placeholder title).
        void track(const char* artist, const char* title, char* out, size_t cap);

        // How many pages `text` takes, at most `width` (LINE) characters each, broken
        // at a space where a word would be cut (a word longer than LINE is
        // cut). 0 for an empty text.
        uint8_t pages(const char* text, uint8_t width = LINE);
        // Page `k` (modulo pages()) into `out` (width + 1), its spaces trimmed.
        void page(const char* text, uint8_t k, char* out, uint8_t width = LINE);
        // The page shown `elapsedMs` after the text came, PAGE_MS each.
        void pageAt(const char* text, uint32_t elapsedMs, char* out, uint8_t width = LINE);

        // The frames that go out when a picture is owed, in the OEM's order
        // (FUN_090f76d8 and the navi start capture): the street (`B3 52`) first,
        // then the picture (`21 0B`). Writes `out` (2), returns how many.
        enum class Frame : uint8_t { Street, Picture };
        uint8_t pictureOrder(bool withLine, Frame* out);

        // Two rows in one `B3 52`: the panel wraps the street by characters, ROW
        // cells a row (glass, rc2 S6/S7). So row 1 is cut to ROW and padded to
        // it, row 2 cut to ROW after it; trailing spaces dropped. `out` holds
        // 2 * ROW + 1. Rows are the panel's ASCII already.
        static constexpr uint8_t ROW = 15;
        void twoRows(const char* r1, const char* r2, char* out);

        // "M:SS" up to "99:59" (saturates), into VALUE + 1.
        void position(uint32_t secs, char* out);
    }
}
