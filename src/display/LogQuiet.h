#pragma once
#include <stdint.h>
#include <string.h>

// The panel link's lines while nobody is on the panel bus (the ignition off:
// the Carminat unpowered). The car, 2026-12-15 (boot 2151): 47 x "nobody ACKs:
// transmit shut", each followed by "transmit open (probing)" and "held 8000 ms
// ... giving up", one round every 30 s for as long as the key was out. The
// first shut is said; the repeats and the probes are counted, not logged,
// until the bus is heard again, which is said once with the count. Pure
// (host-tested, test_affa_log): AffaLogSink applies it.
namespace MegaOpen
{
    class LogQuiet {
    public:
        enum class Act : uint8_t { Pass, Drop, PassAndSay };

        // `said` (PassAndSay): the lines dropped while the bus was silent.
        Act see(const char* tag, const char* msg, uint32_t& said)
        {
            if (!tag || !msg) return Act::Pass;
            const bool twai = !strcmp(tag, "AFFA-TWAI");
            if (twai && starts(msg, "nobody ACKs")) {
                if (!_silent) { _silent = true; _dropped = 0; return Act::Pass; }
                ++_dropped;
                return Act::Drop;
            }
            if (!_silent) return Act::Pass;
            if (twai && starts(msg, "transmit open (probing)")) { ++_dropped; return Act::Drop; }
            if (!strcmp(tag, "AFFA") && strstr(msg, "without a usable link, giving up")) { ++_dropped; return Act::Drop; }
            // The bus heard again: the gate opened on traffic, or the panel
            // announced itself (the car's way back: the gate was open after a
            // probe, so only the link's phase says it).
            if ((twai && starts(msg, "transmit open")) || (!strcmp(tag, "AFFA") && starts(msg, "phase Silent -> Announced"))) {
                _silent = false;
                said = _dropped;
                return Act::PassAndSay;
            }
            return Act::Pass;
        }
        bool silent() const { return _silent; }

    private:
        static bool starts(const char* s, const char* p) { return !strncmp(s, p, strlen(p)); }
        bool     _silent = false;
        uint32_t _dropped = 0;
    };
}
