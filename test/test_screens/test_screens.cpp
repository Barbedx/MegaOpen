// Screen profiles (docs/screen-profile.md, schema 1): the board draws a
// profile with the same bytes as the screen editor.
//
//   pio test -e native -f test_screens
//
// vectors.h is the editor's own output (tools/screen_vectors.mjs: the editor
// played each profile and sent its calls through AffaDisplay as WebAssembly).
// Here the same profile goes through src/display/ScreenProfile and the same
// library natively, on a loopback panel opened as the editor's is, and every
// payload must match.
#include <unity.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <new>
#include <string>
#include <vector>
#include <ArduinoJson.h>
#include <AffaDisplay.h>
#include "link/LoopbackLink.h"
#include "display/ScreenProfile.h"
#include "display/ScreenPictures.h"
#include "display/ScreenRedraws.h"
#include "display/PaneText.h"
#include "media/TrackFields.h"
#include "cfg/Settings.h"
#include "vectors.h"

using namespace MegaOpen;
using namespace affa;

void setUp() {}
void tearDown() {}

namespace
{
    // ---- the panel, opened as affa_bytes.cpp opens it -------------------------
    struct Clock final : IClock {
        uint32_t t = 0;
        uint32_t millis() const override { return t; }
    };
    Frame mk(uint32_t id, std::initializer_list<uint8_t> bytes)
    {
        Frame f;
        f.id = id;
        f.len = 8;
        uint8_t i = 0;
        for (uint8_t b : bytes) if (i < 8) f.data[i++] = b;
        return f;
    }
    struct Rig {
        LoopbackLink<256> link;
        Clock clk;
        CarminatDisplay d;
        Rig() : d(link, clk) {}
        void drain() { Frame f; while (link.takeSent(f)) {} }
        bool pump()
        {
            for (int i = 0; i < 4000 && d.busy(); ++i) { d.poll(); if (d.busy()) clk.t += 1; }
            return !d.busy();
        }
        bool up()
        {
            d.begin();
            d.setSelfAck(true);
            const Frame req = mk(0x3CF, {0x61, 0x11, 0x00, 0xA3, 0xA3, 0xA3, 0xA3, 0xA3});
            link.inject(req); d.poll();
            link.inject(req); d.poll();
            clk.t += carminat::kHelloFirstDelayMs; d.poll();
            link.inject(mk(0x1C1, {0x70, 0xA3, 0xA3, 0xA3, 0xA3, 0xA3, 0xA3, 0xA3}));
            clk.t += carminat::kHelloFrameGapMs; d.poll();
            clk.t += carminat::kHelloFrameGapMs; d.poll();
            d.poll();
            (void)d.setPower(true);
            for (uint8_t i = 0; i < 8 && !d.registered(); ++i) d.poll();
            clk.t += carminat::kPayloadAfterRegistrationMs; d.poll();
            for (uint8_t i = 0; i < 8 && d.phase() == Phase::Powering; ++i) d.poll();
            pump();
            drain();
            return d.registered();
        }
    };

    // affa-bytes.js payloads(): ISO-TP put back together, "151:7755..." each.
    struct Msg { uint32_t id; std::vector<uint8_t> b; size_t len; };
    void payloads(Rig& r, std::vector<Msg>& out)
    {
        Frame f;
        Msg* cur = nullptr;
        while (r.link.takeSent(f)) {
            if (f.id == carminat::kIdSync) continue;
            const uint8_t pci = f.data[0];
            if (pci >> 4 == 1) {
                out.push_back({f.id, std::vector<uint8_t>(f.data + 2, f.data + f.len), (size_t)((pci & 15) << 8 | f.data[1])});
                cur = &out.back();
            } else if (pci >> 4 == 2 && cur && cur->id == f.id && cur->b.size() < cur->len) {
                cur->b.insert(cur->b.end(), f.data + 1, f.data + f.len);
            } else {
                cur = nullptr;
                out.push_back({f.id, std::vector<uint8_t>(f.data + 1, f.data + f.len), (size_t)pci});
            }
        }
    }
    std::string text(const std::vector<Msg>& m)
    {
        std::string s;
        char b[8];
        for (const Msg& x : m) {
            if (!s.empty()) s += ' ';
            snprintf(b, sizeof(b), "%03X:", (unsigned)x.id);
            s += b;
            for (size_t i = 0; i < x.len && i < x.b.size(); ++i) { snprintf(b, sizeof(b), "%02X", x.b[i]); s += b; }
        }
        return s;
    }

    // ---- the editor's values (vectors.h) ------------------------------------------
    struct Vals { const ScreenVec* v; };
    // Only the signals the editor had (its demo set): another stays as typed there.
    bool signal(void* u, const char* name, Vehicle::Meta& m, int32_t& v, bool& fresh)
    {
        const char* list = static_cast<Vals*>(u)->v->vals;
        const size_t n = strlen(name);
        for (const char* p = list; p && *p;) {
            const char* e = strchr(p, ';');
            const size_t len = e ? (size_t)(e - p) : strlen(p);
            if (len > n && !strncmp(p, name, n) && p[n] == '=') {
                const uint8_t sg = Vehicle::sigByName(name);
                if (sg >= Vehicle::SIG_COUNT) return false;
                m = Vehicle::meta(sg);
                fresh = len > n + 1;
                v = fresh ? (int32_t)strtol(p + n + 1, nullptr, 10) : 0;
                return true;
            }
            p = e ? e + 1 : nullptr;
        }
        return false;
    }
    // The editor's bitmap of a layer that is not the library's.
    bool editorBits(const ScreenVec& v, const char* src, uint8_t* out)
    {
        const size_t n = strlen(src);
        for (const char* p = v.layers; p && *p;) {
            const char* e = strchr(p, ';');
            if (!strncmp(p, src, n) && p[n] == '=') {
                const char* h = p + n + 1;
                for (int i = 0; i < 288; ++i) {
                    char two[3] = {h[2 * i], h[2 * i + 1], 0};
                    out[i] = (uint8_t)strtol(two, nullptr, 16);
                }
                return true;
            }
            p = e ? e + 1 : nullptr;
        }
        return false;
    }
    // The editor draws these two with its own line and circle (its
    // Pic.line: Bresenham; Pic.circle: floating sine), not MediaPane's: its
    // preview of them is a few pixels off the board's (docs/BACKLOG.md
    // Findings 2026-12-13). Kept here so the day the editor is fixed this
    // test says so.
    // #369's four stills (PaneArt.h, checked by test_musicviz) the previewer
    // does not know yet: it draws them empty.
    bool editorDrawsOtherwise(const char* src)
    {
        static const char* const kOther[] = {"icon:fuel", "icon:gauge", "bmp:cow_ufo", "bmp:sunflower", "bmp:night_road",
                                             "bmp:tryzub_heart"};
        for (const char* o : kOther) if (!strcmp(src, o)) return true;
        return false;
    }
    bool moves(const char* src) { return !strncmp(src, "scene:", 6) || !strcmp(src, "icon:clock"); }

    // A layer as the board draws it: our still pictures (ScreenPictures, at
    // 00:00 as the editor's), the editor's for what moves (a scene is the ui
    // task's pane on the board, not comparable frame by frame) and for the two above.
    bool layerBits(void* u, const char* src, uint32_t, uint8_t* out)
    {
        if (moves(src) || editorDrawsOtherwise(src)) return editorBits(*static_cast<Vals*>(u)->v, src, out);
        return ScreenPictures::still(src, 0, out);
    }

    std::string media[5];
    void ctxOf(const ScreenVec& v, Vals& vals, Screen::Ctx& c)
    {
        std::string m = v.media;
        for (int i = 0; i < 5; ++i) {
            const size_t e = m.find('\n');
            media[i] = m.substr(0, e);
            m = e == std::string::npos ? "" : m.substr(e + 1);
        }
        vals.v = &v;
        c.signal = signal;
        c.user = &vals;
        c.clock = v.clock;
        c.title = media[0].c_str();
        c.artist = media[1].c_str();
        c.album = media[2].c_str();
        c.pos = media[3].c_str();
        c.dur = media[4].c_str();
    }

    alignas(Rig) unsigned char g_rigMem[sizeof(Rig)];

    // A profile of `v` on a fresh panel: its payloads and each call's verdict.
    std::string run(const ScreenVec& v, std::string& verdicts)
    {
        JsonDocument doc;
        TEST_ASSERT_FALSE_MESSAGE(deserializeJson(doc, v.file), v.name);
        Screen::Errors e;
        TEST_ASSERT_TRUE_MESSAGE(Screen::check(doc.as<JsonVariantConst>(), e), e.count ? e.text[0] : v.name);
        static Screen::Profile p;
        TEST_ASSERT_TRUE_MESSAGE(Screen::load(doc.as<JsonVariantConst>(), v.id, p), v.name);
        Vals vals;
        Screen::Ctx c;
        ctxOf(v, vals, c);
        static Screen::Played pl;
        Screen::play(p, v.t, c, pl, v.pic);
        uint8_t bmp[Screen::BITMAP];
        Screen::picture(Screen::pictureOf(p, v.pic), v.t, c, layerBits, &vals, bmp);
        static Screen::Calls calls;
        Screen::calls(p, pl, bmp, calls);

        Rig* r = new (g_rigMem) Rig();
        TEST_ASSERT_TRUE_MESSAGE(r->up(), "the session opens");
        std::vector<Msg> out;
        verdicts.clear();
        for (uint8_t i = 0; i < calls.n; ++i) {
            const Submitted s = Screen::apply(r->d, calls.call[i]);
            const bool idle = r->pump();
            if (!verdicts.empty()) verdicts += ", ";
            verdicts += Screen::fnName(calls.call[i].fn);
            verdicts += ' ';
            verdicts += s.result != Result::Ok ? resultName(s.result) : idle ? "Ok" : "Stuck";
            payloads(*r, out);
        }
        r->~Rig();
        return text(out);
    }
}

// ---- the key check: the editor's bytes ---------------------------------------------
static void test_every_profile_gives_the_editors_frames()
{
    int bad = 0;
    for (const ScreenVec& v : kScreenVecs) {
        std::string verdicts;
        const std::string got = run(v, verdicts);
        if (got != v.frames || verdicts != v.calls) {
            if (++bad <= 6)
                printf("\n%s @%u\n  calls  editor %s\n         board  %s\n  frames editor %s\n         board  %s\n", v.name,
                       (unsigned)v.t, v.calls, verdicts.c_str(), v.frames, got.c_str());
        }
    }
    char m[64];
    snprintf(m, sizeof(m), "%d of %u profiles differ from the editor", bad, (unsigned)(sizeof(kScreenVecs) / sizeof(kScreenVecs[0])));
    TEST_ASSERT_EQUAL_INT_MESSAGE(0, bad, m);
}

// The layers the firmware draws itself, still ones: the same as the editor's.
static void test_our_still_pictures_are_the_editors()
{
    int bad = 0;
    for (const ScreenVec& v : kScreenVecs) {
        for (const char* p = v.layers; p && *p;) {
            const char* e = strchr(p, ';');
            const char* eq = strchr(p, '=');
            std::string src(p, eq - p);
            p = e ? e + 1 : nullptr;
            if (moves(src.c_str())) continue;
            uint8_t want[288], got[288];
            TEST_ASSERT_TRUE(editorBits(v, src.c_str(), want));
            // bmp:tryzub_clock: the editor draws "00:00" (no time source)
            TEST_ASSERT_TRUE_MESSAGE(ScreenPictures::still(src.c_str(), 0, got), src.c_str());
            const bool same = !memcmp(want, got, 288);
            if (same == editorDrawsOtherwise(src.c_str())) {
                ++bad;
                printf("\n%s: %s\n", src.c_str(), same ? "the editor draws it as the board now: drop it from editorDrawsOtherwise"
                                                        : "the board draws it otherwise");
            }
        }
    }
    TEST_ASSERT_EQUAL_INT_MESSAGE(0, bad, "still layers differ from the editor");
}

// ---- the schema --------------------------------------------------------------------
static void test_a_file_outside_the_schema_is_refused_with_the_editors_words()
{
    for (const SchemaVec& v : kSchemaVecs) {
        JsonDocument doc;
        TEST_ASSERT_FALSE(deserializeJson(doc, v.file));
        Screen::Errors e;
        const bool ok = Screen::check(doc.as<JsonVariantConst>(), e);
        std::string got;
        for (uint16_t i = 0; i < e.count && i < Screen::Errors::MAX; ++i) { if (i) got += '\n'; got += e.text[i]; }
        if (got != v.errs) printf("\nfile %s\n  editor %s\n  board  %s\n", v.file, v.errs, got.c_str());
        TEST_ASSERT_EQUAL_STRING(v.errs, got.c_str());
        TEST_ASSERT_EQUAL(!*v.errs, ok);
    }
}

static std::string fileText(const char* path)
{
    FILE* f = fopen(path, "rb");
    TEST_ASSERT_NOT_NULL_MESSAGE(f, path);   // run from the project root
    std::string s;
    char b[1024];
    size_t n;
    while ((n = fread(b, 1, sizeof(b), f)) > 0) s.append(b, n);
    fclose(f);
    return s;
}

static void test_the_embedded_schema_is_the_contracts()
{
    TEST_ASSERT_EQUAL_STRING(fileText("docs/screen-profile.schema.json").c_str(), Screen::schemaText(1));
    TEST_ASSERT_EQUAL_STRING(fileText("docs/screen-profile.schema-2.json").c_str(), Screen::schemaText(2));
}

// The board's built-in screens (src/display/ScreenDefaults.inc) are the file,
// inside schema 2, and every profile of it loads.
static void test_the_built_in_screens_are_the_default_file()
{
    const std::string want = fileText("docs/screen-profiles.default.json");
    static const char kDefault[] =
#include "display/ScreenDefaults.inc"
        ;
    TEST_ASSERT_EQUAL_STRING(want.c_str(), kDefault);
    JsonDocument doc;
    TEST_ASSERT_FALSE(deserializeJson(doc, kDefault));
    Screen::Errors e;
    TEST_ASSERT_TRUE_MESSAGE(Screen::check(doc.as<JsonVariantConst>(), e), e.count ? e.text[0] : "");
    static Screen::Profile p;
    for (JsonObjectConst x : doc["profiles"].as<JsonArrayConst>()) TEST_ASSERT_TRUE(Screen::load(doc.as<JsonVariantConst>(), x["id"], p));
    TEST_ASSERT_TRUE(Screen::load(doc.as<JsonVariantConst>(), "general", p));
    TEST_ASSERT_TRUE(p.nPics > 1);
    TEST_ASSERT_EQUAL_STRING("gen:tiles", p.pics[0].layers[0].src);
    TEST_ASSERT_TRUE(p.pics[0].layers[0].nTiles >= 3);
}

// «Test: text offset» (ScreenTestOffset.inc): inside the schema; four pictures
// whose first ink is 0, 1, 2, 4 px in; two full 15-cell rows; the library
// takes both calls.
static void test_the_text_offset_screen()
{
    static const char kTest[] =
#include "display/ScreenTestOffset.inc"
        ;
    JsonDocument doc;
    TEST_ASSERT_FALSE(deserializeJson(doc, kTest));
    Screen::Errors e;
    TEST_ASSERT_TRUE_MESSAGE(Screen::check(doc.as<JsonVariantConst>(), e), e.count ? e.text[0] : "");
    static Screen::Profile p;
    TEST_ASSERT_TRUE(Screen::load(doc.as<JsonVariantConst>(), "test_offset", p));
    TEST_ASSERT_EQUAL(Screen::Mode::Street, p.mode);
    TEST_ASSERT_EQUAL_UINT8(4, p.nPics);
    const int gaps[4] = {0, 1, 2, 4};
    Screen::Ctx c;
    for (uint8_t i = 0; i < 4; ++i) {
        uint8_t bmp[Screen::BITMAP];
        Screen::picture(Screen::pictureOf(p, i), 0, c, nullptr, nullptr, bmp);
        int first = 48;
        for (int y = 0; y < 48; ++y)
            for (int x = 0; x < first; ++x)
                if (bmp[y * 6 + x / 8] & (0x80 >> (x % 8))) first = x;
        TEST_ASSERT_EQUAL(gaps[i], first);

        static Screen::Played pl;
        Screen::play(p, 0, c, pl, i);
        static Screen::Calls calls;
        Screen::calls(p, pl, bmp, calls);
        TEST_ASSERT_EQUAL_UINT8(2, calls.n);
        TEST_ASSERT_EQUAL_STRING("Text offset HHHHHHHHHHHHHHHHHH", calls.call[0].s[0]);
        Rig* r = new (g_rigMem) Rig();
        TEST_ASSERT_TRUE(r->up());
        for (uint8_t k = 0; k < calls.n; ++k) {
            TEST_ASSERT_TRUE(Screen::apply(r->d, calls.call[k]).result == Result::Ok);
            TEST_ASSERT_TRUE(r->pump());
        }
        r->~Rig();
    }
}

static void test_the_examples_load()
{
    FILE* f = fopen("docs/screen-profiles.example.json", "rb");
    TEST_ASSERT_NOT_NULL(f);
    std::string s;
    char b[1024];
    size_t n;
    while ((n = fread(b, 1, sizeof(b), f)) > 0) s.append(b, n);
    fclose(f);
    JsonDocument doc;
    TEST_ASSERT_FALSE(deserializeJson(doc, s));
    Screen::Errors e;
    TEST_ASSERT_TRUE(Screen::check(doc.as<JsonVariantConst>(), e));
    static Screen::Profile p;
    TEST_ASSERT_TRUE(Screen::load(doc.as<JsonVariantConst>(), "offroad", p));
    TEST_ASSERT_EQUAL(Screen::Mode::Street, p.mode);
    TEST_ASSERT_EQUAL_UINT8(2, p.pics[0].nLayers);
    TEST_ASSERT_TRUE(p.lines[1].blink);
    TEST_ASSERT_TRUE(p.popup);
    TEST_ASSERT_EQUAL_UINT16(3000, p.popupMs);
    TEST_ASSERT_FALSE(Screen::load(doc.as<JsonVariantConst>(), "nosuch", p));
    TEST_ASSERT_TRUE(Screen::moving(p.pics[0]) == false);
    TEST_ASSERT_TRUE(Screen::load(doc.as<JsonVariantConst>(), "music", p));
    TEST_ASSERT_TRUE(Screen::moving(p.pics[0]));
}

// With screenMode street, net_svc (a 6 kB stack, Plan::NET_STACK) loads the
// built-in profile into the ui task's buffer (ScreenStore refresh). A whole
// Profile temporary on that stack (`p = Profile();`, 53 kB) runs past its end
// over other tasks' stacks and boot-loops the board. Here: the stack load()
// itself uses, painted and measured.
namespace
{
    constexpr size_t STACK_PROBE = 256 * 1024;
    constexpr uint8_t STACK_PAINT = 0xA5;
#pragma GCC diagnostic push
#pragma GCC diagnostic ignored "-Wuninitialized"
#pragma GCC diagnostic ignored "-Wmaybe-uninitialized"
#pragma GCC diagnostic ignored "-Wunused-but-set-variable"
    // The region below the caller's frame, painted. Same frame shape as
    // stackUntouched(), so both arrays sit at the same addresses.
    __attribute__((noinline)) void stackPaint()
    {
        volatile uint8_t b[STACK_PROBE];
        for (size_t i = 0; i < STACK_PROBE; ++i) b[i] = STACK_PAINT;
    }
    // How much of it a call between the two wrote: the paint is intact from
    // the deep end (b[0]) up to the call's deepest write.
    __attribute__((noinline)) size_t stackUsed()
    {
        volatile uint8_t b[STACK_PROBE];
        size_t i = 0;
        while (i < STACK_PROBE && b[i] == STACK_PAINT) ++i;
        return STACK_PROBE - i;
    }
#pragma GCC diagnostic pop
    __attribute__((noinline)) bool loadStreet(JsonVariantConst doc, Screen::Profile& p)
    {
        return Screen::load(doc, "street", p);
    }
}

static void test_loading_a_profile_fits_net_svcs_stack()
{
    static const char kDefault[] =
#include "display/ScreenDefaults.inc"
        ;
    static JsonDocument doc;
    TEST_ASSERT_FALSE(deserializeJson(doc, kDefault));
    Screen::Profile* p = new Screen::Profile();
    stackPaint();
    const bool ok = loadStreet(doc.as<JsonVariantConst>(), *p);
    const size_t used = stackUsed();
    TEST_ASSERT_TRUE(ok);
    TEST_ASSERT_EQUAL(Screen::Mode::Street, p->mode);
    char m[96];
    snprintf(m, sizeof(m), "Screen::load used %u B of stack; a Profile is %u B", (unsigned)used,
             (unsigned)sizeof(Screen::Profile));
    // net_svc has 6 kB for everything else as well; a whole Profile (or a
    // Picture, 6 kB) on the stack is far past it.
    TEST_ASSERT_TRUE_MESSAGE(used < 3072, m);
    delete p;
}

// A firmware screen missing from the redraw list leaves the profiles
// ("profile: off") when the knob lands on it: every one the built-in file
// defines must be on the list.
void test_every_builtin_firmware_screen_is_redrawn()
{
    static const char kFile[] =
#include "display/ScreenDefaults.inc"
        ;
    JsonDocument doc;
    TEST_ASSERT_TRUE(deserializeJson(doc, kFile) == DeserializationError::Ok);
    int boxes = 0;
    for (JsonObjectConst p : doc["profiles"].as<JsonArrayConst>()) {
        const char* id = p["id"] | "";
        for (uint8_t m = 0; m < (uint8_t)Cfg::ScreenMode::_Count; ++m) {
            if (strcmp(id, Cfg::screenModeId(m)) || !(Cfg::isBox(m) || m == (uint8_t)Cfg::ScreenMode::Street)) continue;
            TEST_ASSERT_TRUE_MESSAGE(ScreenRedraws::has(id), id);
            ++boxes;
        }
    }
    TEST_ASSERT_EQUAL_INT(7, boxes);   // street, box, box_engine, box_trip, box_fuel, box_climate, box_drive
    TEST_ASSERT_TRUE(ScreenRedraws::has("box_drive"));
    TEST_ASSERT_FALSE(ScreenRedraws::has("music"));          // a reference, not redrawn
}

// ---- the media screens: no two rows the same, the cover (owner, 2026-12-22) ----
namespace
{
    std::string utf8Of(const Screen::Units& u)
    {
        static Screen::Calls c;
        c.used = 0;
        std::string s = c.text(u);
        while (!s.empty() && s.back() == ' ') s.pop_back();
        while (!s.empty() && s.front() == ' ') s.erase(0, 1);
        return s;
    }
    // A built-in profile's lines for a track as UiMedia hands it over
    // (TrackFields::distinct first), each whole (before its animation window).
    std::vector<std::string> linesOf(const char* id, const char* title, const char* artist, const char* album)
    {
        static const char kFile[] =
#include "display/ScreenDefaults.inc"
            ;
        JsonDocument doc;
        TEST_ASSERT_FALSE(deserializeJson(doc, kFile));
        static Screen::Profile p;
        TEST_ASSERT_TRUE_MESSAGE(Screen::load(doc.as<JsonVariantConst>(), id, p), id);
        char a[64], al[64];
        snprintf(a, sizeof(a), "%s", artist);
        snprintf(al, sizeof(al), "%s", album);
        TrackFields::distinct(title, a, al);
        Screen::Ctx c;
        c.title = title; c.artist = a; c.album = al; c.pos = "1:23"; c.dur = "3:45";
        std::vector<std::string> out;
        static Screen::Units u;
        for (uint8_t i = 0; i < p.nLines; ++i) {
            Screen::resolve(p.lines[i].text, 15, c, u);
            out.push_back(utf8Of(u));
        }
        return out;
    }
}

// A single (album = title) must not run its title on two rows of `box`, nor
// `street` "artist - title" over "title". Every built-in media screen,
// every way a player repeats itself: no text on two rows, no row that is a
// bare separator.
static void test_no_built_in_media_screen_says_a_text_on_two_rows()
{
    struct Track { const char* t; const char* a; const char* al; };
    const Track tracks[] = {
        {"Sudno", "Molchat Doma", "Sudno"},             // a single
        {"Radio ROKS", "Radio ROKS", ""},                // a radio app
        {"Episode 12", "The Show", "The Show"},          // a podcast
        {"Intro", "Intro", "Intro"},
        {"Track 7", "", "Track 7"},                      // no artist, the album repeats the title
        {"Only a title", "", ""},                        // the head unit's own player
        {"Queen - Radio Ga Ga", "Queen", "The Works"},   // Bluetooth / radio: the title says its artist
        {"Queen - Radio Ga Ga", "Queen", ""},
        {"Queen - Radio Ga Ga", "Queen", "Radio Ga Ga"}, // and the album is the track
        {"Bohemian Rhapsody", "Queen", "A Night at the Opera"},
    };
    for (const char* id : {"street", "street_progress", "box", "box_media_time"}) {
        for (const Track& k : tracks) {
            const std::vector<std::string> L = linesOf(id, k.t, k.a, k.al);
            char m[96];
            snprintf(m, sizeof(m), "%s / %s", id, k.t);
            for (size_t i = 0; i < L.size(); ++i) {
                TEST_ASSERT_TRUE_MESSAGE(L[i] != "-" && L[i].rfind("- ", 0) != 0, m);              // no " - " left over
                TEST_ASSERT_TRUE_MESSAGE(L[i].size() < 2 || L[i].compare(L[i].size() - 2, 2, " -") != 0, m);
                for (size_t j = i + 1; j < L.size(); ++j) {
                    if (L[i].empty() || L[j].empty()) continue;
                    TEST_ASSERT_TRUE_MESSAGE(L[i] != L[j], m);
                    // nor one row's text whole inside another ("Artist - Sudno" over "Sudno")
                    TEST_ASSERT_TRUE_MESSAGE(L[i].find(L[j]) == std::string::npos && L[j].find(L[i]) == std::string::npos, m);
                }
            }
        }
    }
    // What is left is what the track has.
    const std::vector<std::string> single = linesOf("box", "Sudno", "Molchat Doma", "Sudno");
    TEST_ASSERT_EQUAL_STRING("Sudno", single[0].c_str());
    TEST_ASSERT_EQUAL_STRING("Molchat Doma", single[1].c_str());
    TEST_ASSERT_EQUAL_STRING("", single[2].c_str());
    const std::vector<std::string> full = linesOf("street", "Bohemian Rhapsody", "Queen", "A Night at the Opera");
    TEST_ASSERT_EQUAL_STRING("Queen - A Night at the Opera", full[0].c_str());
    TEST_ASSERT_EQUAL_STRING("Bohemian Rhapsody", full[1].c_str());
    TEST_ASSERT_EQUAL_STRING("Molchat Doma", linesOf("street", "Sudno", "Molchat Doma", "Sudno")[0].c_str());
    TEST_ASSERT_EQUAL_STRING("", linesOf("street", "Only a title", "", "")[0].c_str());
}

// A profile of the owner's own with "{media.artist} - {media.album}": an empty
// field leaves no separator at an end of the line. Other text is not touched.
static void test_an_empty_media_field_leaves_no_separator_at_the_lines_end()
{
    static Screen::Units u;
    auto line = [&](const char* text, const char* artist, const char* album) {
        Screen::Ctx c;
        c.title = "Track"; c.artist = artist; c.album = album;
        Screen::resolve(text, 15, c, u);
        static Screen::Calls k;
        k.used = 0;
        return std::string(k.text(u));
    };
    TEST_ASSERT_EQUAL_STRING("Album", line("{media.artist} - {media.album}", "", "Album").c_str());
    TEST_ASSERT_EQUAL_STRING("Artist", line("{media.artist} - {media.album}", "Artist", "").c_str());
    TEST_ASSERT_EQUAL_STRING("", line("{media.artist} - {media.album}", "", "").c_str());
    TEST_ASSERT_EQUAL_STRING("Artist - Album", line("{media.artist} - {media.album}", "Artist", "Album").c_str());
    // Nothing of media empty: a dash at an end is the author's.
    TEST_ASSERT_EQUAL_STRING("- Artist -", line("- {media.artist} -", "Artist", "").c_str());
    TEST_ASSERT_EQUAL_STRING("-5 Album", line("-5 {media.album}{media.artist}", "", "Album").c_str());
}

// `scene:cover` over a picture: the cover while the track has one, else the
// picture under it (not a dark pane). The box screens carry it by default.
namespace
{
    bool s_haveCover = false;
    bool coverBits(void*, const char* src, uint32_t, uint8_t* out)
    {
        if (!strcmp(src, "scene:cover")) {
            if (s_haveCover) memset(out, 0xC3, Screen::BITMAP);
            return s_haveCover;
        }
        memset(out, 0x18, Screen::BITMAP);      // any other layer: the scene under it
        return true;
    }
}
static void test_the_box_screens_show_the_cover_when_the_track_has_one()
{
    static const char kFile[] =
#include "display/ScreenDefaults.inc"
        ;
    JsonDocument doc;
    TEST_ASSERT_FALSE(deserializeJson(doc, kFile));
    static Screen::Profile p;
    Screen::Ctx c;
    uint8_t bmp[Screen::BITMAP];
    for (const char* id : {"box", "box_media_time"}) {
        TEST_ASSERT_TRUE(Screen::load(doc.as<JsonVariantConst>(), id, p));
        const Screen::Picture& first = Screen::pictureOf(p, 0);   // the one a new screen starts with
        s_haveCover = true;
        Screen::picture(first, 0, c, coverBits, nullptr, bmp);
        for (uint16_t i = 0; i < Screen::BITMAP; ++i) TEST_ASSERT_EQUAL_HEX8_MESSAGE(0xC3, bmp[i], id);
        s_haveCover = false;
        Screen::picture(first, 0, c, coverBits, nullptr, bmp);
        for (uint16_t i = 0; i < Screen::BITMAP; ++i) TEST_ASSERT_EQUAL_HEX8_MESSAGE(0x18, bmp[i], id);
        TEST_ASSERT_TRUE(Screen::moving(first));                  // made again every pictureMs: a cover that comes late shows
    }
}

// ---- the text under the rows, left of the picture (owner, 2026-12-28) -------------
// The panel's field is five cells and ends against the picture: "1:26" and
// "12:57" end at the same column (photos of 2026-12-13 and 2026-12-12: a cell is
// 9 columns, the last one ends at the picture's column -1). So a caption of up
// to five cells never meets the picture; nothing of it is drawn into the picture.
namespace
{
    int32_t s_batt = 1362;
    bool s_battFresh = true;
    bool battOnly(void*, const char* name, Vehicle::Meta& m, int32_t& v, bool& fresh)
    {
        const uint8_t sg = Vehicle::sigByName(name);
        if (sg >= Vehicle::SIG_COUNT) return false;
        m = Vehicle::meta(sg);
        v = s_batt;
        fresh = s_battFresh;
        return true;
    }
}
static void test_a_caption_never_reaches_the_picture()
{
    static const char kFile[] =
#include "display/ScreenDefaults.inc"
        ;
    JsonDocument doc;
    TEST_ASSERT_FALSE(deserializeJson(doc, kFile));
    struct Row { int32_t batt; bool fresh; uint32_t pos, dur; const char* volts; };
    const Row rows[] = {
        {1340, true, 23, 151, "13.4V"},  {1362, true, 600, 754, "13.6V"},        // 10:00 of 12:34
        {987, true, 3599, 3600, "9.87V"}, {1600, true, 5999, 5999, "16.0V"},     // 99:59
        {0, false, 100000, 100000, "--"},                                        // a mix over 100 minutes, no voltage yet
    };
    int street = 0;
    static Screen::Profile p;
    for (JsonObjectConst x : doc["profiles"].as<JsonArrayConst>()) {
        const char* id = x["id"];
        TEST_ASSERT_TRUE_MESSAGE(Screen::load(doc.as<JsonVariantConst>(), id, p), id);
        for (uint8_t i = 0; i < p.nPics; ++i) {
            const Screen::Picture& pic = p.pics[i];
            for (uint8_t l = 0; l < pic.nLayers; ++l)
                TEST_ASSERT_NULL_MESSAGE(strstr(pic.layers[l].src, "tail"), id);     // no text over a picture
            if (!pic.caption[0]) continue;
            for (const Row& r : rows) {
                char pos[PaneText::VALUE + 1], dur[PaneText::VALUE + 1];
                PaneText::position(r.pos, pos);
                PaneText::position(r.dur, dur);
                s_batt = r.batt;
                s_battFresh = r.fresh;
                Screen::Ctx c;
                c.signal = battOnly;
                c.clock = "12:57"; c.title = "Track"; c.artist = "Artist"; c.album = "Album"; c.pos = pos; c.dur = dur;
                static Screen::Units whole;
                Screen::resolve(pic.caption, 5, c, whole);
                TEST_ASSERT_TRUE_MESSAGE(whole.n >= 1 && whole.n <= 5, id);          // whole, nothing cut off
                static Screen::Played pl;
                Screen::play(p, 0, c, pl, i);
                TEST_ASSERT_EQUAL_UINT16_MESSAGE(whole.n, pl.caption.n, id);
                if (p.mode == Screen::Mode::Street) {
                    TEST_ASSERT_EQUAL_STRING_MESSAGE(r.volts, utf8Of(pl.caption).c_str(), id);
                    ++street;
                }
            }
        }
    }
    TEST_ASSERT_EQUAL_INT(7 * 5, street);   // street and six pictures of street_progress
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_the_embedded_schema_is_the_contracts);
    RUN_TEST(test_the_built_in_screens_are_the_default_file);
    RUN_TEST(test_loading_a_profile_fits_net_svcs_stack);
    RUN_TEST(test_a_file_outside_the_schema_is_refused_with_the_editors_words);
    RUN_TEST(test_the_examples_load);
    RUN_TEST(test_the_text_offset_screen);
    RUN_TEST(test_our_still_pictures_are_the_editors);
    RUN_TEST(test_every_profile_gives_the_editors_frames);
    RUN_TEST(test_every_builtin_firmware_screen_is_redrawn);
    RUN_TEST(test_no_built_in_media_screen_says_a_text_on_two_rows);
    RUN_TEST(test_an_empty_media_field_leaves_no_separator_at_the_lines_end);
    RUN_TEST(test_the_box_screens_show_the_cover_when_the_track_has_one);
    RUN_TEST(test_a_caption_never_reaches_the_picture);
    return UNITY_END();
}
