#include "Itpms.h"
#include "Derived.h"

namespace Vehicle
{
    namespace
    {
        const uint8_t kWheel[Itpms::WHEELS] = {SIG_WHEEL_FL, SIG_WHEEL_FR, SIG_WHEEL_RL, SIG_WHEEL_RR};
        const uint8_t kTyre[Itpms::WHEELS]  = {SIG_TYRE_FL, SIG_TYRE_FR, SIG_TYRE_RL, SIG_TYRE_RR};
        const uint8_t kHu[Itpms::WHEELS]    = {SIG_TPMS_FL, SIG_TPMS_FR, SIG_TPMS_RL, SIG_TPMS_RR};

        int32_t mag(int32_t v) { return v < 0 ? -v : v; }
    }

    void Itpms::dropWindow()
    {
        for (uint32_t& w : _win) w = 0;
        _winN = 0;
        _winWhy = WHY_OK;
    }

    void Itpms::dropBlock()
    {
        dropWindow();
        for (uint64_t& b : _blk) b = 0;
        _blkN = 0;
        _prevHave = _prevGood = false;
    }

    void Itpms::setCal(const Cal& c)
    {
        _cal = c;
        _have = false;
        _cand = WHEELS;
        _streak = _clean = _low = 0;
        _dirty = true;
    }

    void Itpms::calibrate()
    {
        dropBlock();
        for (int64_t& a : _calAcc) a = 0;
        _calN = 0;
        _calibrating = true;
        _have = false;
        _cand = WHEELS;
        _streak = _clean = _low = 0;
        _dirty = true;
    }

    void Itpms::swapSides()
    {
        auto swap = [](int32_t& a, int32_t& b) { const int32_t t = a; a = b; b = t; };
        swap(_cal.ppm[FL], _cal.ppm[FR]);
        swap(_cal.ppm[RL], _cal.ppm[RR]);
        for (uint32_t& t : _ts) t = 0;
        if (_calibrating) calibrate();
        else {
            dropBlock();
            _have = false;
            _cand = WHEELS;
            _streak = _clean = _low = 0;
        }
        _dirty = true;
    }

    uint8_t Itpms::state() const
    {
        if (!_seen)       return ST_NONE;
        if (_calibrating) return ST_CAL;
        if (!_cal.known)  return ST_UNCAL;
        if (!_have)       return ST_WAIT;
        return _low ? ST_LOW : ST_OK;
    }

    Itpms::View Itpms::view() const
    {
        View v;
        v.st = state();
        v.low = _low;
        v.why = _why;
        v.have = _have;
        for (uint8_t i = 0; i < WHEELS; ++i) v.dev[i] = bp(_dev[i]);
        v.diag = bp(_diag);
        v.blockPct = (uint8_t)((uint32_t)_blkN * 100 / BLOCK);
        v.calPct = _calibrating ? (uint8_t)(((uint32_t)_calN * BLOCK + _blkN) * 100 / ((uint32_t)CAL_BLOCKS * BLOCK)) : 0;
        v.blocks = _blocks;
        v.cal = _cal;
        return v;
    }

    uint8_t Itpms::pressure(uint8_t wheel) const
    {
        if (wheel >= WHEELS || !_have || !_cal.known) return 0;
        const uint32_t bar = wheel < RL ? _cfg.barF : _cfg.barR;
        if (!bar || _low != wheel + 1) return (uint8_t)bar;
        // How much faster the wheel turns -> how much pressure went: a guess.
        uint32_t loss = (uint32_t)bp(_lowPpm) * LOSS_PCT_PER_BP_X3 / 3;
        if (loss > LOSS_MAX_PCT) loss = LOSS_MAX_PCT;
        const uint32_t v = bar * (100 - loss) / 100;
        return (uint8_t)(v ? v : 1);
    }

    bool Itpms::sample(const uint16_t w[WHEELS], bool hasSteer, int32_t steer, uint32_t now)
    {
        if (!_seen) { _seen = true; _dirty = true; }
        if (_haveT && (uint32_t)(now - _t) > GAP_MS) {
            dropWindow();
            _prevHave = _prevGood = false;
        }
        _t = now;
        _haveT = true;

        uint32_t sum = 0;
        bool stopped = false;
        for (uint8_t i = 0; i < WHEELS; ++i) {
            sum += w[i];
            if (!w[i]) stopped = true;
            _win[i] += w[i];
        }
        if (stopped || sum < (uint32_t)MIN_RAW * WHEELS) _winWhy = WHY_SLOW;
        else if (!hasSteer) { if (_winWhy == WHY_OK) _winWhy = WHY_NO_STEER; }
        else if (mag(steer) > MAX_STEER) { if (_winWhy == WHY_OK) _winWhy = WHY_TURN; }
        if (++_winN < WIN) return false;

        // ---- the window is full -------------------------------------------------
        uint32_t tot = 0;
        for (uint32_t v : _win) tot += v;
        uint8_t why = _winWhy;
        if (why == WHY_OK && _prevHave) {
            const uint32_t dt = now - _prevT;
            const uint32_t d = tot > _prevSum ? tot - _prevSum : _prevSum - tot;
            // tot is WIN x WHEELS counts; the mean may move MAX_ACCEL a second.
            if ((uint64_t)d * 1000 > (uint64_t)MAX_ACCEL * WIN * WHEELS * dt) why = WHY_ACCEL;
        }
        // The first good window after a bad one only settles: it is not kept.
        const bool keep = why == WHY_OK && _prevGood;
        _prevGood = why == WHY_OK;
        _prevSum = tot;
        _prevT = now;
        _prevHave = true;
        if (why != _why) { _why = why; _dirty = true; }

        bool closed = false;
        if (keep) {
            for (uint8_t i = 0; i < WHEELS; ++i) _blk[i] += _win[i];
            if (++_blkN >= BLOCK) { blockDone(); closed = true; }
        }
        dropWindow();
        return closed;
    }

    void Itpms::blockDone()
    {
        uint64_t tot = 0;
        for (uint64_t b : _blk) tot += b;
        int32_t ppm[WHEELS];
        for (uint8_t i = 0; i < WHEELS; ++i)
            ppm[i] = (int32_t)(((int64_t)(_blk[i] * WHEELS) - (int64_t)tot) * 1000000 / (int64_t)tot);
        for (uint64_t& b : _blk) b = 0;
        _blkN = 0;
        ++_blocks;
        _dirty = true;

        if (_calibrating) {
            for (uint8_t i = 0; i < WHEELS; ++i) _calAcc[i] += ppm[i];
            if (++_calN < CAL_BLOCKS) return;
            for (uint8_t i = 0; i < WHEELS; ++i) _cal.ppm[i] = (int32_t)(_calAcc[i] / CAL_BLOCKS);
            _cal.known = true;
            _calibrating = false;
            return;
        }
        for (uint8_t i = 0; i < WHEELS; ++i) _dev[i] = ppm[i] - (_cal.known ? _cal.ppm[i] : 0);
        _diag = _dev[FL] + _dev[RR] - _dev[FR] - _dev[RL];
        _have = true;
        if (_cal.known) decide(_dev);
    }

    void Itpms::decide(const int32_t dev[WHEELS])
    {
        const int32_t thr = (int32_t)_cfg.thr * 100;     // ppm
        uint8_t cand = WHEELS;
        int32_t by = 0;
        if (thr) {
            // A warning that is up stays up down to 3/4 of the threshold.
            const int32_t edge = _low ? thr * 3 / 4 : thr;
            if (mag(_diag) >= edge) {
                if (_diag > 0) cand = dev[FL] >= dev[RR] ? FL : RR;
                else           cand = dev[FR] >= dev[RL] ? FR : RL;
                by = mag(_diag);
            } else {
                uint8_t top = FL;
                for (uint8_t i = 1; i < WHEELS; ++i) if (dev[i] > dev[top]) top = i;
                // Two tyres of an axle or a side: each shows half of what it lost.
                if (dev[top] >= 2 * edge) { cand = top; by = dev[top] * 2; }
            }
        }
        if (cand == WHEELS) {
            _cand = WHEELS;
            _streak = 0;
            if (_low && ++_clean >= CONFIRM) { _low = 0; _lowPpm = 0; }
            return;
        }
        _clean = 0;
        if (cand == _cand) { if (_streak < 255) ++_streak; }
        else { _cand = cand; _streak = 1; }
        if (_streak >= CONFIRM) { _low = (uint8_t)(cand + 1); _lowPpm = by; }
    }

    void Itpms::update(State& s, uint32_t now, const Derived& d)
    {
        for (uint8_t i = 0; i < WHEELS; ++i)
            if (!s.has(kWheel[i])) {
                // The wheels went (the bus is silent, the rows unbound): no state to show.
                if (_seen) {
                    _seen = false;
                    dropBlock();
                    _haveT = false;
                    _why = WHY_SLOW;
                    publish(s, now, d);
                }
                return;
            }
        bool fresh = true;
        for (uint8_t i = 0; i < WHEELS; ++i) if (s.stamp(kWheel[i]) == _ts[i]) fresh = false;
        if (fresh) {
            uint16_t w[WHEELS];
            for (uint8_t i = 0; i < WHEELS; ++i) {
                _ts[i] = s.stamp(kWheel[i]);
                w[i] = (uint16_t)s.get(kWheel[i]);
            }
            sample(w, s.has(SIG_STEERING), s.get(SIG_STEERING), now);
            // Once a second at least: a bus that went silent dropped them.
            if (++_sinceOut >= 50) _dirty = true;
        }
        if (_dirty) publish(s, now, d);
    }

    void Itpms::publish(State& s, uint32_t now, const Derived& d)
    {
        _dirty = false;
        _sinceOut = 0;
        auto put = [&](uint8_t sig, int32_t v) { if (!d.bound(sig)) s.set(sig, State::clamp(sig, v), now); };
        auto clr = [&](uint8_t sig) { if (!d.bound(sig)) s.clear(sig); };

        const uint8_t st = state();
        put(SIG_TYRE_STATE, st);
        put(SIG_TYRE_LOW, _low);
        for (uint8_t i = 0; i < WHEELS; ++i) {
            if (_have && _seen) put(kTyre[i], bp(_dev[i]));
            else                clr(kTyre[i]);
        }

        // The head unit's panel: only with a pressure to show and a calibration.
        const bool hu = _seen && _cal.known && !_calibrating && _cfg.barF && _cfg.barR;
        if (hu) {
            put(SIG_TPMS_PRESENT, 1);
            put(SIG_TPMS_UNIT, 0);         // 0.1 bar
            put(SIG_TPMS_DIAGRAM, 1);
            put(SIG_TPMS_SHOW_SPARE, 0);
            put(SIG_TPMS_ALARM, _low ? 1 : 0);
            for (uint8_t i = 0; i < WHEELS; ++i) {
                const uint8_t p = pressure(i);
                if (p) put(kHu[i], p);
                else   clr(kHu[i]);
            }
            _sentHu = true;
        } else if (_sentHu) {
            _sentHu = false;
            clr(SIG_TPMS_PRESENT);
            clr(SIG_TPMS_UNIT);
            clr(SIG_TPMS_DIAGRAM);
            clr(SIG_TPMS_SHOW_SPARE);
            clr(SIG_TPMS_ALARM);
            for (uint8_t i = 0; i < WHEELS; ++i) clr(kHu[i]);
        }
    }
}
