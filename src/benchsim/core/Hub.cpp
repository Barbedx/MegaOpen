#include "Hub.h"
#include <ctype.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

namespace Bsim
{
    // ---- Bench.h's helpers ------------------------------------------------------------

    void sayf(Log& log, const char* fmt, ...)
    {
        char b[200];
        va_list ap;
        va_start(ap, fmt);
        vsnprintf(b, sizeof(b), fmt, ap);
        va_end(ap);
        log.line(b);
    }

    void hex(const uint8_t* p, uint16_t n, char* out, size_t cap, uint16_t max)
    {
        size_t k = 0;
        out[0] = 0;
        for (uint16_t i = 0; i < n && i < max; ++i) {
            if (k + 4 >= cap) break;
            k += (size_t)snprintf(out + k, cap - k, i ? " %02X" : "%02X", p[i]);
        }
        if (n > max && k + 4 < cap) snprintf(out + k, cap - k, " ..");
    }

    int parseHex(const char* s, uint8_t* out, int cap)
    {
        int n = 0, half = -1;
        for (; *s; ++s) {
            const char c = *s;
            if (c == ' ' || c == ',' || c == ':' || c == '.') continue;
            int v;
            if (c >= '0' && c <= '9') v = c - '0';
            else if (c >= 'a' && c <= 'f') v = c - 'a' + 10;
            else if (c >= 'A' && c <= 'F') v = c - 'A' + 10;
            else return -1;
            if (half < 0) half = v;
            else {
                if (n >= cap) return -1;
                out[n++] = (uint8_t)(half << 4 | v);
                half = -1;
            }
        }
        return half < 0 ? n : -1;
    }

    // ---- the hub -----------------------------------------------------------------------

    Hub::Hub()
        : clim(Ecu::Kind::Clim, 0x744, 0x764), uch(Ecu::Kind::Uch, 0x745, 0x765), eng(Ecu::Kind::Eng, 0x7E0, 0x7E8)
    {
        ecus_[0] = &clim;
        ecus_[1] = &uch;
        ecus_[2] = &eng;
    }

    void Hub::begin(uint32_t now)
    {
        car.setMode(CarMode::Drive, now);
        panel.setOn(true, now);
    }

    void Hub::onCar(const Msg& m, uint32_t now, Port& out, Log& log)
    {
        ++carRx;
        for (Ecu* e : ecus_)
            if (e->onFrame(m, now, car, out, log)) return;
        ++carUnclaimed;
        // 0x3CF / 0x1C1 are only ever our own panel's (heard here when our two ports share a wire).
        if (traceCar && m.id != PanelSim::ID_REPLY && m.id != PanelSim::ID_KEY) {
            char h[40];
            hex(m.d, m.len, h, sizeof(h));
            sayf(log, "CTRACE %03X %s", (unsigned)m.id, h);
        }
    }

    void Hub::onPanel(const Msg& m, uint32_t now, Port& out, Log& log)
    {
        ++panelRx;
        panel.onFrame(m, now, out, log);
    }

    void Hub::tick(uint32_t now, Port& carOut, Port& panelOut, Log& log)
    {
        car.tick(now, carOut);
        for (Ecu* e : ecus_) e->tick(now, car, carOut, log);
        panel.tick(now, panelOut, log);
    }

    void Hub::stats(Log& log) const
    {
        sayf(log, "STATS mode=%s checkinj=%u car_tx=%lu car_refused=%lu car_rx=%lu replayed=%lu "
                  "clim=%lu/%lu uch=%lu/%lu eng=%lu/%lu fc=%lu/%lu/%lu",
             carModeName(car.mode()), car.checkInj() ? 1 : 0, (unsigned long)car.sent(), (unsigned long)car.refused(),
             (unsigned long)carRx, (unsigned long)replayed,
             (unsigned long)clim.requests, (unsigned long)(clim.replies + clim.negatives),
             (unsigned long)uch.requests, (unsigned long)(uch.replies + uch.negatives),
             (unsigned long)eng.requests, (unsigned long)(eng.replies + eng.negatives),
             (unsigned long)(clim.tp().fcSeen), (unsigned long)(uch.tp().fcSeen),
             (unsigned long)(eng.tp().fcSeen));
        sayf(log, "STATS panel=%s rx=%lu hb=%lu ba=%lu hello=%lu reg=%lu sessions=%lu xfers=%lu fc=%lu keys=%lu keyacks=%lu badseq=%lu last=%s",
             PanelSim::stateName(panel.state()), (unsigned long)panelRx, (unsigned long)panel.heartbeats,
             (unsigned long)panel.announces, (unsigned long)panel.hellos, (unsigned long)panel.regAcks,
             (unsigned long)panel.sessions, (unsigned long)panel.transfers, (unsigned long)panel.flowCtl,
             (unsigned long)panel.keysSent, (unsigned long)panel.keyAcks, (unsigned long)panel.badSeq,
             panel.lastText()[0] ? panel.lastText() : "-");
    }

    Hub::Action Hub::command(const char* line, uint32_t now, Port& carOut, Port& panelOut, Log& log)
    {
        char buf[160];
        snprintf(buf, sizeof(buf), "%s", line);
        char* argv[6] = {};
        int argc = 0;
        for (char* p = strtok(buf, " \t\r\n"); p && argc < 6; p = strtok(nullptr, " \t\r\n")) argv[argc++] = p;
        if (!argc) return Action::None;
        const char* c = argv[0];
        auto onOff = [&](const char* s, bool& v) {
            if (!s) return false;
            if (!strcmp(s, "on") || !strcmp(s, "1")) { v = true; return true; }
            if (!strcmp(s, "off") || !strcmp(s, "0")) { v = false; return true; }
            return false;
        };

        if (!strcmp(c, "f") && argc >= 3) {
            // A replayed frame: `f 181 0011223344556677` (also `f 181#00112233`).
            Msg m;
            char* end = nullptr;
            m.id = (uint32_t)strtoul(argv[1], &end, 16);
            const int n = parseHex(argv[2], m.d, 8);
            if (n < 0 || m.id > 0x7FF || end == argv[1]) { sayf(log, "ERR f: bad frame"); return Action::None; }
            m.len = (uint8_t)n;
            if (carOut.send(m)) ++replayed;
            else ++replayRefused;
            return Action::None;   // no OK: a replay streams hundreds a second
        }
        if (!strcmp(c, "mode") && argc >= 2) {
            CarMode m;
            if (!strcmp(argv[1], "drive")) m = CarMode::Drive;
            else if (!strcmp(argv[1], "replay")) m = CarMode::Replay;
            else if (!strcmp(argv[1], "silent")) m = CarMode::Silent;
            else if (!strcmp(argv[1], "manual")) m = CarMode::Manual;
            else { sayf(log, "ERR mode drive|manual|replay|silent"); return Action::None; }
            car.setMode(m, now);
            sayf(log, "OK mode %s", carModeName(m));
            return Action::None;
        }
        if (!strcmp(c, "set") && argc >= 3) {
            // One car control (CarSim::setControl): switches a driving car to manual.
            if (!car.setControl(argv[1], argv[2], now)) { sayf(log, "ERR set %s %s: no such control or a bad value", argv[1], argv[2]); return Action::None; }
            sayf(log, "OK set %s %s", argv[1], argv[2]);
            return Action::None;
        }
        if (!strcmp(c, "clim") && argc == 1) {
            char b[160];
            clim.climJson(b, sizeof(b));
            sayf(log, "CLIM %s", b);
            return Action::None;
        }
        if (!strcmp(c, "clim") && argc >= 3) {
            if (!clim.setClim(argv[1], argv[2])) {
                sayf(log, "ERR clim set 15..30.5 | cabin C | blower 0..9 | dist 0..5 | ac|recirc auto|on|off | clear 0|1");
                return Action::None;
            }
            sayf(log, "OK clim %s %s", argv[1], argv[2]);
            return Action::None;
        }
        if (!strcmp(c, "checkinj")) {
            bool v;
            if (!onOff(argc > 1 ? argv[1] : nullptr, v)) { sayf(log, "ERR checkinj on|off"); return Action::None; }
            car.setCheckInj(v);
            sayf(log, "OK checkinj %s (0x181 b5 bit7, 0x551 b3 bit2, MIL, 17 FF 00 -> P0300 P0301)", v ? "on" : "off");
            return Action::None;
        }
        if (!strcmp(c, "ecu") && argc >= 3) {
            EcuMode m;
            if (!ecuModeByName(argv[2], m)) { sayf(log, "ERR ecu <clim|uch|eng|all> ok|pending|timeout|negative"); return Action::None; }
            bool any = false;
            for (Ecu* e : ecus_)
                if (!strcmp(argv[1], "all") || !strcmp(argv[1], e->name())) { e->setMode(m); any = true; }
            if (!any) { sayf(log, "ERR ecu: clim, uch, eng or all"); return Action::None; }
            sayf(log, "OK ecu %s %s", argv[1], ecuModeName(m));
            return Action::None;
        }
        if (!strcmp(c, "uch") && argc >= 3 && !strcmp(argv[1], "fault")) {
            const char* w = argv[2];
            uint8_t f = !strcmp(w, "left") ? 1 : !strcmp(w, "right") ? 2 : !strcmp(w, "both") ? 3 : !strcmp(w, "none") ? 0 : 0xFF;
            if (f == 0xFF) { sayf(log, "ERR uch fault none|left|right|both"); return Action::None; }
            uch.setUchFaults(f);
            sayf(log, "OK uch fault %s", w);
            return Action::None;
        }
        if (!strcmp(c, "key") && argc >= 2) {
            PanelKey k;
            if (!panelKeyByName(argv[1], k)) {
                sayf(log, "ERR key load|srcnext|srcprev|volup|voldown|pause|rollup|rolldown [hold]");
                return Action::None;
            }
            const bool hold = argc > 2 && !strcmp(argv[2], "hold");
            panel.key(k, hold, panelOut, log);
            return Action::None;
        }
        if (!strcmp(c, "panel")) {
            bool v;
            if (!onOff(argc > 1 ? argv[1] : nullptr, v)) { sayf(log, "ERR panel on|off"); return Action::None; }
            panel.setOn(v, now);
            sayf(log, "OK panel %s", v ? "on" : "off");
            return Action::None;
        }
        if (!strcmp(c, "trace") && argc >= 3) {
            bool v;
            if (!onOff(argv[2], v)) { sayf(log, "ERR trace car|panel on|off"); return Action::None; }
            if (!strcmp(argv[1], "car")) traceCar = v;
            else if (!strcmp(argv[1], "panel")) panel.setTrace(v);
            else { sayf(log, "ERR trace car|panel on|off"); return Action::None; }
            sayf(log, "OK trace %s %s", argv[1], v ? "on" : "off");
            return Action::None;
        }
        if (!strcmp(c, "peek") && argc >= 2) {
            // The frame the car sends now for an id (what the controls made of it).
            Msg m;
            const uint32_t id = (uint32_t)strtoul(argv[1], nullptr, 16);
            if (!car.encode(id, m)) { sayf(log, "ERR peek: no decode row for %03X", (unsigned)id); return Action::None; }
            char h[40];
            hex(m.d, m.len, h, sizeof(h));
            sayf(log, "PEEK %03X %s", (unsigned)id, h);
            return Action::None;
        }
        if (!strcmp(c, "stats")) { stats(log); return Action::None; }
        if (!strcmp(c, "wiring")) return Action::Wiring;
        if (!strcmp(c, "help")) {
            sayf(log, "HELP mode drive|manual|replay|silent; set <control> <value>; clim <field> <value>; f <id> <hex>; checkinj on|off; "
                      "ecu clim|uch|eng|all ok|pending|timeout|negative; uch fault none|left|right|both");
            sayf(log, "HELP key <load|srcnext|srcprev|volup|voldown|pause|rollup|rolldown> [hold]; panel on|off; "
                      "trace car|panel on|off; peek <id>; wiring; stats; status; selftest");
            return Action::None;
        }
        sayf(log, "ERR unknown command: %s (help)", c);
        return Action::None;
    }
}
