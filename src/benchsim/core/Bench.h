#pragma once
#include <stddef.h>
#include <stdint.h>

// The bench emulator's pure core (docs/design/benchsim.md): the car's broadcast,
// three ECUs on ISO-TP, the AFFA3 panel, and the command line that drives them.
// No Arduino, no driver: frames in, frames and text lines out, a clock given.
// src/benchsim/main.cpp is the only firmware user; test/test_benchsim drives it
// on the host.
//
// NOT MegaOpen: this is the OTHER board on the bench, playing the car and the
// panel toward the board under test (the DUT). It transmits on both buses by
// design; none of this is built into a MegaOpen image (platformio.ini filters
// src/benchsim/ out of every other env, tools/check_rules.py checks that).
namespace Bsim
{
    struct Msg {
        uint32_t id = 0;
        uint8_t  len = 8;
        uint8_t  d[8] = {0, 0, 0, 0, 0, 0, 0, 0};
    };

    // One bus as a role sees it: the car (CAN A of the DUT) or the panel (CAN B).
    struct Port {
        virtual ~Port() {}
        virtual bool send(const Msg& m) = 0;   // false: the controller did not take it
    };

    // The text the PC reads (tools/benchsim.py asserts on the first word).
    struct Log {
        virtual ~Log() {}
        virtual void line(const char* text) = 0;
    };
    void sayf(Log& log, const char* fmt, ...)
#if defined(__GNUC__)
        __attribute__((format(printf, 2, 3)))
#endif
        ;

    // "61 C1 00 ..." into out (at most cap chars), n bytes, max shown.
    void hex(const uint8_t* p, uint16_t n, char* out, size_t cap, uint16_t max = 24);

    // Parses "1A2B" / "1a 2b" / "1A,2B" into bytes; returns the count, -1 on a bad digit.
    int parseHex(const char* s, uint8_t* out, int cap);
}
