#pragma once
#include <stdint.h>
#include <string.h>

// The UCH's key secrets off the record (owner, 2026-12-17: the key's codes
// never in a log, whatever the switches). The UCH (0x745 -> 0x765) answers
// `21 08` with «Code APV», «VSC PSWTag», `21 0A` «Code APV», `21 0B` / `21 0C`
// the badge, `21 6F` «SSPP Code apprentissage APV», `21 AA` «Code verrou _84»
// (DDT, every UCH_84P2_85 file and UCH_84_J84_05_00). Companion never asks
// them (diag/KeySecrets.kt); a tester on the ELM bridge or on the OBD socket
// may, and its reply crosses the bus like any frame. So the rings, the
// live stream and the sniffer's table (Vehicle::CanSniffer) take these
// replies with the data blanked: the ISO-TP PCI and
// `61 xx` stay, so a reader sees that the read happened, not what it said.
// The tester itself still gets the whole reply (ISO-TP reads the bus, not the
// ring). Pure: test/test_rings.
namespace Rings
{
    class SecretMask {
    public:
        static constexpr uint32_t UCH_REPLY = 0x765;

        static bool secretRead(uint8_t r)
        {
            return r == 0x08 || r == 0x0A || r == 0x0B || r == 0x0C || r == 0x6F || r == 0xAA;
        }

        // A car-bus frame (11-bit id): blanks [d] in place when it is (part of)
        // such a reply. Returns true when it did.
        bool apply(uint32_t id, bool ext, uint8_t* d, uint8_t len)
        {
            if (ext || id != UCH_REPLY || len == 0) return false;
            const uint8_t pci = d[0] >> 4;
            uint8_t keep = 0;
            if (pci == 0) {                       // single frame: [n] 61 xx ...
                _inReply = false;
                if (len < 3 || d[1] != 0x61 || !secretRead(d[2])) return false;
                keep = 3;
            } else if (pci == 1) {                // first frame: [1n nn] 61 xx ...
                _inReply = len >= 4 && d[2] == 0x61 && secretRead(d[3]);
                if (!_inReply) return false;
                keep = 4;
            } else if (pci == 2) {                // consecutive frame of the reply
                if (!_inReply) return false;
                keep = 1;
            } else {
                return false;                     // flow control: the UCH's own, nothing in it
            }
            if (keep < len) memset(d + keep, 0, len - keep);
            return true;
        }

    private:
        bool _inReply = false;
    };
}
