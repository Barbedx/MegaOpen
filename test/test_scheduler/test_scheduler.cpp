#include <unity.h>
#include <string.h>
#include <vector>
#include "diag/Scheduler.h"
#include "diag/EngStop.h"

// CAN A's scheduler (src/diag/Scheduler.h): priority, one request in flight,
// the app's hold, the lease, the gates, the bucket. 2.0: two kinds of client,
// the app's ports (Diag::Obd::check) and the board's stop-frame (Diag::allowed:
// 17 FF 00 to 0x7E0 only).

using namespace Diag;
using St = Port::Status;

namespace
{
    struct Sent { uint32_t id; std::vector<uint8_t> d; };
    std::vector<Sent> g_sent;
    bool g_sendOk = true, g_txOk = true;
    std::vector<bool> g_txCalls;
    bool fakeSend(uint32_t id, const uint8_t* d, uint8_t len, void*)
    {
        if (!g_sendOk) return false;
        g_sent.push_back(Sent{id, std::vector<uint8_t>(d, d + len)});
        return true;
    }
    bool fakeTx(bool on, uint32_t, void*) { g_txCalls.push_back(on); return !on || g_txOk; }

    uint8_t g_re[REPLY_MAX], g_ra[4095], g_rb[4095];
    const uint8_t DTC[] = {0x17, 0xFF, 0x00}, U14[] = {0x21, 0x14}, C1[] = {0x21, 0xC1};

    void rx(Scheduler& s, uint32_t id, std::initializer_list<uint8_t> b, uint32_t now)
    {
        std::vector<uint8_t> v(b);
        s.frame(id, v.data(), (uint8_t)v.size(), now);
    }
    // The bus is alive: a broadcast frame now.
    void alive(Scheduler& s, uint32_t now) { rx(s, 0x354, {0, 0}, now); }

    struct Rig {
        Scheduler s{fakeSend, fakeTx, nullptr};
        Port app;
        Port eng{ENG_REQ, ENG_RESP, g_re, sizeof(g_re), REPLY_TIMEOUT_MS};
        Port app2;                                  // a second app-path port, last
        bool tx = false;
        Rig() { app2.noHold(); s.add(app); s.add(eng); s.add(app2); }
        void tick(uint32_t now, bool trial = false, bool fault = false)
        {
            s.tick(now, trial, fault, tx);
            tx = s.transmitting();
        }
        bool dtc(uint32_t now) { return eng.start(DTC, 3, now); }
    };
}

void setUp() { g_sent.clear(); g_sendOk = true; g_txOk = true; g_txCalls.clear(); }
void tearDown() {}

void test_our_port_reads_only_the_stop_frame()
{
    Rig r;
    alive(r.s, 0);
    const uint8_t w[] = {0x3B, 0x01}, a0[] = {0x21, 0xA0}, dtc0[] = {0x17, 0xFF};
    TEST_ASSERT_FALSE(r.eng.start(w, 2, 0));                   // not on its allowlist
    TEST_ASSERT_TRUE(r.eng.status() == St::Refused);
    TEST_ASSERT_FALSE(r.eng.start(a0, 2, 0));                  // the watch's reads are the app's now
    TEST_ASSERT_FALSE(r.eng.start(dtc0, 2, 0));
    TEST_ASSERT_TRUE(r.dtc(0));
    TEST_ASSERT_TRUE(r.eng.status() == St::Waiting);
    TEST_ASSERT_FALSE(r.dtc(0));                               // one at a time
    TEST_ASSERT_EQUAL(0, (int)g_sent.size());                  // nothing until the tick
    r.tick(1);
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());
    TEST_ASSERT_EQUAL_HEX32(0x7E0, g_sent[0].id);
    const uint8_t want[] = {0x03, 0x17, 0xFF, 0x00};
    TEST_ASSERT_EQUAL_HEX8_ARRAY(want, g_sent[0].d.data(), 4);
    rx(r.s, 0x7E8, {0x10, 0x0B, 0x57, 0x03, 0x03, 0x35, 0x20, 0x01}, 5);
    TEST_ASSERT_EQUAL_HEX32(0x7E0, g_sent[1].id);              // FC
    rx(r.s, 0x7E8, {0x21, 0x10, 0x40, 0x04, 0x20, 0x60}, 6);
    r.tick(7);
    TEST_ASSERT_TRUE(r.eng.status() == St::Ok);
    TEST_ASSERT_EQUAL(11, r.eng.replyLen());
    TEST_ASSERT_EQUAL_HEX8(0x57, r.eng.reply()[0]);
    r.eng.clear();
    TEST_ASSERT_TRUE(r.eng.status() == St::Idle);
    // No other id: the board asks nothing of any other ECU by itself.
    Port clim(0x744, 0x764, g_re, sizeof(g_re), REPLY_TIMEOUT_MS);
    TEST_ASSERT_FALSE(clim.start(C1, 2, 0));
    TEST_ASSERT_FALSE(clim.start(DTC, 3, 0));
}

void test_priority_and_one_in_flight()
{
    Rig r;
    alive(r.s, 0);
    TEST_ASSERT_EQUAL(Obd::Verdict::Ok, r.app2.startObd(0x744, C1, 2, g_rb, sizeof(g_rb), 0, 1000, false, false));
    r.dtc(0);
    TEST_ASSERT_EQUAL(Obd::Verdict::Ok, r.app.startObd(0x745, U14, 2, g_ra, sizeof(g_ra), 0, 1000, false, false));
    r.tick(1);
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());
    TEST_ASSERT_EQUAL_HEX32(0x745, g_sent[0].id);              // the app first
    r.tick(2);
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());                  // the others wait for its reply
    rx(r.s, 0x765, {0x02, 0x61, 0x14}, 10);
    r.tick(11);                                                // app done, the stop-frame out
    TEST_ASSERT_TRUE(r.app.status() == St::Ok);
    TEST_ASSERT_EQUAL(2, (int)g_sent.size());
    TEST_ASSERT_EQUAL_HEX32(0x7E0, g_sent[1].id);
    r.tick(11 + REPLY_TIMEOUT_MS);                             // it times out, the last one out
    TEST_ASSERT_TRUE(r.eng.status() == St::Timeout);
    TEST_ASSERT_EQUAL_HEX32(0x744, g_sent[2].id);
}

void test_the_apps_hold_skips_our_read_not_the_apps()
{
    Rig r;
    alive(r.s, 0);
    const uint8_t a0[] = {0x21, 0xA0};
    TEST_ASSERT_EQUAL(Obd::Verdict::Ok, r.app.startObd(0x7E0, a0, 2, g_ra, sizeof(g_ra), 0, 1000, false, false));
    r.tick(1);
    TEST_ASSERT_EQUAL_HEX32(0x7E0, g_sent[0].id);
    rx(r.s, 0x7E8, {0x02, 0x61, 0xA0}, 5);
    r.tick(6);
    TEST_ASSERT_TRUE(r.app.status() == St::Ok);
    TEST_ASSERT_TRUE(r.s.held(ENG_REQ, 6));
    r.dtc(6);
    TEST_ASSERT_EQUAL(Obd::Verdict::Ok, r.app2.startObd(0x744, C1, 2, g_rb, sizeof(g_rb), 6, 1000, false, false));
    r.tick(7);
    TEST_ASSERT_EQUAL_HEX32(0x744, g_sent.back().id);          // the app's other port goes, ours waits
    rx(r.s, 0x7E8, {0x02, 0x57, 0x00}, 8);
    r.tick(9);
    TEST_ASSERT_TRUE(r.eng.status() == St::Waiting);
    TEST_ASSERT_EQUAL(2, (int)g_sent.size());
    TEST_ASSERT_FALSE(r.s.held(0x744, 9));                     // a noHold port holds nothing
    alive(r.s, 1 + Scheduler::APP_HOLD_MS);
    r.tick(1 + Scheduler::APP_HOLD_MS);                        // the hold ran out
    TEST_ASSERT_EQUAL_HEX32(0x7E0, g_sent.back().id);
    TEST_ASSERT_EQUAL_HEX8(0x17, g_sent.back().d[1]);
    // 0x7DF holds the engine.
    r.s.hold(Obd::FUNCTIONAL, 50000);
    TEST_ASSERT_TRUE(r.s.held(0x7E0, 20000));
}

// CarDiag's order: the urgent stop-frame first, then the app. An app polling
// the engine every 150 ms (its hold never runs out) does not starve it: it
// goes right after the app's request on the bus.
void test_the_stop_frame_goes_first_through_an_app_polling_the_engine()
{
    g_sent.clear();
    Scheduler s{fakeSend, fakeTx, nullptr};
    Port eng{ENG_REQ, ENG_RESP, g_re, sizeof(g_re), REPLY_TIMEOUT_MS};
    Port app;
    eng.urgent();
    s.add(eng);
    s.add(app);
    bool tx = false;
    auto tick = [&](uint32_t now) { s.tick(now, false, false, tx); tx = s.transmitting(); };
    const uint8_t a0[] = {0x21, 0xA0};
    uint32_t now = 0, dtcAt = 0, dtcSent = 0;
    for (int i = 0; i < 20; ++i) {
        alive(s, now);
        TEST_ASSERT_EQUAL(Obd::Verdict::Ok, app.startObd(0x7E0, a0, 2, g_ra, sizeof(g_ra), now, 1000, false, false));
        tick(++now);
        if (i == 5) { TEST_ASSERT_TRUE(eng.start(DTC, 3, now)); dtcAt = now; }
        rx(s, 0x7E8, {0x02, 0x61, 0xA0}, now += 20);
        tick(++now);
        TEST_ASSERT_TRUE(app.status() == St::Ok);
        app.clear();
        if (!dtcSent) for (const Sent& f : g_sent) if (f.d.size() > 1 && f.d[1] == 0x17) dtcSent = now;
        if (eng.status() == St::Waiting && dtcSent) { rx(s, 0x7E8, {0x02, 0x57, 0x00}, now += 5); tick(++now); }
        now += 150;                                            // the app's floor between a reply and its next
    }
    TEST_ASSERT_TRUE(dtcSent != 0);
    TEST_ASSERT_TRUE(dtcSent - dtcAt < 100);                   // the very next free slot
    TEST_ASSERT_TRUE(eng.status() == St::Ok);
    TEST_ASSERT_TRUE(s.held(ENG_REQ, now));                    // the app's hold never ran out
    // A non-urgent port of ours would still wait for the hold (the other test).
}

void test_lease_turns_normal_mode_on_and_off()
{
    Rig r;
    alive(r.s, 0);
    r.tick(1);
    TEST_ASSERT_EQUAL(0, (int)g_txCalls.size());               // nobody wants it
    r.eng.start(DTC, 3, 1);
    r.tick(2);
    TEST_ASSERT_TRUE(r.tx);
    TEST_ASSERT_EQUAL(1, (int)g_txCalls.size());
    TEST_ASSERT_TRUE(g_txCalls[0]);
    rx(r.s, 0x7E8, {0x02, 0x57, 0x00}, 3);
    r.tick(4);                                                 // done, no lease: back to listen-only
    TEST_ASSERT_FALSE(r.tx);
    TEST_ASSERT_FALSE(g_txCalls.back());
    r.s.lease(0, 1000);                                        // a poller keeps it
    r.eng.start(DTC, 3, 5);
    r.tick(6);
    rx(r.s, 0x7E8, {0x02, 0x57, 0x00}, 7);
    r.tick(8);
    TEST_ASSERT_TRUE(r.tx);
    alive(r.s, 999);
    r.tick(999);
    TEST_ASSERT_TRUE(r.tx);
    alive(r.s, 1000);
    r.tick(1000);
    TEST_ASSERT_FALSE(r.tx);
}

void test_a_controller_that_will_not_transmit()
{
    Rig r;
    alive(r.s, 0);
    g_txOk = false;
    r.eng.start(DTC, 3, 0);
    r.tick(1);
    TEST_ASSERT_TRUE(r.eng.status() == St::SendFailed);
    TEST_ASSERT_EQUAL_STRING("tx", r.eng.gate());
    TEST_ASSERT_EQUAL(0, (int)g_sent.size());
}

void test_gates_quiet_fault_trial()
{
    Rig r;
    r.eng.start(DTC, 3, 0);
    r.tick(1);                                                 // no frame ever: quiet
    TEST_ASSERT_TRUE(r.eng.status() == St::SendFailed);
    TEST_ASSERT_EQUAL_STRING("quiet", r.eng.gate());
    alive(r.s, 10);
    r.eng.start(DTC, 3, 10);
    r.tick(11, false, true);
    TEST_ASSERT_EQUAL_STRING("fault", r.eng.gate());
    r.eng.start(DTC, 3, 12);
    r.tick(13, true, false);
    TEST_ASSERT_EQUAL_STRING("trial", r.eng.gate());
    TEST_ASSERT_EQUAL(0, (int)g_sent.size());
    // The bus goes quiet while transmitting: back to listen-only.
    r.s.lease(1, 100000);
    r.eng.start(DTC, 3, 14);
    r.tick(14);
    TEST_ASSERT_TRUE(r.tx);
    rx(r.s, 0x7E8, {0x02, 0x57, 0x00}, 15);
    r.tick(16);
    r.tick(15 + Scheduler::QUIET_MS);
    TEST_ASSERT_FALSE(r.tx);
}

void test_the_bucket_counts_every_frame_ours_included()
{
    Rig r;
    alive(r.s, 0);
    r.s.bucket().take(198, 0);                                 // 2 left
    r.eng.start(DTC, 3, 0);                                     // 1 frame + its FC = 2
    r.tick(1);
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());
    rx(r.s, 0x7E8, {0x02, 0x57, 0x00}, 2);
    r.tick(2);
    r.eng.clear();
    r.eng.start(DTC, 3, 3);
    r.tick(3);
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());                  // no tokens: waits, still queued
    TEST_ASSERT_TRUE(r.eng.status() == St::Waiting);
    alive(r.s, 25);
    r.tick(25);                                                // 22 ms = 2 frames
    TEST_ASSERT_EQUAL(2, (int)g_sent.size());
}

void test_the_apps_port_long_request_and_room()
{
    Rig r;
    alive(r.s, 0);
    uint8_t w[20] = {0x2E, 0xF1, 0x90};
    TEST_ASSERT_EQUAL(Obd::Verdict::Arm, r.app.startObd(0x7E0, w, 20, g_ra, sizeof(g_ra), 0, 1000, false, true));
    TEST_ASSERT_EQUAL(0, (int)g_sent.size());
    TEST_ASSERT_EQUAL(Obd::Verdict::Ok, r.app.startObd(0x7E0, w, 20, g_ra, sizeof(g_ra), 0, 1000, true, true));
    r.tick(1);
    TEST_ASSERT_EQUAL_HEX8(0x10, g_sent[0].d[0]);
    rx(r.s, 0x7E8, {0x30, 0x00, 0x00}, 2);
    TEST_ASSERT_EQUAL(3, (int)g_sent.size());
    rx(r.s, 0x7E8, {0x03, 0x6E, 0xF1, 0x90}, 3);
    r.tick(4);
    TEST_ASSERT_TRUE(r.app.status() == St::Ok);
    TEST_ASSERT_EQUAL_HEX32(0x7E8, r.app.respId());
    // Our port's room caps its reply (REPLY_MAX). (The app's hold on 0x7E0 ended.)
    r.s.hold(ENG_REQ, 5);
    r.eng.start(DTC, 3, 5);
    r.tick(5);
    rx(r.s, 0x7E8, {0x10, (uint8_t)(REPLY_MAX + 1), 0x57, 0x2A, 0, 0, 0, 0}, 6);
    r.tick(7);
    TEST_ASSERT_TRUE(r.eng.status() == St::Bad);
}

void test_send_failure_of_the_first_frame()
{
    Rig r;
    alive(r.s, 0);
    g_sendOk = false;
    r.eng.start(DTC, 3, 0);
    r.tick(1);
    TEST_ASSERT_TRUE(r.eng.status() == St::SendFailed);
    TEST_ASSERT_EQUAL_STRING("", r.eng.gate());
    TEST_ASSERT_FALSE(r.s.busy());
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_our_port_reads_only_the_stop_frame);
    RUN_TEST(test_priority_and_one_in_flight);
    RUN_TEST(test_the_apps_hold_skips_our_read_not_the_apps);
    RUN_TEST(test_the_stop_frame_goes_first_through_an_app_polling_the_engine);
    RUN_TEST(test_lease_turns_normal_mode_on_and_off);
    RUN_TEST(test_a_controller_that_will_not_transmit);
    RUN_TEST(test_gates_quiet_fault_trial);
    RUN_TEST(test_the_bucket_counts_every_frame_ours_included);
    RUN_TEST(test_the_apps_port_long_request_and_room);
    RUN_TEST(test_send_failure_of_the_first_frame);
    return UNITY_END();
}
