#include "BodyMarks.h"
#include <stdio.h>

namespace Rings
{
    namespace
    {
        const char* const DOOR[BodyMarks::DOORS] = {"door fl", "door fr", "door rl", "door rr", "boot"};

        void say(int8_t was, int8_t now, const char* name, char out[][BodyMarks::TEXT], uint8_t& n)
        {
            if (now < 0 || now == was || n >= BodyMarks::MAX) return;
            snprintf(out[n++], BodyMarks::TEXT, "%s %d", name, (int)now);
        }
    }

    uint8_t BodyMarks::step(const Body& b, uint32_t sinceFrameMs, char out[][TEXT])
    {
        uint8_t n = 0;
        const bool quiet = sinceFrameMs >= QUIET_MS;
        if (!quiet && _quiet && n < MAX) snprintf(out[n++], TEXT, "bus alive");
        say(_last.acc, b.acc, "acc", out, n);
        say(_last.on, b.on, "ign", out, n);
        say(_last.lock, b.lock, "lock", out, n);
        for (uint8_t i = 0; i < DOORS; ++i) say(_last.door[i], b.door[i], DOOR[i], out, n);
        if (quiet && !_quiet && n < MAX) snprintf(out[n++], TEXT, "bus quiet");

        // the key as last known: a silent bus drops the values, the sleep needs them
        if (b.acc >= 0) _keyAcc = b.acc;
        if (b.on >= 0) _keyOn = b.on;
        if (_keyAcc == 1 || _keyOn == 1) _armed = true;
        if (quiet && _armed && _keyAcc == 0 && _keyOn == 0) { _armed = false; _sleep = true; }

        // a value lost keeps the last known one: its return to the same says nothing
        if (b.acc >= 0) _last.acc = b.acc;
        if (b.on >= 0) _last.on = b.on;
        if (b.lock >= 0) _last.lock = b.lock;
        for (uint8_t i = 0; i < DOORS; ++i) if (b.door[i] >= 0) _last.door[i] = b.door[i];
        _quiet = quiet;
        return n;
    }

    bool BodyMarks::takeSleep()
    {
        const bool s = _sleep;
        _sleep = false;
        return s;
    }
}
