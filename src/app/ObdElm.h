#pragma once
#include "../Features.h"
#if FEATURE_DIAG
#include <stddef.h>
#include <stdint.h>

// The OBD adapter as an ELM327 (docs/design/obd-adapter.md, packages 3-4):
// one Diag::Elm::Engine (src/diag/ElmEngine.h) whose requests go through
// CarDiag's gate (App::CarDiag::obdCall), fed by two pipes:
//   * TCP 35000 on the board's WiFi (AP 192.168.4.1 or the station's IP):
//     pyren, RenScan, Car Scanner as to any WiFi ELM327; one client at a time;
//   * POST /api/obd/elm {sid, cmd}: Companion's bridge on the head unit
//     (127.0.0.1:35000 there), one command a request.
// One session at a time, the bus having one diagnostic owner: the other way
// in gets `BUS BUSY` (TCP) or 409 obd_busy (HTTP) while the first one spoke
// within SESSION_IDLE_MS (a second TCP client waits in the backlog); a new session starts from ATZ's defaults.
// Nothing listens while the adapter is off.
namespace App
{
    namespace ObdElm
    {
        constexpr uint16_t PORT = 35000;
        constexpr uint32_t SESSION_IDLE_MS = 30000;

        // setup(), after CarDiag::begin(): the buffers; the TCP task if the
        // adapter is on. start(): the adapter was switched on (idempotent).
        // The task ends itself when the adapter is switched off.
        void begin();
        void start();

        // httpd. One command of session `sid`; its text into out (cap bytes,
        // cut there). nullptr, or a refusal code (obd_off, obd_busy, obd_mem).
        const char* httpCommand(const char* sid, const char* cmd, char* out, size_t cap, size_t& len);
        void        httpClose(const char* sid);

        struct Stats {
            bool     listening = false;
            bool     tcpClient = false;
            char     owner[24] = {};      // "tcp", the HTTP sid, or "" (none)
            uint32_t commands = 0, sessions = 0, busy = 0;
        };
        void stats(Stats& out);
    }
}
#endif
