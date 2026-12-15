#pragma once
#include <stdint.h>

// Which of this board's two controllers faces which bus of the board under
// test (the DUT), worked out at start (src/benchsim/main.cpp runs the probe):
//   * each controller sends the panel's wake-up `3CF 61 11 01` in normal mode;
//   * the DUT's panel bus (its TWAI, always in normal mode) ACKs it and its
//     AffaDisplay answers on 0x3AF (BA, then the B0 hello);
//   * the DUT's car bus (its MCP2518FD) is listen-only: no ACK, no answer
//     (unless a diagnostic read holds it in normal mode at that moment).
// The verdict: the controller that heard 0x3AF is the panel side; failing
// that, the one that got an ACK; failing that, straight wiring by default
// (MCP = car, TWAI = panel) and marked uncertain. A probe sent on one of our
// controllers and heard on the other means our own two ports share one wire.
namespace Bsim
{
    enum class Ctl : uint8_t { Mcp = 0, Twai = 1 };
    const char* ctlName(Ctl c);          // "mcp" / "twai"
    const char* ctlPort(Ctl c);          // "CAN A" / "CAN B": the T-2CAN's silk

    struct Probe {
        uint8_t  sent = 0;       // probes that left
        uint8_t  acked = 0;      // of those, ACKed (the TEC did not rise)
        uint8_t  nacked = 0;     // of those, not ACKed (the TEC rose)
        uint16_t sync = 0;       // 0x3AF frames heard (the DUT's panel side)
        uint16_t diag = 0;       // 0x7xx requests heard (the DUT's car side, in normal mode)
        uint16_t other = 0;      // any other frame
        uint16_t ownProbe = 0;   // our probe from the other controller, heard here
    };

    struct Verdict {
        Ctl  panel = Ctl::Twai, car = Ctl::Mcp;
        bool certain = false;
        bool joined = false;     // our own two ports are on one wire
        const char* why = "";
        // Against the DUT, which shares the T-2CAN's layout (CAN A = MCP2518FD = car,
        // CAN B = TWAI = panel): straight = A-A and B-B.
        bool straight() const { return car == Ctl::Mcp; }
    };

    Verdict decide(const Probe& mcp, const Probe& twai);
}
