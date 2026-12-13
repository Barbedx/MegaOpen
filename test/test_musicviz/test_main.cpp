#include <unity.h>
#include <string.h>
#include <initializer_list>
#include "display/MusicViz.h"
#include "display/PaneArt.h"

using MegaOpen::MusicViz;
namespace PaneArt = MegaOpen::PaneArt;

void setUp() {}
void tearDown() {}

// As test_pane: "does it look right" is the glass's question. These answer
// what would break the transfer or the panel: writes past 288 bytes, a kind
// table out of step with its enum, a picture that never settles in silence
// (44 frames a picture on the panel bus for nothing), a beat detector that
// fires on a steady tone, and two runs that do not draw the same bits.

static MusicViz g_v;   // ~2.5 kB, as the firmware keeps it: static

// A made-up song, 8 pictures a second: a kick every 4 (120 BPM), a snare between.
static void song(uint32_t n, uint8_t* b, uint8_t& lv)
{
    uint32_t r = n * 2654435761u; r ^= r >> 13;
    const uint32_t ph = n % 4;
    const int kick = ph == 0 ? 255 : ph == 1 ? 140 : 60;
    const int snare = ph == 2 ? 200 : 70;
    for (int i = 0; i < 8; ++i) {
        int v = i < 2 ? kick - i * 20 : i < 5 ? 90 + (int)((r >> (i * 3)) & 63) : snare - (i - 5) * 40 + (int)((r >> i) & 31);
        b[i] = (uint8_t)(v < 0 ? 0 : v > 255 ? 255 : v);
    }
    lv = (uint8_t)((kick + snare) / 2);
}

static int lit(const uint8_t* p, int n = MusicViz::BYTES)
{
    int c = 0;
    for (int i = 0; i < n; ++i) for (uint8_t m = p[i]; m; m &= (uint8_t)(m - 1)) ++c;
    return c;
}

static void test_names_round_trip()
{
    for (uint8_t i = 0; i < MusicViz::KIND_COUNT; ++i) {
        const auto k = (MusicViz::Kind)i;
        TEST_ASSERT_EQUAL_UINT8(i, (uint8_t)MusicViz::fromName(MusicViz::name(k)));
        for (uint8_t j = 0; j < i; ++j) TEST_ASSERT_TRUE(strcmp(MusicViz::name(k), MusicViz::name((MusicViz::Kind)j)) != 0);
    }
    TEST_ASSERT_EQUAL_UINT8((uint8_t)MusicViz::Kind::Scope, (uint8_t)MusicViz::fromName("nope"));
    TEST_ASSERT_EQUAL_UINT8((uint8_t)MusicViz::Kind::Scope, (uint8_t)MusicViz::fromName(nullptr));
    g_v.setKind((MusicViz::Kind)200);
    TEST_ASSERT_EQUAL_UINT8((uint8_t)MusicViz::Kind::Scope, (uint8_t)g_v.kind());
}

static void test_isin()
{
    TEST_ASSERT_EQUAL_INT8(0, MusicViz::isin(0));
    TEST_ASSERT_EQUAL_INT8(127, MusicViz::isin(64));
    TEST_ASSERT_EQUAL_INT8(0, MusicViz::isin(128));
    TEST_ASSERT_EQUAL_INT8(-127, MusicViz::isin(192));
    TEST_ASSERT_EQUAL_INT8(127, MusicViz::icos(0));
    for (int a = 0; a < 128; ++a) TEST_ASSERT_EQUAL_INT8(-MusicViz::isin((uint8_t)a), MusicViz::isin((uint8_t)(a + 128)));
}

// Every kind, 400 pictures of the song, of extremes and of nothing: never a
// byte past the picture.
static void test_canary_every_kind()
{
    uint8_t buf[MusicViz::BYTES + 32];
    for (uint8_t k = 0; k < MusicViz::KIND_COUNT; ++k) {
        g_v.setKind((MusicViz::Kind)k);
        for (uint32_t n = 0; n < 400; ++n) {
            uint8_t b[8], lv;
            song(n, b, lv);
            if (n % 50 > 40) { memset(b, 255, 8); lv = 255; }     // flat out
            if (n % 70 > 60) { memset(b, 0, 8); lv = 0; }         // silence
            memset(buf, 0xA5, sizeof(buf));
            if (n % 97 == 0) g_v.feed(nullptr, lv); else g_v.feed(b, lv);
            g_v.compose(buf);
            for (size_t i = MusicViz::BYTES; i < sizeof(buf); ++i) TEST_ASSERT_EQUAL_HEX8_MESSAGE(0xA5, buf[i], MusicViz::name((MusicViz::Kind)k));
        }
    }
}

// The song lights every kind, and two instances fed the same draw the same.
static void test_every_kind_draws_and_repeats()
{
    static MusicViz other;
    uint8_t a[MusicViz::BYTES], c[MusicViz::BYTES];
    for (uint8_t k = 0; k < MusicViz::KIND_COUNT; ++k) {
        g_v.setKind((MusicViz::Kind)k);
        other.setKind((MusicViz::Kind)k);
        int minLit = 9999;
        for (uint32_t n = 0; n < 120; ++n) {
            uint8_t b[8], lv;
            song(n, b, lv);
            g_v.feed(b, lv); other.feed(b, lv);
            g_v.compose(a); other.compose(c);
            TEST_ASSERT_EQUAL_MEMORY_MESSAGE(a, c, MusicViz::BYTES, MusicViz::name((MusicViz::Kind)k));
            if (n >= 60 && lit(a) < minLit) minLit = lit(a);
        }
        TEST_ASSERT_GREATER_THAN_MESSAGE(20, minLit, MusicViz::name((MusicViz::Kind)k));
    }
}

// A kick every 4 pictures: a beat on each; a steady tone or silence: none.
static void test_beat_detector()
{
    g_v.setKind(MusicViz::Kind::Pulse);
    uint32_t kicks = 0;
    for (uint32_t n = 0; n < 200; ++n) {
        uint8_t b[8], lv;
        song(n, b, lv);
        g_v.feed(b, lv);
        if (n >= 8 && n % 4 == 0) { ++kicks; TEST_ASSERT_TRUE(g_v.beat()); }
        if (n >= 8 && (n % 4 == 1 || n % 4 == 3)) TEST_ASSERT_FALSE(g_v.beat());
    }
    TEST_ASSERT_GREATER_OR_EQUAL(kicks, g_v.beats());

    g_v.setKind(MusicViz::Kind::Pulse);
    const uint8_t tone[8] = {180, 170, 120, 100, 90, 80, 70, 60};
    for (uint32_t n = 0; n < 200; ++n) g_v.feed(tone, 150);
    TEST_ASSERT_LESS_OR_EQUAL(1, g_v.beats());       // at most the first picture's jump

    g_v.setKind(MusicViz::Kind::Pulse);
    for (uint32_t n = 0; n < 200; ++n) g_v.feed(nullptr, 0);
    TEST_ASSERT_EQUAL_UINT32(0, g_v.beats());
}

// After the music stops, the picture stops changing (the caller then sends
// nothing) for every kind but Warp and Ring, which keep drifting on purpose;
// Fire, Waterfall, Fireworks go dark.
static void test_silence_settles()
{
    uint8_t a[MusicViz::BYTES], c[MusicViz::BYTES];
    for (uint8_t k = 0; k < MusicViz::KIND_COUNT; ++k) {
        const auto kind = (MusicViz::Kind)k;
        if (kind == MusicViz::Kind::Warp || kind == MusicViz::Kind::Ring) continue;
        g_v.setKind(kind);
        for (uint32_t n = 0; n < 80; ++n) { uint8_t b[8], lv; song(n, b, lv); g_v.feed(b, lv); }
        const uint8_t zero[8] = {0};
        for (uint32_t n = 0; n < 120; ++n) g_v.feed(zero, 0);
        g_v.compose(a);
        g_v.feed(zero, 0);
        g_v.compose(c);
        if (kind == MusicViz::Kind::Abduction) {
            // the stars twinkle and the cow grazes: it moves, but slowly
            int diff = 0;
            for (int i = 0; i < MusicViz::BYTES; ++i) diff += lit(&a[i], 1) != lit(&c[i], 1);
            TEST_ASSERT_LESS_THAN(30, diff);
            continue;
        }
        if (kind == MusicViz::Kind::Pulse) continue;     // the beads turn round the core
        TEST_ASSERT_EQUAL_MEMORY_MESSAGE(a, c, MusicViz::BYTES, MusicViz::name(kind));
        if (kind == MusicViz::Kind::Fire || kind == MusicViz::Kind::Waterfall || kind == MusicViz::Kind::Fireworks)
            TEST_ASSERT_EQUAL_INT_MESSAGE(0, lit(a), MusicViz::name(kind));
    }
}

// The cow goes all the way up and a new one comes down: with the beam on, a
// picture with no cow in the bottom half, and later one with the cow back.
static void test_abduction_cycles()
{
    g_v.setKind(MusicViz::Kind::Abduction);
    uint8_t p[MusicViz::BYTES];
    bool gone = false, back = false;
    for (uint32_t n = 0; n < 400 && !back; ++n) {
        uint8_t b[8], lv;
        song(n, b, lv);
        g_v.feed(b, lv);
        g_v.compose(p);
        // the cow's band: rows 27..44 (on the ground), columns 9..38
        int cow = 0;
        for (int y = 27; y <= 44; ++y) for (int x = 9; x <= 38; ++x) cow += MusicViz::get(p, x, y);
        if (cow < 4) gone = true;
        else if (gone && cow > 60) back = true;
    }
    TEST_ASSERT_TRUE(gone);
    TEST_ASSERT_TRUE(back);
}

static void test_footprint()
{
    TEST_ASSERT_LESS_THAN(2600, (int)sizeof(MusicViz));
}

// The stills are pictures (lit, not full, each its own) and the sprites own their pixels.
static void test_pane_art()
{
    const uint8_t* const pics[] = {PaneArt::kCowUfo, PaneArt::kSunflower, PaneArt::kNightRoad, PaneArt::kTryzubHeart};
    for (size_t i = 0; i < 4; ++i) {
        const int n = lit(pics[i]);
        TEST_ASSERT_GREATER_THAN(150, n);
        TEST_ASSERT_LESS_THAN(48 * 48 - 300, n);
        for (size_t j = 0; j < i; ++j) TEST_ASSERT_TRUE(memcmp(pics[i], pics[j], 288) != 0);
    }
    for (const PaneArt::Sprite* s : {&PaneArt::kCow, &PaneArt::kUfo}) {
        TEST_ASSERT_EQUAL_UINT8((s->w + 7) / 8, s->stride);
        TEST_ASSERT_TRUE(s->w <= 48 && s->h <= 48);
        for (int i = 0; i < s->stride * s->h; ++i) TEST_ASSERT_EQUAL_HEX8(0, s->bits[i] & (uint8_t)~s->mask[i]);
        TEST_ASSERT_GREATER_THAN(20, lit(s->bits, s->stride * s->h));
    }
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_names_round_trip);
    RUN_TEST(test_isin);
    RUN_TEST(test_canary_every_kind);
    RUN_TEST(test_every_kind_draws_and_repeats);
    RUN_TEST(test_beat_detector);
    RUN_TEST(test_silence_settles);
    RUN_TEST(test_abduction_cycles);
    RUN_TEST(test_footprint);
    RUN_TEST(test_pane_art);
    return UNITY_END();
}
