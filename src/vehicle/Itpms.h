#pragma once
#include <stdint.h>
#include "VehicleState.h"

// The tyre check from the wheel speeds (an indirect TPMS). On the car task
// after each frame's decode, like Derived. Portable and native-tested
// (test_itpms).
//
// No pressure is measured. A tyre that lost pressure is smaller, so its wheel
// turns faster than the other three: about 0.15 % for a quarter of the
// pressure. The four wheel counts (0x284, 0x285: SIG_WHEEL_*) are compared
// with each other only, so their scale does not matter.
//
//   sample   the four wheels of one moment (every 20 ms on the Mégane II)
//   window   WIN samples. Kept when the car is above MIN_RAW, the steering is
//            within MAX_STEER of straight in every sample, and the speed moved
//            less than MAX_ACCEL since the window before.
//   block    BLOCK kept windows (30 s of straight, steady driving): each
//            wheel's share against the mean of the four, in ppm.
//   calibration  CAL_BLOCKS blocks averaged: the tyres' own differences (wear,
//            make), kept in NVS by the car task. Asked for by the owner after
//            the tyres are pumped or changed.
//   verdict  a block's shares minus the calibration. The diagonal sum
//            FL + RR - FR - RL is what decides: a bend moves both left wheels,
//            the drive both front ones, a passenger both wheels of a side, and
//            each leaves it alone (0.01 % of noise on the owner's car, three
//            drives, 2026-11-30). One wheel off by x moves it by x. Past the
//            threshold in CONFIRM blocks in a row for the same wheel: low.
//            Two tyres of one axle or side losing the same leave the diagonal
//            alone: then a wheel's own share, past twice the threshold.
//            Four tyres losing the same are not seen at all.
//
// To the head unit (0x25, the tyre panel) when a pressure is set: that
// pressure for a wheel that is fine, a lower one for the low wheel (a guess
// from how much faster it turns: LOSS_PCT_PER_BP), and the alarm bit. No
// number before the first block of a drive.
namespace Vehicle
{
    class Derived;

    class Itpms {
    public:
        enum : uint8_t { FL = 0, FR, RL, RR, WHEELS };
        enum St : uint8_t {
            ST_NONE = 0,    // no wheel data (the map has no wheel rows, or the bus is silent)
            ST_UNCAL,       // never calibrated
            ST_CAL,         // calibrating
            ST_WAIT,        // calibrated, no block yet since the start
            ST_OK,
            ST_LOW,
        };
        // Why the last window was not kept (the calibration card says it).
        enum Why : uint8_t { WHY_OK = 0, WHY_SLOW, WHY_TURN, WHY_ACCEL, WHY_NO_STEER };

        static constexpr uint8_t  WIN        = 5;      // samples a window: 0.1 s
        static constexpr uint16_t BLOCK      = 300;    // windows a block: 30 s
        static constexpr uint8_t  CAL_BLOCKS = 2;
        static constexpr uint8_t  CONFIRM    = 2;      // blocks in a row
        static constexpr uint16_t MIN_RAW    = 8000;   // about 40 km/h
        static constexpr int32_t  MAX_STEER  = 100;    // 10 degrees of the steering wheel
        static constexpr uint32_t MAX_ACCEL  = 730;    // counts a second: about 1 m/s2
        static constexpr uint32_t GAP_MS     = 200;    // samples further apart: a new start
        static constexpr uint8_t  LOSS_PCT_PER_BP_X3 = 5;   // 0.15 % faster ~ 25 % of the pressure
        static constexpr uint8_t  LOSS_MAX_PCT = 70;

        struct Cal {
            int32_t ppm[WHEELS] = {};
            bool    known = false;
            bool operator==(const Cal& o) const
            {
                for (uint8_t i = 0; i < WHEELS; ++i) if (ppm[i] != o.ppm[i]) return false;
                return known == o.known;
            }
        };

        struct Cfg {
            uint8_t thr  = 15;    // % x100 on the diagonal; 0 = no warning
            uint8_t barF = 22;    // bar x10 the head unit shows, front; 0 = nothing sent
            uint8_t barR = 20;
            bool operator==(const Cfg& o) const { return thr == o.thr && barF == o.barF && barR == o.barR; }
        };

        // What the page shows. dev: % x100 against the calibration (against
        // the mean of the four while there is none).
        struct View {
            uint8_t  st = ST_NONE, low = 0, why = WHY_OK;
            bool     have = false;        // dev and diag are a block's
            int32_t  dev[WHEELS] = {};
            int32_t  diag = 0;
            uint8_t  blockPct = 0, calPct = 0;
            uint32_t blocks = 0;
            Cal      cal;
        };

        void setCfg(const Cfg& c) { if (!(c == _cfg)) { _cfg = c; _dirty = true; } }
        const Cfg& cfg() const { return _cfg; }
        void setCal(const Cal& c);
        const Cal& cal() const { return _cal; }
        // From the next sample on. Ends by itself after CAL_BLOCKS blocks.
        void calibrate();
        // The map's left and right rows changed places: the calibration follows.
        void swapSides();

        // After a frame's decode. Takes a sample when all four wheels are new
        // and writes the tyre_* signals and (a pressure set) the tpms_* ones,
        // each unless a row, a constant or a formula feeds it (d.bound).
        void update(State& s, uint32_t nowMs, const Derived& d);

        // One sample, the wheels in FL FR RL RR order. True when it closed a block.
        bool sample(const uint16_t w[WHEELS], bool hasSteer, int32_t steer, uint32_t nowMs);

        View view() const;
        uint8_t state() const;
        uint8_t low() const { return _low; }   // 0 none, 1 FL .. 4 RR
        // The byte for the head unit (bar x10), 0 when there is none to show.
        uint8_t pressure(uint8_t wheel) const;

        // ppm -> % x100, rounded.
        static int32_t bp(int32_t ppm) { return (ppm + (ppm >= 0 ? 50 : -50)) / 100; }

    private:
        void dropWindow();
        void dropBlock();
        void blockDone();
        void decide(const int32_t dev[WHEELS]);
        void publish(State& s, uint32_t now, const Derived& d);

        Cfg      _cfg;
        Cal      _cal;
        bool     _seen = false, _dirty = true, _calibrating = false, _sentHu = false;
        // this window
        uint32_t _win[WHEELS] = {};
        uint8_t  _winN = 0, _winWhy = WHY_OK;
        // the window before
        uint32_t _prevSum = 0, _prevT = 0, _t = 0;
        bool     _prevHave = false, _prevGood = false, _haveT = false;
        uint8_t  _why = WHY_SLOW;
        // this block
        uint64_t _blk[WHEELS] = {};
        uint16_t _blkN = 0;
        // calibration under way
        int64_t  _calAcc[WHEELS] = {};
        uint8_t  _calN = 0;
        // the last block and the verdict
        int32_t  _dev[WHEELS] = {};
        int32_t  _diag = 0;
        bool     _have = false;
        uint32_t _blocks = 0;
        uint8_t  _cand = WHEELS, _streak = 0, _clean = 0, _low = 0;
        int32_t  _lowPpm = 0;
        // update()'s
        uint32_t _ts[WHEELS] = {};
        uint8_t  _sinceOut = 0;
    };
}
