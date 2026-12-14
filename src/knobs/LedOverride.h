#pragma once
#include <stdint.h>
#include <stddef.h>
#include "KnobConfig.h"

// The app's colours on the knob rings (mo-protocol-2.0.md §14, decision 10):
// LEDS asks for a solid, per-LED, blink or pulse colour for a duration, then
// the board's own state returns. Pure: time is passed in, nothing is read.
// Zones: bit 0 of LedCmd::knobs is the right knob (ZONE_RIGHT), bit 1 the
// left one (ZONE_LEFT).
namespace Knobs
{
    struct LedCmd {
        enum Mode : uint8_t { Off = 0, Solid, PerLed, Blink, Pulse };
        uint8_t  knobs = 0;            // bit 0 right, bit 1 left
        uint8_t  mode = Off;
        uint16_t durationMs = 0;       // 100..60000 (ignored for Off)
        uint8_t  n = 0;                // colours that follow
        Rgb      c[ZONE_LEDS];
    };

    constexpr uint16_t LEDS_MIN_MS = 100, LEDS_MAX_MS = 60000;
    constexpr uint32_t LEDS_BLINK_PERIOD_MS = 500;      // 2 Hz

    // The payload (5 bytes + 3 per colour); false = bad.
    inline bool parseLeds(const uint8_t* p, size_t len, LedCmd& out)
    {
        if (!p || len < 5) return false;
        LedCmd c;
        c.knobs = p[0];
        c.mode = p[1];
        c.durationMs = (uint16_t)(p[2] | p[3] << 8);
        c.n = p[4];
        if (!c.knobs || (c.knobs & ~3u) || c.mode > LedCmd::Pulse) return false;
        if (len != 5u + 3u * c.n) return false;
        switch (c.mode) {
            case LedCmd::Off:   if (c.n) return false; break;
            case LedCmd::PerLed: if (c.n < 1 || c.n > ZONE_LEDS) return false; break;
            default:            if (c.n != 1) return false; break;
        }
        if (c.mode != LedCmd::Off && (c.durationMs < LEDS_MIN_MS || c.durationMs > LEDS_MAX_MS)) return false;
        for (uint8_t i = 0; i < c.n; ++i) {
            c.c[i].r = p[5 + 3 * i];
            c.c[i].g = p[6 + 3 * i];
            c.c[i].b = p[7 + 3 * i];
        }
        out = c;
        return true;
    }

    class LedOverride {
    public:
        // A new command replaces the previous one of each ring it names;
        // mode Off hands those rings back now.
        void set(const LedCmd& c, uint32_t nowMs)
        {
            for (uint8_t b = 0; b < 2; ++b) {
                if (!(c.knobs >> b & 1)) continue;
                const uint8_t zone = b == 0 ? ZONE_RIGHT : ZONE_LEFT;
                Slot& s = _s[zone];
                s.on = c.mode != LedCmd::Off;
                s.cmd = c;
                s.startMs = nowMs;
            }
        }
        // The link went down: every ring is the board's again.
        void clear() { _s[0].on = _s[1].on = false; }

        // Ring `zone` is overridden at `nowMs`.
        bool active(uint8_t zone, uint32_t nowMs) const
        {
            if (zone >= ZONES || !_s[zone].on) return false;
            return (uint32_t)(nowMs - _s[zone].startMs) < _s[zone].cmd.durationMs;
        }

        // The colour of LED `i` of the ring; false: not overridden.
        bool color(uint8_t zone, uint8_t i, uint32_t nowMs, Rgb& out) const
        {
            if (!active(zone, nowMs)) return false;
            const Slot& s = _s[zone];
            const LedCmd& c = s.cmd;
            const uint32_t t = (uint32_t)(nowMs - s.startMs) % LEDS_BLINK_PERIOD_MS;
            switch (c.mode) {
                case LedCmd::PerLed: out = i < c.n ? c.c[i] : Rgb{}; return true;
                case LedCmd::Solid:  out = c.c[0]; return true;
                case LedCmd::Blink:  out = t < LEDS_BLINK_PERIOD_MS / 2 ? c.c[0] : Rgb{}; return true;
                case LedCmd::Pulse: {
                    // A triangle: up for half a period, down for the other half.
                    const uint32_t half = LEDS_BLINK_PERIOD_MS / 2;
                    const uint32_t k = (t < half ? t : LEDS_BLINK_PERIOD_MS - t) * 255 / half;   // 0..255
                    out.r = (uint8_t)(c.c[0].r * k / 255);
                    out.g = (uint8_t)(c.c[0].g * k / 255);
                    out.b = (uint8_t)(c.c[0].b * k / 255);
                    return true;
                }
                default: return false;
            }
        }

    private:
        struct Slot { bool on = false; LedCmd cmd; uint32_t startMs = 0; };
        Slot _s[ZONES];
    };
}
