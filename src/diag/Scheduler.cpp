#include "Scheduler.h"
#include "ClimDiag.h"
#include <string.h>

namespace Diag
{
    // ---- Port -------------------------------------------------------------------------

    bool Port::start(const uint8_t* req, uint8_t n, uint32_t)
    {
        if (_st == Status::Waiting) return false;
        _nrc = 0;
        _len = 0;
        _gate = "";
        if (_app || n == 0 || n > sizeof(_own) - 1 || !allowed(_tx, req, n)) { _st = Status::Refused; return false; }
        memcpy(_own, req, n);
        _req = _own;
        _n = n;
        _queued = true;
        _st = Status::Waiting;
        return true;
    }

    Obd::Verdict Port::startObd(uint32_t tx, const uint8_t* req, uint16_t n, uint8_t* room, uint16_t cap,
                                uint32_t, uint32_t timeoutMs, bool armed, bool standing)
    {
        if (_st == Status::Waiting) return Obd::Verdict::Param;
        _nrc = 0;
        _len = 0;
        _gate = "";
        const Obd::Verdict v = !_app ? Obd::Verdict::Param : Obd::check(tx, req, n, armed, standing);
        if (v != Obd::Verdict::Ok || !room || !cap) { _st = Status::Refused; return v != Obd::Verdict::Ok ? v : Obd::Verdict::Param; }
        _tx = tx;
        _rx = tx == Obd::FUNCTIONAL ? 0 : Obd::replyId(tx);
        _req = req;
        _n = n;
        _room = room;
        _cap = cap;
        _timeoutMs = timeoutMs < Obd::TIMEOUT_MIN_MS ? Obd::TIMEOUT_MIN_MS
                   : timeoutMs > Obd::TIMEOUT_MAX_MS ? Obd::TIMEOUT_MAX_MS : timeoutMs;
        _queued = true;
        _st = Status::Waiting;
        return v;
    }

    // ---- Scheduler --------------------------------------------------------------------

    bool Scheduler::add(Port& p)
    {
        if (_n >= MAX_PORTS) return false;
        _ports[_n++] = &p;
        return true;
    }

    void Scheduler::hold(uint32_t ecu, uint32_t untilMs)
    {
        if (ecu == Obd::FUNCTIONAL) ecu = 0x7E0;            // the engine answers OBD-II here
        Hold* free = nullptr;
        for (Hold& h : _holds) {
            if (h.ecu == ecu) { h.until = untilMs; return; }
            if (!free && !h.ecu) free = &h;
        }
        if (!free) {                                          // the oldest goes
            free = &_holds[0];
            for (Hold& h : _holds) if ((int32_t)(h.until - free->until) < 0) free = &h;
        }
        free->ecu = ecu;
        free->until = untilMs;
    }

    bool Scheduler::held(uint32_t ecu, uint32_t now) const
    {
        for (const Hold& h : _holds)
            if (h.ecu == ecu && (int32_t)(h.until - now) > 0) return true;
        return false;
    }

    bool Scheduler::leased(uint32_t now) const
    {
        for (uint32_t u : _lease) if (u && (int32_t)(u - now) > 0) return true;
        return false;
    }

    bool Scheduler::ensureTx(uint32_t now)
    {
        if (_tx) return true;
        if (!_txFn || !_txFn(true, now, _ctx)) return false;
        _tx = true;
        ++_st.txOn;
        return true;
    }

    bool Scheduler::busy() const
    {
        if (_cur) return true;
        for (uint8_t i = 0; i < _n; ++i) if (_ports[i]->_queued) return true;
        return false;
    }

    void Scheduler::frame(uint32_t id, const uint8_t* d, uint8_t len, uint32_t now)
    {
        _anyFrame = true;
        _lastFrameMs = now;
        if (_cur && _tp.wants(id)) _tp.onFrame(id, d, len, now);
    }

    void Scheduler::finish(uint32_t)
    {
        Port& p = *_cur;
        p._st = _tp.status();
        p._nrc = _tp.nrc();
        p._len = _tp.replyLen();
        p._respId = _tp.respId();
        _tp.clear();
        _cur = nullptr;
    }

    void Scheduler::failQueued(const char* why)
    {
        for (uint8_t i = 0; i < _n; ++i)
            if (_ports[i]->_queued) { _ports[i]->fail(Port::Status::SendFailed, why); ++_st.gated; }
    }

    void Scheduler::tick(uint32_t now, bool trial, bool fault, bool transmitting)
    {
        _tx = transmitting;
        _tp.tick(now);
        if (_cur && _tp.status() != IsoTp::Status::Waiting) finish(now);

        // The gates, for every request: nothing on a quiet bus (nobody would
        // ACK), after a fault, or on an image's trial run.
        const char* gate = trial ? "trial" : fault ? "fault" : quiet(now) ? "quiet" : nullptr;
        if (gate) {
            failQueued(gate);
            if (_tx && !_cur && !fault && _txFn && _txFn(false, now, _ctx)) { _tx = false; ++_st.txOff; }
            return;
        }

        if (!_cur) {
            for (uint8_t i = 0; i < _n; ++i) {
                Port& p = *_ports[i];
                if (!p._queued) continue;
                if (_excl && &p != _excl) continue;            // the sweep alone
                if (!p._app && held(p._tx, now)) continue;     // the app talks to this ECU: wait
                if (!_bucket.take((uint16_t)(Obd::framesFor(p._n) + 1), now)) break;   // our pace: later
                if (!_tx) {
                    if (!_txFn || !_txFn(true, now, _ctx)) { p.fail(Port::Status::SendFailed, "tx"); ++_st.gated; break; }
                    _tx = true;
                    ++_st.txOn;
                }
                p._queued = false;
                _tp.setRoom(p._room, p._cap);
                _cur = &p;
                _curAt = now;
                ++_st.sent;
                if (p._app && p._holds) hold(p._tx, now + APP_HOLD_MS);
                if (!_tp.start(p._tx, p._rx, p._req, p._n, now, p._timeoutMs)) finish(now);   // SendFailed
                break;
            }
        }

        // Normal mode ends with the last lease, when nothing waits.
        if (_tx && !busy() && !leased(now) && _txFn && _txFn(false, now, _ctx)) { _tx = false; ++_st.txOff; }
    }
}
