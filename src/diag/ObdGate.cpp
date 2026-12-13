#include "ObdGate.h"
#include <string.h>

namespace Diag
{
    namespace Obd
    {
        namespace
        {
            // Mégane II (X84), DDT send_id / recv_id (../ddt-db/x84): ABS/ESP,
            // DAE (steering), cluster, climate, UCH, UCT (the CC's roof; the
            // car's DDT4all scan, pyren addr 1C), UPC, ESCL, airbag, FPA,
            // injection, gearbox, LPG.
            struct Pair { uint16_t tx, rx; };
            const Pair PAIRS[] = {
                {0x740, 0x760}, {0x742, 0x762}, {0x743, 0x763}, {0x744, 0x764},
                {0x745, 0x765}, {0x74B, 0x76B}, {0x74D, 0x76D}, {0x751, 0x771},
                {0x752, 0x772}, {0x755, 0x775}, {0x7E0, 0x7E8}, {0x7E1, 0x7E9},
                {0x7E2, 0x7EA},
            };
            constexpr size_t PAIRS_N = sizeof(PAIRS) / sizeof(PAIRS[0]);
        }

        uint32_t replyId(uint32_t tx)
        {
            if (tx == FUNCTIONAL) return 0x7E8;
            for (const Pair& p : PAIRS) if (p.tx == tx) return p.rx;
            return 0;
        }

        size_t   pairCount() { return PAIRS_N; }
        uint32_t pairTx(size_t i) { return i < PAIRS_N ? PAIRS[i].tx : 0; }

        Tier tierOf(const uint8_t* req, uint16_t n)
        {
            if (!req || n == 0) return Tier::Never;
            switch (req[0]) {
                // OBD-II modes (physical), KWP / UDS reads, tester present.
                case 0x01: case 0x02: case 0x03: case 0x05: case 0x06: case 0x07: case 0x09: case 0x0A:
                case 0x12: case 0x17: case 0x18: case 0x19: case 0x1A: case 0x21: case 0x22:
                case 0x3E:
                    return Tier::Read;
                case 0x10:   // sessions: the default and the extended ones only
                    if (n < 2) return Tier::Never;
                    switch (req[1]) {
                        case 0xC0: case 0x81: case 0x01: case 0x03: return Tier::Read;
                        default: return Tier::Never;
                    }
                // Clear, write, actuators, routines, security access; and 23,
                // a read of any memory address (RAM, calibration).
                case 0x04: case 0x08: case 0x14: case 0x2E: case 0x3B: case 0x30: case 0x2F:
                case 0x31: case 0x32: case 0x33: case 0x27: case 0x23:
                    return Tier::Modify;
                case 0x11:   // ECU reset; 11 40 never (RenScan blocks it too)
                    return n >= 2 && req[1] == 0x40 ? Tier::Never : Tier::Modify;
                default:     // 34-37, 28, 85, 3D, 2C, ... and anything unnamed
                    return Tier::Never;
            }
        }

        Verdict check(uint32_t tx, const uint8_t* req, uint16_t n, bool armed, bool standing)
        {
            if (!req || n == 0 || n > MSG_MAX) return Verdict::Param;
            if (tx == FUNCTIONAL) {
                if (n > 7) return Verdict::Never;
                switch (req[0]) {
                    case 0x01: case 0x03: case 0x07: case 0x09: return Verdict::Ok;
                    default: return Verdict::Never;
                }
            }
            if (!replyId(tx)) return Verdict::Addr;
            switch (tierOf(req, n)) {
                case Tier::Read:   return Verdict::Ok;
                case Tier::Modify: return !armed ? Verdict::Arm : !standing ? Verdict::Moving : Verdict::Ok;
                default:           return Verdict::Never;
            }
        }

        const char* code(Verdict v)
        {
            switch (v) {
                case Verdict::Ok:     return "";
                case Verdict::Param:  return "obd_param";
                case Verdict::Addr:   return "obd_addr";
                case Verdict::Never:  return "obd_never";
                case Verdict::Arm:    return "obd_arm";
                case Verdict::Moving: return "obd_moving";
            }
            return "obd_param";
        }

        uint16_t framesFor(uint16_t n)
        {
            if (n <= 7) return 1;
            return (uint16_t)(1 + (n - 6 + 6) / 7);
        }

        bool standing(bool pinned, uint32_t stampMs, int32_t speedX100, uint32_t lastFrameMs, uint32_t now)
        {
            if (pinned || !stampMs || !lastFrameMs) return false;
            if ((uint32_t)(now - stampMs) > SPEED_MAX_AGE_MS) return false;
            if ((uint32_t)(now - lastFrameMs) > SPEED_MAX_AGE_MS) return false;
            return speedX100 >= 0 && speedX100 < STANDING_BELOW_X100;
        }

        void Bucket::refill(uint32_t now)
        {
            if (!_started) { _started = true; _at = now; return; }
            // 64 bits: (now - _at) * rate passes 2^32 after ~12 h at 100/s.
            const uint64_t add = (uint64_t)(uint32_t)(now - _at) * _rate / 1000u;
            if (!add) return;
            if (_tokens + add >= _burst) { _tokens = _burst; _at = now; return; }
            _tokens += (uint32_t)add;
            _at += (uint32_t)(add * 1000u / _rate);
        }

        uint16_t Bucket::tokens(uint32_t now)
        {
            refill(now);
            return (uint16_t)_tokens;
        }

        bool Bucket::take(uint16_t n, uint32_t now)
        {
            refill(now);
            // A request longer than the burst goes when the bucket is full.
            const uint32_t need = n > _burst ? _burst : n;
            if (_tokens < need) return false;
            _tokens -= need;
            return true;
        }

        // ---- Transfer --------------------------------------------------------------

        bool Transfer::wants(uint32_t id) const
        {
            if (_st != Status::Waiting) return false;
            if (_functional) return _rx ? id == _rx : (id >= 0x7E8 && id <= 0x7EF);
            return id == _rx;
        }

        bool Transfer::sendRaw(uint32_t id, const uint8_t* f, uint8_t n)
        {
            if (!_send || !_send(id, f, n, _ctx)) return false;
            ++_sentFrames;
            return true;
        }

        Verdict Transfer::start(uint32_t tx, const uint8_t* req, uint16_t n, uint32_t now,
                                uint32_t timeoutMs, bool armed, bool standing)
        {
            if (_st == Status::Waiting) return Verdict::Param;
            const Verdict v = check(tx, req, n, armed, standing);
            _nrc = 0;
            _want = _have = 0;
            _seq = 0;
            _sentFrames = 0;
            _out = Out::Done;
            if (v != Verdict::Ok) { _st = Status::Refused; return v; }
            _tx = tx;
            _functional = tx == FUNCTIONAL;
            _rx = _functional ? 0 : replyId(tx);
            _sid = req[0];
            _timeoutMs = timeoutMs < TIMEOUT_MIN_MS ? TIMEOUT_MIN_MS : timeoutMs > TIMEOUT_MAX_MS ? TIMEOUT_MAX_MS : timeoutMs;
            _limitMs = _timeoutMs;
            _lastMs = now;
            uint8_t f[8];
            if (n <= 7) {
                f[0] = (uint8_t)n;                       // single frame: PCI 0x0N
                memcpy(f + 1, req, n);
                if (!sendRaw(tx, f, (uint8_t)(n + 1))) { _st = Status::SendFailed; return v; }
            } else {
                f[0] = (uint8_t)(0x10 | (n >> 8));        // first frame: PCI 0x1LLL
                f[1] = (uint8_t)(n & 0xFF);
                memcpy(f + 2, req, 6);
                if (!sendRaw(tx, f, 8)) { _st = Status::SendFailed; return v; }
                _req = req;
                _reqN = n;
                _reqOff = 6;
                _reqSeq = 1;
                _out = Out::WaitFc;
            }
            _st = Status::Waiting;
            return v;
        }

        void Transfer::sendCfs(uint32_t now)
        {
            // At most 8 frames a call: the controller's queue drains between calls.
            for (uint8_t burst = 0; burst < 8 && _out == Out::Sending; ++burst) {
                if ((int32_t)(now - _nextCfAt) < 0) return;
                uint8_t f[8];
                f[0] = (uint8_t)(0x20 | (_reqSeq & 0x0F));
                uint16_t k = (uint16_t)(_reqN - _reqOff);
                if (k > 7) k = 7;
                memcpy(f + 1, _req + _reqOff, k);
                if (!sendRaw(_tx, f, (uint8_t)(k + 1))) return;   // the queue is full: the next tick
                _reqOff = (uint16_t)(_reqOff + k);
                ++_reqSeq;
                _lastMs = now;
                if (_reqOff >= _reqN) { _out = Out::Done; _req = nullptr; return; }
                if (_bs && --_bsLeft == 0) { _out = Out::WaitFc; return; }
                if (_stminMs) { _nextCfAt = now + _stminMs; return; }
            }
        }

        void Transfer::finish(uint32_t)
        {
            if (_buf[0] == 0x7F) {
                if (_have >= 3 && _buf[1] == _sid) {
                    // 78: response pending, the reply still comes; wait on.
                    if (_buf[2] == 0x78) { _have = _want = 0; _limitMs = PENDING_MS; return; }
                    _nrc = _buf[2];
                    _st = Status::Negative;
                } else {
                    _st = Status::Bad;
                }
            } else {
                _st = _buf[0] == (uint8_t)(_sid + 0x40) ? Status::Ok : Status::Bad;
            }
        }

        void Transfer::onFrame(uint32_t id, const uint8_t* d, uint8_t len, uint32_t now)
        {
            if (!d || len < 1 || !wants(id)) return;
            const uint8_t pci = d[0] >> 4;
            if (pci == 0x3) {                                       // the ECU's flow control
                if (_out != Out::WaitFc) return;
                if (len < 3) { _st = Status::Bad; return; }
                const uint8_t fs = d[0] & 0x0F;
                _lastMs = now;
                if (fs == 1) return;                                // wait: the timer starts again
                if (fs != 0) { _st = Status::Bad; return; }         // overflow, or nonsense
                _bs = _bsLeft = d[1];
                const uint8_t st = d[2];
                _stminMs = st <= 0x7F ? st : (st >= 0xF1 && st <= 0xF9) ? 1 : 127;
                _out = Out::Sending;
                _nextCfAt = now;
                sendCfs(now);
                return;
            }
            // A reply before the request is out (a 7F to the first frame): the request ends.
            _out = Out::Done;
            _req = nullptr;
            if (pci == 0x0) {                                       // single frame
                const uint8_t n = d[0] & 0x0F;
                if (_want || n < 1 || n > 7 || n + 1 > len) { _st = Status::Bad; return; }
                memcpy(_buf, d + 1, n);
                _have = _want = n;
            } else if (pci == 0x1) {                                // first frame
                if (_want || len < 8) { _st = Status::Bad; return; }
                const uint16_t total = (uint16_t)(((d[0] & 0x0F) << 8) | d[1]);
                if (total < 8 || total > _cap) { _st = Status::Bad; return; }
                _want = total;
                memcpy(_buf, d + 2, 6);
                _have = 6;
                _seq = 1;
                // Our flow control, to the physical id that answered: all, no gap.
                static const uint8_t fc[3] = {0x30, 0x00, 0x00};
                const uint32_t to = _functional ? id - 8 : _tx;
                if (!sendRaw(to, fc, sizeof(fc))) { _st = Status::SendFailed; return; }
            } else if (pci == 0x2) {                                // consecutive frame
                if (!_want || _have >= _want || (d[0] & 0x0F) != (_seq & 0x0F)) { _st = Status::Bad; return; }
                ++_seq;
                uint16_t k = (uint16_t)(len - 1);
                if (k > _want - _have) k = (uint16_t)(_want - _have);
                memcpy(_buf + _have, d + 1, k);
                _have = (uint16_t)(_have + k);
            } else {
                return;
            }
            if (_functional && !_rx) _rx = id;                      // the first ECU that answered
            _lastMs = now;
            if (_have < _want) return;
            finish(now);
        }

        void Transfer::tick(uint32_t now)
        {
            if (_st != Status::Waiting) return;
            if (_out == Out::Sending) sendCfs(now);
            if (_st == Status::Waiting && (uint32_t)(now - _lastMs) >= _limitMs) _st = Status::Timeout;
        }

        const char* Transfer::statusId(Status s)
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
    }
}
