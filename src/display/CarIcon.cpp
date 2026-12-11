#include "CarIcon.h"
#include <string.h>
#include "MediaPane.h"

namespace MegaOpen
{
    namespace CarIcon
    {
        namespace
        {
            using P = MediaPane;

            // A case, its terminal on the right, three charge bars.
            void battery(uint8_t* b)
            {
                P::rect(b, 3, 12, 40, 35, false);
                P::rect(b, 4, 13, 39, 34, false);       // a double wall reads at this size
                P::rect(b, 41, 19, 44, 28, true);       // the terminal
                for (int i = 0; i < 3; ++i) P::rect(b, 8 + i * 11, 17, 15 + i * 11, 30, true);
            }

            // Filled, by rows: rings of circle() leave holes between them.
            void disc(uint8_t* b, int cx, int cy, int r)
            {
                for (int dy = -r; dy <= r; ++dy) {
                    int dx = 0;
                    while ((dx + 1) * (dx + 1) + dy * dy <= r * r) ++dx;
                    P::hline(b, cx - dx, cx + dx, cy + dy);
                }
            }

            // A tube with a scale, the column, and the bulb, all on x = 23.
            void thermometer(uint8_t* b)
            {
                P::rect(b, 19, 2, 27, 34, false);
                P::rect(b, 21, 12, 25, 34, true);       // the column
                disc(b, 23, 38, 8);                     // the bulb
                for (int y = 6; y <= 26; y += 5) P::hline(b, 30, y == 16 ? 36 : 33, y);   // the scale
            }
        }

        Icon forUnit(const char* unit)
        {
            if (unit && !strcmp(unit, "V")) return Icon::Battery;
            if (unit && !strcmp(unit, "C")) return Icon::Thermometer;
            return Icon::Clock;
        }

        void draw(Icon icon, uint32_t daySecs, uint8_t* out)
        {
            P::clear(out);
            switch (icon) {
                case Icon::Battery:     battery(out); break;
                case Icon::Thermometer: thermometer(out); break;
                case Icon::Clock: {
                    // The pane's own clock face (MediaPane::Scene::Clock).
                    static MediaPane face;
                    face.setScene(MediaPane::Scene::Clock);
                    face.setClockSecs(daySecs);
                    face.compose(out);
                    break;
                }
            }
        }
    }
}
