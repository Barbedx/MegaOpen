#include "PanelSim.h"
#include <stdio.h>
#include <initializer_list>
#include <string.h>

namespace Bsim
{
    namespace
    {
        struct KeyName { PanelKey k; const char* n; };
        const KeyName KEYS[] = {
            {PanelKey::Load, "load"},       {PanelKey::SrcNext, "srcnext"}, {PanelKey::SrcPrev, "srcprev"},
            {PanelKey::VolUp, "volup"},     {PanelKey::VolDown, "voldown"}, {PanelKey::Pause, "pause"},
            {PanelKey::RollUp, "rollup"},   {PanelKey::RollDown, "rolldown"},
        };
        constexpr uint8_t PAD = 0xA3;   // the bench panel's filler

        Msg frame(uint16_t id, std::initializer_list<uint8_t> b)
        {
            Msg m;
            m.id = id;
            m.len = 8;
            uint8_t i = 0;
            for (uint8_t x : b) m.d[i++] = x;
            for (; i < 8; ++i) m.d[i] = PAD;
            return m;
        }

        // The printable runs of a payload (2+ characters), joined by '|'.
        void runs(const uint8_t* p, uint16_t n, char* out, size_t cap)
        {
            size_t k = 0;
            uint16_t i = 0;
            out[0] = 0;
            while (i < n) {
                uint16_t j = i;
                while (j < n && p[j] >= 0x20 && p[j] < 0x7F) ++j;
                if (j - i >= 2) {
                    // Trim the run's trailing spaces.
                    uint16_t e = j;
                    while (e > i && p[e - 1] == ' ') --e;
                    if (e > i) {
                        if (k && k + 1 < cap) out[k++] = '|';
                        for (uint16_t c = i; c < e && k + 1 < cap; ++c) out[k++] = (char)p[c];
                        out[k] = 0;
                    }
                }
                i = j + 1;
            }
        }

        void cells(const uint8_t* p, uint16_t n, char* out, size_t cap)
        {
            size_t k = 0;
            for (uint16_t i = 0; i < n && k + 1 < cap; ++i) out[k++] = (p[i] >= 0x20 && p[i] < 0x7F) ? (char)p[i] : '.';
            while (k && out[k - 1] == ' ') --k;
            out[k] = 0;
        }
    }

    bool panelKeyByName(const char* s, PanelKey& out)
    {
        for (const KeyName& k : KEYS)
            if (!strcmp(s, k.n)) { out = k.k; return true; }
        return false;
    }

    const char* panelKeyName(PanelKey k)
    {
        for (const KeyName& e : KEYS)
            if (e.k == k) return e.n;
        return "?";
    }

    const char* PanelSim::stateName(State s)
    {
        switch (s) {
            case State::Waking:     return "waking";
            case State::Opening:    return "opening";
            case State::Registered: return "registered";
            default:                return "off";
        }
    }

    void PanelSim::enter(State s, uint32_t now, Log& log)
    {
        if (s == _state) return;
        _state = s;
        _stateAt = now;
        if (s == State::Waking || s == State::Off) {
            _reg151 = _reg1F1 = false;
            _chanSent = false;
            _x[0].on = _x[1].on = false;
        }
        _nextWake = now;
        _nextPing = now + PING_MS;
        sayf(log, "PANEL state %s", stateName(s));
    }

    void PanelSim::setOn(bool on, uint32_t now)
    {
        struct Null : Log { void line(const char*) override {} } nul;
        if (on && _state == State::Off) enter(State::Waking, now, nul);
        if (!on) enter(State::Off, now, nul);
    }

    void PanelSim::ack(uint16_t id, Port& out) { out.send(frame((uint16_t)(id | 0x400), {0x74})); }
    void PanelSim::fc(uint16_t id, Port& out)  { ++flowCtl; out.send(frame((uint16_t)(id | 0x400), {0x30, 0x01, 0x00})); }

    void PanelSim::decode(uint16_t id, const uint8_t* p, uint16_t n, Log& log)
    {
        // p: the payload from its first byte (`10 len cmd ...` for a long one).
        glass.apply(id, p, n);
        char t[96];
        char line[140];
        if (n >= 3 && (p[0] & 0xF0) == 0x10) {
            const uint8_t cmd = p[2];
            const uint8_t* c = p + 2;          // the content, from the command byte
            const uint16_t cn = (uint16_t)(n - 2);
            if (cmd == 0x77 && cn >= 14) { cells(c + 6, 8, t, sizeof(t)); snprintf(line, sizeof(line), "PANEL text \"%s\"", t); }
            else if (cmd == 0x74 && cn > 6) { cells(c + 6, (uint16_t)(cn - 6), t, sizeof(t)); snprintf(line, sizeof(line), "PANEL popup \"%s\"", t); }
            else if (cmd == 0x76 && cn > 3) { cells(c + 3, (uint16_t)(cn - 3), t, sizeof(t)); snprintf(line, sizeof(line), "PANEL info \"%s\"", t); }
            else if (cmd == 0x21 && cn > 2) {
                runs(c + 2, (uint16_t)(cn - 2), t, sizeof(t));
                snprintf(line, sizeof(line), "PANEL screen %03X mode=%02X \"%s\"", id, c[1], t);
            } else {
                runs(c, cn, t, sizeof(t));
                snprintf(line, sizeof(line), "PANEL draw %03X cmd=%02X n=%u \"%s\"", id, cmd, (unsigned)n, t);
            }
        } else if (n >= 2) {
            const uint8_t cmd = p[1];
            if (cmd == 0x56 && n >= 6) snprintf(line, sizeof(line), "PANEL clock %c%c:%c%c", p[2], p[3], p[4], p[5]);
            else if (cmd == 0x52 && n >= 3) snprintf(line, sizeof(line), "PANEL power %s", p[2] ? "on" : "off");
            else if (cmd == 0x54) snprintf(line, sizeof(line), "PANEL close");
            else if (cmd == 0x29 && n >= 4) snprintf(line, sizeof(line), "PANEL highlight %02X %02X", p[2], p[3]);
            else {
                char h[40];
                hex(p, n, h, sizeof(h));
                snprintf(line, sizeof(line), "PANEL sf %03X %s", id, h);
            }
        } else return;
        // Each distinct drawing once: the radio repaints the same screen.
        if (!strcmp(line, _text)) return;
        snprintf(_text, sizeof(_text), "%s", line);
        log.line(line);
    }

    void PanelSim::onFrame(const Msg& m, uint32_t now, Port& out, Log& log)
    {
        if (_state == State::Off || m.len < 1) return;
        if (_trace && !(m.id == ID_SYNC && m.d[0] == 0xB9)) {
            char h[40];
            hex(m.d, m.len, h, sizeof(h));
            sayf(log, "PTRACE %03X %s", (unsigned)m.id, h);
        }
        if (m.id == ID_SYNC) {
            _lastSync = now;
            const uint8_t b = m.d[0];
            if (b == 0xB9) { ++heartbeats; return; }
            if (b == 0xBA) { ++announces; return; }
            if (b == 0xB0 || b == 0x70) {
                ++hellos;
                if (_state == State::Registered) {
                    // A new hello burst: the radio opens a new session.
                    sayf(log, "PANEL radio re-opened the session");
                    _reg151 = _reg1F1 = false;
                    _chanSent = false;
                    enter(State::Opening, now, log);
                } else if (_state == State::Waking) {
                    enter(State::Opening, now, log);
                }
                if (!_chanSent) {
                    // The panel opens its own channel between the hello frames (OEM captures).
                    _chanSent = true;
                    out.send(frame(ID_KEY, {0x70}));
                }
            }
            return;
        }
        if (m.id == (ID_KEY | 0x400u)) {
            if (m.d[0] == 0x74) ++keyAcks;
            return;
        }
        if (m.id != ID_TEXT && m.id != ID_NAV) return;
        Xfer& x = _x[m.id == ID_TEXT ? 0 : 1];
        const uint8_t b0 = m.d[0];

        if (b0 == 0x70) {
            // Function registration.
            ++regAcks;
            ack((uint16_t)m.id, out);
            if (m.id == ID_TEXT) _reg151 = true;
            else _reg1F1 = true;
            sayf(log, "PANEL reg %03X", (unsigned)m.id);
            if (_reg151 && _reg1F1 && _state != State::Registered) {
                ++sessions;
                enter(State::Registered, now, log);
            }
            return;
        }
        if ((b0 & 0xF0) == 0x10 && m.len >= 2) {
            x.on = true;
            x.need = (uint16_t)(2 + ((b0 & 0x0F) << 8 | m.d[1]));
            if (x.need > sizeof(x.buf)) x.need = sizeof(x.buf);
            x.have = 0;
            x.seq = 1;
            memcpy(x.buf, m.d, 8);
            x.have = 8;
            if (x.have >= x.need) { ack((uint16_t)m.id, out); x.on = false; ++transfers; decode((uint16_t)m.id, x.buf, x.need, log); }
            else fc((uint16_t)m.id, out);
            return;
        }
        if ((b0 & 0xF0) == 0x20) {
            if (!x.on) return;
            if ((b0 & 0x0F) != (x.seq & 0x0F)) {
                ++badSeq;
                sayf(log, "PANEL %03X sequence %02X, wanted %02X: transfer dropped", (unsigned)m.id, b0, 0x20 | (x.seq & 0x0F));
                x.on = false;
                return;
            }
            ++x.seq;
            const uint16_t k = (uint16_t)(m.len - 1);
            for (uint16_t i = 0; i < k && x.have < sizeof(x.buf); ++i) x.buf[x.have++] = m.d[1 + i];
            if (x.have >= x.need) {
                ack((uint16_t)m.id, out);
                x.on = false;
                ++transfers;
                decode((uint16_t)m.id, x.buf, x.need, log);
            } else {
                fc((uint16_t)m.id, out);
            }
            return;
        }
        if (b0 >= 1 && b0 <= 7) {
            ack((uint16_t)m.id, out);
            ++transfers;
            decode((uint16_t)m.id, m.d, (uint16_t)(1 + b0 < m.len ? 1 + b0 : m.len), log);
        }
    }

    void PanelSim::tick(uint32_t now, Port& out, Log& log)
    {
        switch (_state) {
            case State::Off:
                return;
            case State::Waking:
                if ((int32_t)(now - _nextWake) >= 0) {
                    _nextWake = now + WAKE_MS;
                    out.send(frame(ID_REPLY, {0x61, 0x11, 0x01}));
                }
                return;
            case State::Opening:
                if (now - _stateAt > OPEN_TIMEOUT_MS) {
                    sayf(log, "PANEL opening stalled (151 %s, 1F1 %s): waking again", _reg151 ? "ok" : "no 70",
                         _reg1F1 ? "ok" : "no 70");
                    enter(State::Waking, now, log);
                    return;
                }
                break;
            case State::Registered:
                if (now - _lastSync > LOST_MS) {
                    sayf(log, "PANEL radio lost: no 3AF for %u ms", (unsigned)LOST_MS);
                    enter(State::Waking, now, log);
                    return;
                }
                break;
        }
        if ((int32_t)(now - _nextPing) >= 0) {
            _nextPing = now + PING_MS;
            out.send(frame(ID_REPLY, {0x69}));
        }
    }

    bool PanelSim::key(PanelKey k, bool hold, Port& out, Log& log)
    {
        uint16_t code = (uint16_t)k;
        if (hold) {
            if (k == PanelKey::RollUp || k == PanelKey::RollDown) { sayf(log, "ERR a wheel detent has no hold"); return false; }
            code |= 0xC0;
        }
        const bool ok = out.send(frame(ID_KEY, {0x03, 0x89, (uint8_t)(code >> 8), (uint8_t)code}));
        if (ok) ++keysSent;
        sayf(log, "KEY %s %s %s (1C1 03 89 %02X %02X)", panelKeyName(k), hold ? "hold" : "click",
             ok ? "sent" : "REFUSED", (unsigned)(code >> 8), (unsigned)(code & 0xFF));
        return ok;
    }
}
