// LogQuiet (src/display/LogQuiet.h): the panel link's lines while nobody is on
// the panel bus. The sequence is the car's, boot 2151 (2026-12-15).
#include <unity.h>
#include <string>
#include <vector>
#include "display/LogQuiet.h"

using MegaOpen::LogQuiet;

namespace
{
    struct L { const char* tag; const char* msg; };
    // What the board writes: every passed line, and the summary after a PassAndSay.
    std::vector<std::string> run(LogQuiet& q, const std::vector<L>& in)
    {
        std::vector<std::string> out;
        for (const L& l : in) {
            uint32_t n = 0;
            const LogQuiet::Act a = q.see(l.tag, l.msg, n);
            if (a == LogQuiet::Act::Drop) continue;
            out.push_back(std::string(l.tag) + ": " + l.msg);
            if (a == LogQuiet::Act::PassAndSay) out.push_back("said " + std::to_string(n));
        }
        return out;
    }
    const L SHUT  = {"AFFA-TWAI", "nobody ACKs: transmit shut (tec 128, aborted 1, next probe 1000 ms)"};
    const L PROBE = {"AFFA-TWAI", "transmit open (probing)"};
    const L HELD  = {"AFFA", "held 8000 ms without a usable link, giving up"};
    const L BACK  = {"AFFA", "phase Silent -> Announced"};
    const L READY = {"AFFA", "phase Powering -> Ready"};
}

void setUp() {}
void tearDown() {}

void test_a_silent_panel_bus_is_said_once()
{
    LogQuiet q;
    // The key out for 8.6 min: one round every 30 s.
    std::vector<L> in;
    for (int i = 0; i < 17; ++i) { in.push_back(SHUT); in.push_back(PROBE); in.push_back(HELD); }
    in.push_back(BACK);
    in.push_back(READY);
    const auto out = run(q, in);
    TEST_ASSERT_EQUAL_UINT32(4, out.size());
    TEST_ASSERT_EQUAL_STRING((std::string("AFFA-TWAI: ") + SHUT.msg).c_str(), out[0].c_str());
    TEST_ASSERT_EQUAL_STRING("AFFA: phase Silent -> Announced", out[1].c_str());
    TEST_ASSERT_EQUAL_STRING("said 50", out[2].c_str());          // 16 shuts + 17 probes + 17 helds
    TEST_ASSERT_FALSE(q.silent());

    // The engine stopped, the panel went: said once again.
    const auto again = run(q, {SHUT, PROBE, SHUT, PROBE});
    TEST_ASSERT_EQUAL_UINT32(1, again.size());
    TEST_ASSERT_TRUE(q.silent());
}

void test_lines_out_of_silence_pass()
{
    LogQuiet q;
    // A probe or a held hold while the bus talks are said (they mean something then).
    const auto out = run(q, {PROBE, HELD, {"AFFA-TWAI", "transmit open (the bus is talking)"}, {"disp", "x"}});
    TEST_ASSERT_EQUAL_UINT32(4, out.size());
    uint32_t n = 0;
    TEST_ASSERT_TRUE(q.see(nullptr, "m", n) == LogQuiet::Act::Pass);
    // The gate opening on traffic also ends a silence.
    run(q, {SHUT, PROBE});
    const auto back = run(q, {{"AFFA-TWAI", "transmit open (the bus is talking)"}});
    TEST_ASSERT_EQUAL_UINT32(2, back.size());
    TEST_ASSERT_EQUAL_STRING("said 1", back[1].c_str());
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_a_silent_panel_bus_is_said_once);
    RUN_TEST(test_lines_out_of_silence_pass);
    return UNITY_END();
}
