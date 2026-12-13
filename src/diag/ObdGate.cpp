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

        Verdict Transfer::start(uint32_t tx, const uint8_t* req, uint16_t n, uint32_t now,
                                uint32_t timeoutMs, bool armed, bool standing)
        {
            if (_tp.status() == Status::Waiting) return Verdict::Param;
            const Verdict v = check(tx, req, n, armed, standing);
            if (v != Verdict::Ok) { _tp.refuse(); return v; }
            const uint32_t t = timeoutMs < TIMEOUT_MIN_MS ? TIMEOUT_MIN_MS : timeoutMs > TIMEOUT_MAX_MS ? TIMEOUT_MAX_MS : timeoutMs;
            _tp.start(tx, tx == FUNCTIONAL ? 0 : replyId(tx), req, n, now, t);
            return v;
        }
    }
}
