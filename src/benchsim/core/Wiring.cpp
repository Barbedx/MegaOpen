#include "Wiring.h"

namespace Bsim
{
    const char* ctlName(Ctl c) { return c == Ctl::Mcp ? "mcp" : "twai"; }
    const char* ctlPort(Ctl c) { return c == Ctl::Mcp ? "CAN A" : "CAN B"; }

    Verdict decide(const Probe& mcp, const Probe& twai)
    {
        Verdict v;
        v.joined = mcp.ownProbe > 0 || twai.ownProbe > 0;
        auto set = [&](Ctl panel, bool certain, const char* why) {
            v.panel = panel;
            v.car = panel == Ctl::Mcp ? Ctl::Twai : Ctl::Mcp;
            v.certain = certain && !v.joined;
            v.why = v.joined ? "our own CAN A and CAN B hear each other: one wire" : why;
        };
        const bool sM = mcp.sync > 0, sT = twai.sync > 0;
        if (sM != sT) { set(sM ? Ctl::Mcp : Ctl::Twai, true, "the DUT's panel side (0x3AF) answered there"); return v; }
        const bool dM = mcp.diag > 0, dT = twai.diag > 0;
        if (dM != dT) { set(dM ? Ctl::Twai : Ctl::Mcp, true, "the DUT's diagnostic requests came in on the other one"); return v; }
        const bool aM = mcp.acked > 0 && mcp.nacked == 0, aT = twai.acked > 0 && twai.nacked == 0;
        if (aM != aT) { set(aM ? Ctl::Mcp : Ctl::Twai, true, "only that one was ACKed (the DUT's car side is listen-only)"); return v; }
        if (sM && sT) { set(Ctl::Twai, false, "0x3AF heard on both"); return v; }
        set(Ctl::Twai, false, aM ? "both ACKed, no 0x3AF: assumed straight" : "nothing answered: assumed straight");
        return v;
    }
}
