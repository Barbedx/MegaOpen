#pragma once
#include <stdint.h>

// The head unit's screen after the dash dimmer (Settings::huBright*).
//
// The car says the instrument illumination on 0x645 byte 1 (SIG_BACKLIGHT):
// 0x00..0xFE with the lights on, following the dash rheostat, 0xFF with the
// instruments unlit. The board turns it into a level 0..100 and sends it to
// MegaOpen Companion as a link event {"t":"bright","v":level}
// (src/link/LinkSession.cpp); the app sets the head unit's brightness with it
// (DUDU7: com.syu.ms's toolkit, command 10, the level of the day/night mode
// the unit is in). Portable: host-tested (test/test_hubright).
namespace HuBright
{
    struct Cfg {
        bool     on   = false;
        uint16_t gain = 100;    // %
        uint8_t  min  = 0;
        uint8_t  max  = 100;
    };

    // raw: 0x645 b1, or -1 when the car has not said it lately.
    // -1: say nothing (off, or no value).
    inline int16_t level(int16_t raw, const Cfg& c)
    {
        if (!c.on || raw < 0) return -1;
        uint8_t lo = c.min > 100 ? 100 : c.min, hi = c.max > 100 ? 100 : c.max;
        if (lo > hi) { const uint8_t t = lo; lo = hi; hi = t; }
        if (raw >= 0xFF) return hi;                          // instruments unlit
        const int32_t v = ((int32_t)raw * 100 * c.gain + 0xFE * 50) / (0xFE * 100);
        return (int16_t)(v < lo ? lo : v > hi ? hi : v);
    }

    // Events no closer than this: the rheostat sweeps in 100 ms steps, and
    // each level the app gets is a write in the head unit's settings.
    constexpr uint32_t EVENT_MS = 300;
}
