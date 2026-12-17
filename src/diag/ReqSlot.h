#pragma once
#include <stddef.h>
#include <stdint.h>
#include "ObdGate.h"
#include "Scheduler.h"

// The app's diagnostic requests on the board (megaopen-2.0.md §14 decision 9,
// mo-protocol-2.0.md §10, §11): ONE in flight, shared by DIAG_REQ (the link
// task) and the ELM channel (the ELM task); the car task takes it, sends it
// through the scheduler's app port (Diag::Obd::check there, the firewall,
// with the arm and the standing read at the send), and hands the result back.
//
// The slot's bytes have one owner at a time: the submitter while it fills and
// after Done, the car task between take() and complete(). A submitter that
// goes (the link down, a new HELLO) release()s: a queued request is dropped,
// a running one finishes on the bus and its result is thrown away.
//
// Pure, no lock: CarDiag.cpp holds one around every call.
namespace Diag
{
    // DIAG_RESP's status byte.
    enum class DiagSt : uint8_t { Ok = 0, Negative = 1, Timeout = 2, Refused = 3, Bad = 4 };

    // The refusal codes (mo-protocol-2.0.md §10; the app's text e.<name>).
    enum class Refusal : uint8_t {
        None = 0, Busy = 1, Quiet = 2, Fault = 3, Tx = 4, Trial = 5, Param = 6,
        Addr = 7, Never = 8, Arm = 9, Moving = 10, Off = 11, Mem = 12,
        KeyOff = 13,                              // 0x60D: acc and ignition off (#469: the polls kept the bus awake)
    };
    const char* refusalName(Refusal r);           // "obd_busy", ...; "" None
    Refusal refusalOf(Obd::Verdict v);            // the firewall's verdict
    Refusal refusalOfGate(const char* gate);      // the scheduler's gate: "quiet", "fault", "trial", "tx"

    struct DiagResult {
        DiagSt   st = DiagSt::Timeout;
        uint8_t  code = 0;                        // the NRC (Negative), the Refusal (Refused)
        uint16_t len = 0;                         // reply bytes: the positive reply, or `7F sid nrc`
        uint32_t respId = 0;
        uint32_t ms = 0;
    };
    // A finished app port as DIAG_RESP sees it.
    DiagResult resultOf(const Port& p, uint32_t ms);
    DiagResult refused(Refusal r);

    class ReqSlot {
    public:
        enum class Who : uint8_t { None, Link, Elm };
        enum class State : uint8_t { Free, Queued, Running, Done };

        // req, reply: Obd::MSG_MAX bytes each (PSRAM in the firmware).
        void begin(uint8_t* req, uint8_t* reply, uint16_t cap) { _req = req; _reply = reply; _cap = cap; }

        // ---- the submitter ---------------------------------------------------
        // None: queued. Busy: another request holds the slot. Param: n out of
        // 1..cap or the timeout out of TIMEOUT_MIN_MS..TIMEOUT_MAX_MS (0 =
        // the default). Addr: rx given and not tx's pair (0x7DF: one of
        // 0x7E8..0x7EF). Mem: no room. The bytes are copied.
        Refusal submit(Who who, uint32_t tx, uint32_t rx, const uint8_t* req, uint16_t n, uint32_t timeoutMs);
        bool done(Who who) const { return _st == State::Done && _who == who; }
        const DiagResult& result() const { return _res; }
        const uint8_t*    reply() const { return _reply; }
        // Done: the slot is free again. Before: abandoned (see above).
        void release(Who who);

        // ---- the car task --------------------------------------------------------
        struct Job { uint32_t tx, rx, timeoutMs; const uint8_t* req; uint16_t n; uint8_t* room; uint16_t cap; Who who; };
        // Queued -> Running; false: nothing queued.
        bool take(Job& out);
        // Running -> Done (or Free, abandoned). The reply is already in room.
        void complete(const DiagResult& r);

        State state() const { return _st; }
        Who   owner() const { return _who; }
        bool  abandoned() const { return _gone; }

    private:
        uint8_t*   _req = nullptr;
        uint8_t*   _reply = nullptr;
        uint16_t   _cap = 0;
        State      _st = State::Free;
        Who        _who = Who::None;
        bool       _gone = false;
        uint32_t   _tx = 0, _rx = 0, _timeoutMs = 0;
        uint16_t   _n = 0;
        DiagResult _res;
    };

    // The car task's side: the slot's job onto the scheduler's app port, its
    // result back. Pure; the caller holds the slot's lock around each call.
    class AppServe {
    public:
        enum class Step : uint8_t { None, Started, Refused };
        // The port finished: its result into the slot (out). true: one did.
        bool finish(ReqSlot& s, Port& p, uint32_t nowMs, DiagResult& out);
        // The next job. The adapter off (`on` false): the app's DIAG_REQ of
        // the read tier on a pair still goes (Obd::appRead, decision 9b);
        // any other -> obd_off (obd_never / obd_addr / obd_param for what no
        // switch would let through); an ELM session's -> obd_off. Then the
        // firewall (Obd::check, with the arm and the standing as they are
        // now) -> its refusal; else queued on the port. job: what was taken.
        // keyOff (0x60D acc 0 and ignition 0, both known): every job -> obd_key_off, nothing
        // goes on the bus (#469: the ECUs' replies to our polls kept the network from sleeping).
        Step next(ReqSlot& s, Port& p, uint32_t nowMs, bool on, bool armed, bool standing,
                  DiagResult& refusedOut, ReqSlot::Job& job, bool keyOff = false);
        bool running() const { return _running; }
    private:
        bool     _running = false;
        uint32_t _at = 0;
    };
}
