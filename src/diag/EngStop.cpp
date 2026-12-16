#include "EngStop.h"
#include <string.h>

namespace Diag
{
    bool allowed(uint32_t reqId, const uint8_t* req, uint8_t n)
    {
        if (reqId != ENG_REQ || !req) return false;
        if (n == 2) return req[0] == 0x10 && req[1] == 0xC0;
        return n == 3 && req[0] == 0x17 && req[1] == 0xFF && req[2] == 0x00;
    }

    namespace Eng
    {
        const uint8_t* stepRequest(uint8_t step, uint8_t& n)
        {
            static const uint8_t OPEN[] = {0x10, 0xC0};
            static const uint8_t CODES[] = {0x17, 0xFF, 0x00};
            switch (step) {
                case 0: n = sizeof(OPEN); return OPEN;
                case 1: n = sizeof(CODES); return CODES;
                default: n = 0; return nullptr;
            }
        }

        bool isCodes(uint8_t step, bool readSent, bool ok, const uint8_t* r, uint16_t n)
        {
            return step + 1 == STEPS && readSent && ok && r && n >= 2 && r[0] == 0x57;
        }

        const uint8_t* Steps::next(uint8_t& n)
        {
            n = 0;
            if (_over || _step + 1 >= STEPS) { _over = true; return nullptr; }
            return stepRequest(++_step, n);
        }

        void Steps::queued(bool ok)
        {
            if (_step + 1 == STEPS) _readSent = ok;
            if (!ok) _over = true;
        }
    }

    bool decodeEngDtc(const uint8_t* r, uint8_t n, EngDtc* out, uint8_t cap, uint8_t& count)
    {
        count = 0;
        if (!r || n < 2 || r[0] != 0x57) return false;
        const uint8_t want = r[1];
        for (uint8_t i = 0; i < want && 2 + 3 * i + 2 < n && count < cap; ++i) {
            const uint8_t* p = r + 2 + 3 * i;
            out[count].code = (uint16_t)(p[0] << 8 | p[1]);
            out[count].status = p[2];
            ++count;
        }
        return n >= 2 + 3 * want;
    }

    const char* engDtcName(uint16_t code)
    {
        // DDT S3000_A791_Can_1_X84, data "FirstDTC", the names shortened.
        struct N { uint16_t c; const char* s; };
        static const N T[] = {
            {0x0010, "camshaft phaser (VVT)"}, {0x0105, "manifold pressure"}, {0x0110, "air temperature"},
            {0x0115, "coolant temperature"}, {0x0120, "throttle sensor 1"}, {0x0128, "thermostat"},
            {0x0130, "upstream O2 sensor"}, {0x0135, "upstream O2 heater"}, {0x0136, "downstream O2 sensor"},
            {0x0141, "downstream O2 heater"}, {0x0170, "fuel supply circuit"}, {0x0195, "oil temperature"},
            {0x0201, "injector 1"}, {0x0202, "injector 2"}, {0x0203, "injector 3"}, {0x0204, "injector 4"},
            {0x0220, "throttle sensor 2"}, {0x0225, "pedal sensor 1"}, {0x0235, "boost pressure"},
            {0x0243, "wastegate"}, {0x0300, "misfire, degraded mode"}, {0x0301, "misfire cyl 1"},
            {0x0302, "misfire cyl 2"}, {0x0303, "misfire cyl 3"}, {0x0304, "misfire cyl 4"},
            {0x0313, "misfire, low fuel"}, {0x0315, "crank target learning"}, {0x0325, "knock sensor"},
            {0x0335, "crankshaft (tooth) sensor"}, {0x0340, "intake camshaft sensor"}, {0x0351, "ignition coil 1"},
            {0x0352, "ignition coil 2"}, {0x0353, "ignition coil 3"}, {0x0354, "ignition coil 4"},
            {0x0418, "secondary air"}, {0x0420, "catalyst"}, {0x0443, "canister purge"}, {0x0460, "low fuel"},
            {0x0500, "vehicle speed"}, {0x0530, "A/C pressure"}, {0x0560, "battery voltage"},
            {0x0571, "cruise brake 2"}, {0x0575, "cruise switches"}, {0x0585, "cruise switch coherence"},
            {0x0606, "ECU internal"}, {0x0627, "fuel pump relay"}, {0x0633, "immobiliser lock"},
            {0x0638, "throttle actuator control"}, {0x0641, "sensor supply 1"}, {0x0651, "sensor supply 2"},
            {0x0685, "actuator relay"}, {0x0703, "cruise brake 1"}, {0x0830, "clutch pedal circuit"},
            {0x1170, "LPG supply circuit"}, {0x1300, "misfire on LPG"}, {0x1301, "misfire cyl 1 LPG"},
            {0x1302, "misfire cyl 2 LPG"}, {0x1303, "misfire cyl 3 LPG"}, {0x1304, "misfire cyl 4 LPG"},
            {0x1460, "low LPG"}, {0x1604, "PTC heater"}, {0x1605, "oil vapour PTC relay"},
            {0x2101, "throttle motor control"}, {0x2120, "pedal sensor 2"}, {0x2502, "alternator"},
            {0x2600, "water pump relay"}, {0xC101, "gearbox CAN link"}, {0xC115, "LPG ECU CAN link"},
            {0xC121, "brake contact from UCH"}, {0xC122, "ESP CAN link"}, {0xC155, "cluster CAN link"},
        };
        for (const N& e : T) if (e.c == code) return e.s;
        return "";
    }

    namespace Eng
    {
        const char* eventName(Event e)
        {
            switch (e) {
                case Event::Flag181: return "flag 181";
                case Event::Flag551: return "flag 551";
                default:             return "";
            }
        }

        void Trigger::rise(Event e, Change& c)
        {
            if (_pend != Event::None) return;            // the first rise is the one read
            if (_reads >= MAX) { c.dropped = true; return; }
            _pend = e;
            _retries = 0;                                // a new rise: its first retry is a quick one again
        }

        // A read still waiting out GAP_MS whose flag goes off is dropped: the
        // fault's moment is over, and a late `57 00` would only take a blackbox
        // slot and the next GAP_MS (the bench, 2026-12-15: Check Injection
        // raised both flags; 0x181 was read at once, 0x551's read came 60 s
        // later with both flags long off, and the next real rise waited for it).
        bool Trigger::retry(Event e)
        {
            if (_pend != Event::None || _reads >= MAX) return false;
            const bool up = e == Event::Flag551 ? _f551 : e == Event::Flag181 ? _f181 : false;
            if (!up) return false;
            _pend = e;
            _gap = _retries++ ? GAP_MS : RETRY_MS;
            return true;
        }

        void Trigger::fell(Event e, Change& c)
        {
            if (_pend != e) return;
            _pend = Event::None;
            c.gone = true;
        }

        const char* milName(uint8_t mil)
        {
            switch (mil) {
                case MIL_OFF: return "off";
                case MIL_ON: return "on";
                case MIL_BLINK: return "blinking";
                case MIL_TEST: return "lamp test";
                default: return "?";
            }
        }

        Trigger::Change Trigger::frame(uint32_t id, const uint8_t* d, uint8_t len, uint32_t nowMs)
        {
            Change c;
            if (id == 0x181 && len >= 6) {
                _rpm = (uint16_t)((d[0] << 8 | d[1]) / 8);
                // Running: 0x551 says so, or (not seen yet) the rpm does.
                const bool running = _run == RUN_RUNNING || (_run == RUN_UNKNOWN && _rpm >= 400);
                const bool fl = (d[5] & 0x80) != 0;
                if (fl != _f181) {
                    _f181 = fl;
                    if (fl) { c.rose181 = true; if (running) rise(Event::Flag181, c); }
                    else { c.fell181 = true; fell(Event::Flag181, c); }
                }
            } else if (id == 0x551 && len >= 6) {
                const uint8_t run = d[5] & 3;
                if (!_any) { _any = true; c.first = true; }
                else if (run != _run) { c.run = true; c.from = _run; }
                c.to = run;
                _run = run;
                _b3 = d[3];
                _coolant = (int16_t)(d[0] - 40);
                const uint8_t mil = (uint8_t)((d[3] >> 5) & 3);
                if (mil != _mil) {
                    if (_mil != MIL_UNKNOWN) { c.mil = true; c.milFrom = _mil; c.milTo = mil; }
                    if (mil == MIL_BLINK) { ++_blinks; _blinkFrom = nowMs; }
                    else if (_mil == MIL_BLINK) _blinkMs += nowMs - _blinkFrom;
                    _mil = mil;
                }
                const bool fl = run == RUN_RUNNING && (d[3] & 0x04);
                if (fl != _f551) {
                    _f551 = fl;
                    if (fl) { c.rose551 = true; rise(Event::Flag551, c); }
                    else { c.fell551 = true; fell(Event::Flag551, c); }
                }
            }
            return c;
        }

        Event Trigger::due(uint32_t nowMs) const
        {
            if (_pend == Event::None) return Event::None;
            if (_reads && (uint32_t)(nowMs - _lastAt) < _gap) return Event::None;
            return _pend;
        }

        void Trigger::taken(uint32_t nowMs)
        {
            _pend = Event::None;
            _lastAt = nowMs;
            _gap = GAP_MS;
            ++_reads;
        }
    }
}
