#include <unity.h>
#include <string.h>
#include "vehicle/Formulas.h"
#include "vehicle/Signals.h"

void setUp() {}
void tearDown() {}

// Signals computed by formulas (src/vehicle/Formulas.h): the factory's, which
// took over fuel_pct and range_calc from Derived, and the owner's own.
using namespace Vehicle;

namespace
{
    FormulaRow row(const char* name, const char* src, const char* unit = "", uint8_t dec = 0, bool boolean = false)
    {
        FormulaRow r;
        strncpy(r.name, name, USER_NAME);
        strncpy(r.src, src, Expr::Program::MAX_SRC);
        strncpy(r.unit, unit, USER_UNIT);
        r.decimals = dec;
        r.boolean = boolean;
        return r;
    }
    // One pass: what changed, then the formulas.
    void pass(Formulas& f, State& s, uint32_t now, bool tick = false)
    {
        Expr::SigSet ch;
        s.takeChanged(ch);
        f.step(s, ch, now, tick);
    }
}

// The factory rows give what Derived gave: 31 L of 60 is 51.7 %, and 40 L at
// 14.4 L/100km goes 277 km.
void test_the_factory_formulas_replace_derived()
{
    FormulaSet set;
    set.factory();
    Formulas f;
    FormulaProblem p;
    TEST_ASSERT_TRUE(f.apply(set, p));
    TEST_ASSERT_TRUE(f.targets().has(SIG_FUEL_PCT) && f.targets().has(SIG_RANGE_CALC));
    State s;
    s.set(SIG_FUEL_LEVEL, 31, 1);
    pass(f, s, 10);
    TEST_ASSERT_EQUAL_INT32(517, s.get(SIG_FUEL_PCT));          // x10, to the nearest
    TEST_ASSERT_FALSE(s.has(SIG_RANGE_CALC));                   // no average yet: no value
    s.set(SIG_FUEL_LEVEL, 40, 20);
    s.set(SIG_CONS_AVG, 144, 20);                              // 14.4 L/100km
    pass(f, s, 20);
    TEST_ASSERT_EQUAL_INT32(278, s.get(SIG_RANGE_CALC));        // 277.8, to the nearest
    Expr::SigSet in;
    TEST_ASSERT_TRUE(f.inputsOf(SIG_RANGE_CALC, in));
    TEST_ASSERT_TRUE(in.has(SIG_FUEL_LEVEL) && in.has(SIG_CONS_AVG));
    TEST_ASSERT_FALSE(f.inputsOf(SIG_SPEED, in));
}

// The cabin and the setpoint are two signals and two reads (CAN architecture
// §2.6): the head unit's climate temperature is the setpoint, never the cabin.
void test_cabin_and_setpoint_never_stand_in_for_each_other()
{
    FormulaSet set;
    set.factory();
    Formulas f;
    FormulaProblem p;
    TEST_ASSERT_TRUE(f.apply(set, p));
    State s;
    s.set(SIG_CABIN_TEMP, 180, 10);     // the cabin, 18.0 C: no setpoint read yet
    pass(f, s, 10);
    TEST_ASSERT_FALSE(s.has(SIG_AC_TEMP_DRV));
    TEST_ASSERT_FALSE(s.has(SIG_AC_TEMP_PASS));
    s.set(SIG_CLIM_SET, 215, 20);
    pass(f, s, 20);
    TEST_ASSERT_EQUAL_INT32(215, s.get(SIG_AC_TEMP_DRV));
    s.set(SIG_CABIN_TEMP, 250, 30);     // the cabin moves, the setpoint does not
    pass(f, s, 30);
    TEST_ASSERT_EQUAL_INT32(215, s.get(SIG_AC_TEMP_DRV));
    TEST_ASSERT_EQUAL_INT32(215, s.get(SIG_AC_TEMP_PASS));
    TEST_ASSERT_EQUAL_INT32(250, s.get(SIG_CABIN_TEMP));
}

// The factory's climate rows: the panel's state (clim_*, the ECU's codes)
// becomes the head unit's fields; nothing while that read is off.
void test_the_factory_climate_rows_fill_the_panel_fields()
{
    FormulaSet set;
    set.factory();
    Formulas f;
    FormulaProblem p;
    TEST_ASSERT_TRUE(f.apply(set, p));
    State s;
    pass(f, s, 10);
    TEST_ASSERT_FALSE(s.has(SIG_AC_ON));
    TEST_ASSERT_FALSE(s.has(SIG_AC_TEMP_DRV));
    s.set(SIG_CLIM_SET, 215, 20);       // 21.5 C
    s.set(SIG_CLIM_BLOWER, 4, 20);      // speed 3
    s.set(SIG_CLIM_DIST, 2, 20);        // feet + face
    s.set(SIG_CLIM_RECIRC, 1, 20);
    s.set(SIG_CLIM_AC_REQ, 2, 20);
    s.set(SIG_CLIM_CLEAR, 0, 20);
    pass(f, s, 20);
    TEST_ASSERT_EQUAL_INT32(1, s.get(SIG_AC_ON));
    TEST_ASSERT_EQUAL_INT32(1, s.get(SIG_AC_COMPRESSOR));
    TEST_ASSERT_EQUAL_INT32(1, s.get(SIG_AC_RECIRC));
    TEST_ASSERT_EQUAL_INT32(0, s.get(SIG_AC_AUTO_HI));
    TEST_ASSERT_EQUAL_INT32(0, s.get(SIG_AC_VENT_UP));
    TEST_ASSERT_EQUAL_INT32(1, s.get(SIG_AC_VENT_FACE));
    TEST_ASSERT_EQUAL_INT32(1, s.get(SIG_AC_VENT_FLOOR));
    TEST_ASSERT_EQUAL_INT32(3, s.get(SIG_AC_FAN));
    TEST_ASSERT_EQUAL_INT32(215, s.get(SIG_AC_TEMP_DRV));
    TEST_ASSERT_EQUAL_INT32(215, s.get(SIG_AC_TEMP_PASS));
    TEST_ASSERT_EQUAL_INT32(0, s.get(SIG_AC_DEFOG));
    // AUTO at 20.0 (the car on 2026-10-28), then the OFF key.
    s.set(SIG_CLIM_SET, 200, 30);
    s.set(SIG_CLIM_BLOWER, 0, 30);
    s.set(SIG_CLIM_DIST, 0, 30);
    s.set(SIG_CLIM_AC_REQ, 0, 30);
    pass(f, s, 30);
    TEST_ASSERT_EQUAL_INT32(1, s.get(SIG_AC_AUTO_HI));
    TEST_ASSERT_EQUAL_INT32(0, s.get(SIG_AC_FAN));
    TEST_ASSERT_EQUAL_INT32(1, s.get(SIG_AC_COMPRESSOR));
    TEST_ASSERT_EQUAL_INT32(200, s.get(SIG_AC_TEMP_DRV));
    s.set(SIG_CLIM_BLOWER, 1, 40);
    pass(f, s, 40);
    TEST_ASSERT_EQUAL_INT32(0, s.get(SIG_AC_ON));
    TEST_ASSERT_EQUAL_INT32(0, s.get(SIG_AC_COMPRESSOR));
}

// A new name takes a user slot with its unit and decimals, and reads like any
// signal: in a later formula, in the same pass.
void test_a_user_signal_is_a_signal()
{
    FormulaSet set;
    set.rows.push(row("half_tank", "fuel_level / 2", "L", 1));
    set.rows.push(row("low_half", "half_tank < 10", "", 0, true));
    Formulas f;
    FormulaProblem p;
    TEST_ASSERT_TRUE(f.apply(set, p));
    const uint8_t h = sigByName("half_tank"), l = sigByName("low_half");
    TEST_ASSERT_TRUE(isUser(h) && isUser(l));
    TEST_ASSERT_EQUAL_STRING("L", meta(h).unit);
    TEST_ASSERT_EQUAL_UINT8(1, meta(h).decimals);
    TEST_ASSERT_TRUE(meta(l).boolean);
    State s;
    s.set(SIG_FUEL_LEVEL, 15, 1);
    pass(f, s, 10);
    TEST_ASSERT_EQUAL_INT32(75, s.get(h));                      // 7.5 L, x10
    TEST_ASSERT_EQUAL_INT32(1, s.get(l));                       // the second row saw the first
    // Its inputs change: both follow. Nothing changed: nothing is evaluated.
    s.set(SIG_FUEL_LEVEL, 30, 2);
    pass(f, s, 20);
    TEST_ASSERT_EQUAL_INT32(150, s.get(h));
    TEST_ASSERT_EQUAL_INT32(0, s.get(l));
    const uint32_t stamp = s.stamp(h);
    pass(f, s, 30);
    TEST_ASSERT_EQUAL_UINT32(stamp, s.stamp(h));
    // No input: no value.
    s.clear(SIG_FUEL_LEVEL);
    pass(f, s, 40);
    TEST_ASSERT_FALSE(s.has(h));
    TEST_ASSERT_FALSE(s.has(l));
}

// A name keeps its slot when the set changes around it: what reads its id
// (the HU fields, a binding) does not move under it.
void test_a_name_keeps_its_slot()
{
    Formulas f;
    FormulaProblem p;
    FormulaSet a;
    a.rows.push(row("one", "1"));
    a.rows.push(row("two", "2"));
    TEST_ASSERT_TRUE(f.apply(a, p));
    const uint8_t two = sigByName("two");
    FormulaSet b;
    b.rows.push(row("two", "2"));
    b.rows.push(row("three", "3"));
    TEST_ASSERT_TRUE(f.apply(b, p));
    TEST_ASSERT_EQUAL_UINT8(two, sigByName("two"));
    TEST_ASSERT_EQUAL_UINT8(SIG_COUNT, sigByName("one"));        // gone
    TEST_ASSERT_TRUE(isUser(sigByName("three")));
    // The longest name (23) is a name like any other.
    const char* longest = "abcdefghijklmnopqrstuvw";
    FormulaSet c;
    c.rows.push(row(longest, "1"));
    c.rows.push(row("two", "2"));
    TEST_ASSERT_TRUE(f.apply(c, p));
    TEST_ASSERT_TRUE(isUser(sigByName(longest)));
    TEST_ASSERT_EQUAL_UINT8(two, sigByName("two"));
    TEST_ASSERT_TRUE(f.apply(c, p));
    TEST_ASSERT_EQUAL_STRING(longest, meta(sigByName(longest)).name);
}

// A target bound to CAN or a constant is fed by that: its row stands down.
void test_a_bound_target_stands_down()
{
    FormulaSet set;
    set.factory();
    Formulas f;
    FormulaProblem p;
    TEST_ASSERT_TRUE(f.apply(set, p));
    Expr::SigSet b;
    b.set(SIG_FUEL_PCT);
    f.setBound(b);
    State s;
    s.set(SIG_FUEL_PCT, 999, 1);                               // from its CAN row
    s.set(SIG_FUEL_LEVEL, 30, 1);
    pass(f, s, 10);
    TEST_ASSERT_EQUAL_INT32(999, s.get(SIG_FUEL_PCT));
}

// Functions of time run on the tick, with nothing changed.
void test_a_timed_formula_runs_on_the_tick()
{
    FormulaSet set;
    set.rows.push(row("long_stop", "held(speed < 1, 2)", "", 0, true));
    Formulas f;
    FormulaProblem p;
    TEST_ASSERT_TRUE(f.apply(set, p));
    const uint8_t ls = sigByName("long_stop");
    State s;
    s.set(SIG_SPEED, 0, 1);
    pass(f, s, 1000, true);
    TEST_ASSERT_EQUAL_INT32(0, s.get(ls));
    pass(f, s, 2000);                                           // no tick, nothing changed
    TEST_ASSERT_EQUAL_INT32(0, s.get(ls));
    pass(f, s, 3100, true);
    TEST_ASSERT_EQUAL_INT32(1, s.get(ls));
}

// What check() refuses, with which row; a bad row is off, the rest run.
void test_check_says_which_row()
{
    FormulaProblem p;
    FormulaSet set;
    set.rows.push(row("ok_one", "speed * 2"));
    set.rows.push(row("Bad-Name", "1"));
    TEST_ASSERT_FALSE(Formulas::check(set, p));
    TEST_ASSERT_EQUAL_UINT16(1, p.row);
    TEST_ASSERT_EQUAL_STRING("formula_name", p.e.code);
    set.rows[1] = row("avg", "1");                              // a function's name
    TEST_ASSERT_FALSE(Formulas::check(set, p));
    TEST_ASSERT_EQUAL_STRING("formula_name", p.e.code);
    set.rows[1] = row("ok_one", "1");
    TEST_ASSERT_FALSE(Formulas::check(set, p));
    TEST_ASSERT_EQUAL_STRING("formula_twice", p.e.code);
    set.rows[1] = row("later", "ok_one + nothing");
    TEST_ASSERT_FALSE(Formulas::check(set, p));
    TEST_ASSERT_EQUAL_UINT16(1, p.row);
    TEST_ASSERT_EQUAL_STRING("expr_name", p.e.code);
    TEST_ASSERT_EQUAL_UINT16(9, p.e.pos);
    // A name defined further down is known (it runs a pass later).
    set.rows[1] = row("first", "second + 1");
    set.rows.push(row("second", "speed"));
    TEST_ASSERT_TRUE(Formulas::check(set, p));
    // Applied with a bad row: false, and the good rows run.
    set.rows[1] = row("first", "speed +");
    Formulas f;
    TEST_ASSERT_FALSE(f.apply(set, p));
    TEST_ASSERT_EQUAL_UINT16(1, p.row);
    State s;
    s.set(SIG_SPEED, 1000, 1);                                  // 10 km/h
    pass(f, s, 10);
    TEST_ASSERT_EQUAL_INT32(20, s.get(sigByName("ok_one")));
    TEST_ASSERT_FALSE(s.has(sigByName("first")));
}

// The driving reminders as factory rows (were Derived::safety up to 1.12.16).
// The same cases as the C++ had: each speed band with its half, and the
// handbrake on the gas below it (#447).
namespace
{
    struct Drive {
        Formulas f;
        State s;
        uint32_t t = 1000;
        // The handbrake's frames (0x5C5) still coming: false = the bus lost them.
        bool hbFrames = true;
        explicit Drive(uint8_t lights = FormulaSet::LIGHTS_KMH, uint8_t brake = FormulaSet::BRAKE_KMH)
        {
            FormulaSet set;
            set.rows.push(FormulaSet::noLights(lights));
            set.rows.push(FormulaSet::handbrake(brake));
            FormulaProblem p;
            TEST_ASSERT_TRUE_MESSAGE(f.apply(set, p), p.e.code ? p.e.code : "apply");
        }
        // ms later, at this speed (km/h x100) and rpm; the formulas on each
        // 100 ms tick. The frames keep coming as on the car: speed, rpm, and
        // the handbrake and gas once they are known, restamped each tick.
        void at(uint32_t ms, int32_t kmh100 = 0, int32_t rpm = 800)
        {
            const uint32_t end = t + ms;
            do {
                s.set(SIG_SPEED, kmh100, t); s.set(SIG_RPM, rpm, t);
                if (hbFrames && s.has(SIG_HANDBRAKE)) s.set(SIG_HANDBRAKE, s.get(SIG_HANDBRAKE), t);
                if (s.has(SIG_THROTTLE)) s.set(SIG_THROTTLE, s.get(SIG_THROTTLE), t);
                t = t + 100 < end ? t + 100 : end;
                pass(f, s, t, true);
            } while (t < end);
        }
        void gas(int32_t pct10) { s.set(SIG_THROTTLE, pct10, t); }   // % x10
        int32_t lights() { return s.has(SIG_DRIVE_NO_LIGHTS) ? s.get(SIG_DRIVE_NO_LIGHTS) : -1; }
        int32_t brake()  { return s.has(SIG_DRIVE_HANDBRAKE) ? s.get(SIG_DRIVE_HANDBRAKE) : -1; }
    };
}

void test_the_reminders_are_factory_rows()
{
    FormulaSet set;
    set.factory();
    Formulas f;
    FormulaProblem p;
    TEST_ASSERT_TRUE(f.apply(set, p));
    TEST_ASSERT_TRUE(f.targets().has(SIG_DRIVE_NO_LIGHTS) && f.targets().has(SIG_DRIVE_HANDBRAKE));
    TEST_ASSERT_TRUE(FormulaSet::noLights(0).on == false && FormulaSet::handbrake(7).on);
    TEST_ASSERT_NOT_NULL(strstr(FormulaSet::handbrake(7).src, "speed >= 7, !has(speed) || age(speed) >= 2 || speed < 3.5"));
    TEST_ASSERT_TRUE(strlen(FormulaSet::handbrake(255).src) < Expr::Program::MAX_SRC);   // not cut at the top speed
}

void test_driving_without_lights_or_with_the_handbrake()
{
    Drive d;
    d.s.set(SIG_LIGHT_DIPPED, 0, d.t); d.s.set(SIG_LIGHT_MAIN, 0, d.t); d.s.set(SIG_HANDBRAKE, 1, d.t);
    d.s.set(SIG_NEUTRAL, 1, d.t); d.s.set(SIG_CLUTCH, 0, d.t);
    d.at(50, 0, 2000);
    TEST_ASSERT_EQUAL_INT32(0, d.lights());
    TEST_ASSERT_EQUAL_INT32(0, d.brake());
    d.at(50, 600, 2000);                                        // 6 km/h: the handbrake band only
    TEST_ASSERT_EQUAL_INT32(0, d.lights());
    TEST_ASSERT_EQUAL_INT32(1, d.brake());
    d.at(50, 1200, 2000);                                       // 12 km/h, no beams
    TEST_ASSERT_EQUAL_INT32(1, d.lights());
    d.at(50, 700, 2000);                                        // under 10, above 5: still on
    TEST_ASSERT_EQUAL_INT32(1, d.lights());
    d.s.set(SIG_LIGHT_DIPPED, 1, d.t); d.at(50, 700, 2000);     // dipped on: off
    TEST_ASSERT_EQUAL_INT32(0, d.lights());
    d.s.set(SIG_HANDBRAKE, 0, d.t); d.at(50, 700, 2000);
    TEST_ASSERT_EQUAL_INT32(0, d.brake());
}

// Settings › Reminders' speeds are the rows' now: 20 for the lights, the
// handbrake row off.
void test_reminder_speeds_are_the_rows()
{
    Drive d(20, 0);
    d.s.set(SIG_LIGHT_DIPPED, 0, d.t); d.s.set(SIG_LIGHT_MAIN, 0, d.t); d.s.set(SIG_HANDBRAKE, 1, d.t);
    d.at(50, 1200, 2000);                                       // 12 km/h: under 20
    TEST_ASSERT_EQUAL_INT32(0, d.lights());
    TEST_ASSERT_EQUAL_INT32(-1, d.brake());                     // its row is off: no value at all
    d.at(50, 2100, 2000);
    TEST_ASSERT_EQUAL_INT32(1, d.lights());
    d.at(50, 1100, 2000);                                       // above half (10): still on
    TEST_ASSERT_EQUAL_INT32(1, d.lights());
    d.at(50, 900, 2000);
    TEST_ASSERT_EQUAL_INT32(0, d.lights());
}

// #447, boot 2155 (2026-12-16): stopped, a gear in, the clutch down, then the
// handbrake up. And boot 2153: reverse in before the lever goes down. Neither
// is driving: no warning, however long.
void test_handbrake_quiet_when_parking()
{
    Drive d;
    d.s.set(SIG_HANDBRAKE, 0, d.t); d.gas(4);                   // 0.4 %: an idle
    d.s.set(SIG_NEUTRAL, 0, d.t); d.s.set(SIG_CLUTCH, 0, d.t);
    d.at(2000, 3000, 2000);                                     // driving at 30 km/h
    d.at(1000, 700);
    d.at(1000, 200);
    d.s.set(SIG_CLUTCH, 1, d.t); d.at(3000, 0);                 // stopped, a gear in, clutch down
    TEST_ASSERT_EQUAL_INT32(0, d.brake());
    d.s.set(SIG_HANDBRAKE, 1, d.t); d.at(60000);                // handbrake up: a minute like that
    TEST_ASSERT_EQUAL_INT32(0, d.brake());
    d.s.set(SIG_CLUTCH, 0, d.t); d.s.set(SIG_NEUTRAL, 1, d.t); d.at(5000);
    TEST_ASSERT_EQUAL_INT32(0, d.brake());
    d.s.set(SIG_REVERSE, 1, d.t); d.s.set(SIG_REVERSE_UPC, 1, d.t);   // reverse in, handbrake still up
    d.s.set(SIG_NEUTRAL, 0, d.t); d.s.set(SIG_CLUTCH, 1, d.t); d.at(2000);
    TEST_ASSERT_EQUAL_INT32(0, d.brake());
    d.s.set(SIG_HANDBRAKE, 0, d.t); d.at(500);                  // down, then away on the gas
    d.gas(80); d.at(2000, 300, 1500);
    TEST_ASSERT_EQUAL_INT32(0, d.brake());
}

// #447: the board starts while the car moves, the handbrake already down.
// Nothing until the handbrake is known, then 0: no warning at any point.
void test_handbrake_quiet_when_the_board_starts_on_the_move()
{
    Drive d;
    d.gas(200);
    d.at(300, 5000, 2500);                                      // 50 km/h, the handbrake not heard yet
    TEST_ASSERT_EQUAL_INT32(0, d.brake());
    d.s.set(SIG_HANDBRAKE, 0, d.t); d.at(5000, 5000, 2500);
    TEST_ASSERT_EQUAL_INT32(0, d.brake());
}

// #447: pulling away with the handbrake up warns: the gas held 0.5 s, or
// moving past the reminder speed. A blip of gas does not; nor gas with the
// engine off.
void test_handbrake_warns_on_the_gas()
{
    Drive d;
    d.s.set(SIG_HANDBRAKE, 1, d.t); d.gas(4);
    d.at(1000);
    TEST_ASSERT_EQUAL_INT32(0, d.brake());                      // handbrake up, an idle: quiet
    d.gas(100); d.at(300, 0, 1200);                             // a blip of 10 %
    TEST_ASSERT_EQUAL_INT32(0, d.brake());
    d.gas(4); d.at(300);
    d.gas(80); d.at(400, 0, 1300);                              // 8 %: the pull-away, not 0.5 s yet
    TEST_ASSERT_EQUAL_INT32(0, d.brake());
    d.at(200, 0, 1300);
    TEST_ASSERT_EQUAL_INT32(1, d.brake());
    d.at(1000, 600, 1500);                                      // moving at 6 km/h
    d.gas(4); d.at(1000, 600);                                  // off the gas: the speed band holds it
    TEST_ASSERT_EQUAL_INT32(1, d.brake());
    d.s.set(SIG_HANDBRAKE, 0, d.t); d.at(100, 600);             // handbrake down: off at once
    TEST_ASSERT_EQUAL_INT32(0, d.brake());
    Drive e;                                                    // engine off, ignition on: the pedal alone
    e.s.set(SIG_HANDBRAKE, 1, e.t); e.gas(300);
    e.at(2000, 0, 0);
    TEST_ASSERT_EQUAL_INT32(0, e.brake());
    Drive off(10, 0);                                           // the reminder switched off
    off.s.set(SIG_HANDBRAKE, 1, off.t); off.gas(300);
    off.at(1000, 2000, 2000);
    TEST_ASSERT_EQUAL_INT32(-1, off.brake());
}

// #447: a handbrake not heard for 2 s is not known, nor a speed: no warning
// on an old value.
void test_handbrake_quiet_on_a_stale_value()
{
    Drive d;
    d.s.set(SIG_HANDBRAKE, 1, d.t);
    d.at(500, 2000, 2000);                                      // 20 km/h on the handbrake
    TEST_ASSERT_EQUAL_INT32(1, d.brake());
    d.hbFrames = false;                                         // its frames stop
    d.at(1500, 2000, 2000);
    TEST_ASSERT_EQUAL_INT32(1, d.brake());                      // under 2 s: still
    d.at(600, 2000, 2000);
    TEST_ASSERT_EQUAL_INT32(0, d.brake());
    Drive s;                                                    // the speed's frames stop
    s.s.set(SIG_HANDBRAKE, 1, s.t);
    s.at(500, 2000, 2000);
    TEST_ASSERT_EQUAL_INT32(1, s.brake());
    for (int i = 0; i < 25; ++i) {                              // 2.5 s: only the handbrake and rpm come
        s.s.set(SIG_HANDBRAKE, 1, s.t); s.s.set(SIG_RPM, 2000, s.t);
        s.t += 100;
        pass(s.f, s.s, s.t, true);
    }
    TEST_ASSERT_EQUAL_INT32(0, s.brake());
}

// Steady inputs keep coming (the same value each frame): the target is as fresh
// as they are, so the panel does not show "--" on a current range (1.12.18).
void test_a_target_is_as_fresh_as_its_inputs()
{
    FormulaSet set;
    set.factory();
    Formulas f;
    FormulaProblem p;
    TEST_ASSERT_TRUE(f.apply(set, p));
    State s;
    s.set(SIG_FUEL_LEVEL, 40, 1000);
    s.set(SIG_CONS_AVG, 144, 1000);
    pass(f, s, 1000, true);
    TEST_ASSERT_TRUE(s.has(SIG_RANGE_CALC));
    TEST_ASSERT_EQUAL_UINT32(1000, s.stamp(SIG_RANGE_CALC));
    Expr::SigSet first;
    s.takeChanged(first);                                       // the targets' own first values
    // 9 s on, the same values again: no change, yet the stamp follows.
    s.set(SIG_FUEL_LEVEL, 40, 10000);
    s.set(SIG_CONS_AVG, 144, 9500);
    Expr::SigSet ch;
    s.takeChanged(ch);
    TEST_ASSERT_FALSE(ch.has(SIG_FUEL_LEVEL));
    f.step(s, ch, 10000, true);
    TEST_ASSERT_EQUAL_UINT32(9500, s.stamp(SIG_RANGE_CALC));   // the older of the two
    TEST_ASSERT_FALSE(ch.has(SIG_RANGE_CALC));                  // not a change: no rule fires
    TEST_ASSERT_TRUE(s.fresh(SIG_RANGE_CALC, 10000, 5000));
    // Off the tick: nothing moves.
    s.set(SIG_FUEL_LEVEL, 40, 12000);
    s.set(SIG_CONS_AVG, 144, 12000);
    pass(f, s, 12000, false);
    TEST_ASSERT_EQUAL_UINT32(9500, s.stamp(SIG_RANGE_CALC));
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_the_factory_formulas_replace_derived);
    RUN_TEST(test_cabin_and_setpoint_never_stand_in_for_each_other);
    RUN_TEST(test_the_factory_climate_rows_fill_the_panel_fields);
    RUN_TEST(test_the_reminders_are_factory_rows);
    RUN_TEST(test_driving_without_lights_or_with_the_handbrake);
    RUN_TEST(test_reminder_speeds_are_the_rows);
    RUN_TEST(test_handbrake_quiet_when_parking);
    RUN_TEST(test_handbrake_quiet_when_the_board_starts_on_the_move);
    RUN_TEST(test_handbrake_warns_on_the_gas);
    RUN_TEST(test_handbrake_quiet_on_a_stale_value);
    RUN_TEST(test_a_user_signal_is_a_signal);
    RUN_TEST(test_a_name_keeps_its_slot);
    RUN_TEST(test_a_bound_target_stands_down);
    RUN_TEST(test_a_timed_formula_runs_on_the_tick);
    RUN_TEST(test_a_target_is_as_fresh_as_its_inputs);
    RUN_TEST(test_check_says_which_row);
    return UNITY_END();
}
