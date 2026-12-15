#include "DdtWatch.h"
#include "ObdGate.h"
#include <string.h>

namespace Diag
{
    namespace Ddt
    {
        bool cut(const uint8_t* r, uint16_t n, const Extract& e, int32_t& out)
        {
            if (!r || e.byte < 1 || e.bit > 7 || e.len < 1 || e.len > 32 || !e.div) return false;
            const uint32_t first = (uint32_t)(e.byte - 1) * 8 + e.bit;   // MSB-first bit index
            if (first + e.len > (uint32_t)n * 8) return false;
            uint32_t raw = 0;
            for (uint8_t k = 0; k < e.len; ++k) {
                const uint32_t b = first + k;
                raw = raw << 1 | ((r[b >> 3] >> (7 - (b & 7))) & 1u);
            }
            int64_t v = raw;
            if (e.sign && e.len < 32 && (raw >> (e.len - 1)) & 1u) v -= (int64_t)1 << e.len;
            else if (e.sign && e.len == 32) v = (int32_t)raw;
            v = v * e.mul / e.div + e.add;
            out = (int32_t)v;
            return true;
        }

        uint8_t Watch::load(const Row* rows, uint8_t n)
        {
            _n = n > ROWS ? ROWS : n;
            _turn = 0;
            uint8_t live = 0;
            for (uint8_t i = 0; i < _n; ++i) {
                _r[i] = rows[i];
                if (_r[i].intervalMs < MIN_INTERVAL_MS) _r[i].intervalMs = MIN_INTERVAL_MS;
                _misses[i] = 0;
                _nextAt[i] = 0;
                const bool ok = _r[i].n >= 1 && _r[i].n <= 7 &&
                                Obd::check(_r[i].tx, _r[i].req, _r[i].n, false, false) == Obd::Verdict::Ok;
                _st[i] = ok ? State::Idle : State::Parked;
                live += ok;
            }
            return live;
        }

        int Watch::next(uint32_t now)
        {
            for (uint8_t k = 0; k < _n; ++k) {
                const uint8_t i = (uint8_t)((_turn + k) % _n);
                if (_st[i] != State::Idle || (int32_t)(now - _nextAt[i]) < 0) continue;
                _turn = (uint8_t)((i + 1) % _n);
                _st[i] = State::Waiting;
                _nextAt[i] = now + _r[i].intervalMs;
                return i;
            }
            return -1;
        }

        bool Watch::done(uint8_t i, bool ok, bool refused, const uint8_t* reply, uint16_t n, uint32_t, int32_t& out)
        {
            if (i >= _n || _st[i] != State::Waiting) return false;
            _st[i] = State::Idle;
            if (refused) { _st[i] = State::Parked; return false; }
            if (!ok) {
                if (++_misses[i] >= 3) _st[i] = State::Parked;
                return false;
            }
            _misses[i] = 0;
            return cut(reply, n, _r[i].ex, out);
        }

        void Watch::unpark()
        {
            for (uint8_t i = 0; i < _n; ++i) {
                if (_st[i] != State::Parked) continue;
                if (Obd::check(_r[i].tx, _r[i].req, _r[i].n, false, false) != Obd::Verdict::Ok) continue;
                _st[i] = State::Idle;
                _misses[i] = 0;
            }
        }
    }
}
