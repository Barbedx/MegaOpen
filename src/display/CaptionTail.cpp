#include "CaptionTail.h"
#include <stdio.h>
#include <string.h>
#include "CaptionTailFont.h"
#include "MediaPane.h"
#include "TilePane.h"

namespace MegaOpen
{
    namespace CaptionTail
    {
        static void drawPitch(uint8_t* b, const char* text, int x, int y, uint8_t pitch, uint8_t colon)
        {
            if (!b || !text) return;
            for (; *text; ++text) {
                const char* at = strchr(kTailChars, *text);
                if (at && *text != ' ') {
                    const uint8_t* g = kTailFont[at - kTailChars];
                    for (uint8_t ry = 0; ry < kTailRows; ++ry)
                        for (uint8_t rx = 0; rx < 8; ++rx)
                            if (g[ry] & (0x80 >> rx)) MediaPane::px(b, x + rx, y + ry);
                }
                x += *text == ':' ? colon : pitch;
            }
        }

        void draw(uint8_t* b, const char* text, int x, int y) { drawPitch(b, text, x, y, PITCH, COLON); }

        void tail(uint8_t* b, uint8_t cells, const char* text)
        {
            drawPitch(b, text, GLASS_CELL0 + (int)cells * GLASS_PITCH, GLASS_TOP, GLASS_PITCH, GLASS_PITCH);
        }

        void calib(uint8_t x, int8_t dy, uint8_t* out)
        {
            MediaPane::clear(out);
            draw(out, "678", x, NOMINAL_Y + dy);
            char mark[12];
            snprintf(mark, sizeof(mark), "x%uy%d", (unsigned)x, (int)dy);
            TilePane::text(out, mark, 48 - TilePane::textWidth(mark, 1), 0, 1);
        }

        bool fromScene(const char* name, uint8_t* out)
        {
            // captail_x<d>_<m|z|p>
            if (!name || strncmp(name, "captail_x", 9) || strlen(name) != 12 || name[10] != '_') return false;
            const char d = name[9], s = name[11];
            if (d < '0' || d >= '0' + CALIB_X || (s != 'm' && s != 'z' && s != 'p')) return false;
            calib((uint8_t)(d - '0'), s == 'm' ? -1 : s == 'p' ? 1 : 0, out);
            return true;
        }
    }
}
