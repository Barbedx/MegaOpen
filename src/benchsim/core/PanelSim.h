#pragma once
#include "Bench.h"
#include "Glass.h"

// The AFFA3 display (Carminat) toward the board under test, which plays the
// radio (docs/DISPLAY-INIT-SPEC.md; AffaDisplay's core/AffaSync.cpp is the
// radio side this answers). The panel leads:
//   Waking      3CF `61 11 01 A3..` every WAKE_MS until the radio's 3AF B0 hello
//   Opening     1C1 `70 A3..` (the panel opens its own channel: the radio
//               answers 5C1 74), 3CF `69` pings, and every `70` probe on 0x151
//               / 0x1F1 acknowledged with `74` on id|0x400
//   Registered  both functions acknowledged; `69` every PING_MS
// A radio silent (no 3AF) for LOST_MS sends it back to Waking; a fresh B0 burst
// while open is a new session.
// Payloads on 0x151 / 0x1F1: a first frame (`10 len ...`, eight payload bytes,
// AffaDisplay's convention) and each consecutive frame but the last are
// answered `30 01 00`, the last `74`; a single frame (`0N ...`) `74`. What is
// drawn is decoded into a line (text, menu rows, clock, power).
namespace Bsim
{
    enum class PanelKey : uint16_t {
        Load = 0x0000, SrcNext = 0x0001, SrcPrev = 0x0002, VolUp = 0x0003,
        VolDown = 0x0004, Pause = 0x0005, RollUp = 0x0101, RollDown = 0x0141,
    };
    bool        panelKeyByName(const char* s, PanelKey& out);
    const char* panelKeyName(PanelKey k);

    class PanelSim {
    public:
        static constexpr uint32_t WAKE_MS = 100, PING_MS = 500, OPEN_TIMEOUT_MS = 5000, LOST_MS = 5000;
        static constexpr uint16_t ID_SYNC = 0x3AF, ID_REPLY = 0x3CF, ID_TEXT = 0x151, ID_NAV = 0x1F1, ID_KEY = 0x1C1;
        enum class State : uint8_t { Off, Waking, Opening, Registered };
        static const char* stateName(State s);

        void  setOn(bool on, uint32_t now);
        bool  on() const { return _state != State::Off; }
        State state() const { return _state; }

        void onFrame(const Msg& m, uint32_t now, Port& out, Log& log);
        void tick(uint32_t now, Port& out, Log& log);
        // A key press from the panel: one frame on 0x1C1 (hold: the 0xC0 hold bits).
        bool key(PanelKey k, bool hold, Port& out, Log& log);
        void setTrace(bool on) { _trace = on; }

        // The last text drawn (the 8-cell setText, or a screen's rows joined by '|').
        const char* lastText() const { return _text; }
        // The glass rebuilt from every transfer (the page draws it).
        Glass glass;
        uint32_t heartbeats = 0, hellos = 0, announces = 0, regAcks = 0, transfers = 0, flowCtl = 0,
                 keyAcks = 0, keysSent = 0, sessions = 0, badSeq = 0;

    private:
        void enter(State s, uint32_t now, Log& log);
        void ack(uint16_t id, Port& out);
        void fc(uint16_t id, Port& out);
        void decode(uint16_t id, const uint8_t* p, uint16_t n, Log& log);

        State    _state = State::Off;
        uint32_t _nextWake = 0, _nextPing = 0, _stateAt = 0, _lastSync = 0;
        bool     _reg151 = false, _reg1F1 = false, _chanSent = false, _trace = false;
        // One transfer per function id: 0x151 and 0x1F1.
        struct Xfer { bool on = false; uint16_t need = 0, have = 0; uint8_t seq = 0; uint8_t buf[320]; };
        Xfer     _x[2];
        char     _text[96] = "";
    };
}
