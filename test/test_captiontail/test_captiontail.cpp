#include <unity.h>
#include <string.h>
#include <stdio.h>
#include <initializer_list>
#include "display/CaptionTail.h"
#include "golden.h"

using namespace MegaOpen;

void setUp() {}
void tearDown() {}

// The calibration screen is looked at on glass pixel by pixel, so the board
// must send exactly the pictures the previewer shows: golden.h is the
// previewer's (web/preview/genpics.js, written by tools/gen_screens.mjs).

void test_the_board_draws_the_previewers_calibration_pictures(void)
{
    for (const golden::Calib& c : golden::kCalib) {
        uint8_t out[288];
        memset(out, 0xEE, sizeof(out));
        TEST_ASSERT_TRUE_MESSAGE(CaptionTail::fromScene(c.scene, out), c.scene);
        TEST_ASSERT_EQUAL_HEX8_ARRAY_MESSAGE(c.bits, out, 288, c.scene);
        uint8_t direct[288];
        CaptionTail::calib(c.x, c.dy, direct);
        TEST_ASSERT_EQUAL_HEX8_ARRAY_MESSAGE(c.bits, direct, 288, c.scene);
    }
}

void test_a_tail_goes_over_a_picture_and_is_the_previewers(void)
{
    uint8_t out[288];
    memset(out, 0, sizeof(out));
    CaptionTail::draw(out, golden::kTailText, golden::kTailX, golden::kTailY);
    TEST_ASSERT_EQUAL_HEX8_ARRAY(golden::kTail, out, 288);

    memset(out, 0, sizeof(out));
    out[0] = 0x80;                                   // a pixel of the picture under it
    CaptionTail::draw(out, "6", 0, CaptionTail::NOMINAL_Y);
    TEST_ASSERT_EQUAL_HEX8(0x80, out[0]);            // not cleared
}

void test_every_variant_is_a_different_picture(void)
{
    static uint8_t all[24][288];
    uint8_t n = 0;
    for (const char s : {'m', 'z', 'p'})
        for (uint8_t x = 0; x < CaptionTail::CALIB_X; ++x) {
            char name[16];
            snprintf(name, sizeof(name), "captail_x%u_%c", (unsigned)x, s);
            TEST_ASSERT_TRUE(CaptionTail::fromScene(name, all[n]));
            for (uint8_t k = 0; k < n; ++k) TEST_ASSERT_TRUE_MESSAGE(memcmp(all[k], all[n], 288) != 0, name);
            ++n;
        }
}

void test_other_names_are_not_ours_and_nothing_is_written_outside(void)
{
    uint8_t buf[16 + 288 + 16];
    memset(buf, 0xA5, sizeof(buf));
    for (const char* bad : {"tape", "captail_x8_z", "captail_x3_q", "captail_x3_zz", "captail_x3", "captail_", ""})
        TEST_ASSERT_FALSE_MESSAGE(CaptionTail::fromScene(bad, buf + 16), bad);
    TEST_ASSERT_FALSE(CaptionTail::fromScene(nullptr, buf + 16));
    TEST_ASSERT_EQUAL_HEX8(0xA5, buf[16]);           // a refused name draws nothing

    CaptionTail::calib(7, 1, buf + 16);
    CaptionTail::draw(buf + 16, "0123456789:/-.", -20, 40);   // off both edges and the bottom
    CaptionTail::draw(buf + 16, "88", 40, -5);
    CaptionTail::draw(buf + 16, nullptr, 0, 0);
    for (int i = 0; i < 16; ++i) {
        TEST_ASSERT_EQUAL_HEX8(0xA5, buf[i]);
        TEST_ASSERT_EQUAL_HEX8(0xA5, buf[16 + 288 + i]);
    }
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_the_board_draws_the_previewers_calibration_pictures);
    RUN_TEST(test_a_tail_goes_over_a_picture_and_is_the_previewers);
    RUN_TEST(test_every_variant_is_a_different_picture);
    RUN_TEST(test_other_names_are_not_ours_and_nothing_is_written_outside);
    return UNITY_END();
}
