// src/board/GpioIrqLogic.h: the pins a GPIO interrupt names, and the edge modes.
#include <unity.h>
#include <vector>
#include "board/GpioIrqLogic.h"

void setUp() {}
void tearDown() {}

static std::vector<unsigned> pins(uint32_t lo, uint32_t hi)
{
    std::vector<unsigned> v;
    GpioIrq::forEachPin(lo, hi, [&](unsigned p) { v.push_back(p); });
    return v;
}

void test_none()
{
    TEST_ASSERT_EQUAL(0, (int)pins(0, 0).size());
}

void test_low_and_high_words_in_order()
{
    // GPIO8 (the MCP2518FD's INT), GPIO0, GPIO31, GPIO32, GPIO48.
    const auto v = pins((1u << 8) | 1u | (1u << 31), 1u | (1u << 16));
    const unsigned want[] = {0, 8, 31, 32, 48};
    TEST_ASSERT_EQUAL(5, (int)v.size());
    for (int i = 0; i < 5; ++i) TEST_ASSERT_EQUAL_UINT(want[i], v[i]);
}

void test_modes()
{
    TEST_ASSERT_TRUE(GpioIrq::isEdge(1));       // RISING
    TEST_ASSERT_TRUE(GpioIrq::isEdge(2));       // FALLING
    TEST_ASSERT_TRUE(GpioIrq::isEdge(3));       // CHANGE
    TEST_ASSERT_FALSE(GpioIrq::isEdge(4));      // ONLOW: cleared after the handler
    TEST_ASSERT_FALSE(GpioIrq::isEdge(5));      // ONHIGH
    TEST_ASSERT_TRUE(GpioIrq::isEdge(2 | 8));   // FALLING + wake-up
    TEST_ASSERT_FALSE(GpioIrq::validMode(0));
    TEST_ASSERT_FALSE(GpioIrq::validMode(6));
    TEST_ASSERT_TRUE(GpioIrq::validMode(4 | 8));
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_none);
    RUN_TEST(test_low_and_high_words_in_order);
    RUN_TEST(test_modes);
    return UNITY_END();
}
