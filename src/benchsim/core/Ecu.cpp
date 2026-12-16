#include "Ecu.h"
#include "CarSim.h"
#include "S3000.h"
#include <math.h>
#include <stdlib.h>
#include <stdio.h>
#include <string.h>

namespace Bsim
{
    using namespace Vehicle;

    const char* ecuModeName(EcuMode m)
    {
        switch (m) {
            case EcuMode::Pending:  return "pending";
            case EcuMode::Timeout:  return "timeout";
            case EcuMode::Negative: return "negative";
            default:                return "ok";
        }
    }

    bool ecuModeByName(const char* s, EcuMode& out)
    {
        static const EcuMode ALL[] = {EcuMode::Ok, EcuMode::Pending, EcuMode::Timeout, EcuMode::Negative};
        for (EcuMode m : ALL)
            if (!strcmp(s, ecuModeName(m))) { out = m; return true; }
        return false;
    }

    // ---- transport ------------------------------------------------------------------

    IsoTpServer::In IsoTpServer::onFrame(const Msg& m, uint32_t now)
    {
        if (!takes(m.id) || m.len < 1) return In::None;
        const uint8_t pci = m.d[0] >> 4;
        if (m.id != _rx && pci != 0) return In::None;   // functional: single frames only
        if (pci == 0) {
            const uint8_t n = m.d[0] & 0x0F;
            if (n < 1 || n > 7 || n + 1 > m.len) return In::Bad;
            if (_st != St::Idle) { ++aborted; _st = St::Idle; }
            memcpy(_req, m.d + 1, n);
            _reqLen = n;
            return In::Request;
        }
        if (pci == 3) {
            if (_st != St::WaitFc || m.len < 3) return In::Bad;
            ++fcSeen;
            memcpy(lastFc, m.d, 3);
            switch (m.d[0] & 0x0F) {
                case 0: {
                    _bs = m.d[1];
                    _bsLeft = _bs;
                    const uint8_t st = m.d[2];
                    _stMin = st <= 0x7F ? st : (st >= 0xF1 && st <= 0xF9 ? 1 : 0x7F);
                    _st = St::Sending;
                    _nextCf = now;
                    return In::FlowControl;
                }
                case 1:
                    _deadline = now + FC_TIMEOUT_MS;   // wait: hold on
                    return In::FlowControl;
                default:
                    ++aborted;
                    _st = St::Idle;                    // overflow / abort
                    return In::FlowControl;
            }
        }
        return In::Bad;   // a multi-frame request, or a stray consecutive frame
    }

    bool IsoTpServer::send(const uint8_t* p, uint16_t n, uint32_t now, Port& out)
    {
        if (n == 0 || n > sizeof(_buf) || n > 0xFFF) return false;
        if (_st != St::Idle) ++aborted;
        memcpy(_buf, p, n);
        _n = n;
        Msg m;
        m.id = _tx;
        m.len = 8;
        if (n <= 7) {
            m.d[0] = (uint8_t)n;
            memcpy(m.d + 1, p, n);
            if (!out.send(m)) ++sendFails;
            _st = St::Idle;
            return true;
        }
        m.d[0] = (uint8_t)(0x10 | (n >> 8));
        m.d[1] = (uint8_t)n;
        memcpy(m.d + 2, p, 6);
        if (!out.send(m)) ++sendFails;
        _pos = 6;
        _seq = 1;
        _st = St::WaitFc;
        _deadline = now + FC_TIMEOUT_MS;
        return true;
    }

    void IsoTpServer::sendCf(uint32_t now, Port& out)
    {
        Msg m;
        m.id = _tx;
        m.len = 8;
        m.d[0] = (uint8_t)(0x20 | (_seq & 0x0F));
        const uint16_t k = (uint16_t)(_n - _pos < 7 ? _n - _pos : 7);
        memcpy(m.d + 1, _buf + _pos, k);
        if (!out.send(m)) { ++sendFails; _nextCf = now + 1; return; }   // again on the next tick
        ++cfSent;
        _pos += k;
        ++_seq;
        if (_pos >= _n) { _st = St::Idle; return; }
        if (_bs && --_bsLeft == 0) {
            _st = St::WaitFc;
            _deadline = now + FC_TIMEOUT_MS;
            return;
        }
        _nextCf = now + _stMin;
    }

    bool IsoTpServer::tick(uint32_t now, Port& out)
    {
        if (_st == St::WaitFc) {
            if ((int32_t)(now - _deadline) >= 0) {
                ++fcTimeouts;
                _st = St::Idle;
                return true;
            }
            return false;
        }
        // STmin 0: the whole block at once; else one frame per STmin.
        for (int guard = 0; _st == St::Sending && guard < 64; ++guard) {
            if ((int32_t)(now - _nextCf) < 0) break;
            const uint16_t before = _pos;
            sendCf(now, out);
            if (_pos == before || _stMin) break;
        }
        return false;
    }

    // ---- the ECUs -------------------------------------------------------------------

    namespace
    {
        // A DDT field (S3000.h's convention) set to a physical value.
        void putField(uint8_t* r, uint16_t n, const S3k::Field& f, double x)
        {
            const int start = f.byte - 1;
            const int nbytes = (f.bit + f.bits - 1) / 8 + 1;
            if (f.byte < 1 || start + nbytes > n) return;
            if (f.flags & S3k::F_ASCII) {
                for (int i = 0; i < f.bits / 8; ++i) r[start + i] = (uint8_t)('0' + i % 10);
                return;
            }
            if ((f.flags & S3k::F_HEX) || nbytes > 5) return;
            double rawd = x;
            if (f.flags & S3k::F_SCALED) rawd = (x * (f.div ? f.div : 1.0f) - f.offset) / (f.step ? f.step : 1.0f);
            int64_t raw = llround(rawd);
            const uint64_t mask = f.bits >= 64 ? ~0ull : ((1ull << f.bits) - 1);
            if (f.flags & S3k::F_SIGNED) raw = (int64_t)((uint64_t)raw & mask);
            else if (raw < 0) raw = 0;
            else if ((uint64_t)raw > mask) raw = (int64_t)mask;
            const int shift = nbytes * 8 - f.bit - f.bits;
            uint64_t w = 0;
            for (int i = 0; i < nbytes; ++i) w = w << 8 | r[start + i];
            w &= ~(mask << shift);
            w |= ((uint64_t)raw & mask) << shift;
            for (int i = 0; i < nbytes; ++i) r[start + i] = (uint8_t)(w >> (8 * (nbytes - 1 - i)));
        }

        bool has(const char* s, const char* part) { return strstr(s, part) != nullptr; }

        // J1979 (EOBD) from the engine ECU: the reply, 0 for none (an unsupported
        // PID is not answered, physical or functional, as ISO 15765-4 asks).
        uint16_t obd(const uint8_t* q, uint8_t n, const CarSim& car, uint8_t* r, uint16_t cap)
        {
            using namespace Vehicle;
            const uint8_t sid = q[0];
            uint16_t k = 0;
            r[k++] = (uint8_t)(sid + 0x40);
            if (sid == 0x03 || sid == 0x07) {
                // Stored (03) and pending (07): Check Injection's P0300, P0301.
                if (!car.checkInj()) { r[k++] = 0; return k; }
                const uint8_t d[] = {2, 0x03, 0x00, 0x03, 0x01};
                memcpy(r + k, d, sizeof(d));
                return (uint16_t)(k + sizeof(d));
            }
            if (sid == 0x09) {
                if (n < 2) return 0;
                if (q[1] == 0x00) { const uint8_t d[] = {0x00, 0x40, 0x00, 0x00, 0x00}; memcpy(r + k, d, 5); return 6; }   // PID 02
                if (q[1] != 0x02) return 0;
                r[k++] = 0x02;
                r[k++] = 1;                                    // one data item
                memcpy(r + k, Ecu::VIN, 17);
                return (uint16_t)(k + 17);
            }
            // Mode 01: up to six PIDs a request, each answered in turn.
            const uint16_t head = k;
            for (uint8_t i = 1; i < n && i <= 6 && k + 5 <= cap; ++i) {
                const uint8_t pid = q[i];
                const int32_t rpm = car.sig(SIG_RPM), kmh = car.sig(SIG_SPEED) / 100;
                switch (pid) {
                    case 0x00: {   // 01 05 0C 0D 0F 11 1C
                        r[k++] = pid; r[k++] = 0x88; r[k++] = 0x1A; r[k++] = 0x80; r[k++] = 0x10;
                        break;
                    }
                    case 0x01:     // MIL and the stored count; spark ignition, misfire / fuel / components supported
                        r[k++] = pid;
                        r[k++] = car.checkInj() ? 0x82 : 0x00;
                        r[k++] = 0x07; r[k++] = 0x65; r[k++] = 0x00;
                        break;
                    case 0x05: r[k++] = pid; r[k++] = (uint8_t)(car.sig(SIG_ENG_TEMP) + 40); break;
                    case 0x0C: {
                        const uint32_t v = (uint32_t)(rpm < 0 ? 0 : rpm) * 4;
                        r[k++] = pid; r[k++] = (uint8_t)(v >> 8); r[k++] = (uint8_t)v;
                        break;
                    }
                    case 0x0D: r[k++] = pid; r[k++] = (uint8_t)(kmh < 0 ? 0 : kmh > 255 ? 255 : kmh); break;
                    case 0x0F: r[k++] = pid; r[k++] = (uint8_t)(car.sig(SIG_INTAKE_TEMP) + 40); break;
                    case 0x11: r[k++] = pid; r[k++] = (uint8_t)lround(car.sig(SIG_THROTTLE) / 10.0 * 255 / 100); break;
                    case 0x1C: r[k++] = pid; r[k++] = 0x06; break;   // EOBD (Europe)
                    default: break;                                    // not supported: left out
                }
            }
            return k == head ? 0 : k;
        }

        uint16_t engRead(const S3k::Req& q, const CarSim& car, uint8_t* r, uint16_t cap)
        {
            const uint16_t n = q.minBytes < cap ? q.minBytes : cap;
            memset(r, 0, n);
            r[0] = 0x61;
            r[1] = q.pid;
            const double rpm = car.sig(SIG_RPM), cool = car.sig(SIG_ENG_TEMP);
            const double batt = car.sig(SIG_BATT_V) / 100.0, kmh = car.sig(SIG_SPEED) / 100.0;
            for (uint16_t i = 0; i < q.count; ++i) {
                const S3k::Field& f = S3k::field(q.first + i);
                const char* nm = S3k::str(f.name);
                double x;
                if (has(nm, "Regime moteur")) x = rpm;
                else if (has(nm, "Regime consigne")) x = 800;
                else if (has(nm, "Temperature eau")) x = cool;
                else if (has(nm, "Temperature")) x = 25;
                else if (has(nm, "Tension batterie")) x = batt;
                else if (has(nm, "Vitesse vehicule")) x = kmh;
                else if (f.flags & S3k::F_ASCII) x = 0;
                else continue;   // left at raw 0
                putField(r, n, f, x);
            }
            return n;
        }
    }

    size_t Ecu::climJson(char* out, size_t cap) const
    {
        static const char* const AC[] = {"auto", "off", "on"};
        static const char* const RC[] = {"auto", "on", "off"};   // recirc 1 = recycle (on), 2 = outside (off)
        const ClimPanel& c = climPanel;
        const unsigned cab = (unsigned)(c.cabinX10 < 0 ? -c.cabinX10 : c.cabinX10);
        const int n = snprintf(out, cap,
                               "{\"set\":%u.%u,\"blower\":%u,\"cabin\":%s%u.%u,\"ac\":\"%s\",\"recirc\":\"%s\",\"dist\":%u,\"clear\":%u}",
                               (unsigned)(c.setX10 / 10), (unsigned)(c.setX10 % 10), (unsigned)c.blower,
                               c.cabinX10 < 0 ? "-" : "", (unsigned)(cab / 10), (unsigned)(cab % 10),
                               c.ac < 3 ? AC[c.ac] : "?", c.recirc < 3 ? RC[c.recirc] : "?", (unsigned)c.dist, (unsigned)c.clear);
        return n > 0 ? (size_t)n : 0;
    }

    bool Ecu::setClim(const char* f, const char* v)
    {
        if (!f || !v) return false;
        char* end = nullptr;
        const double x = strtod(v, &end);
        const bool num = end && end != v && *end == 0;
        ClimPanel& c = climPanel;
        if (!strcmp(f, "set") && num && x >= 15 && x <= 30.5) { c.setX10 = (uint16_t)(lround(x * 2) * 5); return true; }
        if (!strcmp(f, "cabin") && num && x >= -40 && x <= 80) { c.cabinX10 = (int16_t)(lround(x * 2) * 5); return true; }
        if (!strcmp(f, "blower") && num && x >= 0 && x <= 9) { c.blower = (uint8_t)x; return true; }
        if (!strcmp(f, "dist") && num && x >= 0 && x <= 5) { c.dist = (uint8_t)x; return true; }
        if (!strcmp(f, "clear") && num && (x == 0 || x == 1)) { c.clear = (uint8_t)x; return true; }
        if (!strcmp(f, "ac") || !strcmp(f, "recirc")) {
            // ac: auto / off / on; recirc: auto / on (recycle) / off (outside air)
            const uint8_t k = !strcmp(v, "auto") ? 0 : !strcmp(v, "off") ? (f[0] == 'a' ? 1 : 2) : !strcmp(v, "on") ? (f[0] == 'a' ? 2 : 1) : 0xFF;
            if (k == 0xFF) return false;
            (f[0] == 'a' ? c.ac : c.recirc) = k;
            return true;
        }
        return false;
    }

    const char* Ecu::name() const
    {
        switch (_kind) {
            case Kind::Clim: return "clim";
            case Kind::Uch:  return "uch";
            default:         return "eng";
        }
    }

    uint16_t Ecu::answer(const uint8_t* q, uint8_t n, const CarSim& car, uint32_t now, uint8_t* r, uint16_t cap)
    {
        auto neg = [&](uint8_t nrc) -> uint16_t { r[0] = 0x7F; r[1] = q[0]; r[2] = nrc; return 3; };
        if (n < 1 || cap < 32) return 0;
        const uint8_t sid = q[0];

        if (sid == 0x10 && n >= 2 && (q[1] == 0xC0 || q[1] == 0x81)) {
            _session = q[1] == 0xC0;
            _sessionAt = now;
            r[0] = 0x50; r[1] = q[1];
            return 2;
        }
        if (_kind != Kind::Uch && sid == 0x3E) { _sessionAt = now; r[0] = 0x7E; return 1; }

        if (_kind == Kind::Eng) {
            if (sid == 0x01 || sid == 0x03 || sid == 0x07 || sid == 0x09) return obd(q, n, car, r, cap);
            // As the car's S3000 (mo-4580, boot 2155): its own reads only in
            // the 10 C0 session, `7F xx 80` in the default one.
            if ((sid == 0x17 || sid == 0x21) && !_session) return neg(0x80);
            if (sid == 0x17 && n >= 3 && q[1] == 0xFF && q[2] == 0x00) {
                r[0] = 0x57;
                if (!car.checkInj()) { r[1] = 0; return 2; }
                // Check Injection: misfire, degraded mode (P0300) and cylinder 1 (P0301), present and stored.
                const uint8_t d[] = {0x57, 0x02, 0x03, 0x00, 0x60, 0x03, 0x01, 0x60};
                memcpy(r, d, sizeof(d));
                return sizeof(d);
            }
            if (sid == 0x21 && n >= 2) {
                const S3k::Req* rq = S3k::find(q[1]);
                if (!rq) return neg(0x12);
                return engRead(*rq, car, r, cap);
            }
            return neg(0x11);
        }

        if (sid != 0x21 || n < 2) return neg(0x11);
        const uint8_t pid = q[1];
        memset(r, 0, cap);
        r[0] = 0x61;
        r[1] = pid;

        if (_kind == Kind::Uch) {
            if (pid == 0x14) {
                uint8_t b = 0;
                if (_uchFaults & 1) b |= 0x08;   // left open / short to earth (DF013)
                if (_uchFaults & 2) b |= 0x40;   // right (DF012)
                r[5] = b;
                r[21] = b;                        // and stored
                return 26;
            }
            if (pid == 0x15) {
                const uint16_t left = (_uchFaults & 1) ? 0 : 0x01F4, right = (_uchFaults & 2) ? 0 : 0x01F4;
                r[2] = (uint8_t)(left >> 8); r[3] = (uint8_t)left;
                r[4] = (uint8_t)(right >> 8); r[5] = (uint8_t)right;
                return 12;
            }
            return neg(0x12);
        }

        // Climate.
        switch (pid) {
            case 0xC1: {
                const int out = car.sig(SIG_OUT_TEMP), cool = car.sig(SIG_ENG_TEMP);
                r[3] = (uint8_t)(out + 40);
                r[5] = (uint8_t)(cool + 40);
                r[7] = (uint8_t)((4 + 40) * 2);           // evaporator 4.0 C
                r[8] = (uint8_t)((climPanel.cabinX10 + 400) / 5);   // cabin, 0.5 C
                r[9] = 100;                               // sun 300 W/m2
                r[11] = (uint8_t)lround(car.sig(SIG_BATT_V) / 100.0 / 0.078);
                return 18;
            }
            case 0x90:
                if (!_session) return neg(0x80);          // as the car's: only in the 10 C0 session
                {
                    const ClimPanel& c = climPanel;
                    r[2] = (uint8_t)((c.recirc & 7) << 5 | ((c.setX10 / 5 - 30) & 0x1F));
                    r[3] = (uint8_t)((c.dist & 0x0F) << 4 | (c.blower & 0x0F));
                    r[4] = (uint8_t)((c.clear & 1) << 4 | (c.ac & 0x0F));
                }
                return 8;
            case 0x80: {
                static const char ID[] = "BENCHSIM CLIM";
                memcpy(r + 2, ID, sizeof(ID) - 1);
                return 22;
            }
            case 0xC0: case 0xC2: case 0xA0:
                return 20;
            default:
                return neg(0x12);
        }
    }

    void Ecu::reply(const uint8_t* r, uint16_t n, uint32_t now, Port& out, Log& log)
    {
        if (!n) return;
        char h[80];
        hex(r, n, h, sizeof(h));
        if (r[0] == 0x7F) { ++negatives; sayf(log, "NEG %s %s", name(), h); }
        else { ++replies; sayf(log, "RSP %s %s (%u B)", name(), h, (unsigned)n); }
        _tp.send(r, n, now, out);
    }

    bool Ecu::onFrame(const Msg& m, uint32_t now, const CarSim& car, Port& out, Log& log)
    {
        if (!_tp.takes(m.id)) return false;
        const IsoTpServer::In in = _tp.onFrame(m, now);
        if (in == IsoTpServer::In::FlowControl) {
            sayf(log, "FC %s %02X %02X %02X", name(), _tp.lastFc[0], _tp.lastFc[1], _tp.lastFc[2]);
            return true;
        }
        if (in == IsoTpServer::In::Bad) {
            char h[40];
            hex(m.d, m.len, h, sizeof(h));
            sayf(log, "ISOTP %s unexpected %s", name(), h);
            return true;
        }
        if (in != IsoTpServer::In::Request) return true;
        ++requests;
        const uint8_t* q = _tp.req();
        const uint8_t n = _tp.reqLen();
        char h[40];
        hex(q, n, h, sizeof(h));
        sayf(log, "REQ %s %s", name(), h);
        switch (_mode) {
            case EcuMode::Timeout:
                ++silent;
                sayf(log, "SILENT %s %s", name(), h);
                return true;
            case EcuMode::Negative: {
                const uint8_t r[3] = {0x7F, q[0], 0x22};
                reply(r, 3, now, out, log);
                return true;
            }
            case EcuMode::Pending: {
                const uint8_t r[3] = {0x7F, q[0], 0x78};
                ++pendings;
                sayf(log, "PENDING %s 7F %02X 78", name(), q[0]);
                _tp.send(r, 3, now, out);
                memcpy(_heldReq, q, n);
                _heldLen = n;
                _held = true;
                _heldAt = now;
                return true;
            }
            default: {
                uint8_t r[256];
                const uint16_t k = answer(q, n, car, now, r, sizeof(r));
                reply(r, k, now, out, log);
                return true;
            }
        }
    }

    void Ecu::tick(uint32_t now, const CarSim& car, Port& out, Log& log)
    {
        if (_tp.tick(now, out)) sayf(log, "ISOTP %s no flow control in %u ms, reply dropped", name(),
                                     (unsigned)IsoTpServer::FC_TIMEOUT_MS);
        if (_session && now - _sessionAt > SESSION_MS) {
            _session = false;
            sayf(log, "SESSION %s back to default (no request for %u ms)", name(), (unsigned)SESSION_MS);
        }
        if (_held && now - _heldAt >= PENDING_MS) {
            _held = false;
            uint8_t r[256];
            const uint16_t k = answer(_heldReq, _heldLen, car, now, r, sizeof(r));
            reply(r, k, now, out, log);
        }
    }
}
