#include "VehicleState.h"
#include <stdio.h>

namespace Vehicle
{
    const char* Origin::text(char* b, size_t cap) const
    {
        switch (kind) {
            case Frame:   if (id == 0xFFFF) snprintf(b, cap, "A ext"); else snprintf(b, cap, "A 0x%03X", (unsigned)id); break;
            case Diag:    snprintf(b, cap, "A diag 0x%03X", (unsigned)id); break;
            case Formula: snprintf(b, cap, "formula"); break;
            case Derived: snprintf(b, cap, "derived"); break;
            case Board:   snprintf(b, cap, "board"); break;
            case Keep:    snprintf(b, cap, "keep"); break;
            case App:     snprintf(b, cap, "app"); break;
            default:      if (cap) b[0] = 0; break;
        }
        return b;
    }

    int32_t State::clamp(uint8_t s, int32_t v)
    {
        const Meta& m = meta(s);
        if (v < m.min) return m.min;
        if (v > m.max) return m.max;
        return v;
    }

    void State::set(uint8_t s, int32_t v, uint32_t nowMs)
    {
        if (s >= SIG_COUNT) return;
        if (!_pinned[s] && (!_ts[s] || _val[s] != v)) _changed.set(s);
        _val[s] = v;
        _ts[s]  = nowMs ? nowMs : 1;    // 0 stays the "never decoded" sentinel
    }

    void State::clear(uint8_t s)
    {
        if (s >= SIG_COUNT || !_ts[s]) return;
        _ts[s] = 0;
        if (!_pinned[s]) _changed.set(s);
    }

    void State::busSilent(uint32_t nowMs)
    {
        for (uint8_t s = 0; s < SIG_COUNT; ++s) {
            if (_pinned[s] || !_ts[s] || fromBoard(s) || origin(s).kind == Origin::App) continue;
            if (s == SIG_SPEED || s == SIG_RPM) set(s, 0, nowMs);
            else clear(s);
        }
    }

    uint8_t State::expireApp(uint32_t nowMs, bool appLinked)
    {
        uint8_t n = 0;
        if (!_o) return 0;
        const uint32_t keep = appLinked ? APP_HOLD_MS : APP_STALE_MS;
        for (uint8_t s = 0; s < SIG_COUNT; ++s) {
            if (_o->kind[s] != Origin::App || !_ts[s] || _pinned[s]) continue;
            if ((uint32_t)(nowMs - _ts[s]) > keep) { clear(s); ++n; }
        }
        return n;
    }

    void State::pin(uint8_t s, int32_t v)
    {
        if (s >= SIG_COUNT) return;
        const int32_t c = clamp(s, v);
        if (!_pinned[s] || _pin[s] != c) _changed.set(s);
        _pin[s]    = c;
        _pinned[s] = true;
    }

    void State::unpin(uint8_t s)
    {
        if (s >= SIG_COUNT || !_pinned[s]) return;
        _pinned[s] = false;
        _changed.set(s);
    }
}
