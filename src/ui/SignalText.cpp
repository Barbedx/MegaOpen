#include "SignalText.h"
#include <stdio.h>
#include <string.h>
#include "../utils/Fixed.h"

namespace MenuUi
{
    void signalValue(char* out, size_t cap, const Vehicle::Meta& m, int32_t v, bool fresh, bool verified)
    {
        if (!cap) return;
        if (!fresh) {
            snprintf(out, cap, "--");
        } else if (m.boolean) {
            snprintf(out, cap, "%s", v ? "on" : "off");
        } else {
            // Too long for `out` (the picture's five cells: "13.62V"): fewer
            // decimals, rounded, so the unit stays ("13.6V"; the glass, 1.20.4:
            // a bare "13.62" said nothing).
            char num[24];
            int64_t x = v;
            uint8_t dec = m.decimals;
            Fixed::text(num, sizeof(num), x, dec);
            while (dec && strlen(num) + strlen(m.unit) + 1 > cap) {
                x = (x + (x < 0 ? -5 : 5)) / 10;
                --dec;
                Fixed::text(num, sizeof(num), x, dec);
            }
            snprintf(out, cap, "%s%s", num, m.unit);
        }
        if (!verified) {
            const size_t n = strlen(out);
            if (n + 1 < cap) { out[n] = '?'; out[n + 1] = 0; }
        }
    }

    // name left, value flush right, on exactly `width` columns (cut to cap-1);
    // the value wins over the name.

    // The words on the glass (#330): what the driver reads, at most LABEL_MAX
    // ASCII characters, by the signal's name (its id stays the web's). A
    // signal with none here (a user signal, a rare one) shows its name.
    const char* label(const Vehicle::Meta& m)
    {
        struct Row { const char* name; const char* label; };
        static const Row kRows[] = {
            {"speed", "Speed"},        {"rpm", "RPM"},             {"steering", "Steer"},
            {"odometer", "Odo"},       {"odo_cluster", "Odo"},     {"out_temp", "Outside"},
            {"eng_temp", "Coolant"},   {"intake_temp", "Intake"},  {"cabin_temp", "Cabin"},
            {"batt_v", "Battery"},     {"fuel_level", "Fuel"},     {"fuel_level_apv", "Fuel"},
            {"fuel_pct", "Fuel"},      {"fuel_inst", "Cons now"},  {"fuel_avg", "Cons avg"},
            {"cons_inst", "Cons now"}, {"cons_avg", "Cons avg"},   {"fuel_rate", "Fuel/h"},
            {"range", "Range"},        {"range_calc", "Range"},    {"trip1", "Trip 1"},
            {"trip2", "Trip 2"},       {"trip_km", "Trip"},        {"trip_min", "Trip t"},
            {"trip_fuel", "Fuel use"}, {"avg_speed", "Avg km/h"},  {"oil_level", "Oil"},
            {"service_km", "Service"}, {"service_calc", "Service"},{"throttle", "Throttle"},
            {"gear", "Gear"},          {"prnd", "Selector"},       {"accel_long", "Accel"},
            {"accel_lat", "Lateral"},  {"yaw_rate", "Yaw"},        {"clim_set", "Clim set"},
            {"clim_air_set", "Air set"}, {"clim_evap", "Evap"},    {"clim_blower", "Blower"},
            {"ac_temp_drv", "Set L"},  {"ac_temp_pass", "Set R"},  {"ac_fan", "Fan"},
            {"sun_lux", "Sun"},        {"roof_pos", "Roof"},       {"wipers", "Wipers"},
            {"handbrake", "Handbrk"},  {"reverse", "Reverse"},     {"mil", "Engine!"},
            {"board_heap", "Heap"},    {"board_uptime", "Uptime"}, {"wifi_rssi", "WiFi"},
        };
        if (!m.name) return "";
        for (const Row& r : kRows) if (!strcmp(r.name, m.name)) return r.label;
        return m.name;
    }
    static void lay(char* out, size_t cap, size_t width, const char* name, const char* val)
    {
        const size_t w = cap - 1 < width ? cap - 1 : width;
        const size_t vl = strlen(val) < w ? strlen(val) : w;
        size_t nl = strlen(name);
        if (nl + vl + 1 > w) nl = w > vl + 1 ? w - vl - 1 : 0;
        memset(out, ' ', w);
        memcpy(out, name, nl);
        memcpy(out + (w - vl), val, vl);
        out[w] = 0;
    }

    void signalRow(char* out, size_t cap, size_t width, const Vehicle::Meta& m, int32_t v,
                   bool fresh, bool verified)
    {
        if (!cap) return;
        char val[24];
        signalValue(val, sizeof(val), m, v, fresh, verified);
        lay(out, cap, width, label(m), val);
    }

    void tripRows(char* const rows[3], size_t cap, size_t width, const TripVal& inst,
                  const TripVal& avg, const TripVal& range, const TripVal& km)
    {
        if (!cap) return;
        // x10 with one decimal, or "--".
        auto x10 = [](char* o, size_t n, const TripVal& t) {
            if (!t.fresh) { snprintf(o, n, "--"); return; }
            const int32_t a = t.v < 0 ? -t.v : t.v;
            snprintf(o, n, "%s%ld.%ld", t.v < 0 ? "-" : "", (long)(a / 10), (long)(a % 10));
        };
        char a[12], b[12], val[28];
        x10(a, sizeof(a), inst);
        x10(b, sizeof(b), avg);
        const bool guess = (inst.fresh && !inst.verified) || (avg.fresh && !avg.verified);
        snprintf(val, sizeof(val), "%s/%s%s", a, b, guess ? "?" : "");
        lay(rows[0], cap, width, "L/100km", val);

        signalValue(val, sizeof(val), Vehicle::meta(Vehicle::SIG_RANGE_CALC), range.v, range.fresh,
                    range.verified || !range.fresh);
        lay(rows[1], cap, width, "Range", val);
        const bool kmShown = km.fresh || km.seen;
        signalValue(val, sizeof(val), Vehicle::meta(Vehicle::SIG_TRIP_KM), km.v, kmShown,
                    !kmShown || (km.fresh && km.verified));
        lay(rows[2], cap, width, "Trip", val);
    }

    void withoutPanelCells(const uint8_t* in, uint8_t n, uint8_t* out)
    {
        uint8_t k = 0;
        for (uint8_t i = 0; i < n; ++i)
            if (in[i] != Vehicle::SIG_OUT_TEMP) out[k++] = in[i];
        while (k < n) out[k++] = Vehicle::SIG_COUNT;
    }
}
