#include <unity.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "vehicle/Itpms.h"
#include "vehicle/Derived.h"
#include "vehicle/VehicleState.h"

// Vehicle::Itpms: the tyre check from the wheel speeds. The numbers are the
// owner's car's (2026-11-30): about 14000 counts at 70 km/h, the four wheels
// within 0.2 % of each other, 50 samples a second.
//
// A real drive: MO_ITPMS_LOG=<candump file> (tools/can_dump.py convert --to
// candump) replays it through the same code; see test_a_recorded_drive.

using namespace Vehicle;

void setUp() {}
void tearDown() {}

namespace
{
    constexpr uint32_t STEP_MS = 20;
    constexpr uint32_t BLOCK_SAMPLES = (uint32_t)Itpms::BLOCK * Itpms::WIN;

    struct Car {
        Itpms    t;
        uint32_t now = 1000;
        uint16_t w[4] = {14000, 14020, 13990, 13975};   // the tyres' own differences
        int32_t  steer = 28;                            // the owner's wheel reads 2.8 deg on a straight

        // n samples; true when a block closed among them.
        bool drive(uint32_t n)
        {
            bool closed = false;
            for (uint32_t i = 0; i < n; ++i) {
                now += STEP_MS;
                if (t.sample(w, true, steer, now)) closed = true;
            }
            return closed;
        }
        // The first window after a start only settles.
        void blocks(uint8_t n) { drive(n * BLOCK_SAMPLES + (t.view().blocks ? 0 : Itpms::WIN)); }
        void calibrate()
        {
            t.calibrate();
            drive(Itpms::CAL_BLOCKS * BLOCK_SAMPLES + 2 * Itpms::WIN);
        }
        // One wheel faster by bp hundredths of a per cent.
        void faster(uint8_t wheel, int32_t bp) { w[wheel] = (uint16_t)(w[wheel] + (int32_t)w[wheel] * bp / 10000); }
    };
}

void test_a_calibration_takes_two_blocks_of_straight_driving()
{
    Car c;
    c.drive(10);
    TEST_ASSERT_EQUAL(Itpms::ST_UNCAL, c.t.state());
    c.t.calibrate();
    TEST_ASSERT_EQUAL(Itpms::ST_CAL, c.t.state());
    c.drive(BLOCK_SAMPLES);
    TEST_ASSERT_EQUAL(Itpms::ST_CAL, c.t.state());
    TEST_ASSERT_TRUE(c.t.view().calPct >= 45 && c.t.view().calPct <= 50);
    c.drive(BLOCK_SAMPLES + 2 * Itpms::WIN);
    TEST_ASSERT_EQUAL(Itpms::ST_WAIT, c.t.state());
    TEST_ASSERT_TRUE(c.t.cal().known);
    // FR is the largest wheel count of the four, RR the smallest.
    TEST_ASSERT_TRUE(c.t.cal().ppm[Itpms::FR] > 1000);
    TEST_ASSERT_TRUE(c.t.cal().ppm[Itpms::RR] < -1000);
}

void test_the_tyres_own_differences_are_calibrated_out()
{
    Car c;
    c.calibrate();
    c.blocks(3);
    const Itpms::View v = c.t.view();
    TEST_ASSERT_EQUAL(Itpms::ST_OK, v.st);
    TEST_ASSERT_EQUAL(0, v.low);
    for (uint8_t i = 0; i < Itpms::WHEELS; ++i) TEST_ASSERT_INT32_WITHIN(1, 0, v.dev[i]);
    TEST_ASSERT_INT32_WITHIN(1, 0, v.diag);
}

void test_each_wheel_turning_faster_is_named_after_two_blocks()
{
    for (uint8_t wheel = 0; wheel < Itpms::WHEELS; ++wheel) {
        Car c;
        c.calibrate();
        c.blocks(1);
        c.faster(wheel, 30);
        c.drive(BLOCK_SAMPLES);
        TEST_ASSERT_EQUAL_MESSAGE(Itpms::ST_OK, c.t.state(), "one block is not enough");
        c.drive(BLOCK_SAMPLES);
        const Itpms::View v = c.t.view();
        TEST_ASSERT_EQUAL(Itpms::ST_LOW, v.st);
        TEST_ASSERT_EQUAL(wheel + 1, v.low);
        // The diagonal carries the whole 0.30 %, the wheel itself three quarters.
        TEST_ASSERT_INT32_WITHIN(2, 30, v.diag < 0 ? -v.diag : v.diag);
        TEST_ASSERT_INT32_WITHIN(2, 22, v.dev[wheel]);
    }
}

void test_a_difference_under_the_threshold_is_no_warning()
{
    Car c;
    c.calibrate();
    c.faster(Itpms::RL, 10);
    c.blocks(4);
    TEST_ASSERT_EQUAL(Itpms::ST_OK, c.t.state());
    TEST_ASSERT_INT32_WITHIN(2, -10, c.t.view().diag);

    // The owner's threshold decides: at 0.08 % the same tyre is low.
    Itpms::Cfg cfg;
    cfg.thr = 8;
    c.t.setCfg(cfg);
    c.drive(2 * BLOCK_SAMPLES);
    TEST_ASSERT_EQUAL(Itpms::ST_LOW, c.t.state());
    TEST_ASSERT_EQUAL(Itpms::RL + 1, c.t.low());

    cfg.thr = 0;                 // no warning asked for
    c.t.setCfg(cfg);
    c.drive(2 * BLOCK_SAMPLES);
    TEST_ASSERT_EQUAL(Itpms::ST_OK, c.t.state());
}

void test_a_long_gentle_bend_is_not_a_low_tyre()
{
    // Inside the steering limit both left wheels turn 0.4 % slower for two
    // minutes: each wheel's share moves, the diagonal does not.
    Car c;
    c.calibrate();
    c.steer = 90;
    c.faster(Itpms::FL, -40);
    c.faster(Itpms::RL, -40);
    c.blocks(4);
    const Itpms::View v = c.t.view();
    TEST_ASSERT_EQUAL(Itpms::ST_OK, v.st);
    TEST_ASSERT_INT32_WITHIN(2, -20, v.dev[Itpms::FL]);
    TEST_ASSERT_INT32_WITHIN(2, 0, v.diag);
}

void test_the_driven_axle_slipping_is_not_a_low_tyre()
{
    Car c;
    c.calibrate();
    c.faster(Itpms::FL, 50);
    c.faster(Itpms::FR, 50);
    c.blocks(4);
    TEST_ASSERT_EQUAL(Itpms::ST_OK, c.t.state());
    TEST_ASSERT_INT32_WITHIN(2, 0, c.t.view().diag);
}

void test_two_tyres_of_one_axle_need_twice_the_loss()
{
    // The diagonal sees nothing; each wheel shows half of what it lost.
    Car c;
    c.calibrate();
    c.faster(Itpms::RL, 70);
    c.faster(Itpms::RR, 70);
    c.blocks(3);
    TEST_ASSERT_EQUAL(Itpms::ST_LOW, c.t.state());
    TEST_ASSERT_TRUE(c.t.low() == Itpms::RL + 1 || c.t.low() == Itpms::RR + 1);
}

void test_turning_slow_and_accelerating_samples_are_not_kept()
{
    Car c;
    c.calibrate();
    c.drive(10 * Itpms::WIN);
    const uint8_t at = c.t.view().blockPct;

    c.steer = 300;                                   // a turn
    c.drive(BLOCK_SAMPLES);
    TEST_ASSERT_EQUAL(Itpms::WHY_TURN, c.t.view().why);
    TEST_ASSERT_EQUAL(at, c.t.view().blockPct);

    c.steer = 28;
    for (uint16_t& w : c.w) w = (uint16_t)(w / 3);   // 23 km/h
    c.drive(BLOCK_SAMPLES);
    TEST_ASSERT_EQUAL(Itpms::WHY_SLOW, c.t.view().why);
    TEST_ASSERT_EQUAL(at, c.t.view().blockPct);

    // Speeding up by 2 m/s2: 1460 counts a second, 29 a sample.
    for (uint16_t& w : c.w) w = (uint16_t)(w * 3);
    for (int i = 0; i < 100; ++i) {
        for (uint16_t& w : c.w) w = (uint16_t)(w + 29);
        c.drive(1);
    }
    TEST_ASSERT_EQUAL(Itpms::WHY_ACCEL, c.t.view().why);
    TEST_ASSERT_EQUAL(at, c.t.view().blockPct);

    // Steady again: one window to settle, then kept.
    c.drive(3 * Itpms::WIN);
    TEST_ASSERT_EQUAL(Itpms::WHY_OK, c.t.view().why);
    c.drive(BLOCK_SAMPLES / 10);
    TEST_ASSERT_TRUE(c.t.view().blockPct > at);
}

void test_no_steering_value_keeps_nothing()
{
    Car c;
    c.t.calibrate();
    for (uint32_t i = 0; i < BLOCK_SAMPLES; ++i) {
        c.now += STEP_MS;
        c.t.sample(c.w, false, 0, c.now);
    }
    TEST_ASSERT_EQUAL(Itpms::WHY_NO_STEER, c.t.view().why);
    TEST_ASSERT_EQUAL(0, c.t.view().calPct);
}

void test_a_gap_in_the_frames_starts_the_window_again()
{
    Car c;
    c.calibrate();
    c.drive(3);                 // half a window
    c.now += 5000;              // the bus was away
    c.drive(Itpms::WIN);        // a whole window, the first after the gap: settles only
    TEST_ASSERT_EQUAL(0, c.t.view().blockPct);
    c.drive(BLOCK_SAMPLES);
    TEST_ASSERT_EQUAL(1, (int)c.t.view().blocks - Itpms::CAL_BLOCKS);
}

void test_the_warning_goes_after_two_clean_blocks_and_holds_in_between()
{
    Car c;
    c.calibrate();
    c.faster(Itpms::FR, 30);
    c.blocks(2);
    TEST_ASSERT_EQUAL(Itpms::FR + 1, c.t.low());
    // Down to 0.13 %: under the threshold of 0.15, above its 3/4: it stays.
    c.w[Itpms::FR] = 14020;
    c.faster(Itpms::FR, 13);
    c.drive(3 * BLOCK_SAMPLES);
    TEST_ASSERT_EQUAL(Itpms::FR + 1, c.t.low());
    // Pumped up.
    c.w[Itpms::FR] = 14020;
    c.drive(BLOCK_SAMPLES);
    TEST_ASSERT_EQUAL(Itpms::FR + 1, c.t.low());
    c.drive(BLOCK_SAMPLES);
    TEST_ASSERT_EQUAL(0, c.t.low());
    TEST_ASSERT_EQUAL(Itpms::ST_OK, c.t.state());
}

void test_swapping_the_sides_swaps_the_calibration()
{
    Car c;
    c.calibrate();
    const Itpms::Cal before = c.t.cal();
    c.t.swapSides();
    TEST_ASSERT_EQUAL_INT32(before.ppm[Itpms::FL], c.t.cal().ppm[Itpms::FR]);
    TEST_ASSERT_EQUAL_INT32(before.ppm[Itpms::RR], c.t.cal().ppm[Itpms::RL]);
    // The map's rows changed places too: the same tyres, now under the other names.
    const uint16_t fl = c.w[Itpms::FL], rl = c.w[Itpms::RL];
    c.w[Itpms::FL] = c.w[Itpms::FR]; c.w[Itpms::FR] = fl;
    c.w[Itpms::RL] = c.w[Itpms::RR]; c.w[Itpms::RR] = rl;
    c.blocks(3);
    TEST_ASSERT_EQUAL(Itpms::ST_OK, c.t.state());
    TEST_ASSERT_INT32_WITHIN(1, 0, c.t.view().diag);
}

void test_the_pressure_for_the_head_unit()
{
    Car c;
    TEST_ASSERT_EQUAL(0, c.t.pressure(Itpms::FL));          // no calibration: no number
    c.calibrate();
    TEST_ASSERT_EQUAL(0, c.t.pressure(Itpms::FL));          // no block yet this drive
    c.blocks(1);
    TEST_ASSERT_EQUAL(22, c.t.pressure(Itpms::FL));
    TEST_ASSERT_EQUAL(20, c.t.pressure(Itpms::RR));
    c.faster(Itpms::RR, 30);                                // 0.30 % -> about half the pressure
    c.drive(2 * BLOCK_SAMPLES);
    TEST_ASSERT_EQUAL(Itpms::RR + 1, c.t.low());
    TEST_ASSERT_UINT8_WITHIN(1, 10, c.t.pressure(Itpms::RR));
    TEST_ASSERT_EQUAL(20, c.t.pressure(Itpms::RL));
    TEST_ASSERT_EQUAL(22, c.t.pressure(Itpms::FL));
}

// ---- through Vehicle::State, as the car task runs it -------------------------------

namespace
{
    struct Bus {
        State    s;
        Derived  d;
        Itpms    t;
        uint32_t now = 1000;
        uint16_t w[4] = {14000, 14020, 13990, 13975};

        void frames(uint32_t n)
        {
            for (uint32_t i = 0; i < n; ++i) {
                now += STEP_MS;
                s.set(SIG_STEERING, 28, now);
                t.update(s, now, d);
                s.set(SIG_WHEEL_FR, w[Itpms::FR], now);     // 0x284
                s.set(SIG_WHEEL_FL, w[Itpms::FL], now);
                t.update(s, now, d);                        // half of the wheels: no sample yet
                s.set(SIG_WHEEL_RR, w[Itpms::RR], now);     // 0x285
                s.set(SIG_WHEEL_RL, w[Itpms::RL], now);
                t.update(s, now, d);
            }
        }
    };
}

void test_the_signals_and_the_head_units_panel()
{
    Bus b;
    b.t.update(b.s, b.now, b.d);
    TEST_ASSERT_FALSE(b.s.has(SIG_TYRE_STATE));             // no wheel rows: nothing said
    b.frames(60);
    TEST_ASSERT_EQUAL_INT32(Itpms::ST_UNCAL, b.s.get(SIG_TYRE_STATE));
    TEST_ASSERT_FALSE(b.s.has(SIG_TPMS_PRESENT));           // no calibration: the panel stays hidden

    b.t.calibrate();
    b.frames(Itpms::CAL_BLOCKS * BLOCK_SAMPLES + 60);
    TEST_ASSERT_EQUAL_INT32(Itpms::ST_WAIT, b.s.get(SIG_TYRE_STATE));
    TEST_ASSERT_EQUAL_INT32(1, b.s.get(SIG_TPMS_PRESENT));
    TEST_ASSERT_EQUAL_INT32(0, b.s.get(SIG_TPMS_ALARM));
    TEST_ASSERT_FALSE(b.s.has(SIG_TPMS_FL));                // 0xFF on the wire: no data yet
    TEST_ASSERT_FALSE(b.s.has(SIG_TYRE_FL));

    b.frames(BLOCK_SAMPLES);
    TEST_ASSERT_EQUAL_INT32(Itpms::ST_OK, b.s.get(SIG_TYRE_STATE));
    TEST_ASSERT_EQUAL_INT32(22, b.s.get(SIG_TPMS_FL));
    TEST_ASSERT_EQUAL_INT32(20, b.s.get(SIG_TPMS_RL));
    TEST_ASSERT_INT32_WITHIN(1, 0, b.s.get(SIG_TYRE_FL));

    b.w[Itpms::FL] = (uint16_t)(b.w[Itpms::FL] + 42);       // 0.30 %
    b.frames(2 * BLOCK_SAMPLES);
    TEST_ASSERT_EQUAL_INT32(Itpms::ST_LOW, b.s.get(SIG_TYRE_STATE));
    TEST_ASSERT_EQUAL_INT32(Itpms::FL + 1, b.s.get(SIG_TYRE_LOW));
    TEST_ASSERT_EQUAL_INT32(1, b.s.get(SIG_TPMS_ALARM));
    TEST_ASSERT_TRUE(b.s.get(SIG_TPMS_FL) < 15);
    TEST_ASSERT_EQUAL_INT32(22, b.s.get(SIG_TPMS_FR));
    TEST_ASSERT_INT32_WITHIN(2, 22, b.s.get(SIG_TYRE_FL));

    // No pressure set: nothing for the head unit, the check itself goes on.
    Itpms::Cfg cfg;
    cfg.barF = 0;
    b.t.setCfg(cfg);
    b.frames(1);
    TEST_ASSERT_FALSE(b.s.has(SIG_TPMS_PRESENT));
    TEST_ASSERT_FALSE(b.s.has(SIG_TPMS_FL));
    TEST_ASSERT_EQUAL_INT32(Itpms::ST_LOW, b.s.get(SIG_TYRE_STATE));
}

void test_a_signal_the_owner_bound_is_left_alone()
{
    Bus b;
    b.d.setBound(SIG_TPMS_FL, true);
    b.s.set(SIG_TPMS_FL, 31, b.now);
    b.t.calibrate();
    b.frames((Itpms::CAL_BLOCKS + 1) * BLOCK_SAMPLES + 60);
    TEST_ASSERT_EQUAL_INT32(31, b.s.get(SIG_TPMS_FL));
    TEST_ASSERT_EQUAL_INT32(22, b.s.get(SIG_TPMS_FR));
}

void test_the_wheels_going_away_ends_the_state()
{
    Bus b;
    b.t.calibrate();
    b.frames((Itpms::CAL_BLOCKS + 1) * BLOCK_SAMPLES + 60);
    TEST_ASSERT_EQUAL_INT32(1, b.s.get(SIG_TPMS_PRESENT));
    b.s.busSilent(b.now);
    b.t.update(b.s, b.now, b.d);
    TEST_ASSERT_EQUAL_INT32(Itpms::ST_NONE, b.s.get(SIG_TYRE_STATE));
    TEST_ASSERT_FALSE(b.s.has(SIG_TPMS_PRESENT));
    // Back: the calibration is still there, the panel returns.
    b.frames(60);
    TEST_ASSERT_EQUAL_INT32(1, b.s.get(SIG_TPMS_PRESENT));
}

void test_the_computed_signals_name_their_inputs()
{
    const uint8_t* in = nullptr;
    TEST_ASSERT_EQUAL(5, Derived::inputs(SIG_TYRE_LOW, in));
    TEST_ASSERT_EQUAL(SIG_WHEEL_FL, in[0]);
    TEST_ASSERT_EQUAL(5, Derived::inputs(SIG_TPMS_FL, in));
    TEST_ASSERT_EQUAL(0, Derived::inputs(SIG_TPMS_SPARE, in));
    TEST_ASSERT_EQUAL(0, Derived::inputs(SIG_WHEEL_FL, in));
}

// ---- a recorded drive -------------------------------------------------------------
// MO_ITPMS_LOG: a candump text of the car's bus ("(12.345000) can0 284#...").
// Calibrates on the drive's first two blocks, then: no warning on the rest as
// recorded, and each wheel named when it is made 0.3 % faster.

namespace
{
    struct Replay {
        Itpms   t;
        uint32_t blocks = 0;
        int32_t  diagMin = INT32_MAX, diagMax = INT32_MIN;
        uint8_t  lowSeen = 0;
    };

    bool replay(const char* path, int faster, int bp, Replay& r)
    {
        FILE* f = fopen(path, "r");
        if (!f) return false;
        char line[160];
        uint16_t w[4] = {};
        int32_t steer = 0;
        bool haveSteer = false, haveFront = false;
        double t0 = -1;
        r.t.calibrate();
        while (fgets(line, sizeof(line), f)) {
            double ts;
            unsigned id;
            char hex[40];
            if (sscanf(line, "(%lf) %*s %x#%39s", &ts, &id, hex) != 3) continue;
            if (id != 0x284 && id != 0x285 && id != 0x0C2) continue;
            uint8_t d[8] = {};
            for (int i = 0; i < 8 && hex[2 * i] && hex[2 * i + 1]; ++i) {
                char b[3] = {hex[2 * i], hex[2 * i + 1], 0};
                d[i] = (uint8_t)strtoul(b, nullptr, 16);
            }
            const uint16_t a = (uint16_t)((d[0] << 8) | d[1]), b2 = (uint16_t)((d[2] << 8) | d[3]);
            if (id == 0x0C2) { steer = (int32_t)a - 0x7FFF; haveSteer = true; continue; }
            if (id == 0x284) { w[Itpms::FR] = a; w[Itpms::FL] = b2; haveFront = true; continue; }
            if (!haveFront) continue;
            haveFront = false;
            w[Itpms::RR] = a; w[Itpms::RL] = b2;
            if (t0 < 0 || ts < t0) t0 = ts;
            uint16_t v[4] = {w[0], w[1], w[2], w[3]};
            if (faster >= 0 && r.t.cal().known) v[faster] = (uint16_t)(v[faster] + (int32_t)v[faster] * bp / 10000);
            if (r.t.sample(v, haveSteer, steer, (uint32_t)((ts - t0) * 1000) + 1000) && r.t.cal().known && r.t.view().have) {
                const Itpms::View vw = r.t.view();
                ++r.blocks;
                if (vw.diag < r.diagMin) r.diagMin = vw.diag;
                if (vw.diag > r.diagMax) r.diagMax = vw.diag;
                if (vw.low) r.lowSeen = vw.low;
                printf("    block %lu: FL %+ld FR %+ld RL %+ld RR %+ld diag %+ld low %u\n", (unsigned long)r.blocks,
                       (long)vw.dev[0], (long)vw.dev[1], (long)vw.dev[2], (long)vw.dev[3], (long)vw.diag, (unsigned)vw.low);
            }
        }
        fclose(f);
        return true;
    }
}

void test_a_recorded_drive()
{
    const char* path = getenv("MO_ITPMS_LOG");
    if (!path || !path[0]) { TEST_IGNORE_MESSAGE("set MO_ITPMS_LOG to a candump file of the car's bus"); return; }
    Replay as;
    TEST_ASSERT_TRUE_MESSAGE(replay(path, -1, 0, as), "cannot open MO_ITPMS_LOG");
    printf("  as recorded: %lu block(s) after the calibration, diagonal %ld .. %ld (%% x100)\n", (unsigned long)as.blocks,
           (long)as.diagMin, (long)as.diagMax);
    TEST_ASSERT_TRUE_MESSAGE(as.t.cal().known, "the drive is too short to calibrate (60 s straight and steady)");
    TEST_ASSERT_EQUAL_MESSAGE(0, as.lowSeen, "a warning on the drive as recorded");
    if (as.blocks < Itpms::CONFIRM) { TEST_IGNORE_MESSAGE("too short to confirm a low tyre after the calibration"); return; }
    for (int wheel = 0; wheel < Itpms::WHEELS; ++wheel) {
        Replay r;
        replay(path, wheel, 30, r);
        printf("  wheel %d 0.30 %% faster: low %u\n", wheel, (unsigned)r.lowSeen);
        TEST_ASSERT_EQUAL(wheel + 1, r.lowSeen);
    }
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_a_calibration_takes_two_blocks_of_straight_driving);
    RUN_TEST(test_the_tyres_own_differences_are_calibrated_out);
    RUN_TEST(test_each_wheel_turning_faster_is_named_after_two_blocks);
    RUN_TEST(test_a_difference_under_the_threshold_is_no_warning);
    RUN_TEST(test_a_long_gentle_bend_is_not_a_low_tyre);
    RUN_TEST(test_the_driven_axle_slipping_is_not_a_low_tyre);
    RUN_TEST(test_two_tyres_of_one_axle_need_twice_the_loss);
    RUN_TEST(test_turning_slow_and_accelerating_samples_are_not_kept);
    RUN_TEST(test_no_steering_value_keeps_nothing);
    RUN_TEST(test_a_gap_in_the_frames_starts_the_window_again);
    RUN_TEST(test_the_warning_goes_after_two_clean_blocks_and_holds_in_between);
    RUN_TEST(test_swapping_the_sides_swaps_the_calibration);
    RUN_TEST(test_the_pressure_for_the_head_unit);
    RUN_TEST(test_the_signals_and_the_head_units_panel);
    RUN_TEST(test_a_signal_the_owner_bound_is_left_alone);
    RUN_TEST(test_the_wheels_going_away_ends_the_state);
    RUN_TEST(test_the_computed_signals_name_their_inputs);
    RUN_TEST(test_a_recorded_drive);
    return UNITY_END();
}
