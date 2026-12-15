#include <unity.h>
#include <string.h>
#include "display/TilePane.h"
#include "display/MediaPane.h"
#include "golden.h"

using namespace MegaOpen;

void setUp() {}
void tearDown() {}

// The "general" picture is numbers inside a bitmap, so here a wrong pixel IS
// the bug: golden.h holds the pictures the previewer draws for the same tiles
// (web/preview/genpics.js, written by tools/gen_screens.mjs), and the board
// must send the same 288 bytes the owner looked at at home.

static int ones(const uint8_t* b)
{
    int n = 0;
    for (int i = 0; i < 288; ++i) for (uint8_t m = 0x80; m; m >>= 1) if (b[i] & m) ++n;
    return n;
}

void test_the_board_draws_the_previewers_pictures(void)
{
    for (const golden::Case& c : golden::kCases) {
        uint8_t out[288];
        memset(out, 0xEE, sizeof(out));   // draw() clears
        TilePane::draw(c.tiles, c.n, out);
        TEST_ASSERT_EQUAL_HEX8_ARRAY_MESSAGE(c.bits, out, 288, c.name);
    }
}

void test_nothing_is_written_outside_the_picture(void)
{
    uint8_t buf[16 + 288 + 16];
    memset(buf, 0xA5, sizeof(buf));
    const TilePane::Tile t[] = {
        {TilePane::Icon::Temp, "WWWWWWWWWWWWWWWWWWWWWWWW"}, {TilePane::Icon::Fuel, "\xC2\xB0\xC2\xB0\xC2\xB0\xC2\xB0\xC2\xB0\xC2\xB0\xC2\xB0"},
        {(TilePane::Icon)200, nullptr}, {TilePane::Icon::Clock, "\xFF\xFE\xC2"}, {TilePane::Icon::Batt, ""}, {TilePane::Icon::Cons, "1"},
        {TilePane::Icon::Rpm, "seventh"},
    };
    for (uint8_t n = 0; n <= 7; ++n) {
        TilePane::draw(t, n, buf + 16);
        for (int i = 0; i < 16; ++i) {
            TEST_ASSERT_EQUAL_HEX8(0xA5, buf[i]);
            TEST_ASSERT_EQUAL_HEX8(0xA5, buf[16 + 288 + i]);
        }
    }
    TilePane::draw(nullptr, 3, buf + 16);
    TEST_ASSERT_EQUAL_INT(0, ones(buf + 16));
}

void test_a_seventh_tile_is_not_drawn(void)
{
    const TilePane::Tile t[] = {{TilePane::Icon::Temp, "1"}, {TilePane::Icon::Temp, "2"}, {TilePane::Icon::Temp, "3"}, {TilePane::Icon::Temp, "4"},
                                {TilePane::Icon::Temp, "5"}, {TilePane::Icon::Temp, "6"}, {TilePane::Icon::Temp, "7"}};
    uint8_t six[288], seven[288];
    TilePane::draw(t, 6, six);
    TilePane::draw(t, 7, seven);
    TEST_ASSERT_EQUAL_HEX8_ARRAY(six, seven, 288);
}

void test_a_text_is_six_cells_and_goes_double_when_it_fits(void)
{
    TEST_ASSERT_EQUAL_UINT8(6 * 6 - 1, TilePane::textWidth("1234567890", 1, TilePane::CELLS));
    TEST_ASSERT_EQUAL_UINT8(3 * 12 - 2, TilePane::textWidth("88\xC2\xB0", 2));     // the degree sign is one cell
    TEST_ASSERT_EQUAL_UINT8(4 * 12 + 8 - 2, TilePane::textWidth("12:57", 2));       // the colon is 4 columns
    TEST_ASSERT_EQUAL_UINT8(0, TilePane::textWidth("", 2));
    TEST_ASSERT_EQUAL_UINT8(0, TilePane::textWidth(nullptr, 1));

    // "42L" on three rows is doubled: four times the pixels of the same text at scale 1.
    const TilePane::Tile t[] = {{TilePane::Icon::None, "42L"}, {TilePane::Icon::None, ""}, {TilePane::Icon::None, ""}};
    uint8_t big[288], small[288];
    TilePane::draw(t, 3, big);
    memset(small, 0, sizeof(small));
    TilePane::text(small, "42L", 0, 0, 1);
    TEST_ASSERT_EQUAL_INT(4 * ones(small), ones(big));
}

// The owner, 2026-12-15: four or more readings go two a row in a 3x5 font (the
// right tile from x 25); a value wider than its 14 columns loses its end.
static bool lit(const uint8_t* b, int x, int y) { return b[y * 6 + (x >> 3)] & (0x80 >> (x & 7)); }
void test_four_and_more_tiles_go_two_a_row(void)
{
    const TilePane::Tile t[] = {{TilePane::Icon::Temp, "1"}, {TilePane::Icon::Temp, "1"}, {TilePane::Icon::Temp, "1"}, {TilePane::Icon::Temp, "13.62"}};
    uint8_t b[288];
    TilePane::draw(t, 4, b);
    // Two rows of 24 px: the icons at x 0 and x 25, centred (rows 8..15 and 32..39).
    TEST_ASSERT_TRUE(lit(b, 3, 8) && lit(b, 28, 8) && lit(b, 3, 32) && lit(b, 28, 32));   // temp icon's top 0x10
    // The values flush right: "1" (3 columns, its foot 0b111) ends at x 22 / 47, rows 9..13.
    TEST_ASSERT_TRUE(lit(b, 22, 13) && lit(b, 20, 13) && !lit(b, 23, 13));
    TEST_ASSERT_TRUE(lit(b, 47, 13) && lit(b, 45, 13));
    // Nothing between the left value and the right icon (x 23, 24).
    for (int y = 0; y < 48; ++y) TEST_ASSERT_FALSE(lit(b, 23, y) || lit(b, 24, y));
    // "13.62" is 17 columns: drawn as "13.6", 13 columns ending at x 47.
    TEST_ASSERT_TRUE(lit(b, 36, 33) && lit(b, 35, 37) && lit(b, 47, 33));   // the 1 from x 35 (its top in the middle), the 6 ends at 47
    TEST_ASSERT_FALSE(lit(b, 34, 33) || lit(b, 34, 37));
}

void test_icon_names_are_the_profiles(void)
{
    for (uint8_t i = 0; i < (uint8_t)TilePane::Icon::_Count; ++i)
        TEST_ASSERT_EQUAL_UINT8(i, (uint8_t)TilePane::iconFromName(TilePane::iconName((TilePane::Icon)i)));
    TEST_ASSERT_EQUAL_STRING("temp", TilePane::iconName(TilePane::Icon::Temp));
    TEST_ASSERT_EQUAL_STRING("clock", TilePane::iconName(TilePane::Icon::Clock));
    TEST_ASSERT_EQUAL_UINT8((uint8_t)TilePane::Icon::None, (uint8_t)TilePane::iconFromName("nosuch"));
    TEST_ASSERT_EQUAL_UINT8((uint8_t)TilePane::Icon::None, (uint8_t)TilePane::iconFromName(nullptr));
    TEST_ASSERT_EQUAL_UINT16(MediaPane::BYTES, TilePane::BYTES);
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_the_board_draws_the_previewers_pictures);
    RUN_TEST(test_nothing_is_written_outside_the_picture);
    RUN_TEST(test_a_seventh_tile_is_not_drawn);
    RUN_TEST(test_a_text_is_six_cells_and_goes_double_when_it_fits);
    RUN_TEST(test_icon_names_are_the_profiles);
    RUN_TEST(test_four_and_more_tiles_go_two_a_row);
    return UNITY_END();
}
