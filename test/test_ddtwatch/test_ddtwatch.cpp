#include <unity.h>
#include <string.h>
#include <initializer_list>
#include "diag/DdtWatch.h"

// The DDT watch (src/diag/DdtWatch.h, CAN architecture step 9).

using namespace Diag::Ddt;

void setUp() {}
void tearDown() {}

namespace
{
    Row row(uint32_t tx, std::initializer_list<uint8_t> req, uint32_t ms = 1000)
    {
        Row r;
        r.tx = tx;
        r.n = 0;
        for (uint8_t b : req) r.req[r.n++] = b;
        r.intervalMs = ms;
        strcpy(r.name, "ddt_x");
        return r;
    }
}

void test_cut_bits_bytes_sign_scale()
{
    // 61 A0, then 0x0D 0x5C (13.72 V x100 in 16 bits from byte 3), then a signed byte.
    const uint8_t r[] = {0x61, 0xA0, 0x05, 0x5C, 0xF6, 0xB4};
    Extract e;
    int32_t v = 0;
    e.byte = 3; e.bit = 0; e.len = 16;
    TEST_ASSERT_TRUE(cut(r, sizeof(r), e, v));
    TEST_ASSERT_EQUAL_INT32(0x055C, v);
    e.mul = 1; e.div = 10;                                    // scaled
    TEST_ASSERT_TRUE(cut(r, sizeof(r), e, v));
    TEST_ASSERT_EQUAL_INT32(0x055C / 10, v);
    e = Extract{}; e.byte = 5; e.len = 8; e.sign = true;      // 0xF6 = -10
    TEST_ASSERT_TRUE(cut(r, sizeof(r), e, v));
    TEST_ASSERT_EQUAL_INT32(-10, v);
    e.add = -40; e.sign = false;                              // 246 - 40
    TEST_ASSERT_TRUE(cut(r, sizeof(r), e, v));
    TEST_ASSERT_EQUAL_INT32(206, v);
    e = Extract{}; e.byte = 6; e.bit = 2; e.len = 3;          // 0xB4 = 1011 0100: bits 2..4 = 110
    TEST_ASSERT_TRUE(cut(r, sizeof(r), e, v));
    TEST_ASSERT_EQUAL_INT32(6, v);
    e = Extract{}; e.byte = 6; e.bit = 0; e.len = 16;         // past the end
    TEST_ASSERT_FALSE(cut(r, sizeof(r), e, v));
    e = Extract{}; e.div = 0;
    TEST_ASSERT_FALSE(cut(r, sizeof(r), e, v));
}

void test_rows_are_read_tier_only_refused_ones_park()
{
    Watch w;
    const Row rows[] = {
        row(0x7E0, {0x21, 0xA0}),          // a read: live
        row(0x7E0, {0x14, 0xFF, 0x00}),    // a clear: never from the watch, parked
        row(0x7E3, {0x21, 0xA0}),          // not in the table: parked
        row(0x744, {0x2E, 0x01, 0x02}),    // a write: parked
    };
    TEST_ASSERT_EQUAL_UINT8(1, w.load(rows, 4));
    TEST_ASSERT_TRUE(w.state(0) == State::Idle);
    TEST_ASSERT_TRUE(w.state(1) == State::Parked);
    TEST_ASSERT_TRUE(w.state(2) == State::Parked);
    TEST_ASSERT_TRUE(w.state(3) == State::Parked);
    TEST_ASSERT_EQUAL(0, w.next(0));
    TEST_ASSERT_EQUAL(-1, w.next(0));                         // waiting, the others parked
}

void test_interval_floor_and_round_robin()
{
    Watch w;
    const Row rows[] = {row(0x7E0, {0x21, 0xA0}, 100), row(0x744, {0x21, 0xC1}, 2000)};
    w.load(rows, 2);
    TEST_ASSERT_EQUAL_UINT32(MIN_INTERVAL_MS, w.row(0).intervalMs);
    int32_t v;
    const uint8_t r[] = {0x61, 0xA0, 1};
    TEST_ASSERT_EQUAL(0, w.next(0));
    w.done(0, true, false, r, 3, 10, v);
    TEST_ASSERT_EQUAL(1, w.next(10));                         // the other's turn
    w.done(1, true, false, r, 3, 20, v);
    TEST_ASSERT_EQUAL(-1, w.next(499));                       // row 0 not due before 500
    TEST_ASSERT_EQUAL(0, w.next(500));
}

void test_three_misses_park_and_unpark_brings_back()
{
    Watch w;
    const Row rows[] = {row(0x7E0, {0x21, 0xA0}, 500)};
    w.load(rows, 1);
    int32_t v;
    for (uint32_t t = 0; t < 3; ++t) {
        TEST_ASSERT_EQUAL(0, w.next(t * 500));
        TEST_ASSERT_FALSE(w.done(0, false, false, nullptr, 0, t * 500 + 1, v));
    }
    TEST_ASSERT_TRUE(w.state(0) == State::Parked);
    TEST_ASSERT_EQUAL(-1, w.next(10000));
    w.unpark();
    TEST_ASSERT_TRUE(w.state(0) == State::Idle);
    TEST_ASSERT_EQUAL(0, w.next(10000));
    TEST_ASSERT_FALSE(w.done(0, false, true, nullptr, 0, 10001, v));   // a refusal parks at once
    TEST_ASSERT_TRUE(w.state(0) == State::Parked);
}

void test_a_good_reply_gives_the_value()
{
    Watch w;
    Row r0 = row(0x7E0, {0x21, 0xA0});
    r0.ex.byte = 3; r0.ex.len = 8; r0.ex.add = -40;
    w.load(&r0, 1);
    const uint8_t r[] = {0x61, 0xA0, 0x7B};
    int32_t v = 0;
    TEST_ASSERT_EQUAL(0, w.next(0));
    TEST_ASSERT_TRUE(w.done(0, true, false, r, 3, 5, v));
    TEST_ASSERT_EQUAL_INT32(0x7B - 40, v);
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_cut_bits_bytes_sign_scale);
    RUN_TEST(test_rows_are_read_tier_only_refused_ones_park);
    RUN_TEST(test_interval_floor_and_round_robin);
    RUN_TEST(test_three_misses_park_and_unpark_brings_back);
    RUN_TEST(test_a_good_reply_gives_the_value);
    return UNITY_END();
}
