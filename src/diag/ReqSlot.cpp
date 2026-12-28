#include "ReqSlot.h"
#include <string.h>

namespace Diag
{
    const char* refusalName(Refusal r)
    {
        static const char* const N[] = {"", "obd_busy", "obd_quiet", "obd_fault", "obd_tx", "obd_trial", "obd_param",
                                        "obd_addr", "obd_never", "obd_arm", "obd_moving", "obd_off", "obd_mem",
                                        "obd_key_off"};
        const uint8_t i = (uint8_t)r;
        return i < sizeof(N) / sizeof(N[0]) ? N[i] : "";
    }

    Refusal refusalOf(Obd::Verdict v)
    {
        switch (v) {
            case Obd::Verdict::Ok:     return Refusal::None;
            case Obd::Verdict::Param:  return Refusal::Param;
            case Obd::Verdict::Addr:   return Refusal::Addr;
            case Obd::Verdict::Never:  return Refusal::Never;
            case Obd::Verdict::Arm:    return Refusal::Arm;
            case Obd::Verdict::Moving: return Refusal::Moving;
        }
        return Refusal::Never;
    }

    Refusal refusalOfGate(const char* g)
    {
        if (!g) return Refusal::Tx;
        if (!strcmp(g, "quiet")) return Refusal::Quiet;
        if (!strcmp(g, "fault")) return Refusal::Fault;
        if (!strcmp(g, "trial")) return Refusal::Trial;
        return Refusal::Tx;
    }

    DiagResult refused(Refusal r)
    {
        DiagResult o;
        o.st = DiagSt::Refused;
        o.code = (uint8_t)r;
        return o;
    }

    DiagResult resultOf(const Port& p, uint32_t ms)
    {
        using S = Port::Status;
        DiagResult o;
        o.ms = ms;
        o.respId = p.respId();
        switch (p.status()) {
            case S::Ok:
                o.st = DiagSt::Ok;
                o.len = p.replyLen();
                break;
            case S::Negative:
                o.st = DiagSt::Negative;
                o.code = p.nrc();
                o.len = p.replyLen() >= 3 ? 3 : 0;      // `7F sid nrc`
                break;
            case S::Timeout:
                o.st = DiagSt::Timeout;
                o.respId = 0;
                break;
            case S::SendFailed:
                o = refused(refusalOfGate(p.gate()[0] ? p.gate() : nullptr));
                break;
            case S::Refused:
                o = refused(Refusal::Never);
                break;
            default:                                     // Bad, and a port still idle / waiting
                o.st = DiagSt::Bad;
                break;
        }
        return o;
    }

    Refusal ReqSlot::submit(Who who, uint32_t tx, uint32_t rx, const uint8_t* req, uint16_t n, uint32_t timeoutMs)
    {
        if (_st != State::Free) return Refusal::Busy;
        if (!_req || !_reply || !_cap) return Refusal::Mem;
        if (!timeoutMs) timeoutMs = Obd::TIMEOUT_DEFAULT_MS;
        if (!req || !n || n > _cap || timeoutMs < Obd::TIMEOUT_MIN_MS || timeoutMs > Obd::TIMEOUT_MAX_MS)
            return Refusal::Param;
        if (rx) {
            const bool pair = tx == Obd::FUNCTIONAL ? rx >= 0x7E8 && rx <= 0x7EF : rx == Obd::replyId(tx);
            if (!pair) return Refusal::Addr;
        }
        memcpy(_req, req, n);
        _n = n;
        _tx = tx;
        _rx = rx;
        _timeoutMs = timeoutMs;
        _who = who;
        _gone = false;
        _res = DiagResult();
        _st = State::Queued;
        return Refusal::None;
    }

    void ReqSlot::release(Who who)
    {
        if (_who != who) return;
        switch (_st) {
            case State::Queued:
            case State::Done:    _st = State::Free; _who = Who::None; break;
            case State::Running: _gone = true; break;
            case State::Free:    break;
        }
    }

    bool ReqSlot::take(Job& out)
    {
        if (_st != State::Queued) return false;
        out.tx = _tx;
        out.rx = _rx;
        out.timeoutMs = _timeoutMs;
        out.req = _req;
        out.n = _n;
        out.room = _reply;
        out.cap = _cap;
        out.who = _who;
        _st = State::Running;
        return true;
    }

    void ReqSlot::complete(const DiagResult& r)
    {
        if (_st != State::Running) return;
        if (_gone) { _st = State::Free; _who = Who::None; _gone = false; return; }
        _res = r;
        _st = State::Done;
    }

    bool AppServe::finish(ReqSlot& s, Port& p, uint32_t now, DiagResult& out)
    {
        if (!_running || p.status() == Port::Status::Waiting) return false;
        out = resultOf(p, now - _at);
        s.complete(out);
        p.clear();
        _running = false;
        return true;
    }

    AppServe::Step AppServe::next(ReqSlot& s, Port& p, uint32_t now, bool on, bool armed, bool standing,
                                  DiagResult& refusedOut, ReqSlot::Job& j, bool keyOff)
    {
        if (_running || !s.take(j)) return Step::None;
        Refusal r = Refusal::None;
        if (keyOff && !Obd::fogStop(j.tx, j.req, j.n)) {
            r = Refusal::KeyOff;
        } else if (!on && !(j.who == ReqSlot::Who::Link && Obd::appRead(j.tx, j.req, j.n))) {
            r = Refusal::Off;
            if (j.who == ReqSlot::Who::Link) {
                // Not "switch the adapter on" for what it would not let through either.
                const Obd::Verdict v = Obd::check(j.tx, j.req, j.n, false, false);
                if (v == Obd::Verdict::Never || v == Obd::Verdict::Addr || v == Obd::Verdict::Param) r = refusalOf(v);
            }
        } else {
            const Obd::Verdict v = p.startObd(j.tx, j.req, j.n, j.room, j.cap, now, j.timeoutMs, armed, standing);
            if (v != Obd::Verdict::Ok) { p.clear(); r = refusalOf(v); }
        }
        if (r != Refusal::None) {
            refusedOut = refused(r);
            s.complete(refusedOut);
            return Step::Refused;
        }
        _running = true;
        _at = now;
        return Step::Started;
    }
}
