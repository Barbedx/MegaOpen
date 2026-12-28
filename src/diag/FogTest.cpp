#include "FogTest.h"
#include <string.h>

namespace Diag
{
    const char* FogTest::whyName(Why w)
    {
        static const char* const N[] = {"none", "time", "stopped", "link", "moving", "asleep",
                                        "can_error", "tx_refused", "busy", "already_on", "key_off"};
        const uint8_t i = (uint8_t)w;
        return i < sizeof(N) / sizeof(N[0]) ? N[i] : "?";
    }

    void FogTest::compose(const uint8_t uch[8], uint8_t out[8])
    {
        memcpy(out, uch, 8);
        out[0] |= POSITION;
        out[1] |= FOG_FRONT;
    }

    void FogTest::frame(uint32_t id, const uint8_t* d, uint8_t len, uint32_t now)
    {
        if (id == ID && len == 8) {
            memcpy(_uch, d, 8);
            _prevAt = _have ? _at : now;
            _at = now;
            _have = true;
            if (_on) {
                ++_st.uch;
                _nextAt = now;                 // ours right after it
            }
            return;
        }
        if (id != UPC_ID || len < 2) return;
        const bool fog = (d[1] & UPC_FOG) != 0;
        if (_on) {
            ++_st.upc;
            if (fog) ++_st.upcOn;
            if (_upcKnown && fog != _upcFog) { ++_st.changes; _changeAt = now; }
        }
        _upcKnown = true;
        _upcFog = fog;
    }

    FogTest::Why FogTest::ready(uint32_t now, bool standing) const
    {
        if (_on) return Why::Busy;
        if (!_have || (uint32_t)(now - _at) > STALE_MS) return Why::Asleep;
        if (!standing) return Why::Moving;
        if (keyOff()) return Why::KeyOff;
        if (_uch[1] & FOG_FRONT) return Why::AlreadyOn;
        return Why::None;
    }

    void FogTest::start(uint32_t now)
    {
        _on = true;
        _why = Why::None;
        _st = Stats();
        _startAt = _keepAt = _nextAt = _changeAt = now;
        _period = PERIOD_MS;
        _judged = _refusing = false;
    }

    void FogTest::stop(Why w)
    {
        if (!_on) return;
        _on = false;
        _why = w;
    }

    uint32_t FogTest::leftMs(uint32_t now) const
    {
        const uint32_t ran = now - _startAt;
        return _on && ran < RUN_MS ? RUN_MS - ran : 0;
    }

    // The UCH's next frame is due: by its last one, or by the one before when
    // the last came early (the extra one of a change; the 100 ms go on from before it).
    bool FogTest::guarded(uint32_t now) const
    {
        if ((uint32_t)(now - _at) >= UCH_MS - GUARD_MS) return true;
        const uint32_t b = now - _prevAt;
        return (uint32_t)(_at - _prevAt) < UCH_MS - GUARD_MS && b >= UCH_MS - GUARD_MS && b <= UCH_MS + GUARD_MS;
    }

    void FogTest::tick(uint32_t now, bool standing, bool canError, bool busy)
    {
        if (!_on) return;
        if (canError) return stop(Why::CanError);
        if (busy) return stop(Why::Busy);
        if ((uint32_t)(now - _startAt) >= RUN_MS) return stop(Why::Time);
        // signed: the app's word is the link task's clock and may be later than this pass's `now`
        if ((int32_t)(now - _keepAt) > (int32_t)KEEP_MS) return stop(Why::Link);
        if (!standing) return stop(Why::Moving);
        if ((uint32_t)(now - _at) > STALE_MS) return stop(Why::Asleep);
        // the UCH goes on for minutes after the key (up to 300 s in our logs): its frames alone do not end it
        if (keyOff()) return stop(Why::KeyOff);
        // the driver switched them on himself: nothing more to prove
        if (_uch[1] & FOG_FRONT) return stop(Why::AlreadyOn);

        if (!_judged && (uint32_t)(now - _startAt) >= FAST_AT_MS) {
            _judged = true;
            if (!_upcFog || (uint32_t)(now - _changeAt) < STEADY_MS) _period = FAST_MS;
        }
        if ((int32_t)(now - _nextAt) < 0 || guarded(now)) return;

        uint8_t out[8];
        compose(_uch, out);
        if (_send(ID, out, 8, _ctx)) {
            ++_st.sent;
            _refusing = false;
            _nextAt = now + _period;
            return;
        }
        ++_st.refused;
        if (!_refusing) { _refusing = true; _refusedAt = now; }
        else if ((uint32_t)(now - _refusedAt) >= REFUSED_MS) stop(Why::TxRefused);
    }
}
