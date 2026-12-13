#pragma once
#include <stdint.h>

// The "general" picture: up to six pairs "mini icon - value" in one 48x48
// pane, the numbers inside the bitmap (a screen profile's `gen:tiles` layer,
// docs/screen-profile-2.md). The caller resolves the placeholders; this only
// draws. Pure (no Arduino), native-tested against the previewer's bitmaps
// (web/preview/genpics.js is the same layout; tools/gen_screens.mjs writes
// this module's font and the test's golden pictures from it).
//
// Layout: n rows of 48/n pixels. The icon is 8x8 at the left, centred in its
// row; the text is flush right, at most CELLS characters of the 5x7 font (a
// cell advances 6 columns, ':' 4). With three rows or fewer, a text that fits
// 36 columns doubled is drawn doubled.
namespace MegaOpen
{
    namespace TilePane
    {
        enum class Icon : uint8_t { None = 0, Temp, Fuel, Batt, Cool, Speed, Rpm, Range, Cons, Cabin, Clock, _Count };

        // The profile's icon names: "temp", "fuel", ... ; None for "none", null or unknown.
        Icon        iconFromName(const char* name);
        const char* iconName(Icon icon);

        struct Tile {
            Icon        icon;
            const char* text;   // UTF-8, placeholders already resolved; ASCII and "°" are drawn, the rest as '?'
        };

        inline constexpr uint8_t MAX_TILES = 6;
        inline constexpr uint8_t CELLS     = 6;
        inline constexpr uint16_t BYTES    = 288;   // MediaPane::BYTES

        // Clears `out` (BYTES) and draws the first min(n, MAX_TILES) tiles.
        void draw(const Tile* tiles, uint8_t n, uint8_t* out);

        // The 5x7 font, for another picture that needs words: `s` at (x, y),
        // scale 1 or 2, at most `maxCells` characters. textWidth: its columns.
        void    text(uint8_t* b, const char* s, int x, int y, uint8_t scale, uint8_t maxCells = 255);
        uint8_t textWidth(const char* s, uint8_t scale, uint8_t maxCells = 255);
    }
}
