// The probe session's frame ring (display/ProbeTrace.h): it records only
// while armed, lapses by itself, and the page's since/next/lost reading
// never repeats or skips a frame silently.
#include <unity.h>
#include <stdint.h>
#include "display/ProbeTrace.h"

using MegaOpen::ProbeTrace;

void setUp() {}
void tearDown() {}

static const uint8_t kAck[] = {0x74, 0xA3};

void test_nothing_is_kept_unless_armed()
{
    ProbeTrace::Rec buf[8];
    ProbeTrace p; p.attach(buf, 8);
    TEST_ASSERT_FALSE(p.onFrame(0x551, 2, kAck, false, 1000));
    TEST_ASSERT_EQUAL_UINT32(0, p.seq());
}

void test_an_armed_session_lapses_by_itself()
{
    ProbeTrace::Rec buf[8];
    ProbeTrace p; p.attach(buf, 8);
    p.arm(1000, 5000);
    TEST_ASSERT_TRUE(p.armed(5999));
    TEST_ASSERT_TRUE(p.onFrame(0x551, 2, kAck, false, 2000));
    TEST_ASSERT_FALSE(p.armed(6000));
    TEST_ASSERT_FALSE(p.onFrame(0x551, 2, kAck, false, 6000));
    TEST_ASSERT_EQUAL_UINT32(1, p.seq());
}

void test_arm_is_clamped_and_zero_turns_it_off()
{
    ProbeTrace::Rec buf[4];
    ProbeTrace p; p.attach(buf, 4);
    p.arm(0, 0xFFFFFFF0u);
    TEST_ASSERT_EQUAL_UINT32(ProbeTrace::MAX_ARM_MS, p.leftMs(0));
    p.arm(10, 0);
    TEST_ASSERT_FALSE(p.armed(11));
}

void test_read_returns_new_frames_in_order_with_their_direction()
{
    ProbeTrace::Rec buf[8], out[8];
    ProbeTrace p; p.attach(buf, 8);
    p.arm(0, 60000);
    const uint8_t t[] = {0x10, 0x0E, 0x77};
    p.onFrame(0x151, 3, t, true, 10);
    p.onFrame(0x551, 2, kAck, false, 11);
    uint32_t next, lost;
    size_t n = p.read(0, out, 8, next, lost);
    TEST_ASSERT_EQUAL(2, n);
    TEST_ASSERT_EQUAL_UINT32(2, next);
    TEST_ASSERT_EQUAL_UINT32(0, lost);
    TEST_ASSERT_EQUAL_HEX16(0x151, out[0].id);
    TEST_ASSERT_EQUAL_UINT8(1, out[0].tx);
    TEST_ASSERT_EQUAL_HEX8(0x77, out[0].data[2]);
    TEST_ASSERT_EQUAL_UINT8(0, out[1].tx);
    n = p.read(next, out, 8, next, lost);
    TEST_ASSERT_EQUAL(0, n);
    TEST_ASSERT_EQUAL_UINT32(2, next);
}

void test_an_overrun_ring_says_how_many_it_lost()
{
    ProbeTrace::Rec buf[4], out[4];
    ProbeTrace p; p.attach(buf, 4);
    p.arm(0, 60000);
    for (uint32_t i = 0; i < 10; ++i) p.onFrame(0x5F1, 2, kAck, false, i);
    uint32_t next, lost;
    size_t n = p.read(0, out, 4, next, lost);
    TEST_ASSERT_EQUAL(4, n);
    TEST_ASSERT_EQUAL_UINT32(6, lost);
    TEST_ASSERT_EQUAL_UINT32(7, out[0].seq);
    TEST_ASSERT_EQUAL_UINT32(10, next);
}

void test_a_since_from_before_a_reboot_resyncs()
{
    ProbeTrace::Rec buf[4], out[4];
    ProbeTrace p; p.attach(buf, 4);
    p.arm(0, 60000);
    p.onFrame(0x551, 2, kAck, false, 1);
    uint32_t next, lost;
    TEST_ASSERT_EQUAL(0, p.read(500, out, 4, next, lost));
    TEST_ASSERT_EQUAL_UINT32(1, next);
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_nothing_is_kept_unless_armed);
    RUN_TEST(test_an_armed_session_lapses_by_itself);
    RUN_TEST(test_arm_is_clamped_and_zero_turns_it_off);
    RUN_TEST(test_read_returns_new_frames_in_order_with_their_direction);
    RUN_TEST(test_an_overrun_ring_says_how_many_it_lost);
    RUN_TEST(test_a_since_from_before_a_reboot_resyncs);
    return UNITY_END();
}
