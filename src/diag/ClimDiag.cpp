#include "ClimDiag.h"
#include "S3000.h"
#include <string.h>

namespace Diag
{
    bool allowed(const uint8_t* req, uint8_t n)
    {
        if (!req || n != 2) return false;
        const uint16_t r = (uint16_t)(req[0] << 8 | req[1]);
        switch (r) {
            case 0x2180: case 0x21C0: case 0x21C1: case 0x21C2: case 0x2190: case 0x21A0:
            case 0x10C0: case 0x3E01: case 0x1081:
                return true;
            default:
                return false;
        }
    }

    bool allowed(uint32_t reqId, const uint8_t* req, uint8_t n)
    {
        if (reqId == CLIM_REQ) return allowed(req, n);
        if (reqId == ENG_REQ) {
            if (!req) return false;
            if (n == 3) return req[0] == 0x17 && req[1] == 0xFF && req[2] == 0x00;
            return n == 2 && req[0] == 0x21 && S3k::find(req[1]) != nullptr;   // every read DDT lists
        }
        if (reqId != UCH_REQ || !req || n != 2) return false;
        const uint16_t r = (uint16_t)(req[0] << 8 | req[1]);
        return r == 0x10C0 || r == 0x2114 || r == 0x2115 || r == 0x1081;
    }

    bool Exchange::start(const uint8_t* req, uint8_t n, uint32_t nowMs)
    {
        if (_tp.status() == Status::Waiting) return false;
        if (!allowed(_reqId, req, n)) { _tp.refuse(); return false; }
        return _tp.start(_reqId, _respId, req, n, nowMs, REPLY_TIMEOUT_MS);
    }

    bool decode21C1(const uint8_t* r, uint8_t n, ClimValues& v)
    {
        // DDT byte k is r[k - 1].
        if (!r || n < 10 || r[0] != 0x61 || r[1] != 0xC1) return false;
        v.outsideC = (int16_t)(r[3] - 40);
        v.coolantC = (int16_t)(r[5] - 40);
        v.evapX10  = (int16_t)(r[7] * 5 - 400);
        v.cabinX10 = (int16_t)(r[8] * 5 - 400);
        v.sunWm2   = (uint16_t)(r[9] * 3);
        v.battX100 = n >= 12 ? (uint16_t)((r[11] * 78 + 5) / 10) : 0;
        return true;
    }

    bool decode2190(const uint8_t* r, uint8_t n, Clim2190& v)
    {
        if (!r || n < 5 || r[0] != 0x61 || r[1] != 0x90) return false;
        v.recirc = (uint8_t)(r[2] >> 5);
        v.setX10 = (uint16_t)(((r[2] & 0x1F) + 30) * 5);
        v.dist   = (uint8_t)(r[3] >> 4);
        v.blower = (uint8_t)(r[3] & 0x0F);
        v.ac     = (uint8_t)(r[4] & 0x0F);
        v.clear  = (uint8_t)((r[4] >> 4) & 1);
        return true;
    }

    bool decode2114(const uint8_t* r, uint8_t n, Indicators& v)
    {
        if (!r || n < 22 || r[0] != 0x61 || r[1] != 0x14) return false;
        v.b6 = r[5];
        v.b22 = r[21];
        v.rightOpen = v.b6 & 0x40;
        v.rightLamp = v.b6 & 0x80;
        v.leftOpen  = v.b6 & 0x08;
        v.leftLamp  = v.b6 & 0x10;
        v.rightOpenStored = v.b22 & 0x40;
        v.leftOpenStored  = v.b22 & 0x08;
        return true;
    }

    bool decode2115(const uint8_t* r, uint8_t n, uint16_t& left, uint16_t& right)
    {
        if (!r || n < 6 || r[0] != 0x61 || r[1] != 0x15) return false;
        left  = (uint16_t)(r[2] << 8 | r[3]);
        right = (uint16_t)(r[4] << 8 | r[5]);
        return true;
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
}
