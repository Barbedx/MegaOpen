#include <unity.h>
#include "app/HuBright.h"

// The head unit's screen level from the dash dimmer (src/app/HuBright.h).
// Values from the owner's car, 2026-12-01: the rheostat down = 0x0C-0x0D,
// up = 0xF3-0xF6; 0xFF = the instruments unlit.

void setUp() {}
void tearDown() {}

static HuBright::Cfg on(uint16_t gain = 100, uint8_t lo = 0, uint8_t hi = 100)
{
    HuBright::Cfg c;
    c.on = true; c.gain = gain; c.min = lo; c.max = hi;
    return c;
}

void test_off_or_no_value_says_nothing()
{
    HuBright::Cfg c;
    TEST_ASSERT_EQUAL_INT16(-1, HuBright::level(0x80, c));
    TEST_ASSERT_EQUAL_INT16(-1, HuBright::level(-1, on()));
}

void test_the_dimmer_maps_onto_0_100()
{
    TEST_ASSERT_EQUAL_INT16(0, HuBright::level(0x00, on()));
    TEST_ASSERT_EQUAL_INT16(5, HuBright::level(0x0D, on()));     // the car's lowest
    TEST_ASSERT_EQUAL_INT16(50, HuBright::level(0x7F, on()));
    TEST_ASSERT_EQUAL_INT16(96, HuBright::level(0xF4, on()));    // the car's highest
    TEST_ASSERT_EQUAL_INT16(100, HuBright::level(0xFE, on()));
}

void test_unlit_instruments_are_the_max()
{
    TEST_ASSERT_EQUAL_INT16(100, HuBright::level(0xFF, on()));
    TEST_ASSERT_EQUAL_INT16(70, HuBright::level(0xFF, on(100, 0, 70)));
}

void test_gain_then_min_max()
{
    TEST_ASSERT_EQUAL_INT16(25, HuBright::level(0x7F, on(50)));
    TEST_ASSERT_EQUAL_INT16(100, HuBright::level(0x7F, on(300)));
    TEST_ASSERT_EQUAL_INT16(20, HuBright::level(0x0D, on(100, 20, 100)));
    TEST_ASSERT_EQUAL_INT16(60, HuBright::level(0xF4, on(100, 0, 60)));
}

void test_min_above_max_is_swapped()
{
    TEST_ASSERT_EQUAL_INT16(30, HuBright::level(0x00, on(100, 80, 30)));
    TEST_ASSERT_EQUAL_INT16(80, HuBright::level(0xFE, on(100, 80, 30)));
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_off_or_no_value_says_nothing);
    RUN_TEST(test_the_dimmer_maps_onto_0_100);
    RUN_TEST(test_unlit_instruments_are_the_max);
    RUN_TEST(test_gain_then_min_max);
    RUN_TEST(test_min_above_max_is_swapped);
    return UNITY_END();
}
