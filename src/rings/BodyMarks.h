#pragma once
#include <stdint.h>

// The body's and the power's moments as MARKER records in the CAN ring (#470,
// owner's form #435): the accessories, the ignition, the lock, the doors, the
// boot lid (0x60D, docs/diag/METHOD.md §6) and the bus falling quiet or
// coming back. Each change is one short text ("acc 0", "lock 3", "door fl 1",
// "bus quiet"); a value first known says itself, a value lost (the car task
// drops them on a silent bus) says nothing. And the sleep: the accessories and
// the ignition off, then the bus quiet, once until either comes back; the car
// task copies the ring to the blackbox then (the board loses its power with
// the head unit minutes later, and the PSRAM ring with it).
// Pure: test/test_rings.
namespace Rings
{
    class BodyMarks {
    public:
        static constexpr uint8_t DOORS = 5;          // fl, fr, rl, rr, boot
        static constexpr uint8_t TEXT = 16;          // one marker's text, with its 0
        static constexpr uint8_t MAX = 9;            // markers one step can give
        static constexpr uint32_t QUIET_MS = 2000;   // no frame this long: the bus is quiet

        // -1: not known now.
        struct Body {
            int8_t acc = -1, on = -1, lock = -1;
            int8_t door[DOORS] = {-1, -1, -1, -1, -1};
        };

        // The car task's pass: the body as the state has it, the last frame's
        // age. out: the markers to write, in order; returns how many.
        uint8_t step(const Body& b, uint32_t sinceFrameMs, char out[][TEXT]);
        // True once when the sleep came (see above); clears itself.
        bool takeSleep();

    private:
        Body _last;
        int8_t _keyAcc = -1, _keyOn = -1;   // last known, kept through a silence
        bool _quiet = false, _armed = true, _sleep = false;
    };
}
