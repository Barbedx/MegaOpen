#pragma once
#include <stddef.h>
#include <stdint.h>

// The other blocks of the car (owner, 2026-12-14, «Моніторинг»): each X84 ECU
// the board does not read for values (the cluster, ABS/ESP, the airbag, the
// roof, ...) gets a row the owner switches on and paces. A block that is on
// is asked, one request at a time through the scheduler, for its
// identification (`21 80`, once per boot) and its fault codes (`17 FF 00`,
// every interval: DDT's ReadDTC for every one of these ECUs). Reads only: no
// session, no clear, no write. The code count goes into its own signal
// (`dtc_<key>`), the codes and the raw replies into the log ([diag] block).
// All off by default; the cluster with a warning (it can reboot when polled).
// Three unanswered requests in a row stop a block until it is switched on
// again; a refused 21 80 is skipped, a refused 17 FF 00 stops it.
//
// Pure (no Arduino): the host tests drive it with a fake clock.
namespace Diag
{
    namespace Blocks
    {
        struct Def {
            const char* key;      // "cluster": the API's id `blk_cluster`, the signal `dtc_cluster`
            uint16_t    tx, rx;   // DDT send_id / recv_id (../ddt-db/x84)
            const char* warn;     // a warning key for the menu, or nullptr
        };
        constexpr uint8_t  N = 11;
        constexpr uint16_t IV_MIN_S = 10, IV_MAX_S = 3600, IV_DEFAULT_S = 60;
        constexpr uint8_t  MISSES_MAX = 3;

        const Def& def(uint8_t i);
        int        find(uint16_t tx);          // -1: not one of ours
        int        findKey(const char* key);   // -1: no such block
        // Diag::allowed()'s part: 17 FF 00 and 21 80 to a block's tx.
        bool       allowed(uint32_t tx, const uint8_t* req, uint8_t n);

        enum class State : uint8_t { Off, Idle, Waiting, Stopped };
        enum class Result : uint8_t { Ok, Negative, Timeout, Other };

        class Poller {
        public:
            void     setOn(uint8_t i, bool on, uint32_t nowMs);
            bool     on(uint8_t i) const { return i < N && _on[i]; }
            void     setInterval(uint8_t i, uint16_t s);
            uint16_t interval(uint8_t i) const { return i < N ? _iv[i] : IV_DEFAULT_S; }
            State    state(uint8_t i) const;
            bool     any() const;

            // The next request due (round robin): the block, its bytes. -1: none.
            int      next(uint32_t nowMs, const uint8_t*& req, uint8_t& n);
            // Not sent after all (a gate, the app holds the ECU): due again.
            void     again(uint8_t i);
            // The result of block i's request. dtcN: the code count when this
            // was a positive 17 FF 00 (else -1). true: a 17 FF 00 answered.
            bool     done(uint8_t i, Result r, const uint8_t* reply, uint16_t n, uint32_t nowMs, int& dtcN);
            bool     wasIdent(uint8_t i) const { return i < N && _askIdent[i]; }
            int      dtcN(uint8_t i) const { return i < N ? _dtcN[i] : -1; }
            uint32_t lastAt(uint8_t i) const { return i < N ? _at[i] : 0; }

        private:
            bool     _on[N] = {};
            uint16_t _iv[N] = {IV_DEFAULT_S, IV_DEFAULT_S, IV_DEFAULT_S, IV_DEFAULT_S, IV_DEFAULT_S, IV_DEFAULT_S,
                               IV_DEFAULT_S, IV_DEFAULT_S, IV_DEFAULT_S, IV_DEFAULT_S, IV_DEFAULT_S};
            bool     _identDone[N] = {};   // 21 80 asked this boot (answered or refused)
            bool     _askIdent[N] = {};    // the request out is 21 80
            bool     _waiting[N] = {};
            bool     _stopped[N] = {};
            uint8_t  _misses[N] = {};
            uint32_t _nextAt[N] = {};
            uint32_t _at[N] = {};
            int16_t  _dtcN[N] = {-1, -1, -1, -1, -1, -1, -1, -1, -1, -1, -1};
            uint8_t  _turn = 0;
        };
    }
}
