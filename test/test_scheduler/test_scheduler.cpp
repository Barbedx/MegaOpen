#include <unity.h>
#include <string.h>
#include <vector>
#include "diag/Scheduler.h"
#include "diag/ClimDiag.h"

// CAN A's scheduler (src/diag/Scheduler.h, architecture step 2): priority,
// one request in flight, the app's hold, the lease, the gates, the bucket.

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

    uint8_t g_rc[REPLY_MAX], g_ru[REPLY_MAX], g_re[REPLY_MAX], g_ra[4095];
    const uint8_t C1[] = {0x21, 0xC1}, U14[] = {0x21, 0x14}, A0[] = {0x21, 0xA0};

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
        Port uch{UCH_REQ, UCH_RESP, g_ru, sizeof(g_ru), REPLY_TIMEOUT_MS};
        Port clim{CLIM_REQ, CLIM_RESP, g_rc, sizeof(g_rc), REPLY_TIMEOUT_MS};
        bool tx = false;
        Rig() { s.add(app); s.add(eng); s.add(uch); s.add(clim); }
        void tick(uint32_t now, bool trial = false, bool fault = false)
        {
            s.tick(now, trial, fault, tx);
            tx = s.transmitting();
        }
    };
}

void setUp() { g_sent.clear(); g_sendOk = true; g_txOk = true; g_txCalls.clear(); }
void tearDown() {}

void test_a_port_is_exchange_for_its_client()
{
    Rig r;
    alive(r.s, 0);
    const uint8_t w[] = {0x3B, 0x01};
    TEST_ASSERT_FALSE(r.clim.start(w, 2, 0));                  // not on its allowlist
    TEST_ASSERT_TRUE(r.clim.status() == St::Refused);
    TEST_ASSERT_TRUE(r.clim.start(C1, 2, 0));
    TEST_ASSERT_TRUE(r.clim.status() == St::Waiting);
    TEST_ASSERT_FALSE(r.clim.start(C1, 2, 0));                 // one at a time
    TEST_ASSERT_EQUAL(0, (int)g_sent.size());                  // nothing until the tick
    r.tick(1);
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());
    TEST_ASSERT_EQUAL_HEX32(0x744, g_sent[0].id);
    const uint8_t want[] = {0x02, 0x21, 0xC1};
    TEST_ASSERT_EQUAL_HEX8_ARRAY(want, g_sent[0].d.data(), 3);
    rx(r.s, 0x764, {0x10, 0x0C, 0x61, 0xC1, 1, 2, 3, 4}, 5);
    TEST_ASSERT_EQUAL_HEX32(0x744, g_sent[1].id);              // FC
    rx(r.s, 0x764, {0x21, 5, 6, 7, 8, 9, 10}, 6);
    r.tick(7);
    TEST_ASSERT_TRUE(r.clim.status() == St::Ok);
    TEST_ASSERT_EQUAL(12, r.clim.replyLen());
    TEST_ASSERT_EQUAL_HEX8(0x61, r.clim.reply()[0]);
    r.clim.clear();
    TEST_ASSERT_TRUE(r.clim.status() == St::Idle);
}

void test_priority_and_one_in_flight()
{
    Rig r;
    alive(r.s, 0);
    r.clim.start(C1, 2, 0);
    r.uch.start(U14, 2, 0);
    r.eng.start(A0, 2, 0);
    r.tick(1);
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());
    TEST_ASSERT_EQUAL_HEX32(0x7E0, g_sent[0].id);              // the engine first
    r.tick(2);
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());                  // the others wait for its reply
    rx(r.s, 0x7E8, {0x02, 0x61, 0xA0}, 10);
    r.tick(11);                                                // engine done, UCH out
    TEST_ASSERT_TRUE(r.eng.status() == St::Ok);
    TEST_ASSERT_EQUAL(2, (int)g_sent.size());
    TEST_ASSERT_EQUAL_HEX32(0x745, g_sent[1].id);
    r.tick(11 + REPLY_TIMEOUT_MS);                             // UCH times out, climate out
    TEST_ASSERT_TRUE(r.uch.status() == St::Timeout);
    TEST_ASSERT_EQUAL_HEX32(0x744, g_sent[2].id);
}

void test_the_apps_hold_skips_a_poller_not_the_others()
{
    Rig r;
    alive(r.s, 0);
    TEST_ASSERT_EQUAL(Obd::Verdict::Ok, r.app.startObd(0x745, U14, 2, g_ra, sizeof(g_ra), 0, 1000, false, false));
    r.tick(1);
    TEST_ASSERT_EQUAL_HEX32(0x745, g_sent[0].id);
    rx(r.s, 0x765, {0x02, 0x61, 0x14}, 5);
    r.tick(6);
    TEST_ASSERT_TRUE(r.app.status() == St::Ok);
    TEST_ASSERT_TRUE(r.s.held(UCH_REQ, 6));
    r.uch.start(U14, 2, 6);
    r.clim.start(C1, 2, 6);
    r.tick(7);
    TEST_ASSERT_EQUAL_HEX32(0x744, g_sent.back().id);          // the climate goes, the UCH waits
    rx(r.s, 0x764, {0x02, 0x61, 0xC1}, 8);
    r.tick(9);
    TEST_ASSERT_TRUE(r.uch.status() == St::Waiting);
    TEST_ASSERT_EQUAL(2, (int)g_sent.size());
    alive(r.s, 1 + Scheduler::APP_HOLD_MS);
    r.tick(1 + Scheduler::APP_HOLD_MS);                        // the hold ran out
    TEST_ASSERT_EQUAL_HEX32(0x745, g_sent.back().id);
    // 0x7DF holds the engine.
    r.s.hold(Obd::FUNCTIONAL, 50000);
    TEST_ASSERT_TRUE(r.s.held(0x7E0, 20000));
}

void test_lease_turns_normal_mode_on_and_off()
{
    Rig r;
    alive(r.s, 0);
    r.tick(1);
    TEST_ASSERT_EQUAL(0, (int)g_txCalls.size());               // nobody wants it
    r.clim.start(C1, 2, 1);
    r.tick(2);
    TEST_ASSERT_TRUE(r.tx);
    TEST_ASSERT_EQUAL(1, (int)g_txCalls.size());
    TEST_ASSERT_TRUE(g_txCalls[0]);
    rx(r.s, 0x764, {0x02, 0x61, 0xC1}, 3);
    r.tick(4);                                                 // done, no lease: back to listen-only
    TEST_ASSERT_FALSE(r.tx);
    TEST_ASSERT_FALSE(g_txCalls.back());
    r.s.lease(0, 1000);                                        // a poller keeps it
    r.clim.start(C1, 2, 5);
    r.tick(6);
    rx(r.s, 0x764, {0x02, 0x61, 0xC1}, 7);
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
    r.clim.start(C1, 2, 0);
    r.tick(1);
    TEST_ASSERT_TRUE(r.clim.status() == St::SendFailed);
    TEST_ASSERT_EQUAL_STRING("tx", r.clim.gate());
    TEST_ASSERT_EQUAL(0, (int)g_sent.size());
}

void test_gates_quiet_fault_trial()
{
    Rig r;
    r.clim.start(C1, 2, 0);
    r.tick(1);                                                 // no frame ever: quiet
    TEST_ASSERT_TRUE(r.clim.status() == St::SendFailed);
    TEST_ASSERT_EQUAL_STRING("quiet", r.clim.gate());
    alive(r.s, 10);
    r.clim.start(C1, 2, 10);
    r.tick(11, false, true);
    TEST_ASSERT_EQUAL_STRING("fault", r.clim.gate());
    r.clim.start(C1, 2, 12);
    r.tick(13, true, false);
    TEST_ASSERT_EQUAL_STRING("trial", r.clim.gate());
    TEST_ASSERT_EQUAL(0, (int)g_sent.size());
    // The bus goes quiet while transmitting: back to listen-only.
    r.s.lease(1, 100000);
    r.clim.start(C1, 2, 14);
    r.tick(14);
    TEST_ASSERT_TRUE(r.tx);
    rx(r.s, 0x764, {0x02, 0x61, 0xC1}, 15);
    r.tick(16);
    r.tick(15 + Scheduler::QUIET_MS);
    TEST_ASSERT_FALSE(r.tx);
}

void test_the_bucket_counts_every_frame_ours_included()
{
    Rig r;
    alive(r.s, 0);
    r.s.bucket().take(198, 0);                                 // 2 left
    r.clim.start(C1, 2, 0);                                    // 1 frame + its FC = 2
    r.tick(1);
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());
    rx(r.s, 0x764, {0x02, 0x61, 0xC1}, 2);
    r.tick(2);
    r.clim.clear();
    r.clim.start(C1, 2, 3);
    r.tick(3);
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());                  // no tokens: waits, still queued
    TEST_ASSERT_TRUE(r.clim.status() == St::Waiting);
    alive(r.s, 25);
    r.tick(25);                                                // 22 ms = 2 frames
    TEST_ASSERT_EQUAL(2, (int)g_sent.size());
}

void test_the_sweep_is_exclusive()
{
    Rig r;
    alive(r.s, 0);
    r.s.setExclusive(&r.clim);
    r.eng.start(A0, 2, 0);
    r.clim.start(C1, 2, 0);
    r.tick(1);
    TEST_ASSERT_EQUAL_HEX32(0x744, g_sent[0].id);              // the engine, first by rank, waits
    rx(r.s, 0x764, {0x02, 0x61, 0xC1}, 2);
    r.tick(3);
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());
    r.s.setExclusive(nullptr);
    r.tick(4);
    TEST_ASSERT_EQUAL_HEX32(0x7E0, g_sent[1].id);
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
    // Our port's room caps its reply (64 bytes as Exchange did).
    r.clim.start(C1, 2, 5);
    r.tick(5);
    rx(r.s, 0x764, {0x10, 65, 0x61, 0xC1, 0, 0, 0, 0}, 6);
    r.tick(7);
    TEST_ASSERT_TRUE(r.clim.status() == St::Bad);
}

void test_send_failure_of_the_first_frame()
{
    Rig r;
    alive(r.s, 0);
    g_sendOk = false;
    r.clim.start(C1, 2, 0);
    r.tick(1);
    TEST_ASSERT_TRUE(r.clim.status() == St::SendFailed);
    TEST_ASSERT_EQUAL_STRING("", r.clim.gate());
    TEST_ASSERT_FALSE(r.s.busy());
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_a_port_is_exchange_for_its_client);
    RUN_TEST(test_priority_and_one_in_flight);
    RUN_TEST(test_the_apps_hold_skips_a_poller_not_the_others);
    RUN_TEST(test_lease_turns_normal_mode_on_and_off);
    RUN_TEST(test_a_controller_that_will_not_transmit);
    RUN_TEST(test_gates_quiet_fault_trial);
    RUN_TEST(test_the_bucket_counts_every_frame_ours_included);
    RUN_TEST(test_the_sweep_is_exclusive);
    RUN_TEST(test_the_apps_port_long_request_and_room);
    RUN_TEST(test_send_failure_of_the_first_frame);
    return UNITY_END();
}
