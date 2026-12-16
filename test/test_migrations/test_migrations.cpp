// The settings' stored-format steps (src/cfg/Migrations.h), on a map standing
// in for NVS. Each step gets its cases here: what it carries over, that it
// leaves no old key, that it runs once and is safe to run twice.
#include <unity.h>
#include <initializer_list>
#include <map>
#include <string>
#include <stdio.h>
#include <string.h>
#include "cfg/Migrations.h"
#include <set>

using namespace Cfg;

namespace
{
    struct Fake : Migrations::Store {
        std::map<std::string, std::string> kv;   // every value as text: "1"/"0" for a Bool
        bool failVersion = false;

        bool has(const char* k) override { return kv.count(k) != 0; }
        bool getBool(const char* k, bool d) override { return has(k) ? kv[k] == "1" : d; }
        uint8_t getU8(const char* k, uint8_t d) override { return has(k) ? (uint8_t)std::stoi(kv[k]) : d; }
        uint16_t getU16(const char* k, uint16_t d) override { return has(k) ? (uint16_t)std::stoi(kv[k]) : d; }
        void getStr(const char* k, char* out, size_t cap) override
        {
            snprintf(out, cap, "%s", has(k) ? kv[k].c_str() : "");
        }
        bool putU8(const char* k, uint8_t v) override
        {
            if (failVersion && !strcmp(k, "cfgVer")) return false;
            kv[k] = std::to_string(v);
            return true;
        }
        bool putBool(const char* k, bool v) override { kv[k] = v ? "1" : "0"; return true; }
        bool putStr(const char* k, const char* v) override { kv[k] = v; return true; }
        void remove(const char* k) override { kv.erase(k); }
    };

    // The other namespaces: what a step erased or removed there.
    struct FakeSpaces : Migrations::Spaces {
        std::set<std::string> erased, removed;   // removed: "ns/key"
        void erase(const char* ns) override { erased.insert(ns); }
        void remove(const char* ns, const char* k) override { removed.insert(std::string(ns) + "/" + k); }
    };
    FakeSpaces g_ns;

    uint8_t run(Fake& f, FakeSpaces& ns = g_ns)
    {
        uint8_t was = 0xEE;
        Migrations::Carry c;
        return Migrations::run(f, ns, was, c);
    }
}

void setUp() { g_ns.erased.clear(); g_ns.removed.clear(); }
void tearDown() {}

// A fresh board: nothing to carry, the version is written.
void test_a_fresh_board_gets_the_current_version()
{
    Fake f;
    uint8_t was = 0xEE;
    Migrations::Carry c;
    TEST_ASSERT_EQUAL_UINT8(Migrations::CURRENT, Migrations::run(f, g_ns, was, c));
    TEST_ASSERT_EQUAL_UINT8(0, was);
    TEST_ASSERT_EQUAL_STRING(std::to_string(Migrations::CURRENT).c_str(), f.kv["cfgVer"].c_str());
    TEST_ASSERT_FALSE(f.has("panelRole"));
}

// v4: 1.8's funcReg becomes the role and is gone.
void test_v4_funcreg_off_is_the_extension_role()
{
    Fake f;
    f.kv = {{"cfgVer", "3"}, {"funcReg", "0"}};
    TEST_ASSERT_EQUAL_UINT8(Migrations::CURRENT, run(f));
    TEST_ASSERT_EQUAL_STRING("extension", f.kv["panelRole"].c_str());
    TEST_ASSERT_FALSE(f.has("funcReg"));
}

void test_v4_funcreg_on_is_the_emulator_role()
{
    Fake f;
    f.kv = {{"cfgVer", "3"}, {"funcReg", "1"}};
    run(f);
    TEST_ASSERT_EQUAL_STRING("emulator", f.kv["panelRole"].c_str());
}

// A role already stored is the owner's: never overwritten from funcReg.
void test_v4_keeps_a_stored_role()
{
    Fake f;
    f.kv = {{"cfgVer", "3"}, {"funcReg", "1"}, {"panelRole", "extension"}};
    run(f);
    TEST_ASSERT_EQUAL_STRING("extension", f.kv["panelRole"].c_str());
    TEST_ASSERT_FALSE(f.has("funcReg"));
}

// v4 leaves nothing older firmware wrote and this one does not read; today's
// keys stay.
void test_v4_leaves_no_old_key()
{
    Fake f;
    f.kv = {{"cfgVer", "3"}, {"gr1", "80"}, {"gr5", "400"}, {"g1", "85"},
            {"carSig0", "3"}, {"carSigV", "2"}, {"carSigN0", "batt_v"},
            {"decode", "x"}, {"huFmap", "x"}, {"alerts", "x"}, {"macros", "x"}};
    run(f);
    for (const char* k : {"gr1", "gr5", "carSig0", "carSigV", "decode", "huFmap", "alerts", "macros"})
        TEST_ASSERT_FALSE_MESSAGE(f.has(k), k);
    TEST_ASSERT_TRUE(f.has("g1"));
    TEST_ASSERT_TRUE(f.has("carSigN0"));
}

// v5: the guessed 1st gear (80) goes, so the default (91) is read; a value
// the owner set stays. Safe twice.
void test_v5_drops_the_guessed_first_gear_only()
{
    Fake f;
    f.kv = {{"cfgVer", "4"}, {"g1", "80"}, {"g2", "147"}};
    TEST_ASSERT_EQUAL_UINT8(Migrations::CURRENT, run(f));
    TEST_ASSERT_FALSE(f.has("g1"));
    TEST_ASSERT_TRUE(f.has("g2"));
    Fake own;
    own.kv = {{"cfgVer", "4"}, {"g1", "88"}};
    run(own);
    TEST_ASSERT_EQUAL_STRING("88", own.kv["g1"].c_str());
    f.kv["cfgVer"] = "4";
    run(f);
    TEST_ASSERT_FALSE(f.has("g1"));
}

// v6: the board's tyre check went to the app; its three settings go. Safe twice.
void test_v6_drops_the_tyre_settings()
{
    Fake f;
    f.kv = {{"cfgVer", "5"}, {"tyThr", "15"}, {"tyBarF", "22"}, {"tyBarR", "20"}, {"g2", "147"}};
    TEST_ASSERT_EQUAL_UINT8(Migrations::CURRENT, run(f));
    TEST_ASSERT_FALSE(f.has("tyThr"));
    TEST_ASSERT_FALSE(f.has("tyBarF"));
    TEST_ASSERT_FALSE(f.has("tyBarR"));
    TEST_ASSERT_TRUE(f.has("g2"));
    f.kv["cfgVer"] = "5";
    TEST_ASSERT_EQUAL_UINT8(Migrations::CURRENT, run(f));
}

// v7: the reminders' speeds leave NVS for the car file (carried), both keys go.
void test_v7_carries_the_reminder_speeds()
{
    Fake f;
    f.kv = {{"cfgVer", "6"}, {"rmLights", "20"}, {"rmBrake", "0"}, {"g2", "147"}};
    uint8_t was = 0;
    Migrations::Carry c;
    TEST_ASSERT_EQUAL_UINT8(Migrations::CURRENT, Migrations::run(f, g_ns, was, c));
    TEST_ASSERT_EQUAL_INT16(20, c.lightsKmh);
    TEST_ASSERT_EQUAL_INT16(0, c.brakeKmh);
    TEST_ASSERT_FALSE(f.has("rmLights"));
    TEST_ASSERT_FALSE(f.has("rmBrake"));
    TEST_ASSERT_TRUE(f.has("g2"));
    // Nothing stored: nothing carried; and run twice, nothing either.
    Fake none;
    none.kv = {{"cfgVer", "6"}};
    Migrations::Carry n;
    Migrations::run(none, g_ns, was, n);
    TEST_ASSERT_EQUAL_INT16(-1, n.lightsKmh);
    TEST_ASSERT_EQUAL_INT16(-1, n.brakeKmh);
    f.kv["cfgVer"] = "6";
    Migrations::Carry again;
    Migrations::run(f, g_ns, was, again);
    TEST_ASSERT_EQUAL_INT16(-1, again.lightsKmh);
}

// v8: the two screen switches become one choice (Cfg::ScreenMode: 0 Music,
// 1 Car, 3 Clock), the glass as it was: the car switch won over the other.
void test_v8_screen_switches_become_one_choice()
{
    struct Case { const char* media; const char* car; const char* mode; };
    const Case cases[] = {
        {nullptr, nullptr, "0"},     // a board that never saved: the defaults, Music
        {"1", "0", "0"},
        {"1", "1", "1"},
        {"0", "1", "1"},             // the car screen showed with music off
        {"0", "0", "3"},             // neither: the panel's own clock
        {"0", nullptr, "3"},
    };
    for (const Case& k : cases) {
        Fake f;
        f.kv = {{"cfgVer", "7"}};
        if (k.media) f.kv["mediaScr"] = k.media;
        if (k.car) f.kv["carScr"] = k.car;
        TEST_ASSERT_EQUAL_UINT8(Migrations::CURRENT, run(f));
        TEST_ASSERT_EQUAL_STRING(k.mode, f.kv["scrMode"].c_str());
        TEST_ASSERT_FALSE(f.has("mediaScr"));
        TEST_ASSERT_FALSE(f.has("carScr"));
    }
}

// A stored choice is the owner's; the old keys still go.
void test_v8_keeps_a_stored_choice()
{
    Fake f;
    f.kv = {{"cfgVer", "7"}, {"scrMode", "2"}, {"carScr", "1"}, {"mediaScr", "1"}};
    run(f);
    TEST_ASSERT_EQUAL_STRING("2", f.kv["scrMode"].c_str());
    TEST_ASSERT_FALSE(f.has("mediaScr"));
    TEST_ASSERT_FALSE(f.has("carScr"));
}

// v9: the splash's «where» from its old length and the layout, the glass as
// it was: 0 = Off (and the 0 goes); a narrow layout (info, text) showed it
// over the car screen too = Always; else Music.
void test_v9_splash_mode_from_the_length_and_layout()
{
    struct Case { const char* ms; const char* lay; const char* mode; bool msKept; };
    const Case cases[] = {
        {nullptr, nullptr, "1", false},          // never saved: Music
        {"4000", "fullscreen", "1", true},
        {"4000", "info", "2", true},
        {"3000", "text", "2", true},
        {"0", "info", "0", false},               // off, whatever the layout
        {"0", nullptr, "0", false},
    };
    for (const Case& k : cases) {
        Fake f;
        f.kv = {{"cfgVer", "8"}};
        if (k.ms) f.kv["splashMs"] = k.ms;
        if (k.lay) f.kv["medLay"] = k.lay;
        TEST_ASSERT_EQUAL_UINT8(Migrations::CURRENT, run(f));
        TEST_ASSERT_EQUAL_STRING(k.mode, f.kv["splMode"].c_str());
        TEST_ASSERT_EQUAL(k.msKept, f.has("splashMs"));
        if (k.lay) TEST_ASSERT_TRUE(f.has("medLay"));   // the layout stays the owner's
    }
    // A stored mode is the owner's.
    Fake g;
    g.kv = {{"cfgVer", "8"}, {"splMode", "2"}, {"splashMs", "0"}};
    run(g);
    TEST_ASSERT_EQUAL_STRING("2", g.kv["splMode"].c_str());
}

// v10: rc2's picture switches go; the owner's other keys stay.
void test_v10_drops_the_rc2_picture_switches()
{
    Fake f;
    f.kv = {{"cfgVer", "9"}, {"picText", "1"}, {"picRow3", "1"}, {"longSt", "1"}, {"medLay", "info"}};
    TEST_ASSERT_EQUAL_UINT8(Migrations::CURRENT, run(f));
    TEST_ASSERT_FALSE(f.has("picText"));
    TEST_ASSERT_FALSE(f.has("picRow3"));
    TEST_ASSERT_FALSE(f.has("longSt"));
    TEST_ASSERT_TRUE(f.has("medLay"));
}

// v11: 1.20.1's screen switches become the one screen choice.
void test_v11_switches_become_screens()
{
    struct Case { const char* mode; const char* box; const char* street; const char* want; };
    const Case cases[] = {
        {"0", "1", "0", "6"},            // boxes on: the box screen
        {"2", nullptr, nullptr, "6"},    // never stored: its default was on
        {"1", "0", nullptr, "1"},        // boxes off: the screen stays
        {"3", "1", nullptr, "3"},        // Clock stays Clock
        {"0", "1", "1", "5"},            // the street screen chosen
    };
    for (const Case& k : cases) {
        Fake f;
        f.kv = {{"cfgVer", "10"}, {"scrMode", k.mode}};
        if (k.box) f.kv["boxScr"] = k.box;
        if (k.street) f.kv["longSt"] = k.street;
        TEST_ASSERT_EQUAL_UINT8(Migrations::CURRENT, run(f));
        TEST_ASSERT_EQUAL_STRING(k.want, f.kv["scrMode"].c_str());
        TEST_ASSERT_FALSE(f.has("boxScr"));
        TEST_ASSERT_FALSE(f.has("longSt"));
    }
}

// A board at CURRENT runs nothing, even with an old key present.
void test_a_current_board_runs_nothing()
{
    Fake f;
    f.kv = {{"cfgVer", std::to_string(Migrations::CURRENT)}, {"funcReg", "0"}};
    run(f);
    TEST_ASSERT_FALSE(f.has("panelRole"));
}

// usbPage (#449, 2.0.4) is a new key, not a changed one: no step. A 2.0.3
// board's NVS (version 16, no usbPage) runs nothing and keeps every key; Config
// reads the absent key as its default "" (the build's page), as it does any
// key a board never wrote (Config.cpp: isKey first).
void test_a_board_without_the_usb_page_needs_no_step()
{
    TEST_ASSERT_EQUAL_UINT8(16, Migrations::CURRENT);   // 2.0.3's: usbPage added none
    Fake f;
    f.kv = {{"cfgVer", "16"}, {"panelRole", "emulator"}, {"radioCode", ""}, {"logTags", "hu=DBG"}, {"apName", "MegaOpen"}};
    const auto before = f.kv;
    TEST_ASSERT_EQUAL_UINT8(16, run(f));
    TEST_ASSERT_TRUE(before == f.kv);
    TEST_ASSERT_FALSE(f.has("usbPage"));
}

// v14 (2.0 F2): the settings of WiFi, Bluetooth, the flash log, the log
// push and autobaud go; the retired modules' namespaces are erased; "sys"
// keeps the boot counter. The recovery AP's settings and the name stay.
void test_v14_drops_the_radio_and_flash_settings()
{
    Fake f;
    f.kv = {{"cfgVer", "13"}, {"ssid", "home"}, {"pass", "secret"}, {"wifiAuto", "1"},
            {"logFlash", "3"}, {"logPush", "4"}, {"bleMode", "ams"}, {"can2Bps", "0"},
            {"can2Det", "500000"}, {"apName", "MegaOpen"}, {"apPass", "megaopen"},
            {"mdns", "car"}, {"logLv", "2"}};
    FakeSpaces ns;
    TEST_ASSERT_EQUAL_UINT8(Migrations::CURRENT, run(f, ns));
    for (const char* k : {"ssid", "pass", "wifiAuto", "logFlash", "logPush", "bleMode", "can2Bps", "can2Det"})
        TEST_ASSERT_FALSE_MESSAGE(f.has(k), k);
    for (const char* k : {"apName", "apPass", "mdns", "logLv"}) TEST_ASSERT_TRUE_MESSAGE(f.has(k), k);
    for (const char* n : {"cfgsync", "logpush", "fw", "net2", "cap"}) TEST_ASSERT_TRUE_MESSAGE(ns.erased.count(n) == 1, n);
    TEST_ASSERT_EQUAL(5, (int)ns.erased.size());
    TEST_ASSERT_FALSE(ns.erased.count("sys"));     // the boot counter lives there
    for (const char* k : {"sys/logfsInit", "sys/logfsSize", "sys/next"}) TEST_ASSERT_TRUE_MESSAGE(ns.removed.count(k) == 1, k);
    // A current board runs nothing.
    FakeSpaces again;
    run(f, again);
    TEST_ASSERT_TRUE(again.erased.empty() && again.removed.empty());
}

// v15 (2.0 F4): the ECU polls' switches leave NVS "diag"; the stop-frame's
// and the adapter's stay. Nothing in Config's namespace changes.
void test_v15_drops_the_ecu_polls_switches()
{
    Fake f;
    f.kv = {{"cfgVer", "14"}, {"logLv", "2"}};
    FakeSpaces ns;
    TEST_ASSERT_EQUAL_UINT8(Migrations::CURRENT, run(f, ns));
    for (const char* k : {"diag/on", "diag/iv", "diag/ses", "diag/uch", "diag/uiv", "diag/engw", "diag/ewiv",
                          "diag/ddtw", "diag/b_abs", "diag/bi_abs", "diag/b_lpg", "diag/bi_lpg", "diag/b_cluster"})
        TEST_ASSERT_TRUE_MESSAGE(ns.removed.count(k) == 1, k);
    TEST_ASSERT_FALSE(ns.removed.count("diag/eng"));
    TEST_ASSERT_FALSE(ns.removed.count("diag/obd"));
    TEST_ASSERT_TRUE(ns.erased.empty());
    TEST_ASSERT_TRUE(f.has("logLv"));
    FakeSpaces again;
    run(f, again);
    TEST_ASSERT_TRUE(again.removed.empty());
}

// v16: the iPhone's leftovers go; a track source of "ams" becomes "hu", any
// other stays.
void test_v16_drops_the_iphone_settings()
{
    Fake f;
    f.kv = {{"cfgVer", "15"}, {"ancsPop", "1"}, {"rtAms", "3"}, {"rtHid", "4"}, {"medSrc", "ams"}, {"rtUart", "15"}};
    TEST_ASSERT_EQUAL_UINT8(Migrations::CURRENT, run(f));
    for (const char* k : {"ancsPop", "rtAms", "rtHid"}) TEST_ASSERT_FALSE_MESSAGE(f.has(k), k);
    TEST_ASSERT_EQUAL_STRING("hu", f.kv["medSrc"].c_str());
    TEST_ASSERT_TRUE(f.has("rtUart"));

    Fake g;
    g.kv = {{"cfgVer", "15"}, {"medSrc", "app"}};
    run(g);
    TEST_ASSERT_EQUAL_STRING("app", g.kv["medSrc"].c_str());
}

// The version write fails: the old version is reported, the steps run again
// next boot and give the same result.
void test_a_failed_version_write_repeats_safely()
{
    Fake f;
    f.kv = {{"cfgVer", "3"}, {"funcReg", "0"}};
    f.failVersion = true;
    TEST_ASSERT_EQUAL_UINT8(3, run(f));
    TEST_ASSERT_EQUAL_STRING("extension", f.kv["panelRole"].c_str());
    f.failVersion = false;
    TEST_ASSERT_EQUAL_UINT8(Migrations::CURRENT, run(f));
    TEST_ASSERT_EQUAL_STRING("extension", f.kv["panelRole"].c_str());
}

void test_v13_drops_the_mdns_switch()
{
    Fake f;
    f.kv = {{"cfgVer", "12"}, {"mdnsOn", "0"}, {"mdns", "car"}};
    TEST_ASSERT_EQUAL_UINT8(Migrations::CURRENT, run(f));
    TEST_ASSERT_FALSE(f.has("mdnsOn"));
    TEST_ASSERT_TRUE(f.has("mdns"));   // the board's name stays
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_a_fresh_board_gets_the_current_version);
    RUN_TEST(test_v4_funcreg_off_is_the_extension_role);
    RUN_TEST(test_v4_funcreg_on_is_the_emulator_role);
    RUN_TEST(test_v4_keeps_a_stored_role);
    RUN_TEST(test_v4_leaves_no_old_key);
    RUN_TEST(test_v5_drops_the_guessed_first_gear_only);
    RUN_TEST(test_v6_drops_the_tyre_settings);
    RUN_TEST(test_v7_carries_the_reminder_speeds);
    RUN_TEST(test_v8_screen_switches_become_one_choice);
    RUN_TEST(test_v8_keeps_a_stored_choice);
    RUN_TEST(test_v9_splash_mode_from_the_length_and_layout);
    RUN_TEST(test_v10_drops_the_rc2_picture_switches);
    RUN_TEST(test_v11_switches_become_screens);
    RUN_TEST(test_v13_drops_the_mdns_switch);
    RUN_TEST(test_v14_drops_the_radio_and_flash_settings);
    RUN_TEST(test_v15_drops_the_ecu_polls_switches);
    RUN_TEST(test_v16_drops_the_iphone_settings);
    RUN_TEST(test_a_current_board_runs_nothing);
    RUN_TEST(test_a_board_without_the_usb_page_needs_no_step);
    RUN_TEST(test_a_failed_version_write_repeats_safely);
    return UNITY_END();
}
