#include <unity.h>
#include <string.h>
#include <vector>
#include "diag/IsoTp.h"

// Diag::IsoTp, the one ISO-TP (docs/design/can-architecture.md, step 1): what
// test_diag pins for CarDiag's reads (Exchange) and test_obd for the adapter
// (Obd::Transfer), against the core itself, no policy.

using Diag::IsoTp;
using St = IsoTp::Status;

namespace
{
    struct Sent { uint32_t id; std::vector<uint8_t> d; };
    std::vector<Sent> g_sent;
    bool g_sendOk = true;
    bool fakeSend(uint32_t id, const uint8_t* d, uint8_t len, void*)
    {
        if (!g_sendOk) return false;
        g_sent.push_back(Sent{id, std::vector<uint8_t>(d, d + len)});
        return true;
    }
    uint8_t g_small[64], g_big[4095];
    const uint8_t R2[] = {0x21, 0xC1};

    void rx(IsoTp& t, uint32_t id, std::initializer_list<uint8_t> b, uint32_t now)
    {
        std::vector<uint8_t> v(b);
        t.onFrame(id, v.data(), (uint8_t)v.size(), now);
    }
}

void setUp() { g_sent.clear(); g_sendOk = true; }
void tearDown() {}

// ---- the request ----------------------------------------------------------------

void test_single_frame_padded_to_8_and_one_at_a_time()
{
    IsoTp t(fakeSend, nullptr, g_small, sizeof(g_small));
    TEST_ASSERT_TRUE(t.start(0x744, 0x764, R2, 2, 0, 1000));
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());
    TEST_ASSERT_EQUAL_HEX32(0x744, g_sent[0].id);
    // 8 bytes, 00 after the request: the S3000 answered no 3-byte frame (mo-4580, 2026-12-15)
    const uint8_t want[] = {0x02, 0x21, 0xC1, 0, 0, 0, 0, 0};
    TEST_ASSERT_EQUAL(8, (int)g_sent[0].d.size());
    TEST_ASSERT_EQUAL_HEX8_ARRAY(want, g_sent[0].d.data(), 8);
    TEST_ASSERT_FALSE(t.start(0x744, 0x764, R2, 2, 1, 1000));
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());
    TEST_ASSERT_TRUE(t.status() == St::Waiting);
}

void test_multi_frame_request_paced_by_flow_control()
{
    IsoTp t(fakeSend, nullptr, g_big, sizeof(g_big));
    uint8_t r[20] = {0x2E};
    for (int i = 1; i < 20; ++i) r[i] = (uint8_t)i;
    TEST_ASSERT_TRUE(t.start(0x7E0, 0x7E8, r, 20, 0, 1000));
    TEST_ASSERT_EQUAL_HEX8(0x10, g_sent[0].d[0]);
    TEST_ASSERT_EQUAL_HEX8(20, g_sent[0].d[1]);
    t.tick(50);
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());               // nothing before the FC
    rx(t, 0x7E8, {0x30, 0x00, 0x05}, 60);                   // all, 5 ms apart
    TEST_ASSERT_EQUAL(2, (int)g_sent.size());
    t.tick(64);
    TEST_ASSERT_EQUAL(2, (int)g_sent.size());
    t.tick(65);
    TEST_ASSERT_EQUAL(3, (int)g_sent.size());
    TEST_ASSERT_EQUAL_HEX8(0x22, g_sent[2].d[0]);
    TEST_ASSERT_EQUAL(8, (int)g_sent[2].d.size());
    rx(t, 0x7E8, {0x03, 0x6E, 0x01, 0x02}, 80);
    TEST_ASSERT_TRUE(t.status() == St::Ok);
    TEST_ASSERT_EQUAL_UINT16(3, t.framesSent());
}

void test_block_size_wait_and_overflow()
{
    IsoTp t(fakeSend, nullptr, g_big, sizeof(g_big));
    uint8_t r[30] = {0x3B};
    t.start(0x745, 0x765, r, 30, 0, 1000);
    rx(t, 0x765, {0x30, 0x02, 0x00}, 10);                   // two, then ask
    TEST_ASSERT_EQUAL(3, (int)g_sent.size());
    rx(t, 0x765, {0x31, 0x00, 0x00}, 20);                   // wait
    t.tick(30);
    TEST_ASSERT_EQUAL(3, (int)g_sent.size());
    rx(t, 0x765, {0x30, 0x00, 0x00}, 40);
    TEST_ASSERT_EQUAL(5, (int)g_sent.size());
    t.clear();
    t.start(0x745, 0x765, r, 30, 100, 1000);
    rx(t, 0x765, {0x32, 0x00, 0x00}, 110);                  // overflow
    TEST_ASSERT_TRUE(t.status() == St::Bad);
}

void test_a_full_queue_retries_the_consecutive_frame()
{
    IsoTp t(fakeSend, nullptr, g_big, sizeof(g_big));
    uint8_t r[20] = {0x2E};
    t.start(0x7E0, 0x7E8, r, 20, 0, 1000);
    g_sendOk = false;
    rx(t, 0x7E8, {0x30, 0x00, 0x00}, 5);
    TEST_ASSERT_TRUE(t.status() == St::Waiting);
    g_sendOk = true;
    t.tick(6);
    TEST_ASSERT_EQUAL(3, (int)g_sent.size());
}

void test_a_7f_to_the_first_frame_ends_the_request()
{
    IsoTp t(fakeSend, nullptr, g_big, sizeof(g_big));
    uint8_t r[20] = {0x2E};
    t.start(0x7E0, 0x7E8, r, 20, 0, 1000);
    rx(t, 0x7E8, {0x03, 0x7F, 0x2E, 0x22}, 10);
    TEST_ASSERT_TRUE(t.status() == St::Negative);
    t.tick(20);
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());
}

void test_first_frame_not_taken_is_send_failed()
{
    IsoTp t(fakeSend, nullptr, g_small, sizeof(g_small));
    g_sendOk = false;
    TEST_ASSERT_FALSE(t.start(0x744, 0x764, R2, 2, 0, 1000));
    TEST_ASSERT_TRUE(t.status() == St::SendFailed);
}

// ---- the reply ------------------------------------------------------------------

void test_a_multi_frame_reply_gets_one_flow_control()
{
    IsoTp t(fakeSend, nullptr, g_small, sizeof(g_small));
    t.start(0x744, 0x764, R2, 2, 0, 1000);
    rx(t, 0x764, {0x10, 0x0C, 0x61, 0xC1, 1, 2, 3, 4}, 10);
    TEST_ASSERT_EQUAL(2, (int)g_sent.size());
    const uint8_t fc[] = {0x30, 0x00, 0x00};
    TEST_ASSERT_EQUAL_HEX32(0x744, g_sent[1].id);
    TEST_ASSERT_EQUAL_HEX8_ARRAY(fc, g_sent[1].d.data(), 3);
    rx(t, 0x764, {0x21, 5, 6, 7, 8, 9, 10, 0xAA}, 20);      // past the length: ignored
    TEST_ASSERT_TRUE(t.status() == St::Ok);
    TEST_ASSERT_EQUAL_UINT16(12, t.replyLen());
    TEST_ASSERT_EQUAL(2, (int)g_sent.size());
}

void test_the_room_bounds_the_reply()
{
    IsoTp t(fakeSend, nullptr, g_small, sizeof(g_small));
    t.start(0x744, 0x764, R2, 2, 0, 1000);
    rx(t, 0x764, {0x10, 65, 0x61, 0xC1, 0, 0, 0, 0}, 1);
    TEST_ASSERT_TRUE(t.status() == St::Bad);
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());               // no FC for what does not fit
    IsoTp b(fakeSend, nullptr, g_big, sizeof(g_big));
    b.start(0x7E0, 0x7E8, R2, 2, 0, 1000);
    rx(b, 0x7E8, {0x1F, 0xFF, 0x61, 0x80, 0, 0, 0, 0}, 1);  // 4095
    TEST_ASSERT_TRUE(b.status() == St::Waiting);
}

void test_reply_checks_sid_lengths_sequence()
{
    IsoTp t(fakeSend, nullptr, g_small, sizeof(g_small));
    t.start(0x744, 0x764, R2, 2, 0, 1000);
    rx(t, 0x764, {0x03, 0x62, 0xC1, 0x00}, 1);              // not 61
    TEST_ASSERT_TRUE(t.status() == St::Bad);
    t.start(0x744, 0x764, R2, 2, 2, 1000);
    rx(t, 0x764, {0x03, 0x7F, 0x10, 0x12}, 3);              // a 7F to another service
    TEST_ASSERT_TRUE(t.status() == St::Bad);
    t.start(0x744, 0x764, R2, 2, 4, 1000);
    rx(t, 0x764, {0x00, 0x61}, 5);                          // SF of length 0
    TEST_ASSERT_TRUE(t.status() == St::Bad);
    t.start(0x744, 0x764, R2, 2, 6, 1000);
    rx(t, 0x764, {0x05, 0x61, 0xC1}, 7);                    // says 5, carries 2
    TEST_ASSERT_TRUE(t.status() == St::Bad);
    t.start(0x744, 0x764, R2, 2, 8, 1000);
    rx(t, 0x764, {0x10, 0x10, 0x61, 0xC1, 0, 0, 0, 0}, 9);
    rx(t, 0x764, {0x22, 0, 0, 0, 0, 0, 0, 0}, 10);          // SN 2 before 1
    TEST_ASSERT_TRUE(t.status() == St::Bad);
    t.start(0x744, 0x764, R2, 2, 11, 1000);
    rx(t, 0x764, {0x02, 0x61, 0xC1, 0xAA, 0xAA, 0xAA, 0xAA, 0xAA}, 12);   // padded: the length rules
    TEST_ASSERT_TRUE(t.status() == St::Ok);
    TEST_ASSERT_EQUAL_UINT16(2, t.replyLen());
}

void test_other_ids_and_frames_outside_a_request_are_ignored()
{
    IsoTp t(fakeSend, nullptr, g_small, sizeof(g_small));
    rx(t, 0x764, {0x03, 0x61, 0xC1, 0x00}, 0);              // nothing asked
    TEST_ASSERT_TRUE(t.status() == St::Idle);
    t.start(0x745, 0x765, R2, 2, 0, 1000);
    rx(t, 0x764, {0x10, 0x0C, 0x61, 0xC1, 1, 2, 3, 4}, 1);  // another ECU
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());
    rx(t, 0x765, {0x30, 0x00, 0x00}, 2);                    // an ECU's FC with no long request
    TEST_ASSERT_TRUE(t.status() == St::Waiting);
    t.tick(1000);                                           // and it moved no timer
    TEST_ASSERT_TRUE(t.status() == St::Timeout);
}

void test_pending_waits_its_own_limit_then_negative_or_timeout()
{
    IsoTp t(fakeSend, nullptr, g_small, sizeof(g_small));
    t.start(0x744, 0x764, R2, 2, 0, 1000);
    rx(t, 0x764, {0x03, 0x7F, 0x21, 0x78}, 100);
    t.tick(100 + IsoTp::PENDING_MS - 1);
    TEST_ASSERT_TRUE(t.status() == St::Waiting);
    rx(t, 0x764, {0x03, 0x7F, 0x21, 0x12}, 2000);
    TEST_ASSERT_TRUE(t.status() == St::Negative);
    TEST_ASSERT_EQUAL_HEX8(0x12, t.nrc());
    TEST_ASSERT_EQUAL_UINT16(3, t.replyLen());
    t.start(0x744, 0x764, R2, 2, 3000, 1000);
    rx(t, 0x764, {0x03, 0x7F, 0x21, 0x78}, 3100);
    t.tick(3100 + IsoTp::PENDING_MS);
    TEST_ASSERT_TRUE(t.status() == St::Timeout);
    t.start(0x744, 0x764, R2, 2, 10000, 1000);              // the next one has its own limit again
    t.tick(10999);
    TEST_ASSERT_TRUE(t.status() == St::Waiting);
    t.tick(11000);
    TEST_ASSERT_TRUE(t.status() == St::Timeout);
}

void test_functional_takes_the_first_responder()
{
    IsoTp t(fakeSend, nullptr, g_big, sizeof(g_big));
    const uint8_t r[] = {0x01, 0x00};
    t.start(0x7DF, 0, r, 2, 0, 1000);
    rx(t, 0x7F0, {0x02, 0x41, 0x00}, 1);                    // outside 7E8..7EF
    TEST_ASSERT_TRUE(t.status() == St::Waiting);
    rx(t, 0x7E9, {0x10, 0x08, 0x41, 0x00, 1, 2, 3, 4}, 2);
    TEST_ASSERT_EQUAL_HEX32(0x7E1, g_sent[1].id);
    rx(t, 0x7E8, {0x06, 0x41, 0x00, 9, 9, 9, 9}, 3);        // not ours now
    rx(t, 0x7E9, {0x21, 5, 6}, 4);
    TEST_ASSERT_TRUE(t.status() == St::Ok);
    TEST_ASSERT_EQUAL_HEX32(0x7E9, t.respId());
}

void test_refuse_clears_and_sends_nothing()
{
    IsoTp t(fakeSend, nullptr, g_small, sizeof(g_small));
    t.start(0x744, 0x764, R2, 2, 0, 1000);
    rx(t, 0x764, {0x02, 0x61, 0xC1}, 1);
    TEST_ASSERT_EQUAL_UINT16(2, t.replyLen());
    t.refuse();
    TEST_ASSERT_TRUE(t.status() == St::Refused);
    TEST_ASSERT_EQUAL_UINT16(0, t.replyLen());
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());
    TEST_ASSERT_EQUAL_STRING("refused", IsoTp::statusId(t.status()));
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_single_frame_padded_to_8_and_one_at_a_time);
    RUN_TEST(test_multi_frame_request_paced_by_flow_control);
    RUN_TEST(test_block_size_wait_and_overflow);
    RUN_TEST(test_a_full_queue_retries_the_consecutive_frame);
    RUN_TEST(test_a_7f_to_the_first_frame_ends_the_request);
    RUN_TEST(test_first_frame_not_taken_is_send_failed);
    RUN_TEST(test_a_multi_frame_reply_gets_one_flow_control);
    RUN_TEST(test_the_room_bounds_the_reply);
    RUN_TEST(test_reply_checks_sid_lengths_sequence);
    RUN_TEST(test_other_ids_and_frames_outside_a_request_are_ignored);
    RUN_TEST(test_pending_waits_its_own_limit_then_negative_or_timeout);
    RUN_TEST(test_functional_takes_the_first_responder);
    RUN_TEST(test_refuse_clears_and_sends_nothing);
    return UNITY_END();
}
