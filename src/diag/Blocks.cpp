#include "Blocks.h"
#include <string.h>

namespace Diag
{
    namespace Blocks
    {
        namespace
        {
            // Mégane II (X84), DDT send_id / recv_id; the same pairs as the
            // OBD adapter's table (src/diag/ObdGate.cpp) but the engine (its
            // own stop-frame and watch) and the climate (its own read).
            const Def DEFS[N] = {
                {"abs",     0x740, 0x760, nullptr},           // ABS / ESP (Bosch 8.x)
                {"dae",     0x742, 0x762, nullptr},           // electric power steering
                {"cluster", 0x743, 0x763, "cluster_reboot"},  // instrument cluster (TdB)
                {"uch",     0x745, 0x765, nullptr},           // body control unit
                {"roof",    0x74B, 0x76B, nullptr},           // the CC's roof (UCT)
                {"upc",     0x74D, 0x76D, nullptr},           // engine-bay fuse box (UPC / USM)
                {"escl",    0x751, 0x771, nullptr},           // steering lock
                {"airbag",  0x752, 0x772, nullptr},           // airbag (ACU)
                {"fpa",     0x755, 0x775, nullptr},           // electric parking brake
                {"gearbox", 0x7E1, 0x7E9, nullptr},           // automatic gearbox
                {"lpg",     0x7E2, 0x7EA, nullptr},           // LPG
            };
            const uint8_t REQ_DTC[] = {0x17, 0xFF, 0x00};
            const uint8_t REQ_ID[]  = {0x21, 0x80};
        }

        const Def& def(uint8_t i) { return DEFS[i < N ? i : 0]; }

        int find(uint16_t tx)
        {
            for (uint8_t i = 0; i < N; ++i) if (DEFS[i].tx == tx) return i;
            return -1;
        }

        int findKey(const char* key)
        {
            if (!key) return -1;
            for (uint8_t i = 0; i < N; ++i) if (!strcmp(DEFS[i].key, key)) return i;
            return -1;
        }

        bool allowed(uint32_t tx, const uint8_t* req, uint8_t n)
        {
            if (!req || tx > 0xFFFF || find((uint16_t)tx) < 0) return false;
            if (n == 3) return !memcmp(req, REQ_DTC, 3);
            return n == 2 && !memcmp(req, REQ_ID, 2);
        }

        void Poller::setOn(uint8_t i, bool on, uint32_t nowMs)
        {
            if (i >= N) return;
            _on[i] = on;
            _stopped[i] = false;
            _misses[i] = 0;
            _nextAt[i] = nowMs;
        }

        void Poller::setInterval(uint8_t i, uint16_t s)
        {
            if (i >= N) return;
            _iv[i] = s < IV_MIN_S ? IV_MIN_S : s > IV_MAX_S ? IV_MAX_S : s;
        }

        State Poller::state(uint8_t i) const
        {
            if (i >= N || !_on[i]) return State::Off;
            if (_stopped[i]) return State::Stopped;
            return _waiting[i] ? State::Waiting : State::Idle;
        }

        bool Poller::any() const
        {
            for (uint8_t i = 0; i < N; ++i) if (_on[i] && !_stopped[i]) return true;
            return false;
        }

        int Poller::next(uint32_t nowMs, const uint8_t*& req, uint8_t& n)
        {
            for (uint8_t i = 0; i < N; ++i) if (_waiting[i]) return -1;   // one at a time
            for (uint8_t k = 0; k < N; ++k) {
                const uint8_t i = (uint8_t)((_turn + k) % N);
                if (!_on[i] || _stopped[i] || (int32_t)(nowMs - _nextAt[i]) < 0) continue;
                _turn = (uint8_t)((i + 1) % N);
                _waiting[i] = true;
                _askIdent[i] = !_identDone[i];
                if (_askIdent[i]) { req = REQ_ID; n = sizeof(REQ_ID); }
                else              { req = REQ_DTC; n = sizeof(REQ_DTC); }
                return i;
            }
            return -1;
        }

        void Poller::again(uint8_t i)
        {
            if (i >= N || !_waiting[i]) return;
            _waiting[i] = false;
        }

        bool Poller::done(uint8_t i, Result r, const uint8_t* reply, uint16_t n, uint32_t nowMs, int& dtcN)
        {
            dtcN = -1;
            if (i >= N || !_waiting[i]) return false;
            _waiting[i] = false;
            const bool ident = _askIdent[i];
            if (r == Result::Timeout) {
                if (++_misses[i] >= MISSES_MAX) _stopped[i] = true;
                _nextAt[i] = nowMs + (uint32_t)_iv[i] * 1000u;
                return false;
            }
            _misses[i] = 0;
            if (ident) {
                // Answered or refused, the identification is asked once a boot;
                // the codes follow at once.
                _identDone[i] = true;
                _nextAt[i] = nowMs;
                return false;
            }
            _nextAt[i] = nowMs + (uint32_t)_iv[i] * 1000u;
            if (r == Result::Negative) { _stopped[i] = true; return false; }   // the block says no to 17 FF 00
            if (r != Result::Ok || !reply || n < 2 || reply[0] != 0x57) return false;
            dtcN = reply[1];
            _dtcN[i] = (int16_t)dtcN;
            _at[i] = nowMs ? nowMs : 1;
            return true;
        }
    }
}
