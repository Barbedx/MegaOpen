#include <unity.h>
#include <string.h>
#include <stdio.h>
#include "diag/Blocks.h"
#include "diag/ClimDiag.h"
#include "diag/Sources.h"
#include "vehicle/Signals.h"

// The other blocks (src/diag/Blocks.h): which ECUs, what they may be asked,
// the pace, and when a block stops.

using namespace Diag::Blocks;

void setUp() {}
void tearDown() {}

void test_the_blocks_and_their_pairs()
{
    TEST_ASSERT_EQUAL(11, N);
    TEST_ASSERT_EQUAL(2, findKey("cluster"));
    TEST_ASSERT_EQUAL_HEX16(0x743, def(2).tx);
    TEST_ASSERT_EQUAL_HEX16(0x763, def(2).rx);
    TEST_ASSERT_EQUAL_STRING("cluster_reboot", def(2).warn);
    for (uint8_t i = 0; i < N; ++i) {
        if (i != 2) TEST_ASSERT_NULL(def(i).warn);
        TEST_ASSERT_NOT_EQUAL(0x7E0, def(i).tx);         // the engine has its own reads
        TEST_ASSERT_NOT_EQUAL(0x744, def(i).tx);         // so has the climate
        TEST_ASSERT_EQUAL(i, find(def(i).tx));
        // its signal and its menu row, in the same order
        char sig[16];
        snprintf(sig, sizeof(sig), "dtc_%s", def(i).key);
        TEST_ASSERT_EQUAL(Vehicle::SIG_DTC_ABS + i, Vehicle::sigByName(sig));
        Diag::Sources::Id id;
        char row[16];
        snprintf(row, sizeof(row), "blk_%s", def(i).key);
        TEST_ASSERT_TRUE(Diag::Sources::find(row, id));
        TEST_ASSERT_EQUAL(i, Diag::Sources::block(id));
        TEST_ASSERT_EQUAL_HEX32(def(i).tx, Diag::Sources::row((size_t)id).ecu);
        TEST_ASSERT_TRUE(Diag::Sources::row((size_t)id).interval);
    }
    TEST_ASSERT_EQUAL(-1, find(0x7E0));
    TEST_ASSERT_EQUAL(-1, findKey("engine"));
}

void test_reads_only_17_ff_00_and_21_80()
{
    const uint8_t dtc[] = {0x17, 0xFF, 0x00}, id[] = {0x21, 0x80};
    const uint8_t clear[] = {0x14, 0xFF, 0x00}, ses[] = {0x10, 0xC0}, tp[] = {0x3E, 0x01}, wr[] = {0x3B, 0x01},
                  rst[] = {0x11, 0x01}, io[] = {0x30, 0x01}, rd[] = {0x21, 0x81}, dtc2[] = {0x17, 0xFF, 0x01},
                  rid[] = {0x31, 0x01}, sec[] = {0x27, 0x01};
    for (uint8_t i = 0; i < N; ++i) {
        const uint32_t tx = def(i).tx;
        TEST_ASSERT_TRUE(Diag::allowed(tx, dtc, 3));
        TEST_ASSERT_TRUE(Diag::allowed(tx, id, 2));
        TEST_ASSERT_FALSE(Diag::allowed(tx, clear, 3));
        TEST_ASSERT_FALSE(Diag::allowed(tx, dtc2, 3));
        TEST_ASSERT_FALSE(Diag::allowed(tx, rid, 2));
        TEST_ASSERT_FALSE(Diag::allowed(tx, sec, 2));
        TEST_ASSERT_FALSE(Diag::allowed(tx, wr, 2));
        TEST_ASSERT_FALSE(Diag::allowed(tx, rst, 2));
        TEST_ASSERT_FALSE(Diag::allowed(tx, io, 2));
        if (tx != Diag::UCH_REQ) {                        // the UCH's own reads aside
            TEST_ASSERT_FALSE(Diag::allowed(tx, ses, 2));
            TEST_ASSERT_FALSE(Diag::allowed(tx, tp, 2));
            TEST_ASSERT_FALSE(Diag::allowed(tx, rd, 2));
        }
    }
    TEST_ASSERT_FALSE(Diag::allowed(0x7DF, dtc, 3));     // never functional
    TEST_ASSERT_FALSE(Diag::allowed(0x741, dtc, 3));     // not a pair of ours
}

void test_ident_once_then_codes_every_interval()
{
    Poller p;
    const uint8_t* req = nullptr;
    uint8_t n = 0;
    TEST_ASSERT_EQUAL(-1, p.next(0, req, n));            // all off
    p.setOn(2, true, 1000);
    p.setInterval(2, 30);
    TEST_ASSERT_EQUAL(2, p.next(1000, req, n));
    TEST_ASSERT_EQUAL(2, n);
    TEST_ASSERT_EQUAL_HEX8(0x21, req[0]);
    TEST_ASSERT_EQUAL_HEX8(0x80, req[1]);
    TEST_ASSERT_EQUAL(-1, p.next(1000, req, n));         // one at a time
    TEST_ASSERT_TRUE(p.state(2) == State::Waiting);
    const uint8_t idr[] = {0x61, 0x80, 1, 2, 3};
    int k = 0;
    TEST_ASSERT_FALSE(p.done(2, Result::Ok, idr, sizeof(idr), 1100, k));
    TEST_ASSERT_EQUAL(-1, k);
    TEST_ASSERT_EQUAL(2, p.next(1100, req, n));          // the codes at once
    TEST_ASSERT_EQUAL(3, n);
    TEST_ASSERT_EQUAL_HEX8(0x17, req[0]);
    const uint8_t codes[] = {0x57, 0x02, 0x90, 0x12, 0x20, 0x91, 0x34, 0x40};
    TEST_ASSERT_TRUE(p.done(2, Result::Ok, codes, sizeof(codes), 1200, k));
    TEST_ASSERT_EQUAL(2, k);
    TEST_ASSERT_EQUAL(2, p.dtcN(2));
    TEST_ASSERT_EQUAL(-1, p.next(1200 + 29000, req, n)); // not before its interval
    TEST_ASSERT_EQUAL(2, p.next(1200 + 30000, req, n));
    TEST_ASSERT_EQUAL(3, n);                             // no second identification
    const uint8_t none[] = {0x57, 0x00};
    TEST_ASSERT_TRUE(p.done(2, Result::Ok, none, 2, 31300, k));
    TEST_ASSERT_EQUAL(0, k);
}

void test_round_robin_and_the_interval_range()
{
    Poller p;
    p.setOn(0, true, 0);
    p.setOn(7, true, 0);
    const uint8_t* req;
    uint8_t n;
    int k;
    const int a = p.next(0, req, n);
    p.done((uint8_t)a, Result::Negative, nullptr, 0, 0, k);   // a refused identification: on to the codes
    const int b = p.next(0, req, n);
    TEST_ASSERT_NOT_EQUAL(a, b);                          // the other block's turn
    p.setInterval(0, 1);
    TEST_ASSERT_EQUAL(IV_MIN_S, p.interval(0));
    p.setInterval(0, 60000);
    TEST_ASSERT_EQUAL(IV_MAX_S, p.interval(0));
}

void test_three_silences_or_a_refusal_stop_a_block()
{
    Poller p;
    p.setOn(5, true, 0);
    p.setInterval(5, 10);
    const uint8_t* req;
    uint8_t n;
    int k;
    uint32_t t = 0;
    for (int m = 0; m < 3; ++m) {
        TEST_ASSERT_EQUAL(5, p.next(t, req, n));
        p.done(5, Result::Timeout, nullptr, 0, t, k);
        t += 10000;
    }
    TEST_ASSERT_TRUE(p.state(5) == State::Stopped);
    TEST_ASSERT_EQUAL(-1, p.next(t, req, n));
    TEST_ASSERT_FALSE(p.any());
    p.setOn(5, true, t);                                  // switched on again
    TEST_ASSERT_TRUE(p.state(5) == State::Idle);
    TEST_ASSERT_EQUAL(5, p.next(t, req, n));              // 21 80
    p.done(5, Result::Ok, nullptr, 0, t, k);
    TEST_ASSERT_EQUAL(5, p.next(t, req, n));              // 17 FF 00
    p.done(5, Result::Negative, nullptr, 0, t, k);        // the block says no to its codes
    TEST_ASSERT_TRUE(p.state(5) == State::Stopped);
    // not sent (a gate): due again, no miss
    Poller q;
    q.setOn(1, true, 0);
    TEST_ASSERT_EQUAL(1, q.next(0, req, n));
    q.again(1);
    TEST_ASSERT_TRUE(q.state(1) == State::Idle);
    TEST_ASSERT_EQUAL(1, q.next(0, req, n));
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_the_blocks_and_their_pairs);
    RUN_TEST(test_reads_only_17_ff_00_and_21_80);
    RUN_TEST(test_ident_once_then_codes_every_interval);
    RUN_TEST(test_round_robin_and_the_interval_range);
    RUN_TEST(test_three_silences_or_a_refusal_stop_a_block);
    return UNITY_END();
}
