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

// ---- OtaMode: the board while an image comes in --------------------------------------
#include "app/OtaMode.h"
namespace OM = App::OtaMode;

void test_ota_mode_from_the_first_byte_to_the_end()
{
    OM::reset();
    TEST_ASSERT_FALSE(OM::active());
    const uint32_t s0 = OM::seq();
    OM::progress(8192, 0, 100);                    // the total not known yet
    TEST_ASSERT_TRUE(OM::active());
    TEST_ASSERT_EQUAL(OM::State::Running, OM::state());
    TEST_ASSERT_EQUAL_UINT8(0, OM::percent());
    TEST_ASSERT_TRUE(OM::seq() != s0);
    OM::progress(740000, 2000000, 200);
    TEST_ASSERT_EQUAL_UINT8(37, OM::percent());
    const uint32_t s1 = OM::seq();
    OM::progress(741000, 2000000, 210);            // the same percent: no change to draw
    TEST_ASSERT_EQUAL_UINT32(s1, OM::seq());
    OM::end(true, nullptr, 300);
    TEST_ASSERT_EQUAL(OM::State::Ok, OM::state());
    TEST_ASSERT_EQUAL_UINT8(100, OM::percent());
    OM::tick(300 + OM::FAIL_SHOW_MS * 10);          // a success stays (the reboot ends it)
    TEST_ASSERT_TRUE(OM::active());
}

void test_ota_mode_a_failure_is_shown_then_resumes()
{
    OM::reset();
    OM::progress(1000, 2000, 0);
    OM::end(false, "fw_md5", 1000);
    TEST_ASSERT_EQUAL(OM::State::Failed, OM::state());
    TEST_ASSERT_EQUAL_STRING("fw_md5", OM::why());
    OM::tick(1000 + OM::FAIL_SHOW_MS - 1);
    TEST_ASSERT_TRUE(OM::active());
    OM::tick(1000 + OM::FAIL_SHOW_MS);
    TEST_ASSERT_FALSE(OM::active());
    OM::progress(10, 100, 20000);                  // a new try clears the old error
    TEST_ASSERT_EQUAL_STRING("", OM::why());
    TEST_ASSERT_EQUAL_UINT8(10, OM::percent());
    OM::tick(20000 + OM::STALL_MS - 1);
    TEST_ASSERT_EQUAL(OM::State::Running, OM::state());
    OM::tick(20000 + OM::STALL_MS);                // broke off: a failure, shown, then back
    TEST_ASSERT_EQUAL(OM::State::Failed, OM::state());
    TEST_ASSERT_EQUAL_STRING("stalled", OM::why());
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_an_image_that_is_not_on_trial_gets_no_verdict);
    RUN_TEST(test_confirmed_at_the_first_pass_where_everything_runs);
    RUN_TEST(test_nothing_after_the_confirmation);
    RUN_TEST(test_reverted_when_it_never_started);
    RUN_TEST(test_a_slow_start_inside_the_window_is_confirmed);
    RUN_TEST(test_ota_mode_from_the_first_byte_to_the_end);
    RUN_TEST(test_ota_mode_a_failure_is_shown_then_resumes);
    return UNITY_END();
}
