#include <unity.h>
#include "bus/TxGate.h"
#include "bus/TwaiVehicleSource.h"

using namespace Bus;

void setUp() {}
void tearDown() {}

// ---- CAN A's transmit gate (bus/TxGate.h): fixed 500k, no autobaud ----------------

void test_the_rate_is_500k()
{
    TEST_ASSERT_EQUAL_UINT32(500000, TxGate::BITRATE);
}

void test_a_heard_bus_with_no_fault_may_transmit()
{
    TEST_ASSERT_EQUAL(TxGate::Why::Ok, TxGate::check(true, false, true, 1000, 1000 + TxGate::QUIET_MS - 1));
}

void test_a_controller_down_never_transmits()
{
    TEST_ASSERT_EQUAL(TxGate::Why::Down, TxGate::check(false, false, true, 1000, 1001));
    TEST_ASSERT_EQUAL_STRING("down", TxGate::whyName(TxGate::Why::Down));
}

void test_a_latched_fault_wins_over_a_heard_bus()
{
    TEST_ASSERT_EQUAL(TxGate::Why::Fault, TxGate::check(true, true, true, 1000, 1001));
}

void test_nothing_heard_since_start_is_quiet()
{
    TEST_ASSERT_EQUAL(TxGate::Why::Quiet, TxGate::check(true, false, false, 0, 0));
}

void test_a_bus_silent_for_quiet_ms_is_quiet()
{
    TEST_ASSERT_EQUAL(TxGate::Why::Quiet, TxGate::check(true, false, true, 1000, 1000 + TxGate::QUIET_MS));
}

void test_millis_wrap_keeps_a_recent_frame_heard()
{
    const uint32_t last = 0xFFFFFF00u;
    TEST_ASSERT_EQUAL(TxGate::Why::Ok, TxGate::check(true, false, true, last, last + 0x200));
    TEST_ASSERT_EQUAL(TxGate::Why::Quiet, TxGate::check(true, false, true, last, last + TxGate::QUIET_MS));
}

// ---- the TWAI hand-over ring ------------------------------------------------------

void test_twai_ring_hands_frames_over_in_order_and_counts_overflow()
{
    static TwaiVehicleSource src;   // big: off the stack
    Frame f;
    f.len = 1;
    for (uint16_t i = 0; i < TwaiVehicleSource::DEPTH + 5; ++i) {
        f.id = i;
        src.put(f);
    }
    // One slot is the full/empty gap.
    Frame out[TwaiVehicleSource::DEPTH];
    const size_t n = src.drain(out, TwaiVehicleSource::DEPTH, 0);
    TEST_ASSERT_EQUAL_UINT32(TwaiVehicleSource::DEPTH - 1, n);
    for (size_t i = 0; i < n; ++i) {
        TEST_ASSERT_EQUAL_UINT32(i, out[i].id);
        TEST_ASSERT_EQUAL_UINT8(Frame::SRC_VH_CAN, out[i].source);
    }
    TEST_ASSERT_EQUAL_UINT32(6, src.stats().dropped);
    TEST_ASSERT_EQUAL_UINT32(n, src.stats().frames);
    TEST_ASSERT_EQUAL_UINT32(0, src.drain(out, 4, 0));
}

void test_twai_ring_drain_respects_max()
{
    static TwaiVehicleSource src;
    Frame f;
    for (uint8_t i = 0; i < 10; ++i) { f.id = i; src.put(f); }
    Frame out[4];
    TEST_ASSERT_EQUAL_UINT32(4, src.drain(out, 4, 0));
    TEST_ASSERT_EQUAL_UINT32(3, out[3].id);
    TEST_ASSERT_EQUAL_UINT32(4, src.drain(out, 4, 0));
    TEST_ASSERT_EQUAL_UINT32(2, src.drain(out, 4, 0));
    TEST_ASSERT_EQUAL_UINT32(9, out[1].id);
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_the_rate_is_500k);
    RUN_TEST(test_a_heard_bus_with_no_fault_may_transmit);
    RUN_TEST(test_a_controller_down_never_transmits);
    RUN_TEST(test_a_latched_fault_wins_over_a_heard_bus);
    RUN_TEST(test_nothing_heard_since_start_is_quiet);
    RUN_TEST(test_a_bus_silent_for_quiet_ms_is_quiet);
    RUN_TEST(test_millis_wrap_keeps_a_recent_frame_heard);
    RUN_TEST(test_twai_ring_hands_frames_over_in_order_and_counts_overflow);
    RUN_TEST(test_twai_ring_drain_respects_max);
    return UNITY_END();
}
