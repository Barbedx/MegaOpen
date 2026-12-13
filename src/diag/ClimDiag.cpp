#include "ClimDiag.h"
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
            return n == 2 && req[0] == 0x21 && (req[1] == 0xA0 || req[1] == 0xA2 || req[1] == 0xA6);
        }
        if (reqId != UCH_REQ || !req || n != 2) return false;
        const uint16_t r = (uint16_t)(req[0] << 8 | req[1]);
        return r == 0x10C0 || r == 0x2114 || r == 0x2115 || r == 0x1081;
    }

    bool Exchange::start(const uint8_t* req, uint8_t n, uint32_t nowMs)
    {
        if (_st == Status::Waiting) return false;
        _nrc = 0;
        _have = _want = _seq = 0;
        if (!allowed(_reqId, req, n)) { done(Status::Refused); return false; }
        uint8_t f[8];
        f[0] = n;                       // single frame: PCI 0x0N
        memcpy(f + 1, req, n);
        _sid = req[0];
        if (!_send || !_send(_reqId, f, (uint8_t)(n + 1), _ctx)) { done(Status::SendFailed); return false; }
        _lastMs = nowMs;
        _limitMs = REPLY_TIMEOUT_MS;
        _st = Status::Waiting;
        return true;
    }

    void Exchange::onFrame(uint32_t id, const uint8_t* d, uint8_t len, uint32_t nowMs)
    {
        if (_st != Status::Waiting || id != _respId || !d || len < 1) return;
        const uint8_t pci = d[0] >> 4;
        if (pci == 0x0) {                                    // single frame
            const uint8_t n = d[0] & 0x0F;
            if (_want || n < 1 || n > 7 || n + 1 > len) { done(Status::Bad); return; }
            memcpy(_buf, d + 1, n);
            _have = _want = n;
        } else if (pci == 0x1) {                             // first frame
            if (_want || len < 8) { done(Status::Bad); return; }
            const uint16_t total = (uint16_t)(((d[0] & 0x0F) << 8) | d[1]);
            if (total < 8 || total > REPLY_MAX) { done(Status::Bad); return; }
            _want = (uint8_t)total;
            memcpy(_buf, d + 2, 6);
            _have = 6;
            _seq = 1;
            // Flow control, the only other frame out: send everything, no gap.
            static const uint8_t fc[3] = {0x30, 0x00, 0x00};
            if (!_send || !_send(_reqId, fc, sizeof(fc), _ctx)) { done(Status::SendFailed); return; }
        } else if (pci == 0x2) {                             // consecutive frame
            if (!_want || _have >= _want || (d[0] & 0x0F) != (_seq & 0x0F)) { done(Status::Bad); return; }
            ++_seq;
            uint8_t k = (uint8_t)(len - 1);
            if (k > _want - _have) k = (uint8_t)(_want - _have);
            memcpy(_buf + _have, d + 1, k);
            _have = (uint8_t)(_have + k);
        } else {
            return;                                          // 0x3: not ours to read
        }
        _lastMs = nowMs;
        if (_have < _want) return;

        if (_buf[0] == 0x7F) {
            if (_have >= 3 && _buf[1] == _sid) {
                // 78: response pending, the reply still comes; wait on.
                if (_buf[2] == 0x78) { _have = _want = 0; _limitMs = PENDING_TIMEOUT_MS; return; }
                _nrc = _buf[2];
                done(Status::Negative);
            } else {
                done(Status::Bad);
            }
        } else if (_buf[0] == (uint8_t)(_sid + 0x40)) {
            done(Status::Ok);
        } else {
            done(Status::Bad);
        }
    }

    void Exchange::tick(uint32_t nowMs)
    {
        if (_st == Status::Waiting && (uint32_t)(nowMs - _lastMs) >= _limitMs) done(Status::Timeout);
    }

    const char* Exchange::statusId(Status s)
    {
        switch (s) {
            case Status::Idle:       return "idle";
            case Status::Waiting:    return "waiting";
            case Status::Ok:         return "ok";
            case Status::Negative:   return "negative";
            case Status::Timeout:    return "timeout";
            case Status::Refused:    return "refused";
            case Status::SendFailed: return "send_failed";
            case Status::Bad:        return "bad";
        }
        return "?";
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

    bool decode21A0(const uint8_t* r, uint8_t n, Eng21A0& v)
    {
        if (!r || n < 14 || r[0] != 0x61 || r[1] != 0xA0) return false;
        v.battMv     = (uint16_t)((r[2] * 3215u + 50) / 100 + 8000);
        v.coolantX10 = (int16_t)(r[3] * 25 / 4 - 400);
        v.airX10     = (int16_t)(r[4] * 25 / 4 - 400);
        v.mapMbar    = (uint16_t)(((uint32_t)(r[5] << 8 | r[6]) * 578 + 5000) / 10000 + 103);
        v.rpm        = (uint16_t)(r[8] << 8 | r[9]);
        v.idleTarget = (uint16_t)(r[10] << 8 | r[11]);
        v.kmh        = r[13];
        return true;
    }

    bool decode21A2(const uint8_t* r, uint8_t n, Eng21A2& v)
    {
        if (!r || n < 14 || r[0] != 0x61 || r[1] != 0xA2) return false;
        auto p256 = [](uint8_t x) { return (uint16_t)((x * 1000u + 128) / 256); };
        v.thr1   = (uint16_t)((r[3] * 1000u + 256) / 512);
        v.thr2   = (uint16_t)((r[4] * 1000u + 256) / 512);
        v.pedal  = p256(r[11]);
        v.pedal1 = p256(r[12]);
        v.pedal2 = p256(r[13]);
        if (n >= 38) {
            v.thr    = (uint16_t)(((uint32_t)(r[32] << 8 | r[33]) * 1000u + 512) / 1024);
            v.thrSet = (uint16_t)(((uint32_t)(r[34] << 8 | r[35]) * 1000u + 512) / 1024);
            v.limp1  = p256(r[36]);
            v.limp2  = p256(r[37]);
        }
        return true;
    }

    bool decode21A6(const uint8_t* r, uint8_t n, Eng21A6& v)
    {
        if (!r || n < 8 || r[0] != 0x61 || r[1] != 0xA6) return false;
        v.misfire  = (uint8_t)(r[3] >> 4);
        v.degraded = r[7] & 0x10;
        v.milKm    = n >= 18 ? (uint16_t)(r[16] << 8 | r[17]) : 0;
        return true;
    }
}
