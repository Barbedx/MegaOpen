#include "BoxPages.h"
#include <stdio.h>
#include <string.h>
#include "PaneText.h"
#include "../ui/SignalText.h"
#include "../vehicle/Signals.h"

namespace MegaOpen
{
    namespace BoxPages
    {
        namespace
        {
            struct Def {
                const char*   title;
                CarIcon::Icon icon;
                uint8_t       sig[2];
            };
            // Row = Page; Media has no signals.
            const Def kPages[COUNT] = {
                {"",        CarIcon::Icon::Clock,       {Vehicle::SIG_COUNT,     Vehicle::SIG_COUNT}},
                {"ENGINE",  CarIcon::Icon::Thermometer, {Vehicle::SIG_ENG_TEMP,  Vehicle::SIG_BATT_V}},
                {"TRIP",    CarIcon::Icon::Gauge,       {Vehicle::SIG_CONS_AVG,  Vehicle::SIG_RANGE_CALC}},
                {"FUEL",    CarIcon::Icon::Fuel,        {Vehicle::SIG_FUEL_LEVEL, Vehicle::SIG_CONS_INST}},
                {"CLIMATE", CarIcon::Icon::Thermometer, {Vehicle::SIG_OUT_TEMP,  Vehicle::SIG_CABIN_TEMP}},
                {"DRIVE",   CarIcon::Icon::Gauge,       {Vehicle::SIG_SPEED,     Vehicle::SIG_RPM}},
            };
            const Def& def(Page p) { return kPages[(uint8_t)p < COUNT ? (uint8_t)p : 0]; }
        }

        const char* title(Page p) { return def(p).title; }
        CarIcon::Icon icon(Page p) { return def(p).icon; }

        bool shown(Page p, const Car* car)
        {
            if (p == Page::Media) return true;
            if ((uint8_t)p >= COUNT || !car || !car->has) return false;
            for (uint8_t sg : def(p).sig)
                if (sg < Vehicle::SIG_COUNT && car->has(car->ctx, sg)) return true;
            return false;
        }

        Page step(Page p, int8_t dir, const Car* car)
        {
            uint8_t i = (uint8_t)p < COUNT ? (uint8_t)p : 0;
            for (uint8_t n = 0; n < COUNT; ++n) {
                i = (uint8_t)((i + COUNT + (dir < 0 ? -1 : 1)) % COUNT);
                if (shown((Page)i, car)) return (Page)i;
            }
            return shown(p, car) ? p : Page::Media;
        }

        Page firstCar(const Car* car)
        {
            for (uint8_t i = 1; i < COUNT; ++i) if (shown((Page)i, car)) return (Page)i;
            return Page::Media;
        }

        void carRows(Page p, const Car& car, Rows out)
        {
            snprintf(out[0], sizeof(out[0]), "%s", title(p));
            for (uint8_t r = 0; r < 2; ++r) {
                const uint8_t sg = def(p).sig[r];
                out[r + 1][0] = 0;
                if (sg >= Vehicle::SIG_COUNT || !car.has || !car.has(car.ctx, sg)) continue;
                MenuUi::signalRow(out[r + 1], sizeof(out[r + 1]), TEXT, Vehicle::meta(sg),
                                  car.get(car.ctx, sg), car.fresh && car.fresh(car.ctx, sg), true);
            }
        }

        void mediaRows(const char* t, const char* a, const char* al, const char* pos,
                       uint32_t elapsedMs, Rows out)
        {
            if (t && !strcmp(t, "---")) t = "";        // the head unit's placeholder
            PaneText::pageAt(t ? t : "", elapsedMs, out[0], TEXT);
            PaneText::pageAt(a ? a : "", elapsedMs, out[1], TEXT);
            if (al && al[0]) PaneText::pageAt(al, elapsedMs, out[2], TEXT);
            else             snprintf(out[2], sizeof(out[2]), "%s", pos ? pos : "");
        }
    }
}
