#pragma once
#include <AffaTwai.h>
#include <stdio.h>
#include "LogQuiet.h"

// The library's log lines, formatted "<L> [tag] msg" and forwarded. Only the
// link header: env:direct, which has no panel, uses it too (affa::setLogSink).
namespace MegaOpen
{
    // A sink is a leaf: it can be called mid-transition and must never call back
    // into the library, so it only formats and forwards.
    class AffaLogSink final : public affa::ILogSink {
    public:
        using EmitFn = void (*)(const char* line);
        void begin(EmitFn e) { _emit = e; }
        void write(uint8_t level, const char* tag, const char* msg) override
        {
            if (!_emit) return;
            uint32_t dropped = 0;
            const LogQuiet::Act act = _quiet.see(tag, msg, dropped);
            if (act == LogQuiet::Act::Drop) return;
            static const char kL[] = "-EWIDT";
            char b[200];
            snprintf(b, sizeof(b), "%c [%s] %s", kL[level <= 5 ? level : 0],
                     tag ? tag : "?", msg ? msg : "");
            _emit(b);
            if (act == LogQuiet::Act::PassAndSay && dropped) {
                snprintf(b, sizeof(b), "I [%s] the panel bus answers again; %lu line(s) of its silence not logged",
                         tag ? tag : "?", (unsigned long)dropped);
                _emit(b);
            }
        }

    private:
        EmitFn   _emit = nullptr;
        LogQuiet _quiet;
    };
}
