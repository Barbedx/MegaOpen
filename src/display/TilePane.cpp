#include "TilePane.h"
#include <string.h>
#include "MediaPane.h"
#include "TilePaneFont.h"

namespace MegaOpen
{
    namespace TilePane
    {
        namespace
        {
            struct IconDef { const char* name; uint8_t rows[8]; };
            // Row = Icon. 8x8, a byte a row, MSB left (web/preview/genpics.js MINI).
            const IconDef kIcons[(uint8_t)Icon::_Count] = {
                {"none",  {0, 0, 0, 0, 0, 0, 0, 0}},
                {"temp",  {0x10, 0x28, 0x28, 0x28, 0x38, 0x7C, 0x7C, 0x38}},
                {"fuel",  {0x78, 0x48, 0x4E, 0x7A, 0x7A, 0x7A, 0x78, 0xFC}},
                {"batt",  {0x66, 0xFF, 0x81, 0xA1, 0xF5, 0xA1, 0x81, 0xFF}},
                {"cool",  {0x10, 0x1C, 0x10, 0x1C, 0x10, 0x38, 0x00, 0xDB}},
                {"speed", {0x3C, 0x42, 0x85, 0x89, 0x91, 0x81, 0x42, 0x00}},
                {"rpm",   {0x00, 0x3C, 0x42, 0x99, 0xA5, 0x81, 0x42, 0x00}},
                {"range", {0x08, 0x0C, 0xFE, 0xFF, 0xFE, 0x0C, 0x08, 0x00}},
                {"cons",  {0x10, 0x10, 0x38, 0x38, 0x7C, 0x7C, 0x7C, 0x38}},
                {"cabin", {0x18, 0x3C, 0x7E, 0xFF, 0x66, 0x66, 0x7E, 0x00}},
                {"clock", {0x3C, 0x42, 0x91, 0x91, 0x9D, 0x81, 0x42, 0x3C}},
            };

            // The next character of a UTF-8 text as a font index (kTileFont):
            // ASCII 0x20..0x7E -> 0..94, "°" (C2 B0) -> 95, anything else '?'.
            // Advances `s` past it; false at the end.
            bool next(const char*& s, uint8_t& glyph, bool& colon)
            {
                const uint8_t c = (uint8_t)*s;
                if (!c) return false;
                colon = c == ':';
                if (c < 0x80) {
                    ++s;
                    glyph = (c >= 0x20 && c <= 0x7E) ? (uint8_t)(c - 0x20) : (uint8_t)('?' - 0x20);
                    return true;
                }
                if (c == 0xC2 && (uint8_t)s[1] == 0xB0) { s += 2; glyph = 95; return true; }
                ++s;
                while (((uint8_t)*s & 0xC0) == 0x80) ++s;   // the rest of a multi-byte character
                glyph = (uint8_t)('?' - 0x20);
                return true;
            }
        }

        // ---- the two-column layout (4 tiles and more) -------------------------
        // The owner, 2026-12-15: the many-readings picture had one reading a
        // row; two a row with a smaller font. A tile is the icon (8 px) and
        // the value flush right in the 14 px after it, in a 3x5 font (a digit
        // 4 columns, '.' ':' 2, the degree 4); the right tile starts at x 25,
        // 2 px clear of the left one's value. A value wider than that loses
        // characters from its end ("13.62" -> "13.6").
        namespace Small
        {
            struct G { char c; uint8_t w; uint8_t rows[5]; };   // rows: the low w bits, the left column highest
            const G kGlyphs[] = {
                {'0', 3, {7, 5, 5, 5, 7}}, {'1', 3, {2, 6, 2, 2, 7}}, {'2', 3, {7, 1, 7, 4, 7}},
                {'3', 3, {7, 1, 3, 1, 7}}, {'4', 3, {5, 5, 7, 1, 1}}, {'5', 3, {7, 4, 7, 1, 7}},
                {'6', 3, {7, 4, 7, 5, 7}}, {'7', 3, {7, 1, 2, 2, 2}}, {'8', 3, {7, 5, 7, 5, 7}},
                {'9', 3, {7, 5, 7, 1, 7}}, {'.', 1, {0, 0, 0, 0, 1}}, {':', 1, {0, 1, 0, 1, 0}},
                {'-', 3, {0, 0, 7, 0, 0}}, {'L', 3, {4, 4, 4, 4, 7}}, {'V', 3, {5, 5, 5, 5, 2}},
                {'C', 3, {3, 4, 4, 4, 3}}, {'%', 3, {5, 1, 2, 4, 5}}, {'/', 3, {1, 1, 2, 4, 4}},
                {'k', 3, {4, 5, 6, 5, 5}}, {'m', 3, {0, 6, 7, 5, 5}}, {'h', 3, {4, 4, 6, 5, 5}},
                {' ', 1, {0, 0, 0, 0, 0}}, {'?', 3, {7, 1, 2, 0, 2}},
            };
            const G kDegree = {0, 3, {2, 5, 2, 0, 0}};
            const G* of(const char*& s)
            {
                const uint8_t c = (uint8_t)*s;
                if (c == 0xC2 && (uint8_t)s[1] == 0xB0) { s += 2; return &kDegree; }
                ++s;
                if (c >= 0x80) while (((uint8_t)*s & 0xC0) == 0x80) ++s;
                for (const G& g : kGlyphs) if ((uint8_t)g.c == c) return &g;
                return &kGlyphs[sizeof(kGlyphs) / sizeof(kGlyphs[0]) - 1];   // '?'
            }
            constexpr int TEXT_W = 14;
            // The glyphs of `s` that fit TEXT_W columns (a column between two), and their width.
            uint8_t fit(const char* s, const G** out, uint8_t cap, int& width)
            {
                uint8_t n = 0;
                width = 0;
                while (s && *s && n < cap) {
                    const G* g = of(s);
                    const int w = width + (n ? 1 : 0) + g->w;
                    if (w > TEXT_W) break;
                    out[n++] = g;
                    width = w;
                }
                while (n > 1 && out[n - 1]->c == '.') { --n; width -= out[n]->w + 1; }   // no dangling dot
                return n;
            }
            void drawText(uint8_t* b, const char* s, int right, int y)
            {
                const G* g[16];
                int w;
                const uint8_t n = fit(s, g, sizeof(g) / sizeof(g[0]), w);
                int x = right - w + 1;
                for (uint8_t i = 0; i < n; ++i) {
                    for (uint8_t ry = 0; ry < 5; ++ry)
                        for (uint8_t rx = 0; rx < g[i]->w; ++rx)
                            if (g[i]->rows[ry] & (1 << (g[i]->w - 1 - rx))) MediaPane::px(b, x + rx, y + ry);
                    x += g[i]->w + 1;
                }
            }
        }

        Icon iconFromName(const char* name)
        {
            if (!name) return Icon::None;
            for (uint8_t i = 0; i < (uint8_t)Icon::_Count; ++i)
                if (!strcmp(name, kIcons[i].name)) return (Icon)i;
            return Icon::None;
        }

        const char* iconName(Icon icon)
        {
            return kIcons[(uint8_t)icon < (uint8_t)Icon::_Count ? (uint8_t)icon : 0].name;
        }

        uint8_t textWidth(const char* s, uint8_t scale, uint8_t maxCells)
        {
            if (!s) return 0;
            uint16_t w = 0;
            uint8_t g, cells = 0;
            bool colon;
            while (cells < maxCells && next(s, g, colon)) { w += (colon ? 4 : 6) * scale; ++cells; }
            if (cells) w -= scale;
            return w > 255 ? 255 : (uint8_t)w;
        }

        void text(uint8_t* b, const char* s, int x, int y, uint8_t scale, uint8_t maxCells)
        {
            if (!s) return;
            uint8_t g, cells = 0;
            bool colon;
            while (cells < maxCells && next(s, g, colon)) {
                for (uint8_t ry = 0; ry < 8; ++ry) {
                    const uint8_t row = kTileFont[g][ry];
                    for (uint8_t rx = 0; rx < 5; ++rx) {
                        if (!(row & (0x10 >> rx))) continue;
                        for (uint8_t dy = 0; dy < scale; ++dy)
                            for (uint8_t dx = 0; dx < scale; ++dx)
                                MediaPane::px(b, x + rx * scale + dx, y + ry * scale + dy);
                    }
                }
                x += (colon ? 4 : 6) * scale;
                ++cells;
            }
        }

        void draw(const Tile* tiles, uint8_t n, uint8_t* out)
        {
            MediaPane::clear(out);
            if (!tiles || !n) return;
            if (n > MAX_TILES) n = MAX_TILES;
            if (n >= 4) {
                // Two a row: 4 tiles in 2 rows of 24 px, 5 or 6 in 3 rows of 16.
                const int rows = (n + 1) / 2, rowH = 48 / rows;
                for (uint8_t i = 0; i < n; ++i) {
                    const int x0 = (i % 2) * 25, y0 = (i / 2) * rowH;
                    const uint8_t ic = (uint8_t)tiles[i].icon;
                    if (ic && ic < (uint8_t)Icon::_Count) {
                        const int iy = y0 + (rowH - 8) / 2;
                        for (uint8_t ry = 0; ry < 8; ++ry)
                            for (uint8_t rx = 0; rx < 8; ++rx)
                                if (kIcons[ic].rows[ry] & (0x80 >> rx)) MediaPane::px(out, x0 + rx, iy + ry);
                    }
                    Small::drawText(out, tiles[i].text, x0 + 22, y0 + (rowH - 5) / 2);
                }
                return;
            }
            const int rowH = 48 / n;
            for (uint8_t i = 0; i < n; ++i) {
                const char* s = tiles[i].text ? tiles[i].text : "";
                const uint8_t k = (n <= 3 && textWidth(s, 2, CELLS) <= 36) ? 2 : 1;
                const int y0 = i * rowH;
                const uint8_t ic = (uint8_t)tiles[i].icon;
                if (ic && ic < (uint8_t)Icon::_Count) {
                    const int iy = y0 + (rowH - 8) / 2;
                    for (uint8_t ry = 0; ry < 8; ++ry)
                        for (uint8_t rx = 0; rx < 8; ++rx)
                            if (kIcons[ic].rows[ry] & (0x80 >> rx)) MediaPane::px(out, rx, iy + ry);
                }
                text(out, s, 48 - textWidth(s, k, CELLS), y0 + (rowH - 7 * k) / 2, k, CELLS);
            }
        }
    }
}
