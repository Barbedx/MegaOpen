#pragma once
#include <stddef.h>
#include <stdint.h>

// The DDT watch (docs/design/can-architecture.md §2.5, step 9): parameters
// Companion took from the DDT database, polled by the board and written into
// signals like any other. A row is a request (<= 7 bytes, one frame), its
// ECU, its pace, and how to cut one value out of the raw reply; the database
// itself stays in Companion. The rows belong to the car (the car file's
// `watch` section).
//
// Safety: a row rides the app's path (the scheduler's app port), so it is
// checked by Diag::Obd::check with the READ tier only, never armed; a row
// the check refuses, or that goes unanswered three times running, is parked.
// Its own switch (CarDiag::setDdt), and it does not open TCP 35000.
//
// The signals: a range of their own, SIG_DDT_0.. (owner 2026-12-14), named
// at run time by the rows. Pure: the host tests drive it.
namespace Diag
{
    namespace Ddt
    {
        constexpr uint8_t  ROWS = 6;              // the signal ids left in a byte
        constexpr uint32_t MIN_INTERVAL_MS = 500;
        constexpr uint8_t  NAME_LEN = 23;

        // Bits counted as DDT counts them: byte 1 is the reply's first (the
        // positive SID), bit 0 the byte's most significant; len 1..32 bits,
        // big-endian across bytes. value = raw (signed: two's complement of
        // len bits) * mul / div + add.
        struct Extract {
            uint8_t byte = 1, bit = 0, len = 8;
            bool    sign = false;
            int32_t mul = 1, div = 1, add = 0;
        };
        // false: the reply is too short for it.
        bool cut(const uint8_t* reply, uint16_t n, const Extract& e, int32_t& out);

        struct Row {
            uint32_t tx = 0;
            uint8_t  req[7] = {};
            uint8_t  n = 0;
            uint32_t intervalMs = 1000;
            Extract  ex;
            char     name[NAME_LEN + 1] = {};     // the signal's name (the DDT data item's)
            char     unit[8] = {};
            uint8_t  decimals = 0;
        };

        // The car file's rows (CarStore's part "watch").
        struct RowSet {
            Row     rows[ROWS];
            uint8_t n = 0;
            void factory() { n = 0; }
        };

        enum class State : uint8_t { Off, Idle, Waiting, Parked };

        class Watch {
        public:
            // The rows to poll; each is checked (read tier) here: refused ones
            // start parked. Returns how many are live.
            uint8_t load(const Row* rows, uint8_t n);
            uint8_t count() const { return _n; }
            const Row& row(uint8_t i) const { return _r[i]; }
            State   state(uint8_t i) const { return i < _n ? _st[i] : State::Off; }
            // The next row due now, round robin; -1: none.
            int     next(uint32_t nowMs);
            // Its result: ok with the reply (the value cut out into `out`,
            // true when there is one), or not (timeout / refusal / negative).
            bool    done(uint8_t i, bool ok, bool refused, const uint8_t* reply, uint16_t n, uint32_t nowMs, int32_t& out);
            // Parked rows live again (the switch turned on).
            void    unpark();
            // Not sent after all (a gate: quiet bus, fault): due again, no miss counted.
            void    again(uint8_t i) { if (i < _n && _st[i] == State::Waiting) { _st[i] = State::Idle; _nextAt[i] = 0; } }

        private:
            Row      _r[ROWS];
            State    _st[ROWS] = {};
            uint32_t _nextAt[ROWS] = {};
            uint8_t  _misses[ROWS] = {};
            uint8_t  _n = 0, _turn = 0;
        };
    }
}
