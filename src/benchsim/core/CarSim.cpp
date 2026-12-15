#include "CarSim.h"
#include "../../vehicle/CanDecode.h"
#include <ctype.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

namespace Bsim
{
    using namespace Vehicle;

    namespace
    {
        // MegaOpen's factory decode rows, the same file CanDecode compiles.
        const DecodeRow ROWS[] = {
#include "../../vehicle/decode_defaults.inc"
        };
        constexpr size_t NROWS = sizeof(ROWS) / sizeof(ROWS[0]);

        // Close to the car's periods; ~560 frames/s in all.
        const CarSim::Sched SCHED[] = {
            {0x0C2, 10},  {0x181, 10},  {0x215, 20},  {0x284, 20},  {0x285, 20},
            {0x2A0, 20},  {0x354, 20},  {0x061, 100}, {0x1F9, 100}, {0x35D, 100},
            {0x374, 100}, {0x551, 100}, {0x5C5, 100}, {0x60D, 100}, {0x625, 100},
            {0x645, 100}, {0x651, 100}, {0x684, 200}, {0x715, 500}, {0x5FD, 1000},
        };
        constexpr uint8_t NSCHED = sizeof(SCHED) / sizeof(SCHED[0]);
        static_assert(NSCHED <= 24, "CarSim::_due has 24 slots");

        void putRow(const DecodeRow& r, int32_t v, uint8_t* d)
        {
            const int32_t mul = r.mul ? r.mul : 1, div = r.div ? r.div : 1;
            int64_t raw;
            if (r.flags & DF_STATE2) raw = (r.flags & DF_STATE2_INV) ? (v ? 0 : 1) : (v ? 1 : 0);
            else raw = llround((double)((int64_t)v - r.add) * div / mul);
            const uint64_t mask = r.mask;
            if (r.flags & DF_SIGNED) raw = (int64_t)((uint64_t)raw & mask);
            else if (raw < 0) raw = 0;
            else if ((uint64_t)raw > mask) raw = (int64_t)mask;
            const uint8_t n = r.numBytes;
            uint64_t w = 0;
            for (uint8_t i = 0; i < n; ++i) {
                const uint8_t b = (r.flags & DF_LE) ? d[r.startByte + n - 1 - i] : d[r.startByte + i];
                w = w << 8 | b;
            }
            w &= ~(mask << r.shift);
            w |= ((uint64_t)raw & mask) << r.shift;
            for (uint8_t i = 0; i < n; ++i) {
                const uint8_t b = (uint8_t)(w >> (8 * (n - 1 - i)));
                if (r.flags & DF_LE) d[r.startByte + n - 1 - i] = b;
                else d[r.startByte + i] = b;
            }
        }

        double clampd(double x, double lo, double hi) { return x < lo ? lo : (x > hi ? hi : x); }
    }

    const char* carModeName(CarMode m)
    {
        switch (m) {
            case CarMode::Drive:  return "drive";
            case CarMode::Replay: return "replay";
            case CarMode::Manual: return "manual";
            default:              return "silent";
        }
    }

    const CarSim::Sched* CarSim::schedule(uint8_t& n)
    {
        n = NSCHED;
        return SCHED;
    }

    void CarSim::setMode(CarMode m, uint32_t now)
    {
        if (m == CarMode::Drive && _mode != CarMode::Drive) {
            _t0 = now;
            _last = now;
            _cycles = 0;
            // Spread the first frames over 10 ms so the periods do not all fall due together.
            for (uint8_t i = 0; i < NSCHED; ++i) _due[i] = now + (i % 10);
        }
        if (m == CarMode::Manual && _mode != CarMode::Manual) {
            // Carry on from where the loop (or the start) was.
            if (_mode != CarMode::Drive) model(now);
            _engine = _run == 2;
            _key = 2;
            _gear = _v[SIG_SPEED] > 200 ? 'D' : 'N';
            _indL = _indR = _hazard = false;
            _last = now;
        }
        _mode = m;
    }

    bool CarSim::encode(uint32_t id, Msg& m) const
    {
        m = Msg();
        m.id = id;
        m.len = 8;
        bool any = false;
        for (size_t i = 0; i < NROWS; ++i) {
            const DecodeRow& r = ROWS[i];
            if (r.canId != id || (r.flags & DF_EXT)) continue;
            putRow(r, _v[r.sig], m.d);
            any = true;
        }
        if (!any) return false;
        // Outside the table: what CarDiag's engine watch reads (src/app/CarDiag.cpp engWatch).
        if (id == 0x181 && _checkInj) m.d[5] |= 0x80;   // b5 bit7: limp flag
        if (id == 0x551) {
            m.d[5] = (uint8_t)((m.d[5] & ~3) | (_run & 3));   // run state
            if (_checkInj && _run == 2) m.d[3] |= 0x04;       // b3 bit2 with the engine running
        }
        return true;
    }

    void CarSim::model(uint32_t now)
    {
        // One 90 s loop: (first cycle only: 3 s key on, 1 s cranking), idle,
        // pull away through five gears to 90 km/h, cruise, brake to a stop with
        // the left indicator on, park (handbrake, the driver's door opens), idle.
        const uint32_t el = now - _t0;
        const uint32_t CYCLE = 90000;
        _cycles = el / CYCLE;
        const uint32_t t = el % CYCLE;   // later cycles idle through 0-8 s: no restart
        _phase = t;
        const double dt = (double)(now - _last) / 1000.0;
        _last = now;

        double speed = 0, throttle = 0;
        bool brake = false, indL = false, handbrake = false, doorFL = false, starter = false;
        uint8_t run = 2;
        if (_cycles == 0 && t < 3000) run = 0;
        else if (_cycles == 0 && t < 4000) { run = 3; starter = true; }
        if (t >= 8000 && t < 26000) { speed = 90.0 * (t - 8000) / 18000.0; throttle = 40; }
        else if (t >= 26000 && t < 46000) { speed = 90; throttle = 15; }
        else if (t >= 46000 && t < 60000) { speed = 90.0 * (60000 - t) / 14000.0; brake = true; }
        if (t >= 50000 && t < 58000) indL = ((now / 333) & 1) != 0;
        if (t >= 61000 && t < 80000) handbrake = true;
        if (t >= 65000 && t < 70000) doorFL = true;
        _run = run;

        // Five gears by km/h per 1000 rpm; idle at 800.
        static const double KMH_PER_KRPM[5] = {7.5, 13.5, 20.0, 27.0, 34.0};
        uint8_t gear = 0;
        double rpm = run == 2 ? 800 : (run == 3 ? 250 : 0);
        if (speed > 2) {
            gear = speed < 20 ? 1 : speed < 38 ? 2 : speed < 55 ? 3 : speed < 72 ? 4 : 5;
            const double r = speed / KMH_PER_KRPM[gear - 1] * 1000.0;
            if (r > rpm) rpm = r;
        }
        // Distance and fuel: ~6 l/100 km cruising, ~0.8 l/h idling.
        _distKm += speed * dt / 3600.0;
        consume(dt, run == 2 ? rpm : -1, throttle);

        const double secs = el / 1000.0;
        const double cool = clampd(20 + secs / 2.0, 20, 90);

        _v[SIG_SPEED] = (int32_t)lround(speed * 100);
        _v[SIG_RPM] = (int32_t)lround(rpm);
        _v[SIG_THROTTLE] = (int32_t)lround(throttle * 10);
        _v[SIG_BRAKE] = brake;
        _v[SIG_CLUTCH] = 0;
        _v[SIG_STARTER] = starter;
        _v[SIG_NEUTRAL] = speed <= 2;
        _v[SIG_REVERSE_UPC] = 0;
        _v[SIG_REVERSE] = 0;
        const int32_t wheel = (int32_t)lround(speed * 203);
        _v[SIG_WHEEL_FR] = _v[SIG_WHEEL_FL] = _v[SIG_WHEEL_RR] = _v[SIG_WHEEL_RL] = wheel;
        _v[SIG_STEERING] = (int32_t)lround(50 * sin(secs / 4.0));   // +-5 deg
        _v[SIG_ACCEL_LONG] = 0;
        _v[SIG_ACCEL_LAT] = 0;
        _v[SIG_YAW_RATE] = 0;
        _v[SIG_ENG_TEMP] = (int32_t)lround(cool);
        _v[SIG_INTAKE_TEMP] = 25;
        _v[SIG_OUT_TEMP] = 12;
        const double litres = clampd(40.0 - _fuelMl / 1000.0, 0, 60);
        _v[SIG_FUEL_LEVEL] = (int32_t)litres;
        _v[SIG_FUEL_LEVEL_APV] = (int32_t)litres;
        _v[SIG_FUEL_LOW] = litres < 7;
        _v[SIG_FUEL_GAUGE_DIAG] = 0;
        const int32_t odo = 187654 + (int32_t)_distKm;
        _v[SIG_ODO_CLUSTER] = odo;
        _v[SIG_ODOMETER] = odo;
        _v[SIG_SERVICE_KM] = 27600;
        _v[SIG_HANDBRAKE] = handbrake;
        _v[SIG_KEY_ON] = 1;
        _v[SIG_KEY_ACC] = 1;
        _v[SIG_LIGHT_POS] = 1;
        _v[SIG_LIGHT_DIPPED] = 1;
        _v[SIG_LIGHT_MAIN] = 0;
        _v[SIG_FOG_FRONT] = 0;
        _v[SIG_FOG_REAR] = 0;
        _v[SIG_IND_LEFT] = indL;
        _v[SIG_IND_RIGHT] = 0;
        _v[SIG_DOOR_FL] = doorFL;
        _v[SIG_DOOR_FR] = _v[SIG_DOOR_RL] = _v[SIG_DOOR_RR] = _v[SIG_BOOT] = 0;
        _v[SIG_LOCKED] = 0;
        _v[SIG_BATT_V] = run == 2 ? 1410 : 1240;
        _v[SIG_BATT_LAMP] = run != 2;
        _v[SIG_OIL_PRESS_SW] = 0;
        _v[SIG_BACKLIGHT] = 0x80;
        _v[SIG_BELT_DRV] = 1;
        _v[SIG_BELT_PASS] = 0;
        _v[SIG_PASS_PRESENT] = 0;
        _v[SIG_AIRBAG_FAULT] = 0;
        _v[SIG_PASS_AIRBAG_OFF] = 0;
        _v[SIG_OIL_LEVEL] = 9;
        _v[SIG_MIL] = _checkInj ? 1 : 0;
        _v[SIG_AC_REQUEST] = 1;
        _v[SIG_AC_COMP_UPC] = run == 2;
        _v[SIG_REAR_DEFROST] = 0;
        _v[SIG_REAR_DEFROST_REQ] = 0;
        _v[SIG_WIPERS] = 0;
        _v[SIG_HEATER_W] = 0;
        _v[SIG_ROLLING] = speed > 2;
        _v[SIG_SUN_LUX] = 20000;
        _v[SIG_CLIM_AIR_SET] = 21;
        _v[SIG_CLIM_AC_SEL] = 1;
        _v[SIG_CLIM_FAN_STATE] = 1;
        _v[SIG_CLIM_EVAP] = 40;   // 4.0 C
        _v[SIG_ROOF_POS] = 0;
        _v[SIG_ROOF_FAULT] = 0;
    }

    void CarSim::consume(double dt, double rpm, double throttle)
    {
        // ~6 l/100 km cruising, ~0.8 l/h idling; rpm < 0: the engine is off.
        const double mlps = rpm >= 0 ? (0.22 + rpm / 1000.0 * throttle / 100.0 * 1.6) : 0;
        _fuelMl += mlps * dt;
        _fuelCnt += mlps * dt * 1000.0 / 80.0;   // 0x551 b1: 80 mm3 a count
        _v[SIG_FUEL_COUNTER] = (int32_t)((uint64_t)_fuelCnt & 0xFF);
    }

    void CarSim::manual(uint32_t now)
    {
        const double dt = (double)(now - _last) / 1000.0;
        _last = now;
        const double kmh = _v[SIG_SPEED] / 100.0;
        _distKm += kmh * dt / 3600.0;
        _run = _engine ? 2 : 0;
        consume(dt, _engine ? _v[SIG_RPM] : -1, _v[SIG_THROTTLE] / 10.0);
        const bool phase = ((now / 333) & 1) != 0;   // 1.5 Hz, as the car's blink
        _v[SIG_IND_LEFT] = (_indL || _hazard) && phase;
        _v[SIG_IND_RIGHT] = (_indR || _hazard) && phase;
        _v[SIG_KEY_ON] = _key >= 2;
        _v[SIG_KEY_ACC] = _key >= 1;
        _v[SIG_REVERSE] = _v[SIG_REVERSE_UPC] = _gear == 'R';
        _v[SIG_NEUTRAL] = _gear == 'N' || _gear == 'P';
        _v[SIG_ROLLING] = kmh > 2;
        const int32_t wheel = (int32_t)lround(kmh * 203);
        _v[SIG_WHEEL_FR] = _v[SIG_WHEEL_FL] = _v[SIG_WHEEL_RR] = _v[SIG_WHEEL_RL] = wheel;
        _v[SIG_BATT_LAMP] = !_engine && _key >= 2;
        _v[SIG_MIL] = _checkInj ? 1 : 0;
        _v[SIG_FUEL_LOW] = _v[SIG_FUEL_LEVEL] < 7;
    }

    namespace
    {
        enum Kind : uint8_t { K_BOOL, K_INT, K_X10, K_X100, K_SPECIAL };
        struct Control { const char* name; uint8_t sig; Kind kind; int32_t lo, hi; };
        // lo/hi in the control's own unit (km/h, C, V ...).
        const Control CONTROLS[] = {
            {"speed", SIG_SPEED, K_X100, 0, 250},          {"rpm", SIG_RPM, K_INT, 0, 8000},
            {"throttle", SIG_THROTTLE, K_X10, 0, 100},     {"brake", SIG_BRAKE, K_BOOL, 0, 1},
            {"clutch", SIG_CLUTCH, K_BOOL, 0, 1},          {"handbrake", SIG_HANDBRAKE, K_BOOL, 0, 1},
            {"door_fl", SIG_DOOR_FL, K_BOOL, 0, 1},        {"door_fr", SIG_DOOR_FR, K_BOOL, 0, 1},
            {"door_rl", SIG_DOOR_RL, K_BOOL, 0, 1},        {"door_rr", SIG_DOOR_RR, K_BOOL, 0, 1},
            {"boot", SIG_BOOT, K_BOOL, 0, 1},              {"locked", SIG_LOCKED, K_BOOL, 0, 1},
            {"pos", SIG_LIGHT_POS, K_BOOL, 0, 1},          {"dipped", SIG_LIGHT_DIPPED, K_BOOL, 0, 1},
            {"main", SIG_LIGHT_MAIN, K_BOOL, 0, 1},        {"fog_front", SIG_FOG_FRONT, K_BOOL, 0, 1},
            {"fog_rear", SIG_FOG_REAR, K_BOOL, 0, 1},      {"belt_drv", SIG_BELT_DRV, K_BOOL, 0, 1},
            {"belt_pass", SIG_BELT_PASS, K_BOOL, 0, 1},    {"pass_present", SIG_PASS_PRESENT, K_BOOL, 0, 1},
            {"coolant", SIG_ENG_TEMP, K_INT, -40, 150},    {"outside", SIG_OUT_TEMP, K_INT, -40, 80},
            {"intake", SIG_INTAKE_TEMP, K_INT, -40, 120},  {"fuel", SIG_FUEL_LEVEL, K_INT, 0, 60},
            {"batt", SIG_BATT_V, K_X100, 0, 15},           {"odo", SIG_ODO_CLUSTER, K_INT, 0, 999999},
            {"wipers", SIG_WIPERS, K_INT, 0, 7},           {"backlight", SIG_BACKLIGHT, K_INT, 0, 255},
            {"oil_level", SIG_OIL_LEVEL, K_INT, 0, 15},    {"service_km", SIG_SERVICE_KM, K_INT, 0, 38000},
            {"ac_request", SIG_AC_REQUEST, K_BOOL, 0, 1},  {"rear_defrost", SIG_REAR_DEFROST, K_BOOL, 0, 1},
            {"steering", SIG_STEERING, K_X10, -600, 600},  {"airbag_fault", SIG_AIRBAG_FAULT, K_BOOL, 0, 1},
            {"ind_left", 0, K_SPECIAL, 0, 1},              {"ind_right", 0, K_SPECIAL, 0, 1},
            {"hazard", 0, K_SPECIAL, 0, 1},                {"key", 0, K_SPECIAL, 0, 2},
            {"engine", 0, K_SPECIAL, 0, 1},                {"gear", 0, K_SPECIAL, 0, 0},
        };
        constexpr uint8_t NCTL = sizeof(CONTROLS) / sizeof(CONTROLS[0]);
        const char* const* names()
        {
            static const char* n[NCTL];
            for (uint8_t i = 0; i < NCTL; ++i) n[i] = CONTROLS[i].name;
            return n;
        }
        bool parseNum(const char* s, double& v)
        {
            if (!s || !*s) return false;
            if (!strcmp(s, "on") || !strcmp(s, "true")) { v = 1; return true; }
            if (!strcmp(s, "off") || !strcmp(s, "false")) { v = 0; return true; }
            char* end = nullptr;
            v = strtod(s, &end);
            return end && *end == 0;
        }
    }

    const char* const* CarSim::controlNames(uint8_t& n)
    {
        n = NCTL;
        return names();
    }

    bool CarSim::setControl(const char* name, const char* value, uint32_t now)
    {
        const Control* c = nullptr;
        for (const Control& k : CONTROLS)
            if (!strcmp(k.name, name)) { c = &k; break; }
        if (!c || !value) return false;
        if (c->kind == K_SPECIAL && !strcmp(name, "gear")) {
            const char g = (char)toupper((unsigned char)value[0]);
            if (!value[0] || value[1] || !strchr("PRND", g)) return false;
            if (_mode != CarMode::Manual) setMode(CarMode::Manual, now);
            _gear = g;
            return true;
        }
        double v;
        if (!parseNum(value, v) || v < c->lo || v > c->hi) return false;
        if (_mode != CarMode::Manual) setMode(CarMode::Manual, now);
        const bool b = v != 0;
        switch (c->kind) {
            case K_BOOL:  _v[c->sig] = b; break;
            case K_INT:   _v[c->sig] = (int32_t)lround(v); break;
            case K_X10:   _v[c->sig] = (int32_t)lround(v * 10); break;
            case K_X100:  _v[c->sig] = (int32_t)lround(v * 100); break;
            case K_SPECIAL:
                if (!strcmp(name, "ind_left")) _indL = b;
                else if (!strcmp(name, "ind_right")) _indR = b;
                else if (!strcmp(name, "hazard")) _hazard = b;
                else if (!strcmp(name, "key")) {
                    _key = (uint8_t)lround(v);
                    if (_key < 2) _engine = false;
                } else if (!strcmp(name, "engine")) {
                    _engine = b && _key >= 2;
                    if (_engine && _v[SIG_RPM] < 600) _v[SIG_RPM] = 800;
                    if (!_engine) _v[SIG_RPM] = 0;
                    _v[SIG_BATT_V] = _engine ? 1410 : 1240;
                }
                break;
        }
        if (c->sig == SIG_FUEL_LEVEL) _v[SIG_FUEL_LEVEL_APV] = _v[SIG_FUEL_LEVEL];
        if (c->sig == SIG_ODO_CLUSTER) { _v[SIG_ODOMETER] = _v[SIG_ODO_CLUSTER]; _distKm = 0; }
        manual(now);
        return true;
    }

    size_t CarSim::json(char* out, size_t cap) const
    {
        size_t k = 0;
        auto put = [&](const char* fmt, auto... a) {
            if (k < cap) {
                const int n = snprintf(out + k, cap - k, fmt, a...);
                if (n > 0) k += (size_t)n;
            }
        };
        put("{\"mode\":\"%s\",\"checkinj\":%s,\"run\":%u,\"ctl\":{", carModeName(_mode), _checkInj ? "true" : "false",
            (unsigned)_run);
        for (uint8_t i = 0; i < NCTL; ++i) {
            const Control& c = CONTROLS[i];
            const int32_t v = _v[c.sig];
            const char* sep = i ? "," : "";
            switch (c.kind) {
                case K_BOOL:  put("%s\"%s\":%d", sep, c.name, v ? 1 : 0); break;
                case K_INT:   put("%s\"%s\":%ld", sep, c.name, (long)v); break;
                case K_X10:   put("%s\"%s\":%.1f", sep, c.name, v / 10.0); break;
                case K_X100:  put("%s\"%s\":%.2f", sep, c.name, v / 100.0); break;
                case K_SPECIAL: {
                    const char* n = c.name;
                    if (!strcmp(n, "gear")) put("%s\"gear\":\"%c\"", sep, _mode == CarMode::Manual ? _gear : (_v[SIG_NEUTRAL] ? 'N' : 'D'));
                    else if (!strcmp(n, "key")) put("%s\"key\":%u", sep, (unsigned)(_mode == CarMode::Manual ? _key : 2));
                    else if (!strcmp(n, "engine")) put("%s\"engine\":%d", sep, _run == 2 ? 1 : 0);
                    else if (!strcmp(n, "ind_left")) put("%s\"ind_left\":%d", sep, _mode == CarMode::Manual ? (int)_indL : (int)_v[SIG_IND_LEFT]);
                    else if (!strcmp(n, "ind_right")) put("%s\"ind_right\":%d", sep, _mode == CarMode::Manual ? (int)_indR : (int)_v[SIG_IND_RIGHT]);
                    else put("%s\"hazard\":%d", sep, _mode == CarMode::Manual ? (int)_hazard : 0);
                    break;
                }
            }
        }
        put("%s", "}}");
        return k < cap ? k : cap - 1;
    }

    void CarSim::tick(uint32_t now, Port& out)
    {
        if (_mode == CarMode::Drive) model(now);
        else if (_mode == CarMode::Manual) manual(now);
        else return;
        for (uint8_t i = 0; i < NSCHED; ++i) {
            if ((int32_t)(now - _due[i]) < 0) continue;
            _due[i] += SCHED[i].periodMs;
            if ((int32_t)(now - _due[i]) > 1000) _due[i] = now + SCHED[i].periodMs;   // a long stall: no burst
            Msg m;
            if (!encode(SCHED[i].id, m)) continue;
            if (out.send(m)) ++_sent;
            else ++_refused;
        }
    }
}
