#pragma once
#include <stdint.h>

// The pure part of src/board/GpioIrq.cpp (host-tested, test/test_gpioirq):
// which pins a GPIO interrupt names, and which of them are cleared before
// their handler runs.
namespace GpioIrq
{
    // Arduino's modes (esp32-hal-gpio.h): RISING 1, FALLING 2, CHANGE 3,
    // ONLOW 4, ONHIGH 5; bit 3 asks for wake-up too. 1..3 are edges.
    inline bool isEdge(int mode)
    {
        const int t = mode & 0x7;
        return t >= 1 && t <= 3;
    }

    inline bool validMode(int mode)
    {
        const int t = mode & 0x7;
        return t >= 1 && t <= 5;
    }

    // Every set bit of the two status words, lowest first, as a pin number:
    // bit n of `lo` is GPIO n, bit n of `hi` is GPIO 32 + n.
    template <class F>
    inline void forEachPin(uint32_t lo, uint32_t hi, F&& call)
    {
        while (lo) {
            const unsigned n = (unsigned)__builtin_ctz(lo);
            lo &= lo - 1u;
            call(n);
        }
        while (hi) {
            const unsigned n = (unsigned)__builtin_ctz(hi);
            hi &= hi - 1u;
            call(32u + n);
        }
    }
}
