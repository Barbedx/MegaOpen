#include <unity.h>
#include "app/OtaVerdict.h"

// The OTA trial's verdict (src/app/OtaVerdict.h): confirmed as soon as the
// image has started (every critical task running), reverted only when it did
// not start within START_MS. The owner (2026-12-12): a later crash must not
// throw the image away.

void setUp() {}
void tearDown() {}

using Act = OtaVerdict::Act;
static constexpr uint32_t S = OtaVerdict::START_MS;

void test_an_image_that_is_not_on_trial_gets_no_verdict()
{
    OtaVerdict v;
    v.begin(false);
    TEST_ASSERT_FALSE(v.onTrial());
    TEST_ASSERT_TRUE(v.tick(100, true) == Act::None);
    TEST_ASSERT_TRUE(v.tick(S + 1000, false) == Act::None);
}

void test_confirmed_at_the_first_pass_where_everything_runs()
{
    OtaVerdict v;
    v.begin(true);
    TEST_ASSERT_TRUE(v.tick(2000, false) == Act::None);     // a task not round yet
    TEST_ASSERT_TRUE(v.tick(2020, true) == Act::Confirm);
    TEST_ASSERT_FALSE(v.onTrial());
}

void test_nothing_after_the_confirmation()
{
    OtaVerdict v;
    v.begin(true);
    TEST_ASSERT_TRUE(v.tick(3000, true) == Act::Confirm);
    // a task stuck later (the probes, a hang): no revert, the image stays
    TEST_ASSERT_TRUE(v.tick(S + 5000, false) == Act::None);
    TEST_ASSERT_TRUE(v.tick(10 * S, false) == Act::None);
}

void test_reverted_when_it_never_started()
{
    OtaVerdict v;
    v.begin(true);
    TEST_ASSERT_TRUE(v.tick(S, false) == Act::None);
    TEST_ASSERT_TRUE(v.tick(S + 20, false) == Act::Revert);
    TEST_ASSERT_FALSE(v.onTrial());
    TEST_ASSERT_TRUE(v.tick(S + 40, true) == Act::None);    // one verdict a boot
}

void test_a_slow_start_inside_the_window_is_confirmed()
{
    OtaVerdict v;
    v.begin(true);
    for (uint32_t t = 0; t < S - 1000; t += 20) TEST_ASSERT_TRUE(v.tick(t, false) == Act::None);
    TEST_ASSERT_TRUE(v.tick(S - 1000, true) == Act::Confirm);
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_an_image_that_is_not_on_trial_gets_no_verdict);
    RUN_TEST(test_confirmed_at_the_first_pass_where_everything_runs);
    RUN_TEST(test_nothing_after_the_confirmation);
    RUN_TEST(test_reverted_when_it_never_started);
    RUN_TEST(test_a_slow_start_inside_the_window_is_confirmed);
    return UNITY_END();
}
