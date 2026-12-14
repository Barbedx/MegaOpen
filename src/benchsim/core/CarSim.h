#pragma once
#include "Bench.h"
#include "../../vehicle/Signals.h"

// The car's broadcast on CAN A. The frames are built FROM MegaOpen's own
// decode table (src/vehicle/decode_defaults.inc): each row is inverted, so a
// signal set here reads back as the same value on the board under test, and a
// row added there is emulated here with no change. The few bits MegaOpen
// reads outside the table (CarDiag's engine watch: 0x181 b5 bit7, 0x551 b3
// bit2 and b5 bits 0-1) are added by hand in encode().
namespace Bsim
{
    // Drive: the 90 s loop sets every value. Manual: the values stay as set
    // (setControl, the page's car panel); the broadcast goes on. Setting a
    // control while driving switches to Manual from where the loop was.
    enum class CarMode : uint8_t { Silent, Drive, Replay, Manual };
    const char* carModeName(CarMode m);

    class CarSim {
    public:
        // The ids sent in Drive, with their periods (ms): close to the car's.
        struct Sched { uint16_t id; uint16_t periodMs; };
        static const Sched* schedule(uint8_t& n);

        void     setMode(CarMode m, uint32_t nowMs);
        CarMode  mode() const { return _mode; }
        void     setCheckInj(bool on) { _checkInj = on; }
        bool     checkInj() const { return _checkInj; }

        // Advances the drive cycle to nowMs and sends every frame now due.
        void     tick(uint32_t nowMs, Port& out);

        // The model's value of a signal, in MegaOpen's units (Signals.h).
        int32_t  sig(uint8_t s) const { return s < Vehicle::SIG_COUNT ? _v[s] : 0; }
        void     set(uint8_t s, int32_t v) { if (s < Vehicle::SIG_COUNT) _v[s] = v; }
        uint8_t  runState() const { return _run; }   // 0x551 b5: 0 off, 3 cranking, 2 running, 1 stopping
        uint32_t phaseMs() const { return _phase; }  // where in the 90 s drive cycle

        // A named control (docs/design/benchsim.md, the page's car panel):
        // speed km/h, rpm, door_fl..boot, lights, ind_left/right, hazard,
        // key 0/1/2, engine 0/1, gear P/R/N/D, temperatures C, fuel l, batt V,
        // odo km ... false: no such control or a bad value.
        bool     setControl(const char* name, const char* value, uint32_t nowMs);
        // {"mode":..,"checkinj":..,"ctl":{name: value, ...}} into out.
        size_t   json(char* out, size_t cap) const;
        static const char* const* controlNames(uint8_t& n);

        // The frame for one id from the current values; false: no row has that id.
        bool     encode(uint32_t id, Msg& m) const;

        uint32_t sent() const { return _sent; }
        uint32_t refused() const { return _refused; }

        // The model at a time: public so the tests can step it without sending.
        void     model(uint32_t nowMs);

    private:
        CarMode  _mode = CarMode::Silent;
        bool     _checkInj = false;
        uint32_t _t0 = 0, _last = 0, _phase = 0, _cycles = 0;
        uint8_t  _run = 0;
        // Manual mode's own state; the drive loop's is in _v.
        bool     _indL = false, _indR = false, _hazard = false, _engine = true;
        uint8_t  _key = 2;
        char     _gear = 'N';
        void     manual(uint32_t nowMs);
        void     consume(double dt, double rpm, double throttlePct);
        double   _distKm = 0, _fuelMl = 0, _fuelCnt = 0;
        int32_t  _v[Vehicle::SIG_COUNT] = {};
        uint32_t _due[24] = {};
        uint32_t _sent = 0, _refused = 0;
    };
}
