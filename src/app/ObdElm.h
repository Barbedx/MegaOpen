#pragma once
#include "../Features.h"
#if FEATURE_DIAG
#include <stddef.h>
#include <stdint.h>

// The OBD adapter as an ELM327 (docs/design/obd-adapter.md, packages 3-4):
// one Diag::Elm::Engine (src/diag/ElmEngine.h) whose requests go through
// CarDiag's gate (App::CarDiag::obdCall), fed by POST /api/obd/elm {sid, cmd}:
// Companion's bridge on the head unit (127.0.0.1:35000 there), one command a
// request, over the USB link. The board has no TCP port of its own since 2.0
// (no WiFi in the main image). One session at a time, the bus having one
// diagnostic owner: another sid gets 409 obd_busy while the first one spoke
// within SESSION_IDLE_MS; a new session starts from ATZ's defaults.
namespace App
{
    namespace ObdElm
    {
        constexpr uint32_t SESSION_IDLE_MS = 30000;

        // setup(), after CarDiag::begin(): the buffers; the ELM task if the
        // adapter is on. start(): the adapter was switched on (idempotent).
        // The task ends itself when the adapter is switched off.
        void begin();
        void start();

        // httpd, never waiting (CAN architecture step 5): one command of
        // session `sid` handed to the ELM task, the only one that waits on
        // the bus. nullptr and a
        // ticket id, or a refusal code (obd_off, obd_busy, obd_param, obd_mem).
        const char* httpSubmit(const char* sid, const char* cmd, uint32_t& id);
        enum class Poll : uint8_t { Pending, Done, Gone };
        // Done: the ELM's text in out (cut at cap), or code (the task went
        // with the adapter switched off). The ticket is freed.
        Poll        httpPoll(uint32_t id, char* out, size_t cap, size_t& len, const char*& code);
        void        httpClose(const char* sid);

        struct Stats {
            char     owner[24] = {};      // the HTTP sid, or "" (none)
            uint32_t commands = 0, sessions = 0, busy = 0;
        };
        void stats(Stats& out);
    }
}
#endif
