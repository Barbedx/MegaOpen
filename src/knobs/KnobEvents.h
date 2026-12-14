#pragma once
#include <stdint.h>
#include <stddef.h>

// The knob events the app hears over MO (KNOB `F5`, mo-protocol-2.0.md §14,
// decision 10): the board acts on a knob on its own, the app is told too.
// Pure: a small fixed log the knob task fills and the link task empties
// (the caller holds the lock); turns within 20 ms of one knob merge.
namespace Knobs
{
    struct KnobRec {
        enum Kind : uint8_t { Turn = 0, Press, Release, Click, Hold };
        uint8_t  knob = 0;       // 0 right, 1 left
        uint8_t  kind = Turn;
        int8_t   detents = 0;    // Turn: + clockwise
        uint8_t  action = 0;     // the Keys::Action the board's map fired; 0 none
        uint32_t tMs = 0;
    };
    constexpr size_t   KNOB_REC_LEN = 8;
    constexpr uint8_t  KNOB_MAX = 16;            // records in one KNOB frame
    constexpr uint32_t KNOB_MERGE_MS = 20;

    // 8 bytes: knob, kind, detents, action, u32 tMs.
    inline void knobRecPayload(const KnobRec& r, uint8_t out[KNOB_REC_LEN])
    {
        out[0] = r.knob; out[1] = r.kind; out[2] = (uint8_t)r.detents; out[3] = r.action;
        out[4] = (uint8_t)r.tMs; out[5] = (uint8_t)(r.tMs >> 8);
        out[6] = (uint8_t)(r.tMs >> 16); out[7] = (uint8_t)(r.tMs >> 24);
    }

    class EventLog {
    public:
        // A full log drops the new record and counts it.
        void add(const KnobRec& r)
        {
            if (r.kind == KnobRec::Turn && _n) {
                KnobRec& l = _r[_n - 1];
                if (l.kind == KnobRec::Turn && l.knob == r.knob && (uint32_t)(r.tMs - l.tMs) <= KNOB_MERGE_MS &&
                    (l.detents > 0) == (r.detents > 0)) {
                    const int s = (int)l.detents + r.detents;
                    l.detents = (int8_t)(s > 127 ? 127 : s < -127 ? -127 : s);
                    l.tMs = r.tMs;
                    if (r.action) l.action = r.action;
                    return;
                }
            }
            if (_n == CAP) { ++_dropped; return; }
            _r[_n++] = r;
        }
        uint8_t size() const { return _n; }
        // Up to KNOB_MAX records, oldest first, off the log; how many.
        uint8_t take(KnobRec* out)
        {
            const uint8_t k = _n < KNOB_MAX ? _n : KNOB_MAX;
            for (uint8_t i = 0; i < k; ++i) out[i] = _r[i];
            for (uint8_t i = k; i < _n; ++i) _r[i - k] = _r[i];
            _n = (uint8_t)(_n - k);
            return k;
        }
        void clear() { _n = 0; }
        uint32_t dropped() const { return _dropped; }
    private:
        static constexpr uint8_t CAP = 32;
        KnobRec  _r[CAP];
        uint8_t  _n = 0;
        uint32_t _dropped = 0;
    };
}
