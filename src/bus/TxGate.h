#pragma once
#include <stdint.h>

// When CAN A may leave listen-only (docs/design/megaopen-2.0.md §14, decision
// 4: "autobaud goes"). The bus runs at a fixed 500 kbit/s; the chip starts
// listen-only and goes to normal mode only while
//   * the controller is running,
//   * no fault is latched (bus trouble in normal mode, cleared by the owner),
//   * the bus is heard: a frame came in within QUIET_MS. A silent bus is a
//     car that is off (nobody would ACK) or a rate that is wrong (every
//     frame we sent would be an error on the car's bus).
// Pure: the car task's Mcp2518Source asks it; host-tested (test_txgate).
namespace Bus
{
    namespace TxGate
    {
        constexpr uint32_t BITRATE = 500000;
        constexpr uint32_t QUIET_MS = 2000;   // = App::CarDiag::BUS_QUIET_MS

        enum class Why : uint8_t { Ok, Down, Fault, Quiet };
        inline const char* whyName(Why w)
        {
            switch (w) {
                case Why::Ok:    return "ok";
                case Why::Down:  return "down";
                case Why::Fault: return "fault";
                default:         return "quiet";
            }
        }

        // `anyRx`: a frame came in since the controller started; `lastRxMs`
        // its time.
        inline Why check(bool live, bool fault, bool anyRx, uint32_t lastRxMs, uint32_t nowMs)
        {
            if (!live) return Why::Down;
            if (fault) return Why::Fault;
            if (!anyRx || (uint32_t)(nowMs - lastRxMs) >= QUIET_MS) return Why::Quiet;
            return Why::Ok;
        }
    }
}
