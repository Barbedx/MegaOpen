#pragma once
#include "../Features.h"
#if FEATURE_DIAG
#include <stddef.h>
#include <stdint.h>

// The ELM channel (mo-protocol-2.0.md §11): the app listens on TCP
// 127.0.0.1:35000 on the head unit and pipes one client's bytes over the MO
// link; the board runs the ELM327 (Diag::Elm::Engine, src/diag/ElmEngine.h).
// ELM_IN's bytes are cut into lines on the link task (Link::ElmLines) and
// handed to the ELM task, the only one that waits on the bus: each request
// goes through CarDiag's one app request (the same one-in-flight and the same
// firewall as DIAG_REQ). The engine's text comes back through a stream the
// link task reads into ELM_OUT frames. One session at a time.
namespace App
{
    namespace ObdElm
    {
        // How long a request waits for the one slot (a DIAG_REQ in flight)
        // before the ELM says BUS BUSY.
        constexpr uint32_t SLOT_WAIT_MS = 3000;

        // setup(), after CarDiag::begin(): the buffers. The task starts with
        // the first ELM_OPEN.
        void begin();

        // ---- the link task ----------------------------------------------------------
        // ELM_OPEN: the session (re)starts from ATZ's defaults. false: no
        // memory / no task.
        bool open();
        // ELM_CLOSE, the link down, a new HELLO.
        void close();
        bool isOpen();
        // ELM_IN: the client's bytes, any split.
        void input(const uint8_t* d, size_t n);
        // The engine's text for ELM_OUT, up to cap bytes; 0 none.
        size_t output(uint8_t* out, size_t cap);

        struct Stats { uint32_t commands = 0, sessions = 0, busy = 0, dropped = 0; bool open = false; };
        void stats(Stats& out);
    }
}
#endif
