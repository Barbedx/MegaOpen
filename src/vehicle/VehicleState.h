#pragma once
#include "Signals.h"
#include "Expr.h"
#include "../utils/PsHeap.h"

// One value per signal, plus where it came from:
//   * unknown      — never decoded, not pinned: the emitter stays silent about it;
//   * decoded      — a CAN frame set it, with a timestamp so staleness is visible;
//   * pinned       — a value typed in the web UI, which WINS over CAN.
// Pinning lets the head-unit side be tested without any decoded CAN.
namespace Vehicle
{
    // Where a signal's value came from, recorded by whoever set it (CAN
    // architecture §2.3, step 6): a frame of CAN A and its id, a diagnostic
    // read and the ECU's request id, a formula, Derived's math, the board's
    // own numbers, a value kept in NVS. A pin is State::pinned(), not an origin.
    struct Origin {
        enum Kind : uint8_t { None = 0, Frame, Diag, Formula, Derived, Board, Keep, App };
        uint8_t  kind = None;
        uint16_t id = 0;          // the frame id (0xFFFF: a 29-bit one) or the ECU's request id
        static Origin frame(uint32_t fid, bool ext = false) { Origin o; o.kind = Frame; o.id = ext ? 0xFFFF : (uint16_t)fid; return o; }
        static Origin diag(uint32_t ecu) { Origin o; o.kind = Diag; o.id = (uint16_t)ecu; return o; }
        // A value the app pushed over MO (SIG_SET): "app", source letter 'a'.
        static Origin app() { return of(App); }
        static Origin of(Kind k) { Origin o; o.kind = k; return o; }
        // "A 0x354", "A diag 0x744", "formula", "derived", "board", "keep", "" (none).
        const char* text(char* b, size_t cap) const;
    };

    class State {
    public:
        State() = default;
        State(const State&) = delete;
        State& operator=(const State&) = delete;
        ~State() { PsHeap::free(_o); }

        // --- from the decoder -------------------------------------------------
        // Without an origin the one recorded stays (State::busSilent's zero).
        void set(uint8_t s, int32_t v, uint32_t nowMs);
        void set(uint8_t s, int32_t v, uint32_t nowMs, Origin o)
        {
            set(s, v, nowMs);
            if (s >= SIG_COUNT) return;
            // The table in PSRAM (0.8 kB), taken at the first origin recorded.
            if (!_o) _o = static_cast<OriginTab*>(PsHeap::calloc(1, sizeof(OriginTab)));
            if (_o) { _o->kind[s] = o.kind; _o->id[s] = o.id; }
        }
        Origin origin(uint8_t s) const
        {
            Origin o;
            if (_o && s < SIG_COUNT) { o.kind = _o->kind[s]; o.id = _o->id[s]; }
            return o;
        }

        // No value any more (a formula that has none): has() is false again.
        void clear(uint8_t s);

        // A computed value (a formula's target) is as fresh as its inputs:
        // its timestamp moves up to `ts` without its value changing, so it
        // is not marked changed. Nothing for a pinned or valueless signal.
        void restamp(uint8_t s, uint32_t ts)
        {
            if (s < SIG_COUNT && !_pinned[s] && _ts[s] && ts && (int32_t)(ts - _ts[s]) > 0) _ts[s] = ts;
        }

        // --- the app's values (mo-protocol-2.0.md §13, decision 6) -----------
        // A value the app set (origin App) is shown only while it is kept
        // fresh: APP_STALE_MS after the last SIG_SET it is "--" again.
        static constexpr uint32_t APP_STALE_MS = 30000;
        // While the app is still on the link its values are the last known,
        // kept this long: its polls go quiet for a while (a backoff after
        // timeouts, the climate ECU asleep with the key out) and the glass
        // showed "--" between them (the car, 2026-12-15: the climate screen
        // "often --"). The app gone: APP_STALE_MS as before.
        static constexpr uint32_t APP_HOLD_MS = 600000;
        // Whether the app may set `s` now: not pinned, and no bus or
        // diagnostic value fresher than APP_STALE_MS stands there (those win).
        bool appMaySet(uint8_t s, uint32_t nowMs) const
        {
            if (s >= SIG_COUNT || _pinned[s]) return false;
            const uint8_t k = origin(s).kind;
            return !(_ts[s] && k != Origin::App && k != Origin::None && (uint32_t)(nowMs - _ts[s]) <= APP_STALE_MS);
        }
        // The app's value (the car task only: one writer). False: refused.
        bool setApp(uint8_t s, int32_t v, uint32_t nowMs)
        {
            if (!appMaySet(s, nowMs)) return false;
            set(s, clamp(s, v), nowMs, Origin::app());
            return true;
        }
        // Back to "--" now; only a value the app set.
        bool clearApp(uint8_t s)
        {
            if (s >= SIG_COUNT || !_ts[s] || origin(s).kind != Origin::App) return false;
            clear(s);
            return true;
        }
        // The app's signals not set again for APP_STALE_MS (APP_HOLD_MS while
        // `appLinked`) are cleared; how many.
        uint8_t expireApp(uint32_t nowMs, bool appLinked = false);

        // The bus went silent: speed and rpm read 0 (the head unit and the
        // rules must not keep the last ones), every other decoded value is
        // dropped. Pinned signals stay.
        void busSilent(uint32_t nowMs);

        // --- from the web UI --------------------------------------------------
        void pin(uint8_t s, int32_t v);      // clamped to the signal's range
        void unpin(uint8_t s);
        bool pinned(uint8_t s) const { return s < SIG_COUNT && _pinned[s]; }

        // --- consumers --------------------------------------------------------
        // has() is what the emitter asks: is there anything worth sending?
        bool has(uint8_t s) const { return s < SIG_COUNT && (_pinned[s] || _ts[s] != 0); }
        bool fresh(uint8_t s, uint32_t nowMs, uint32_t maxAgeMs) const {
            if (s >= SIG_COUNT) return false;
            if (_pinned[s]) return true;                 // a pinned value never goes stale
            return _ts[s] != 0 && since(_ts[s], nowMs) <= maxAgeMs;
        }
        int32_t get(uint8_t s, int32_t fallback = 0) const {
            if (s >= SIG_COUNT) return fallback;
            if (_pinned[s]) return _pin[s];
            return _ts[s] ? _val[s] : fallback;
        }
        // Last decoded value regardless of any pin (the UI shows both).
        int32_t decoded(uint8_t s) const { return s < SIG_COUNT ? _val[s] : 0; }
        uint32_t stamp(uint8_t s) const { return s < SIG_COUNT ? _ts[s] : 0; }
        // Since CAN last set it: 0 while pinned (a pin is always current),
        // NEVER when nothing has set it.
        static constexpr uint32_t NEVER = UINT32_MAX;
        uint32_t ageMs(uint8_t s, uint32_t nowMs) const {
            if (s >= SIG_COUNT) return NEVER;
            if (_pinned[s]) return 0;
            return _ts[s] ? since(_ts[s], nowMs) : NEVER;
        }
        // A reader on another task takes its `now` first and reads the state
        // after: the car task may stamp a value in between, later than that
        // `now`. Such a value is brand new (0), not 49 days old (the bench,
        // 2026-12-15: /api/map?live=1 ages 4294967293, the glass's STALE_MS
        // checks reading a fresh value as stale).
        static uint32_t since(uint32_t ts, uint32_t nowMs) {
            const uint32_t d = nowMs - ts;
            return (int32_t)d < 0 ? 0 : d;
        }

        static int32_t clamp(uint8_t s, int32_t v);

        // --- what changed (the rules engine, docs/design/rules.md) ------------
        // The signals whose value (as get() reads it) changed since the last
        // take, or that got their first value or lost a pin. The car task
        // only: it is the one writer, and the one taker.
        void takeChanged(Expr::SigSet& out) { out = _changed; _changed.clear(); }

    private:
        Expr::SigSet _changed;
        int32_t  _val[SIG_COUNT] = {};
        uint32_t _ts[SIG_COUNT]  = {};    // 0 = never decoded
        int32_t  _pin[SIG_COUNT] = {};
        bool     _pinned[SIG_COUNT] = {};
        struct OriginTab { uint8_t kind[SIG_COUNT]; uint16_t id[SIG_COUNT]; };
        OriginTab* _o = nullptr;           // Origin::Kind and id per signal
    };
}
