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
            // A pump: the body with its window, the hose to the nozzle on the right.
            void fuel(uint8_t* b)
            {
                P::rect(b, 8, 8, 27, 44, false);
                P::rect(b, 9, 9, 26, 43, false);
                P::rect(b, 12, 13, 23, 22, true);       // the window
                P::hline(b, 4, 31, 45);                 // the base
                P::hline(b, 4, 31, 46);
                P::line(b, 27, 14, 35, 14);             // the hose
                P::line(b, 35, 14, 39, 20);
                P::vline(b, 39, 20, 36);
                P::vline(b, 40, 20, 36);
                P::line(b, 39, 36, 34, 40);
            }

            // A dial: the rim, the ticks of its upper half, a needle, the hub.
            void gauge(uint8_t* b)
            {
                P::circle(b, 24, 26, 21);
                P::circle(b, 24, 26, 20);
                for (int a = -90; a <= 90; a += 30) {   // from the left, over the top
                    const int s = P::isin(a), c = P::icos(a);
                    P::line(b, 24 + s * 15 / 1024, 26 - c * 15 / 1024, 24 + s * 19 / 1024, 26 - c * 19 / 1024);
                }
                P::line(b, 24, 26, 36, 14);             // the needle, past the middle
                disc(b, 24, 26, 3);
            }

            // Filled, column by column.
            void play(uint8_t* b)
            {
                for (int x = 14; x <= 38; ++x) {
                    const int h = (38 - x) * 14 / 24;
                    P::vline(b, x, 24 - h, 24 + h);
                }
            }
            void pause(uint8_t* b)
            {
                P::rect(b, 13, 10, 20, 38, true);
                P::rect(b, 28, 10, 35, 38, true);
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
                case Icon::Fuel:        fuel(out); break;
                case Icon::Gauge:       gauge(out); break;
                case Icon::Play:        play(out); break;
                case Icon::Pause:       pause(out); break;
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
