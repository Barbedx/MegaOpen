#include <unity.h>

// The board while an image comes in (src/app/OtaMode.h; env:direct only,
// the 2.0 main image never writes itself).

void setUp() {}
void tearDown() {}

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
    RUN_TEST(test_ota_mode_from_the_first_byte_to_the_end);
    RUN_TEST(test_ota_mode_a_failure_is_shown_then_resumes);
    return UNITY_END();
}
