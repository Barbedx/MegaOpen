#include "LinkSession.h"
#if FEATURE_APP_LINK
#include <Arduino.h>
#include <ArduinoJson.h>
#include <string.h>
#include <fcntl.h>
#include "lwip/sockets.h"
#include "../Version.h"
#include "../boot/BootLogic.h"
#if FEATURE_RECOVERY
#include "../boot/CrashGuard.h"
#endif
#include "../app/CarTask.h"
#include "../app/Rings.h"
#include "../app/Blackbox.h"
#if FEATURE_DIAG
#include "../app/CarDiag.h"
#include "../app/ObdElm.h"
#endif
#include <esp_timer.h>
#include "../app/HuBright.h"
#include "../media/AppBeat.h"
#include "../utils/FlashGate.h"
#include "../utils/LogBus.h"
#include "../utils/PsHeap.h"
#include "../utils/WallClock.h"

namespace Link
{
    // The app sent a frame lately (it pings every second).
    bool Session::hostLive() const { return _anyRx && millis() - _lastRx < ALIVE_MS; }

    bool Session::alive() const { return _up && hostLive(); }

    bool Session::busy() const
    {
        for (const auto& c : _ch) if (c.fd >= 0) return true;
#if FEATURE_RINGS
        if (_pull.on || _lwOn || App::Rings::liveOn()) return true;
#endif
        return !txIdle();
    }

    // ---- out ----------------------------------------------------------------
    // Nothing here waits (R2). The frame being written keeps its offset and
    // goes on next pass; the give-up is counted across passes. A host that
    // stops reading is given TX_GIVE_UP_MS (a flash write stalls the board
    // itself for half a second, and a frame given up half-written costs the
    // app its response). An app that has gone quiet (no frame in ALIVE_MS:
    // it died, or was closed, with the transport still up) reads nothing:
    // the full 3 s a frame for it kept this task from reading the next app's
    // HELLO (the car's "USB: failed, write", boot 192, 2026-10-28). Its
    // frames wait TX_GONE_MS, then are dropped.
    bool Session::fill(Out& o, uint8_t type, uint8_t flags, uint16_t chan, const uint8_t* p, size_t len)
    {
        size_t n = encode(type, flags, chan, p, len, o.buf);
        if (!n) return false;
        const size_t pad = _pipe.pad(n);   // the USB filler: at most 1, buf has MAX_FRAME + 1
        memset(o.buf + n, 0, pad);
        n += pad;
        o.n = (uint16_t)n;
        o.at = 0;
        o.type = type;
        o.flags = flags;
        o.chan = chan;
        return true;
    }

    bool Session::control(uint8_t type, uint8_t flags, uint16_t chan, const uint8_t* p, size_t len)
    {
        if (!_up) return false;
        if (_ctlN == CTL_SLOTS) { ++_st.dropped; return false; }
        Out& o = _ctl[(_ctlHead + _ctlN) % CTL_SLOTS];
        if (!fill(o, type, flags, chan, p, len)) return false;
        ++_ctlN;
        return true;
    }

    bool Session::controlText(uint8_t type, uint16_t chan, const char* s)
    {
        return control(type, FIN, chan, (const uint8_t*)s, strlen(s));
    }

    // No progress since _txSince: given up yet? True when it was.
    bool Session::txStalled(uint32_t t)
    {
        const uint32_t w = t - _txSince;
        if (w > _st.txWaitMax) _st.txWaitMax = w;
        const bool talking = _pipe.cutWhileTalking() && _st.rxFrames != _txRx && w > TX_RX_WAITING_MS;
        if (w <= (hostLive() ? TX_GIVE_UP_MS : TX_GONE_MS) && !talking) return false;
        txDone(false);
        return true;
    }

    // The frame being written is out (ok) or given up.
    void Session::txDone(bool ok)
    {
        Out& o = *_cur;
        _cur = nullptr;
        const uint8_t type = o.type, flags = o.flags;
        const uint16_t chan = o.chan, n = o.n, at = o.at;
        o.n = 0;
        if (&o != &_data) { _ctlHead = (uint8_t)((_ctlHead + 1) % CTL_SLOTS); --_ctlN; }
        if (ok) {
            ++_st.txFrames;
            _st.txBytes += n;
            if (type == EVENT) ++_st.events;
            return;
        }
        if (at) ++_st.cut; else ++_st.dropped;
        switch (type) {
            // Cut or not sent: the app hears 91 (if the link is back), never silence.
            case HTTP_RESP:
                if (!(flags & FIN) && chanOf(chan) < CHANS && _ch[chanOf(chan)].id == reqOf(chan)) fail(chanOf(chan), "send");
                break;
            case HELLO_ACK:
                ++_st.helloAckFails;
                LOGW("link", "%s: HELLO_ACK not sent (%s, wait %lu ms)", tag(), at ? "cut" : "dropped",
                     (unsigned long)_st.txWaitMax);
                break;
            default: break;
        }
    }

    // The next data frame (mo-protocol-2.0.md §16): the last words (control,
    // right after HELLO_ACK), the live CAN batch, then the channels' answers
    // and the alerts in turns, so neither waits out a long one of the other;
    // ring data only when none of these has anything, paced.
    namespace
    {
        KnobTakeFn s_knobTake = nullptr;
        LedsFn     s_leds = nullptr;
    }
    void setKnobHooks(KnobTakeFn take, LedsFn leds) { s_knobTake = take; s_leds = leds; }

    namespace { FactoryFn s_factory = nullptr; }
    void setFactoryReset(FactoryFn fn) { s_factory = fn; }

    // SIG_SET: every entry on its own; the taken ones go to the car task.
    void Session::sigSet(const Frame& f)
    {
        SigEntry e[SIG_SET_MAX];
        const SigSetParse r = parseSigSet(f.payload, f.len, e);
        if (r.code == Result::Bad) return result(f.type, f.chan, Result::Bad);
        uint32_t mask = r.mask;
        bool full = false;
        for (uint8_t i = 0; i < r.n; ++i) {
            if (!e[i].taken) continue;
            const bool ok = e[i].clear ? App::Car::appClear(e[i].sig) : App::Car::appSet(e[i].sig, e[i].value);
            if (!ok) { mask |= 1u << i; full = true; }
        }
        Result code = r.code;
        if (code == Result::Ok && full) code = Result::Busy;
        result(f.type, f.chan, code, mask);
    }

    void Session::ledsFrame(const Frame& f)
    {
        if (!s_leds) return result(f.type, f.chan, Result::NoCap);
        Knobs::LedCmd c;
        if (!Knobs::parseLeds(f.payload, f.len, c)) return result(f.type, f.chan, Result::Bad);
        s_leds(c);
        result(f.type, f.chan, Result::Ok);
    }

    // «Тест протитуманок» (§14b): start, stop, or "the app is still here"; the
    // answer is always how it stands.
    void Session::fogTest(const Frame& f)
    {
#if FEATURE_DIAG
        if (f.len < 1 || f.payload[0] > 2) return result(f.type, f.chan, Result::Bad);
        if (f.payload[0] == 1) App::CarDiag::fogStart();
        else if (f.payload[0] == 0) App::CarDiag::fogStop(Diag::FogTest::Why::Stopped);
        else App::CarDiag::fogKeep();
        App::CarDiag::FogView v;
        App::CarDiag::fogView(v);
        FogStat s;
        s.state = v.state;
        s.why = (uint8_t)v.why;
        s.period = v.period;
        s.tecNow = v.tecNow;
        s.tec = v.tec;
        s.rec = v.rec;
        s.leftMs = v.leftMs;
        s.sent = v.st.sent;
        s.uch = v.st.uch;
        s.upc = v.st.upc;
        s.upcOn = v.st.upcOn;
        s.changes = v.st.changes;
        uint8_t p[FOG_STAT_LEN];
        fogStatPayload(s, p);
        control(FOG_STAT, FIN, f.chan, p, sizeof(p));
#else
        result(f.type, f.chan, Result::NoCap);
#endif
    }

    bool Session::knobOne()
    {
        if (!_hello || !s_knobTake) return false;
        Knobs::KnobRec r[Knobs::KNOB_MAX];
        const uint8_t n = s_knobTake(r);
        if (!n) return false;
        for (uint8_t i = 0; i < n; ++i) Knobs::knobRecPayload(r[i], _body + i * Knobs::KNOB_REC_LEN);
        return fill(_data, KNOB, FIN, 0, _body, (size_t)n * Knobs::KNOB_REC_LEN);
    }

    bool Session::nextData(uint32_t now)
    {
        if (lastWordsOne() || diagOne() || knobOne() || elmOne() || liveOne()) return true;
        for (uint8_t k = 0; k < 2; ++k) {
            const uint8_t p = (uint8_t)((_rr + k) % 2);
            if (p == 0 ? pumpOne(now) : eventOne(now)) {
                _rr = (uint8_t)((p + 1) % 2);
                return true;
            }
        }
        return ringOne(now);
    }

    // ---- protocol 3: last words, live CAN, rings ------------------------------
    bool Session::lastWordsOne()
    {
        if (!_lwOn) return false;
        const char* lw = nullptr;
        const size_t n = App::Rings::lastWords(lw);
        if (!lw || _lwAt >= n) { _lwOn = false; return false; }
        const size_t k = n - _lwAt < MAX_PAYLOAD ? n - _lwAt : MAX_PAYLOAD;
        const bool last = _lwAt + k >= n;
        if (!fill(_data, LAST_WORDS, last ? FIN : 0, _lwIdx, (const uint8_t*)lw + _lwAt, k)) return false;
        _lwAt += (uint32_t)k;
        ++_lwIdx;
        if (last) _lwOn = false;
        return true;
    }

    bool Session::liveOne()
    {
#if FEATURE_RINGS
        if (!_hello) return false;
        const size_t n = App::Rings::liveTake((uint64_t)esp_timer_get_time(), _body);
        if (!n) return false;
        return fill(_data, CAN_FRAMES, FIN, _liveSeq++, _body, n);
#else
        return false;
#endif
    }

    bool Session::ringOne(uint32_t now)
    {
#if FEATURE_RINGS
        if (!_pull.on || !_hello || !_pacer.may(now)) return false;
        if (_pull.bb) return bbOne(now);
        const uint32_t want = _pull.left < RING_DATA_MAX ? _pull.left : (uint32_t)RING_DATA_MAX;
        uint32_t n = 0;
        bool closed = false;
        const ::Rings::Res r = App::Rings::read(_pull.ring, _pull.seg, _pull.off, _body + RING_DATA_HEAD, want, n, closed);
        if (r != ::Rings::Res::Ok) {
            // Overwritten mid-pull: what was sent stays, the rest is gone.
            _pull.on = false;
            result(RING_PULL, _pull.chan, r == ::Rings::Res::Gone ? Result::Gone : Result::Range);
            return false;
        }
        // The end: the segment's (closed), the newest one's for now, or maxBytes.
        const bool fin = n < want || n == _pull.left;
        ringDataHead(_pull.ring, closed ? RING_CLOSED : 0, _pull.seg, _pull.off, _body);
        if (!fill(_data, RING_DATA, fin ? FIN : 0, _pull.chan, _body, RING_DATA_HEAD + n)) return false;
        _pacer.spent(now, (uint32_t)(RING_DATA_HEAD + n));
        _pull.off += n;
        _pull.left -= n;
        if (fin) _pull.on = false;
        return true;
#else
        (void)now;
        return false;
#endif
    }

    void Session::canStart(const Frame& f)
    {
#if FEATURE_RINGS
        LiveCfg c;
        if (!parseCanStart(f.payload, f.len, c)) return result(f.type, f.chan, Result::Bad);
        App::Rings::liveStart(c);
        _liveSeq = 0;
        LOGI("link", "%s: live CAN on (buses %u, tx %u, %u ms)", tag(), (unsigned)c.buses, (unsigned)(c.flags & 1),
             (unsigned)c.batchMs);
        result(f.type, f.chan, Result::Ok);
#else
        result(f.type, f.chan, Result::NoCap);
#endif
    }

    void Session::ringStat(const Frame& f)
    {
#if FEATURE_RINGS
        RingInfo i;
        if (f.len < 1 || !App::Rings::info(f.payload[0], i)) return result(f.type, f.chan, Result::Bad);
        uint8_t p[RING_INFO_LEN];
        ringInfoPayload(i, p);
        control(RING_INFO, FIN, f.chan, p, sizeof(p));
#else
        result(f.type, f.chan, Result::NoCap);
#endif
    }

    void Session::ringPull(const Frame& f)
    {
#if FEATURE_RINGS
        RingPull rp;
        if (!parseRingPull(f.payload, f.len, rp)) return result(f.type, f.chan, Result::Bad);
        // A new pull (either ring) ends the current one; its frames stop without FIN.
        _pull.on = false;
        uint32_t n = 0;
        bool closed = false;
        const ::Rings::Res r = App::Rings::read(rp.ring, rp.seg, rp.offset, _body, 0, n, closed);
        if (r != ::Rings::Res::Ok)
            return result(f.type, f.chan, r == ::Rings::Res::Gone ? Result::Gone : Result::Range);
        _pull.bb = false;
        _pull.ring = rp.ring;
        _pull.chan = f.chan;
        _pull.seg = rp.seg;
        _pull.off = rp.offset;
        _pull.left = rp.maxBytes ? rp.maxBytes : UINT32_MAX;
        _pull.on = true;
#else
        result(f.type, f.chan, Result::NoCap);
#endif
    }

    void Session::ringAck(const Frame& f)
    {
#if FEATURE_RINGS
        uint8_t ring;
        uint32_t seg;
        if (!parseRingAck(f.payload, f.len, ring, seg)) return result(f.type, f.chan, Result::Bad);
        const ::Rings::Res r = App::Rings::ack(ring, seg);
        result(f.type, f.chan, r == ::Rings::Res::Ok ? Result::Ok : Result::Range);
#else
        result(f.type, f.chan, Result::NoCap);
#endif
    }

    // ---- protocol 3: the blackbox (§9) -----------------------------------------------
    void Session::bbList(const Frame& f)
    {
#if FEATURE_BLACKBOX
        if (!App::Blackbox::on()) return result(f.type, f.chan, Result::NoCap);
        BbEntry e[App::Blackbox::SLOTS];
        const uint8_t n = App::Blackbox::list(e, App::Blackbox::SLOTS);
        uint8_t p[BB_INFO_HEAD + App::Blackbox::SLOTS * BB_ENTRY_LEN];
        bbInfoHead(n, p);
        for (uint8_t i = 0; i < n; ++i) bbEntryPayload(e[i], p + BB_INFO_HEAD + i * BB_ENTRY_LEN);
        control(BB_INFO, FIN, f.chan, p, BB_INFO_HEAD + (size_t)n * BB_ENTRY_LEN);
#else
        result(f.type, f.chan, Result::NoCap);
#endif
    }

    void Session::bbPull(const Frame& f)
    {
#if FEATURE_BLACKBOX
        if (!App::Blackbox::on()) return result(f.type, f.chan, Result::NoCap);
        BbPull bp;
        if (!parseBbPull(f.payload, f.len, bp)) return result(f.type, f.chan, Result::Bad);
        // One pull for the rings and the blackbox: a new one ends the current one.
        _pull.on = false;
        uint32_t n = 0, total = 0;
        const ::Rings::Res r = App::Blackbox::read(bp.slot, bp.seq, bp.offset, _body, 0, n, total);
        if (r != ::Rings::Res::Ok)
            return result(f.type, f.chan, r == ::Rings::Res::Gone ? Result::Gone : Result::Range);
        _pull.bb = true;
        _pull.ring = bp.slot;
        _pull.seg = bp.seq;
        _pull.chan = f.chan;
        _pull.off = bp.offset;
        _pull.left = bp.maxBytes ? bp.maxBytes : UINT32_MAX;
        _pull.on = true;
#else
        result(f.type, f.chan, Result::NoCap);
#endif
    }

    bool Session::bbOne(uint32_t now)
    {
#if FEATURE_BLACKBOX
        const uint32_t want = _pull.left < BB_DATA_MAX ? _pull.left : (uint32_t)BB_DATA_MAX;
        uint32_t n = 0, total = 0;
        const ::Rings::Res r = App::Blackbox::read(_pull.ring, _pull.seg, _pull.off, _body + BB_DATA_HEAD, want, n, total);
        if (r != ::Rings::Res::Ok) {
            // Acked and erased under the pull: what was sent stays, the rest is gone.
            _pull.on = false;
            result(BB_PULL, _pull.chan, r == ::Rings::Res::Gone ? Result::Gone : Result::Range);
            return false;
        }
        // The slot's end, or maxBytes.
        const bool fin = _pull.off + n >= total || n == _pull.left;
        bbDataHead(_pull.ring, _pull.off, _body);
        if (!fill(_data, BB_DATA, fin ? FIN : 0, _pull.chan, _body, BB_DATA_HEAD + n)) return false;
        _pacer.spent(now, (uint32_t)(BB_DATA_HEAD + n));
        _pull.off += n;
        _pull.left -= n;
        if (fin) _pull.on = false;
        return true;
#else
        (void)now;
        return false;
#endif
    }

    void Session::bbAck(const Frame& f)
    {
#if FEATURE_BLACKBOX
        if (!App::Blackbox::on()) return result(f.type, f.chan, Result::NoCap);
        uint8_t slot;
        uint32_t seq;
        if (!parseBbAck(f.payload, f.len, slot, seq)) return result(f.type, f.chan, Result::Bad);
        result(f.type, f.chan, App::Blackbox::ack(slot, seq) ? Result::Ok : Result::Gone);
#else
        result(f.type, f.chan, Result::NoCap);
#endif
    }

    void Session::bbSave(const Frame& f)
    {
#if FEATURE_BLACKBOX
        uint32_t seq = 0;
        switch (App::Blackbox::save(::Rings::Bb::Event::App, seq)) {
            case App::Blackbox::Save::Ok:     return result(f.type, f.chan, Result::Ok, seq);
            case App::Blackbox::Save::NoSlot: return result(f.type, f.chan, Result::NoSlot);
            case App::Blackbox::Save::Busy:   return result(f.type, f.chan, Result::Busy);
            case App::Blackbox::Save::Off:    break;
        }
#endif
        result(f.type, f.chan, Result::NoCap);
    }

    // ---- protocol 3: the diagnostic request, the ELM channel ---------------------
    void Session::diagRefuse(uint16_t chan, uint8_t code)
    {
        uint8_t p[DIAG_RESP_HEAD];
        bool last;
        diagRespFrame(3 /* refused */, code, 0, 0, 0, nullptr, p, last);
        control(DIAG_RESP, FIN, chan, p, sizeof(p));
    }

    void Session::diagReq(const Frame& f)
    {
#if FEATURE_DIAG
        DiagReq q;
        if (!parseDiagReq(f.payload, f.len, q)) return result(f.type, f.chan, Result::Bad);
        // One of ours in flight: the next one is refused, never queued.
        if (_diag.on) return diagRefuse(f.chan, (uint8_t)Diag::Refusal::Busy);
        const Diag::Refusal r = App::CarDiag::submit(App::CarDiag::Who::Link, q.tx, q.rx, q.req, q.n, q.timeoutMs);
        if (r != Diag::Refusal::None) return diagRefuse(f.chan, (uint8_t)r);
        _diag.on = true;
        _diag.chan = f.chan;
        _diag.off = 0;
#else
        result(f.type, f.chan, Result::NoCap);
#endif
    }

    bool Session::diagOne()
    {
#if FEATURE_DIAG
        if (!_diag.on) return false;
        Diag::DiagResult res;
        const uint8_t* rep = nullptr;
        if (!App::CarDiag::poll(App::CarDiag::Who::Link, res, rep)) return false;
        bool last = false;
        const size_t n = diagRespFrame((uint8_t)res.st, res.code, res.len, _diag.off, res.respId, rep, _body, last);
        if (!fill(_data, DIAG_RESP, last ? FIN : 0, _diag.chan, _body, n)) return false;
        _diag.off = (uint16_t)(_diag.off + (n - DIAG_RESP_HEAD));
        if (last) {
            App::CarDiag::release(App::CarDiag::Who::Link);
            _diag.on = false;
        }
        return true;
#else
        return false;
#endif
    }

    bool Session::elmOne()
    {
#if FEATURE_DIAG
        if (!_hello || !App::ObdElm::isOpen()) return false;
        const size_t n = App::ObdElm::output(_body, MAX_PAYLOAD);
        if (!n) return false;
        return fill(_data, ELM_OUT, elmPrompt(_body, n) ? FIN : 0, 0, _body, n);
#else
        return false;
#endif
    }

    void Session::elmFrame(const Frame& f)
    {
#if FEATURE_DIAG
        switch (f.type) {
            case ELM_OPEN:
                if (!App::ObdElm::open()) return result(f.type, f.chan, Result::NoCap);
                return result(f.type, f.chan, Result::Ok);
            case ELM_IN:
                if (!App::ObdElm::isOpen()) return result(f.type, f.chan, Result::State);
                App::ObdElm::input(f.payload, f.len);
                return;
            case ELM_CLOSE:
                App::ObdElm::close();
                return result(f.type, f.chan, Result::Ok);
            default: return;
        }
#else
        result(f.type, f.chan, Result::NoCap);
#endif
    }

    // Per session (§2): a new HELLO or the link down ends the live stream and
    // the pull; acks stay.
    void Session::dropSession()
    {
#if FEATURE_RINGS
        App::Rings::liveStop();
#endif
        _pull.on = false;
        _lwOn = false;
        _lwAt = 0;
        _lwIdx = 0;
#if FEATURE_DIAG
        // A request in flight finishes on the bus; its reply is dropped.
        if (_diag.on) App::CarDiag::release(App::CarDiag::Who::Link);
        App::ObdElm::close();
        App::CarDiag::fogStop(Diag::FogTest::Why::Link);
#endif
        _diag.on = false;
        // The rings are the board's again, and the knob events of a gone app go.
        if (s_leds) {
            Knobs::LedCmd off;
            off.knobs = 3;
            s_leds(off);
        }
        if (s_knobTake) { Knobs::KnobRec r[Knobs::KNOB_MAX]; while (s_knobTake(r)) {} }
    }

    // Control first, at frame boundaries; then data. As much as the pipe
    // takes now, at most TX_FRAMES_PASS frames.
    void Session::txService()
    {
        const uint32_t now = millis();
        for (uint8_t k = 0; k < TX_FRAMES_PASS; ++k) {
            if (!_cur) {
                if (_ctlN) _cur = &_ctl[_ctlHead];
                // A restart answered: no new data, the RESULT goes out alone.
                else if (_data.n || (_rebootTo == 0xFF && nextData(now))) _cur = &_data;
                else return;
                _txSince = millis();
                _txRx = _st.rxFrames;
            }
            Out& o = *_cur;
            if (o.at == 0 && !_pipe.ready()) {
                if (txStalled(millis())) continue;
                return;
            }
            const size_t w = _pipe.write(o.buf + o.at, o.n - o.at);
            if (w) {
                FlashGate::moved();
                o.at = (uint16_t)(o.at + w);
                _txSince = millis();
                _txRx = _st.rxFrames;
            }
            if (o.at >= o.n) { txDone(true); continue; }
            if (w) return;                       // the pipe is full: next pass
            if (!txStalled(millis())) return;
        }
    }

    // ---- channels -------------------------------------------------------------
    void Session::closeChan(uint16_t c)
    {
        if (c >= CHANS || _ch[c].fd < 0) return;
        ::close(_ch[c].fd);
        _ch[c].fd = -1;
        _ch[c].connecting = false;
        _ch[c].reqN = _ch[c].reqAt = 0;
    }

    void Session::fail(uint16_t c, const char* why)
    {
        closeChan(c);
        ++_st.fails;
        controlText(HTTP_FAIL, tagOf(c), why);
    }

    void Session::closeAll()
    {
        for (uint16_t c = 0; c < CHANS; ++c) closeChan(c);
    }

    // Non-blocking: connect() goes on in sockService.
    bool Session::openChan(uint16_t c)
    {
        const int fd = ::socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
        if (fd < 0) return false;
        fcntl(fd, F_SETFL, fcntl(fd, F_GETFL, 0) | O_NONBLOCK);
        struct sockaddr_in a;
        memset(&a, 0, sizeof(a));
        a.sin_family = AF_INET;
        a.sin_port = htons(80);
        a.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
        const int cr = ::connect(fd, (struct sockaddr*)&a, sizeof(a));
        if (cr != 0 && errno != EINPROGRESS) {
            ::close(fd);
            return false;
        }
        Chan& ch = _ch[c];
        ch.fd = fd;
        ch.connecting = cr != 0;
        ch.since = ch.lastMs = millis();
        ch.reqN = ch.reqAt = 0;
        ++_st.reqs;
        return true;
    }

    bool Session::reqWaiting() const
    {
        for (const auto& c : _ch) if (c.fd >= 0 && c.reqAt < c.reqN) return true;
        return false;
    }

    // The channel's request bytes to the server, as many as it takes now.
    void Session::reqFlush(uint16_t c, uint32_t now)
    {
        Chan& ch = _ch[c];
        while (ch.fd >= 0 && !ch.connecting && ch.reqAt < ch.reqN) {
            const int w = ::send(ch.fd, ch.req + ch.reqAt, ch.reqN - ch.reqAt, MSG_DONTWAIT);
            if (w > 0) {
                ch.reqAt = (uint16_t)(ch.reqAt + w);
                if (now - ch.since > _st.sockSendMax) _st.sockSendMax = now - ch.since;
                ch.since = now;
                continue;
            }
            if (w < 0 && (errno == EAGAIN || errno == EWOULDBLOCK)) {
                if (now - ch.since > SOCK_GIVE_UP_MS) fail(c, "send");
                return;
            }
            fail(c, "send");
            return;
        }
        if (ch.fd >= 0 && ch.reqAt >= ch.reqN) ch.reqN = ch.reqAt = 0;
    }

    // connect() done yet, then the request bytes.
    void Session::sockService(uint32_t now)
    {
        for (uint16_t c = 0; c < CHANS; ++c) {
            Chan& ch = _ch[c];
            if (ch.fd < 0) continue;
            if (ch.connecting) {
                fd_set w;
                FD_ZERO(&w);
                FD_SET(ch.fd, &w);
                struct timeval tv = {0, 0};
                if (::select(ch.fd + 1, nullptr, &w, nullptr, &tv) <= 0) {
                    if (now - ch.since > SOCK_GIVE_UP_MS) fail(c, "connect");
                    continue;
                }
                int err = 0;
                socklen_t l = sizeof(err);
                getsockopt(ch.fd, SOL_SOCKET, SO_ERROR, &err, &l);
                if (now - ch.since > _st.connectMax) _st.connectMax = now - ch.since;
                if (err) { fail(c, "connect"); continue; }
                ch.connecting = false;
                ch.since = now;
            }
            reqFlush(c, now);
        }
    }

    void Session::onRequest(const Frame& f)
    {
        const uint16_t c = chanOf(f.chan);
        if (c >= CHANS) { controlText(HTTP_FAIL, f.chan, "busy"); ++_st.fails; return; }
        _ch[c].id = reqOf(f.chan);
        if (_ch[c].fd < 0 && !openChan(c)) { fail(c, "connect"); return; }
        Chan& ch = _ch[c];
        if (ch.reqAt) {
            memmove(ch.req, ch.req + ch.reqAt, ch.reqN - ch.reqAt);
            ch.reqN = (uint16_t)(ch.reqN - ch.reqAt);
            ch.reqAt = 0;
        }
        // Never full: the pipe is not read while bytes wait (Chan).
        if (ch.reqN + f.len > sizeof(ch.req)) { fail(c, "send"); return; }
        const uint32_t now = millis();
        if (!ch.reqN && !ch.connecting) ch.since = now;
        memcpy(ch.req + ch.reqN, f.payload, f.len);
        ch.reqN = (uint16_t)(ch.reqN + f.len);
        ch.lastMs = now;
        reqFlush(c, now);
    }

    // Server to app: one recv into the data frame; the server closing is FIN.
    bool Session::pumpOne(uint32_t now)
    {
        for (uint16_t k = 0; k < CHANS; ++k) {
            const uint16_t c = (uint16_t)((_pumpC + k) % CHANS);
            Chan& ch = _ch[c];
            if (ch.fd < 0 || ch.connecting) continue;
            const int r = ::recv(ch.fd, _body, sizeof(_body), MSG_DONTWAIT);
            if (r >= 0) {
                if (r) ch.lastMs = now;
                else closeChan(c);
                fill(_data, HTTP_RESP, r ? 0 : FIN, tagOf(c), _body, (size_t)r);
                _pumpC = (uint8_t)((c + 1) % CHANS);
                return true;
            }
            if (errno != EAGAIN && errno != EWOULDBLOCK) fail(c, "recv");
            else if (ch.reqAt >= ch.reqN && (int32_t)(now - ch.lastMs) > (int32_t)IDLE_MS)   // signed: a request may have opened it after `now`
                fail(c, "timeout");
        }
        return false;
    }

    // ---- control ------------------------------------------------------------
    void Session::hello(const Frame& f)
    {
        {
            JsonDocument a;
            if (!deserializeJson(a, f.payload, f.len) && a["time"].is<int64_t>())
                WallClock::fromApp(a["time"].as<int64_t>(), tag());
        }
        JsonDocument d;
        d["proto"] = PROTO;
        d["fw"] = MEGAOPEN_VERSION;
        // An rc carries its final's version: only the tag tells rc1 from rc2 ("" for a local build).
        d["tag"] = MegaOpen::releaseTag();
        d["build"] = MegaOpen::buildId();
        d["name"] = _name.c_str();
        d["chans"] = CHANS;
        d["upMs"] = millis();
        d["via"] = tag();
        // Protocol 3's boot keys (mo-protocol-2.0.md §3), the ones this image has.
        d["boot"] = MegaOpen::bootNo();
        d["image"] = "main";
#if FEATURE_RECOVERY
        d["reset"] = Boot::resetName(Boot::CrashGuard::resetReason());
        d["crashes"] = Boot::CrashGuard::count();
#else
        d["reset"] = Boot::resetName((int)esp_reset_reason());
        d["crashes"] = 0;
#endif
        {
            JsonArray caps = d["caps"].to<JsonArray>();
            caps.add("http");
#if FEATURE_RINGS
            caps.add("can");
            caps.add("ring");
            JsonArray rings = d["rings"].to<JsonArray>();
            static const char* const NAMES[2] = {"can", "log"};
            for (uint8_t id = 0; id < 2; ++id) {
                RingInfo i;
                if (!App::Rings::info(id, i)) continue;
                JsonObject o = rings.add<JsonObject>();
                o["id"] = id;
                o["name"] = NAMES[id];
                o["seg"] = App::Rings::segBytes(id);
                o["size"] = App::Rings::ringBytes(id);
                o["small"] = id == 0 && App::Rings::small();
                o["oldest"] = i.oldest;
                o["newest"] = i.newest;
                o["lost"] = i.lost;
                o["lostFrames"] = i.lostFrames;
            }
#endif
#if FEATURE_BLACKBOX
            if (App::Blackbox::on()) {
                caps.add("bb");
                BbEntry e[App::Blackbox::SLOTS];
                const uint8_t n = App::Blackbox::list(e, App::Blackbox::SLOTS);
                uint8_t dumped = 0;
                for (uint8_t i = 0; i < n; ++i)
                    if (e[i].state == (uint8_t)::Rings::Bb::State::Dumped) ++dumped;
                JsonObject bb = d["bb"].to<JsonObject>();
                bb["slots"] = App::Blackbox::SLOTS;
                bb["dumped"] = dumped;
            }
#endif
#if FEATURE_DIAG
            caps.add("diag");
            caps.add("elm");
            caps.add("fog");
#endif
            caps.add("sig");   // SIG_SET goes to the car task in every main image
            if (s_knobTake) caps.add("knob");
            if (s_leds) caps.add("leds");
        }
#if FEATURE_DIAG
        {
            // The engine's stop-frame (decision 9): the last one this boot, its
            // reply kept for the blackbox (mo-protocol-2.0.md §3 "stop").
            App::CarDiag::StopView v;
            App::CarDiag::stopView(v);
            JsonObject o = d["stop"].to<JsonObject>();
            o["on"] = v.on;
            o["n"] = v.reads;
            o["ev"] = v.event;
            o["upMs"] = v.upMs;
            o["st"] = v.st;
            o["len"] = v.len;
            o["dtc"] = v.dtcN;
        }
#endif
        const char* lw = nullptr;
        const size_t lwN = App::Rings::lastWords(lw);
        d["lw"] = lw ? lwN : 0;
        // Applink's stack is small; the reply is up to a frame.
        static char out[MAX_PAYLOAD];
        const size_t n = serializeJson(d, out, sizeof(out));
        // The alerts of the last half minute again (the app drops the ones it
        // said, by number): one that rose while the link was down is heard.
        _evSeq = App::Car::alertsReplayFrom(App::Car::ALERT_REPLAY_MS);
        _evMore = true;
        _brSent = -1;     // a new app: the screen level again
        closeAll();     // a new HELLO is a new app: its old requests are gone
        dropSession();
        _lwOn = lw && lwN;   // the last words again, right after HELLO_ACK
        // ... and the old app's data frame, unless half of it is out already.
        if (_data.n && !(_cur == &_data && _data.at)) {
            if (_cur == &_data) _cur = nullptr;
            _data.n = 0;
        }
        if (!_hello) LOGI("link", "%s: the app said HELLO", tag());
        _hello = true;
        ++_st.hellos;
        // The car (boot 291, 2026-11-22): HELLO in every 5 s, the app never
        // saw the answer. Whether it went out is the first question; a
        // give-up later is said by txDone.
        if (!control(HELLO_ACK, FIN, 0, (const uint8_t*)out, n)) {
            ++_st.helloAckFails;
            LOGW("link", "%s: HELLO_ACK not sent (%s)", tag(), _up ? "queue full" : "no host");
        }
    }

    void Session::result(uint8_t type, uint16_t chan, Result code, uint32_t arg)
    {
        uint8_t p[RESULT_LEN];
        resultPayload(type, code, arg, p);
        control(RESULT, FIN, chan, p, sizeof(p));
    }

    // REBOOT (mo-protocol-2.0.md §4): normal, or recovery (manual); start-main
    // is the recovery image's.
    void Session::reboot(const Frame& f)
    {
        if (f.len < 1) return result(f.type, f.chan, Result::Bad);
        const uint8_t to = f.payload[0];
        const bool here = to == (uint8_t)RebootTo::Normal ||
                          (FEATURE_RECOVERY && to == (uint8_t)RebootTo::Recovery);
        if (to > (uint8_t)RebootTo::StartMain) return result(f.type, f.chan, Result::Bad);
        if (!here) return result(f.type, f.chan, Result::State);
        result(f.type, f.chan, Result::Ok);
        LOGW("link", "%s: the app asked for a restart%s", tag(), to ? " into recovery" : "");
        _rebootTo = to;
        _rebootAt = millis();
    }

    // FACTORY (§4b): the word, then RESULT ok; the settings go right before
    // the restart, once the RESULT left (Link::rebootDue).
    void Session::factory(const Frame& f)
    {
        const size_t n = sizeof(FACTORY_WORD) - 1;
        if (f.len != n || memcmp(f.payload, FACTORY_WORD, n)) return result(f.type, f.chan, Result::Bad);
        if (!s_factory) return result(f.type, f.chan, Result::NoCap);
        result(f.type, f.chan, Result::Ok);
        LOGW("link", "%s: the app asked for a factory reset: the settings go, then a restart", tag());
        _wipe = true;
        _rebootTo = (uint8_t)RebootTo::Normal;
        _rebootAt = millis();
    }

    void Session::onFrame(const Frame& f)
    {
        ++_st.rxFrames;
        _lastRx = millis();
        _anyRx = true;
        switch (f.type) {
            case HELLO:      hello(f); break;
            case PING:       control(PONG, FIN, f.chan, f.payload, f.len); break;
            case HTTP_REQ:   onRequest(f); break;
            case HTTP_CLOSE:     // of the request it names: a stale one leaves the next alone
                if (chanOf(f.chan) < CHANS && _ch[chanOf(f.chan)].id == reqOf(f.chan)) closeChan(chanOf(f.chan));
                break;
            case BEAT:       AppBeat::feed(f.payload, f.len, millis()); break;
            case REBOOT:     reboot(f); break;
            case FACTORY:    factory(f); break;
            // The main image never writes itself (§5): the app restarts into recovery first.
            case OTA_BEGIN: case OTA_CHUNK: case OTA_END: case OTA_ABORT:
                result(f.type, f.chan, Result::NoCap);
                break;
            case CAN_START:  canStart(f); break;
            case CAN_STOP:
#if FEATURE_RINGS
                App::Rings::liveStop();
                result(f.type, f.chan, Result::Ok);
#else
                result(f.type, f.chan, Result::NoCap);
#endif
                break;
            case RING_STAT:  ringStat(f); break;
            case RING_PULL:  ringPull(f); break;
            case RING_ACK:   ringAck(f); break;
            case BB_LIST:    bbList(f); break;
            case BB_PULL:    bbPull(f); break;
            case BB_ACK:     bbAck(f); break;
            case BB_SAVE:    bbSave(f); break;
            case DIAG_REQ:   diagReq(f); break;
            case SIG_SET:    sigSet(f); break;
            case LEDS:       ledsFrame(f); break;
            case FOG_TEST:   fogTest(f); break;
            case ELM_OPEN: case ELM_IN: case ELM_CLOSE: elmFrame(f); break;
            default: break;        // an app newer than us: ignored
        }
    }

    namespace { BrightFn s_bright = nullptr; }
    void setBrightSource(BrightFn fn) { s_bright = fn; }

    // One event into the data frame: the screen level when it changed
    // (HuBright, at most every EVENT_MS), else one alert. An app gone
    // quiet: the alerts wait (_evSeq stays) for it or the next HELLO.
    bool Session::eventOne(uint32_t now)
    {
        if (!_hello || !hostLive()) return false;
        if (s_bright) {
            const int16_t b = s_bright(now);
            if (b >= 0 && b != _brSent && now - _brAt >= HuBright::EVENT_MS) {
                char out[32];
                const int len = snprintf(out, sizeof(out), "{\"t\":\"bright\",\"v\":%d}", (int)b);
                if (!fill(_data, EVENT, FIN, 0, (const uint8_t*)out, (size_t)len)) return false;
                _brSent = b;
                _brAt = now;
                return true;
            }
        }
        if (!_evMore && now - _evAt < EVENT_MS) return false;
        _evAt = now;
        App::Car::AlertEntry e;
        uint32_t last = 0;
        const uint8_t n = App::Car::alertsSince(_evSeq, &e, 1, last);
        if (last < _evSeq) _evSeq = 0;   // cannot happen without a reboot; be safe
        _evMore = n != 0;
        if (!n) return false;
        _evSeq = e.seq;
        JsonDocument d;
        JsonObject o = d.to<JsonObject>();
        o["t"] = "alert";
        o["upMs"] = now;                 // a reboot numbers the alerts from 1 again
        App::Car::alertJson(o, e, now);
        char out[320];
        const size_t len = serializeJson(d, out, sizeof(out));
        return fill(_data, EVENT, FIN, 0, (const uint8_t*)out, len);
    }

    void Session::down()
    {
        closeAll();
        dropSession();
        _parser.reset();
        _cur = nullptr;
        _data.n = 0;
        _ctlN = 0;
        _kickAgain = false;
        if (_hello) LOGI("link", "%s: the app is gone", tag());
        _hello = false;
        _anyRx = false;
    }

    void Session::service(uint32_t now)
    {
        const bool up = _pipe.up();
        if (up != _up) {
            _up = up;
            if (!up) down();
        }
        if (up) {
            sockService(now);
            // Not while a request waits for the server: the pipe holds the
            // rest (USB NAKs the host).
            size_t r;
            while (!reqWaiting() && (r = _pipe.read(_rx, sizeof(_rx))) > 0) {
                _st.rxBytes += r;
                FlashGate::moved();
                _parser.feed(_rx, r, frameCb, this);
            }
            txService();
            _kickAgain = _pipe.kick();
        }
        // REBOOT answered: done once the answer left, or REBOOT_MAX_MS
        // after it whether or not the link stayed up for it.
        const bool sent = !up || (txIdle() && _pipe.drained());
        if (_rebootTo != 0xFF && rebootDue(now, _rebootAt, sent)) {
            LOGW("link", "%s: restarting %lu ms after the answer (%s)", tag(), (unsigned long)(now - _rebootAt),
                 !up ? "link down" : sent ? "it left" : "not taken");
            if (_wipe && s_factory) s_factory();
#if FEATURE_RECOVERY
            if (_rebootTo == (uint8_t)RebootTo::Recovery) Boot::CrashGuard::restartRecovery();
#endif
            esp_restart();
        }
        uint8_t open = 0;
        for (const auto& c : _ch) open += c.fd >= 0;
        _st.open = open;
        _st.up = up;
        _st.hello = _hello;
        _st.bad = _parser.bad();
    }

    void Session::stats(SessionStats& out) const
    {
        out = _st;
        out.alive = alive();
        out.lastRxAgoMs = _anyRx ? millis() - _lastRx : UINT32_MAX;
    }
}
#endif
