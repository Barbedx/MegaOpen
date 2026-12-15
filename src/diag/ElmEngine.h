#pragma once
#include <stddef.h>
#include <stdint.h>

// An ELM327 as diagnostic apps expect it (docs/design/obd-adapter.md §3.1):
// command lines in, the ELM's text out. Every request reaches the bus through
// `ExchangeFn`, which is CarDiag's OBD gate in the firmware (src/diag/ObdGate.h:
// the pair table, the tiers, one request at a time), so this file only
// translates; it never decides what may be sent.
//
// Both framings the apps use:
//   * CAF1 (Car Scanner, generic apps): a line is a request, the reply is
//     printed ELM-style (one line up to 7 bytes, else `01A` / `0: ..` / `1: ..`
//     with headers off, raw frames with headers on);
//   * CAF0 (pyren, RenScan): a line is one raw frame, PCI included. A single
//     frame is a request. A first frame from the app is answered at once with
//     a flow control `30 00 00` and its consecutive frames are collected here
//     (`NO DATA` to each but the last, as an ELM's timeout would print); the
//     whole request then goes to the gate in one piece, so the gate checks the
//     full message and does the real ISO-TP with the ECU. The reply comes back
//     as the frames an ECU sends (single, or first + consecutive), the
//     response-pending `7F xx 78` already waited out by the gate.
//
// A request the gate refuses (the tiers) reads as the ECU's own refusal,
// `7F <sid> 22` (conditions not correct); an id not in the table as `NO DATA`
// (nobody there); a silent or faulted bus as `CAN ERROR`. K-line, J1850 and
// 29-bit ids answer `?`; `ATSP 8` (250k) is accepted and its requests answer
// `CAN ERROR`, so RenScan's 250k probe falls back to 500k.
//
// Pure (no Arduino): the host tests drive it with a fake exchange.
namespace Diag
{
    namespace Elm
    {
        enum class St : uint8_t {
            Ok,         // a positive reply in `reply`
            Negative,   // `7F sid nrc` in `reply`
            Timeout,    // the ECU said nothing
            Bad,        // a reply that made no ISO-TP sense
            NoEcu,      // the id is not in the gate's table
            Refused,    // the gate's tiers (arm, moving, never)
            BusError,   // quiet bus, fault, controller, adapter off
            Busy,       // the gate is held by someone else
            Param,      // the request itself is malformed
        };
        // Blocking: one request, its reply into `reply` (cap bytes).
        using ExchangeFn = St (*)(uint32_t tx, const uint8_t* req, uint16_t n, uint32_t timeoutMs,
                                  uint8_t* reply, uint16_t cap, uint16_t& len, uint32_t& respId, void* ctx);
        using WriteFn = void (*)(const char* s, size_t n, void* ctx);
        // The battery for ATRV, V x100; 0: unknown (prints 12.0V).
        using VoltsFn = uint16_t (*)(void* ctx);

        constexpr const char* VERSION = "ELM327 v1.5";

        class Engine {
        public:
            // reply, pend: MSG_MAX bytes each (the reply, the app's
            // multi-frame request being collected).
            Engine(ExchangeFn ex, WriteFn wr, VoltsFn volts, void* ctx, uint8_t* reply, uint8_t* pend, uint16_t cap)
                : _ex(ex), _wr(wr), _volts(volts), _ctx(ctx), _reply(reply), _pend(pend), _cap(cap) { reset(); }

            // ATZ / ATD: every setting back to its default.
            void reset();
            // One command line, without its CR; writes the whole answer,
            // the prompt `>` last.
            void command(const char* line);

            // For the tests and the log.
            uint32_t header() const { return _sh; }
            bool     caf() const { return _caf; }
            uint32_t timeoutMs() const;

        private:
            void eol();
            void put(const char* s);
            void line(const char* s) { put(s); eol(); }
            void bytes(const uint8_t* b, uint16_t n);
            void frameLine(uint32_t id, const uint8_t* f, uint8_t n);
            bool at(const char* c);                 // false: unknown (`?`)
            void data(const char* hex);
            void exchange(const uint8_t* req, uint16_t n);
            void printReply(uint32_t id, const uint8_t* m, uint16_t n);

            ExchangeFn _ex;
            WriteFn    _wr;
            VoltsFn    _volts;
            void*      _ctx;
            uint8_t*   _reply;
            uint8_t*   _pend;
            uint16_t   _cap;
            char       _last[64] = {};             // an empty line repeats it

            bool     _echo = true, _lf = false, _spaces = true, _headers = false, _caf = true;
            bool     _auto = true, _k250 = false;   // ATSP 0 / A6; ATSP 8
            uint32_t _sh = 0x7DF;
            uint8_t  _st = 0x32;                    // x4 ms
            // The app's multi-frame request (CAF0).
            uint16_t _pendWant = 0, _pendHave = 0;
            uint8_t  _pendSeq = 0;
            uint32_t _pendTx = 0;
        };
    }
}
