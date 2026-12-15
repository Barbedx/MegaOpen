#pragma once
#include <stdint.h>

// A picture caption longer than its five cells: the panel draws the first
// five ("0:00/", the picture header's text field), and the rest (":45") is
// drawn here as pixels at the left edge of the 48x48 picture, in a font like
// the glass's, so the two read as one row.
//
// Where the caption ends against the picture is not measured yet (photos say
// the sixth cell would start a few columns LEFT of the bitmap, so a tail can
// only start at column 0 or later). calib() is the screen that measures it:
// caption "12345" from the panel, "678" from here at column x (0..7) and row
// NOMINAL_Y + dy, the variant written small in the corner. The owner steps
// the variants on the glass and names the one that reads "12345678" evenly;
// that pair becomes the constant draw() is called with.
//
// Pure (no Arduino), native-tested against the previewer's bitmaps
// (web/preview/genpics.js; tools/gen_screens.mjs writes the font and the
// golden pictures).
namespace MegaOpen
{
    namespace CaptionTail
    {
        inline constexpr int     NOMINAL_Y = 32;   // the caption's top row on glass (33) less the picture's (1)
        inline constexpr uint8_t PITCH     = 11;   // a cell of the glass's big font; ':' advances COLON
        inline constexpr uint8_t COLON     = 5;
        inline constexpr uint8_t CALIB_X   = 8;    // calib variants: x 0..7
        inline constexpr uint16_t BYTES    = 288;

        // Draws `text` into `b` (not cleared: it goes over a picture) with its
        // first cell's left column at x and top row at y. Glyphs: digits and
        // ":/-. "; anything else is a blank cell.
        void draw(uint8_t* b, const char* text, int x, int y);

        // The caption's cells on glass, from the owner's photo (2026-12-13,
        // TryzubClock under the old firmware: the caption "1:26" left of the
        // picture, "> 1:26" and the progress in the bitmap): a big cell is
        // GLASS_PITCH columns, ':' a whole cell; the caption's digits start on
        // the picture's row GLASS_TOP; cell 0 starts at the picture's column
        // GLASS_CELL0 (left of it), so the cell after four characters starts
        // at column 1. Read off the photo, not swept: one or two columns either way.
        inline constexpr uint8_t GLASS_PITCH = 9;
        inline constexpr int     GLASS_TOP   = 34;
        inline constexpr int     GLASS_CELL0 = -35;

        // `text` drawn as the caption's continuation (not cleared): from the
        // cell after `cells` caption characters, GLASS_PITCH a cell, the
        // caption's rows. "1:26" + "/3:45" reads as one row.
        void tail(uint8_t* b, uint8_t cells, const char* text);

        // The calibration picture: clears `out`, "678" at (x, NOMINAL_Y + dy),
        // "x<x>y<dy>" in the top right corner.
        void calib(uint8_t x, int8_t dy, uint8_t* out);

        // A profile's scene name for a calibration picture, "captail_x<0-7>_<m|z|p>"
        // (dy -1, 0, +1): draws it and returns true; false for any other name.
        bool fromScene(const char* name, uint8_t* out);
    }
}
