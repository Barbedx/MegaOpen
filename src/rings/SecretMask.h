#pragma once
#include <stdint.h>
#include <string.h>

// The UCH's key secrets off the record (owner, 2026-12-17: the key's codes
// never in a log, whatever the switches). By DDT (every UCH_84P2_85 file and
// UCH_84_J84_05_00), on the UCH's pair 0x745 -> 0x765:
//   * replies (0x765) `61 08` «Code APV», «VSC PSWTag»; `61 0A` «Code APV»;
//     `61 0B` / `61 0C` the badge; `61 6F` «SSPP Code apprentissage APV»;
//     `61 AA` «Code verrou _84»;
//   * requests (0x745) that carry the APV code: `3B 08` «ACCEDER AU MODE
//     APRES-VENTE», `31 30` / `31 33` «Apprentissage sécurisé» (injection,
//     verrou).
// Companion never asks the reads (diag/KeySecrets.kt); a tester on the ELM
// bridge or on the OBD socket may, and both its requests and the replies cross
// the bus like any frame. So every record of the car bus (the CAN ring, the
// live stream, the sniffer's table, the frame ring of LoopTask) takes them with
// the data blanked: the ISO-TP PCI and the two service bytes stay, so a reader
// sees that the exchange happened, not what it said. Applied once a direction,
// before every consumer: the car task's RX (after CarDiag, whose ISO-TP gives
// the tester the whole reply) and the one transmit path (CarDiag sendFrame).
// One instance per stream (it follows a first frame's consecutive frames).
// Pure: test/test_rings.
namespace Rings
{
    class SecretMask {
    public:
        static constexpr uint32_t UCH_REQ = 0x745;
        static constexpr uint32_t UCH_REPLY = 0x765;

        static bool secretRead(uint8_t r)
        {
            return r == 0x08 || r == 0x0A || r == 0x0B || r == 0x0C || r == 0x6F || r == 0xAA;
        }
        // A request to the UCH whose data is the APV code.
        static bool secretRequest(uint8_t sid, uint8_t sub)
        {
            return (sid == 0x3B && sub == 0x08) || (sid == 0x31 && (sub == 0x30 || sub == 0x33));
        }
        // The two ids it may touch: anything else is passed through without a copy.
        static bool watched(uint32_t id, bool ext) { return !ext && (id == UCH_REQ || id == UCH_REPLY); }

        // A car-bus frame: blanks [d] in place when it is (part of) such a
        // request or reply. Returns true when it did.
        bool apply(uint32_t id, bool ext, uint8_t* d, uint8_t len)
        {
            if (!watched(id, ext) || len == 0) return false;
            const bool reply = id == UCH_REPLY;
            bool& open = reply ? _inReply : _inReq;
            const uint8_t pci = d[0] >> 4;
            uint8_t keep = 0;
            if (pci == 0) {                       // single frame: [n] s1 s2 ...
                open = false;
                if (len < 3 || !secret(reply, d[1], d[2])) return false;
                keep = 3;
            } else if (pci == 1) {                // first frame: [1n nn] s1 s2 ...
                open = len >= 4 && secret(reply, d[2], d[3]);
                if (!open) return false;
                keep = 4;
            } else if (pci == 2) {                // consecutive frame
                if (!open) return false;
                keep = 1;
            } else {
                return false;                     // flow control: nothing in it
            }
            if (keep < len) memset(d + keep, 0, len - keep);
            return true;
        }

        // [data] as the records should see it: [data] itself for any other id
        // (no copy), else a copy in [buf] (8 bytes), blanked where needed.
        const uint8_t* view(uint32_t id, bool ext, const uint8_t* data, uint8_t len, uint8_t* buf)
        {
            if (!watched(id, ext)) return data;
            if (len > 8) len = 8;
            memset(buf, 0, 8);
            memcpy(buf, data, len);
            apply(id, ext, buf, len);
            return buf;
        }

    private:
        static bool secret(bool reply, uint8_t a, uint8_t b)
        {
            return reply ? (a == 0x61 && secretRead(b)) : secretRequest(a, b);
        }
        bool _inReply = false, _inReq = false;
    };
}
