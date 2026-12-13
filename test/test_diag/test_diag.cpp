#include <unity.h>
#include <string.h>
#include <vector>
#include "diag/ClimDiag.h"

// The one transmit on the car bus (src/diag/ClimDiag.h): what goes out, what
// a reply must look like, and that nothing else ever leaves.

using namespace Diag;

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
    const uint8_t REQ[] = {0x21, 0xC1};

    void rx(Exchange& e, std::initializer_list<uint8_t> b, uint32_t now, uint32_t id = CLIM_RESP)
    {
        std::vector<uint8_t> v(b);
        e.onFrame(id, v.data(), (uint8_t)v.size(), now);
    }
}

void setUp() { g_sent.clear(); g_sendOk = true; }
void tearDown() {}

void test_only_the_sweeps_four_requests_are_allowed_and_nothing_else_leaves()
{
    Exchange e(fakeSend, nullptr);
    const uint8_t clear[] = {0x14, 0xFF, 0x00}, other[] = {0x21, 0xC3}, prog[] = {0x10, 0x85},
                  write[] = {0x3B, 0x01}, reset[] = {0x11, 0x01}, tp00[] = {0x3E, 0x00};
    TEST_ASSERT_FALSE(e.start(clear, 3, 0));
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Refused);
    TEST_ASSERT_FALSE(e.start(other, 2, 0));
    TEST_ASSERT_FALSE(e.start(prog, 2, 0));
    TEST_ASSERT_FALSE(e.start(write, 2, 0));
    TEST_ASSERT_FALSE(e.start(reset, 2, 0));
    TEST_ASSERT_FALSE(e.start(tp00, 2, 0));
    TEST_ASSERT_FALSE(e.start(nullptr, 0, 0));
    TEST_ASSERT_EQUAL(0, (int)g_sent.size());
    const uint8_t ok[][2] = {{0x21, 0xC1}, {0x21, 0x80}, {0x21, 0xC0}, {0x21, 0xC2}, {0x21, 0x90},
                             {0x21, 0xA0}, {0x10, 0xC0}, {0x3E, 0x01}, {0x10, 0x81}};
    for (const auto& r : ok) TEST_ASSERT_TRUE(Diag::allowed(r, 2));
    const uint8_t no[][2] = {{0x3B, 0x90}, {0x30, 0x01}, {0x31, 0x01}, {0x21, 0x81}, {0x10, 0x00}};
    for (const auto& r : no) TEST_ASSERT_FALSE(Diag::allowed(r, 2));
}

void test_decode_2190_setpoint_blower_distribution()
{
    // byte 3: recirc 1 (0b001), setpoint x=14 -> 22.0 C; byte 4: dist 5, blower 4 (= 3);
    // byte 5: voir clair on, AC on.
    const uint8_t r[] = {0x61, 0x90, (uint8_t)(1 << 5 | 14), 0x54, 0x12, 0, 0};
    Clim2190 v;
    TEST_ASSERT_TRUE(decode2190(r, sizeof(r), v));
    TEST_ASSERT_EQUAL(1, v.recirc);
    TEST_ASSERT_EQUAL(220, v.setX10);
    TEST_ASSERT_EQUAL(5, v.dist);
    TEST_ASSERT_EQUAL(4, v.blower);
    TEST_ASSERT_EQUAL(2, v.ac);
    TEST_ASSERT_EQUAL(1, v.clear);
    // The car's own reply (2026-10-28, in the 10 C0 session): AUTO, 20.0 C.
    const uint8_t car[] = {0x61, 0x90, 0x0A, 0x00, 0x00, 0x00, 0xF0, 0x00, 0x00, 0x38, 0x33, 0x2B};
    TEST_ASSERT_TRUE(decode2190(car, sizeof(car), v));
    TEST_ASSERT_EQUAL(200, v.setX10);
    TEST_ASSERT_EQUAL(0, v.blower);
    TEST_ASSERT_EQUAL(0, v.dist);
    TEST_ASSERT_EQUAL(0, v.recirc);
    TEST_ASSERT_EQUAL(0, v.ac);
    TEST_ASSERT_EQUAL(0, v.clear);
    const uint8_t c1[] = {0x61, 0xC1, 0, 0, 0};
    TEST_ASSERT_FALSE(decode2190(c1, sizeof(c1), v));
}

void test_a_session_reply_50_c0_is_ok()
{
    Exchange e(fakeSend, nullptr);
    const uint8_t s[] = {0x10, 0xC0};
    TEST_ASSERT_TRUE(e.start(s, 2, 0));
    rx(e, {0x02, 0x50, 0xC0}, 10);
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Ok);
}

void test_the_request_is_02_21_c1_to_0x744_unpadded()
{
    Exchange e(fakeSend, nullptr);
    TEST_ASSERT_TRUE(e.start(REQ, 2, 100));
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());
    TEST_ASSERT_EQUAL_HEX32(0x744, g_sent[0].id);
    const uint8_t want[] = {0x02, 0x21, 0xC1};
    TEST_ASSERT_EQUAL(3, (int)g_sent[0].d.size());
    TEST_ASSERT_EQUAL_HEX8_ARRAY(want, g_sent[0].d.data(), 3);
    TEST_ASSERT_FALSE(e.start(REQ, 2, 101));              // one at a time
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());
}

void test_a_multi_frame_reply_gets_one_flow_control_and_decodes()
{
    Exchange e(fakeSend, nullptr);
    e.start(REQ, 2, 0);
    // 61 C1, id 01, outside 49 (9 C), UCH 02, water 130 (90 C), ECM 03,
    // evap 100 (10.0 C), cabin 84 (2.0 C), sun 20 (60 W/m2), 00, batt 176.
    rx(e, {0x10, 0x0C, 0x61, 0xC1, 0x01, 49, 0x02, 130}, 10);
    TEST_ASSERT_EQUAL(2, (int)g_sent.size());
    const uint8_t fc[] = {0x30, 0x00, 0x00};
    TEST_ASSERT_EQUAL_HEX32(0x744, g_sent[1].id);
    TEST_ASSERT_EQUAL(3, (int)g_sent[1].d.size());
    TEST_ASSERT_EQUAL_HEX8_ARRAY(fc, g_sent[1].d.data(), 3);
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Waiting);
    rx(e, {0x21, 0x03, 100, 84, 20, 0x00, 176, 0xAA}, 20);   // past the length: ignored
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Ok);
    TEST_ASSERT_EQUAL(12, e.replyLen());
    TEST_ASSERT_EQUAL(2, (int)g_sent.size());               // no second flow control
    ClimValues v;
    TEST_ASSERT_TRUE(decode21C1(e.reply(), e.replyLen(), v));
    TEST_ASSERT_EQUAL_INT16(20, v.cabinX10);
    TEST_ASSERT_EQUAL_INT16(100, v.evapX10);
    TEST_ASSERT_EQUAL_INT16(9, v.outsideC);
    TEST_ASSERT_EQUAL_INT16(90, v.coolantC);
    TEST_ASSERT_EQUAL_UINT16(60, v.sunWm2);
    TEST_ASSERT_EQUAL_UINT16(1373, v.battX100);              // 176 x 0.078 = 13.73 V
}

void test_other_ids_and_frames_before_the_request_are_ignored()
{
    Exchange e(fakeSend, nullptr);
    rx(e, {0x03, 0x61, 0xC1, 0x00}, 0);                      // nothing asked
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Idle);
    e.start(REQ, 2, 0);
    rx(e, {0x10, 0x0C, 0x61, 0xC1, 1, 2, 3, 4}, 5, 0x763);   // another ECU
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());                // no flow control for it
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Waiting);
}

void test_a_negative_reply_and_response_pending()
{
    Exchange e(fakeSend, nullptr);
    e.start(REQ, 2, 0);
    rx(e, {0x03, 0x7F, 0x21, 0x78}, 500);                    // pending: wait on, longer
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Waiting);
    e.tick(500 + REPLY_TIMEOUT_MS + 100);
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Waiting);
    rx(e, {0x03, 0x7F, 0x21, 0x12}, 2000);
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Negative);
    TEST_ASSERT_EQUAL_HEX8(0x12, e.nrc());
}

void test_timeout_bad_sequence_and_a_refusing_controller()
{
    Exchange e(fakeSend, nullptr);
    e.start(REQ, 2, 0);
    e.tick(REPLY_TIMEOUT_MS - 1);
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Waiting);
    e.tick(REPLY_TIMEOUT_MS);
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Timeout);

    e.clear();
    e.start(REQ, 2, 0);
    rx(e, {0x10, 0x0C, 0x61, 0xC1, 1, 2, 3, 4}, 1);
    rx(e, {0x22, 5, 6, 7, 8, 9, 10, 11}, 2);                 // seq 2, wanted 1
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Bad);

    g_sendOk = false;
    e.clear();
    TEST_ASSERT_FALSE(e.start(REQ, 2, 0));
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::SendFailed);
}

void test_decode_wants_61_c1()
{
    ClimValues v;
    const uint8_t wrong[] = {0x61, 0xC2, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
    const uint8_t shortr[] = {0x61, 0xC1, 0, 0};
    TEST_ASSERT_FALSE(decode21C1(wrong, sizeof(wrong), v));
    TEST_ASSERT_FALSE(decode21C1(shortr, sizeof(shortr), v));
}

void test_uch_allowlist_reads_only_and_nothing_crosses_ecus()
{
    const uint8_t ok[][2] = {{0x10, 0xC0}, {0x21, 0x14}, {0x21, 0x15}, {0x10, 0x81}};
    for (const auto& r : ok) TEST_ASSERT_TRUE(Diag::allowed(UCH_REQ, r, 2));
    // no clear (14 FF 00), no write, no IO control, no other read, no climate read on the UCH
    const uint8_t no[][2] = {{0x14, 0xFF}, {0x3B, 0x14}, {0x30, 0x01}, {0x21, 0x10}, {0x21, 0xC1}, {0x3E, 0x01}};
    for (const auto& r : no) TEST_ASSERT_FALSE(Diag::allowed(UCH_REQ, r, 2));
    TEST_ASSERT_FALSE(Diag::allowed(0x7DF, ok[1], 2));
    TEST_ASSERT_FALSE(Diag::allowed(CLIM_REQ, ok[1], 2));   // 21 14 is not the climate's
    const uint8_t clear[] = {0x14, 0xFF, 0x00};
    TEST_ASSERT_FALSE(Diag::allowed(UCH_REQ, clear, 3));
}

void test_uch_21_14_goes_to_0x745_reads_0x765_and_decodes_the_indicators()
{
    Exchange e(fakeSend, nullptr, UCH_REQ, UCH_RESP);
    const uint8_t req[] = {0x21, 0x14};
    TEST_ASSERT_TRUE(e.start(req, 2, 0));
    TEST_ASSERT_EQUAL_HEX32(0x745, g_sent[0].id);
    const uint8_t sf[] = {0x02, 0x21, 0x14};
    TEST_ASSERT_EQUAL_HEX8_ARRAY(sf, g_sent[0].d.data(), 3);
    // 24 bytes: byte 6 (r[5]) = 0x50 (right open 0x40 + left lamp 0x10), byte 22 (r[21]) = 0x08 (left stored)
    rx(e, {0x10, 24, 0x61, 0x14, 0, 0, 0, 0x50}, 10, CLIM_RESP);   // the climate's id: not ours
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Waiting);
    rx(e, {0x10, 24, 0x61, 0x14, 0, 0, 0, 0x50}, 10, UCH_RESP);
    TEST_ASSERT_EQUAL(2, (int)g_sent.size());
    TEST_ASSERT_EQUAL_HEX32(0x745, g_sent[1].id);              // flow control to the UCH
    rx(e, {0x21, 0, 0, 0, 0, 0, 0, 0}, 20, UCH_RESP);          // bytes 7..13
    rx(e, {0x22, 0, 0, 0, 0, 0, 0, 0}, 30, UCH_RESP);          // 14..20
    rx(e, {0x23, 0, 0x08, 0, 0, 0, 0, 0}, 40, UCH_RESP);       // 21..24
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Ok);
    TEST_ASSERT_EQUAL(24, e.replyLen());
    Indicators v;
    TEST_ASSERT_TRUE(decode2114(e.reply(), e.replyLen(), v));
    TEST_ASSERT_TRUE(v.rightOpen);
    TEST_ASSERT_FALSE(v.rightLamp);
    TEST_ASSERT_FALSE(v.leftOpen);
    TEST_ASSERT_TRUE(v.leftLamp);
    TEST_ASSERT_TRUE(v.leftOpenStored);
    TEST_ASSERT_FALSE(v.rightOpenStored);
    TEST_ASSERT_EQUAL_HEX8(0x50, v.b6);
    TEST_ASSERT_EQUAL_HEX8(0x08, v.b22);
}

void test_decode_2114_masks_and_2115_currents()
{
    uint8_t r[34] = {0x61, 0x14};
    Indicators v;
    r[5] = 0x80 | 0x08; r[21] = 0x40;                          // right lamp, left open; right stored
    TEST_ASSERT_TRUE(decode2114(r, sizeof(r), v));
    TEST_ASSERT_TRUE(v.rightLamp && v.leftOpen && v.rightOpenStored);
    TEST_ASSERT_FALSE(v.rightOpen || v.leftLamp || v.leftOpenStored);
    r[5] = 0x27; r[21] = 0xB7;                                 // every other bit: nothing of ours
    TEST_ASSERT_TRUE(decode2114(r, sizeof(r), v));
    TEST_ASSERT_FALSE(v.rightOpen || v.rightLamp || v.leftOpen || v.leftLamp || v.rightOpenStored || v.leftOpenStored);
    TEST_ASSERT_FALSE(decode2114(r, 21, v));                   // stops before byte 22
    r[1] = 0x15;
    TEST_ASSERT_FALSE(decode2114(r, sizeof(r), v));
    const uint8_t c[] = {0x61, 0x15, 0x01, 0x2C, 0x00, 0x0A};
    uint16_t l = 0, rr = 0;
    TEST_ASSERT_TRUE(decode2115(c, sizeof(c), l, rr));
    TEST_ASSERT_EQUAL_UINT16(300, l);
    TEST_ASSERT_EQUAL_UINT16(10, rr);
    TEST_ASSERT_FALSE(decode2115(c, 5, l, rr));
}


int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_only_the_sweeps_four_requests_are_allowed_and_nothing_else_leaves);
    RUN_TEST(test_a_session_reply_50_c0_is_ok);
    RUN_TEST(test_decode_2190_setpoint_blower_distribution);
    RUN_TEST(test_the_request_is_02_21_c1_to_0x744_unpadded);
    RUN_TEST(test_a_multi_frame_reply_gets_one_flow_control_and_decodes);
    RUN_TEST(test_other_ids_and_frames_before_the_request_are_ignored);
    RUN_TEST(test_a_negative_reply_and_response_pending);
    RUN_TEST(test_timeout_bad_sequence_and_a_refusing_controller);
    RUN_TEST(test_decode_wants_61_c1);
    RUN_TEST(test_uch_allowlist_reads_only_and_nothing_crosses_ecus);
    RUN_TEST(test_uch_21_14_goes_to_0x745_reads_0x765_and_decodes_the_indicators);
    RUN_TEST(test_decode_2114_masks_and_2115_currents);
    return UNITY_END();
}
