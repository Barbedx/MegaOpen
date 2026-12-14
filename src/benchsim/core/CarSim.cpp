#include "CarSim.h"
#include "../../vehicle/CanDecode.h"
#include <math.h>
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
        const double mlps = run == 2 ? (0.22 + rpm / 1000.0 * throttle / 100.0 * 1.6) : 0;
        _fuelMl += mlps * dt;
        _fuelCnt += mlps * dt * 1000.0 / 80.0;   // 0x551 b1: 80 mm3 a count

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
        _v[SIG_FUEL_COUNTER] = (int32_t)((uint64_t)_fuelCnt & 0xFF);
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

    void CarSim::tick(uint32_t now, Port& out)
    {
        if (_mode != CarMode::Drive) return;
        model(now);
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
