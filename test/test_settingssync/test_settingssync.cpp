#include <unity.h>
#include <string.h>
#include <string>
#include "cfg/SettingsRegistry.h"
#include "cfg/SettingsJson.h"
#include "cfg/SettingsSync.h"
#include "proto/canbox/Protocol.h"
#include "proto/canbox/Rav4Emitter.h"
#include "utils/Log.h"

// The settings file on GitHub (cfg/SettingsSync.h): what goes in, what never
// does, and the verdict on a trial of the risky entries.

using namespace Cfg;
namespace SS = Cfg::SettingsSync;

void setUp() {}
void tearDown() {}

namespace
{
    struct Fixture {
        Settings          s;
        Knobs::Config     k;
        Capture::Settings c;
        Canbox::HuConfig  hu;
        Model             m{&s, &k, &c, hu.tuning, hu.msgOn};
        Fixture() { Canbox::activeProtocol().initConfig(hu); }
    };
}

// The two that never go, and why; and nothing else the file carries is lost.
void test_never_and_risky()
{
    TEST_ASSERT_TRUE(SS::never("radioCode"));
    TEST_ASSERT_TRUE(SS::never("wifiAuto"));
    TEST_ASSERT_FALSE(SS::never("huBright"));
    TEST_ASSERT_EQUAL_UINT8(SS::BUS_CAN, SS::risk("can2Bitrate"));
    TEST_ASSERT_EQUAL_UINT8(SS::BUS_PANEL, SS::risk("panelRole"));
    TEST_ASSERT_EQUAL_UINT8(SS::BUS_PANEL, SS::risk("displayType"));
    TEST_ASSERT_EQUAL_UINT8(SS::BUS_HU, SS::risk("huProtocol"));
    TEST_ASSERT_EQUAL_UINT8(SS::BUS_HU, SS::risk("uartBaud"));
    TEST_ASSERT_EQUAL_UINT8(0, SS::risk("huBright"));
}

// Every id the rule names exists: a rename in the registry must not leave the
// rule pointing at nothing.
void test_rules_name_real_entries()
{
    for (const char* id : {"radioCode", "wifiAuto", "can2Bitrate", "panelRole", "displayType", "huProtocol", "uartBaud"})
        TEST_ASSERT_NOT_NULL_MESSAGE(Registry::find(id), id);
}

// The file carries what the settings file carries, less the two.
void test_write_is_the_settings_file_less_never()
{
    Fixture f;
    JsonDocument file, mine;
    SettingsJson::write(f.m, file.to<JsonObject>(), true);
    SS::write(f.m, mine.to<JsonObject>());
    TEST_ASSERT_TRUE(mine["huBright"].is<bool>());
    TEST_ASSERT_TRUE(mine["autoTime"].is<bool>());
    TEST_ASSERT_TRUE(mine["can2Bitrate"].is<const char*>() || mine["can2Bitrate"].isNull());
    TEST_ASSERT_FALSE(mine.as<JsonObject>().containsKey("radioCode"));
    TEST_ASSERT_FALSE(mine.as<JsonObject>().containsKey("wifiAuto"));
    // No table, no read-only, no volatile.
    TEST_ASSERT_FALSE(mine.as<JsonObject>().containsKey("huMessages"));
    TEST_ASSERT_FALSE(mine.as<JsonObject>().containsKey("can2Detected"));
    TEST_ASSERT_FALSE(mine.as<JsonObject>().containsKey("devMode"));
    TEST_ASSERT_EQUAL((int)file.size() - (file.as<JsonObject>().containsKey("radioCode") ? 1 : 0) -
                      (file.as<JsonObject>().containsKey("wifiAuto") ? 1 : 0), (int)mine.size());
}

// What the board wrote is what it reads: the file's own settings pass the
// registry's checks and change nothing.
void test_round_trip()
{
    Fixture f;
    JsonDocument mine;
    SS::write(f.m, mine.to<JsonObject>());
    SettingsJson::Read rd;
    SettingsJson::Errors er;
    SettingsJson::read(f.m, mine.as<JsonObjectConst>(), rd, er, true);
    TEST_ASSERT_FALSE_MESSAGE(er.any(), er.line[0]);
    for (uint8_t i = 0; i < rd.n; ++i) TEST_ASSERT_FALSE(SettingsJson::differs(f.m, rd.ch[i]));
}

// meta() describes every synced entry and only those; an enum's options are
// listed once under its dom.
void test_meta()
{
    JsonDocument d;
    SS::meta(d.to<JsonObject>());
    JsonObject ent = d["entries"];
    JsonObject enums = d["enums"];
    size_t n = 0;
    for (size_t i = 0; i < Registry::count(); ++i) {
        const SEntry& e = Registry::at(i);
        if (!SS::synced(e)) { TEST_ASSERT_FALSE(ent.containsKey(e.id)); continue; }
        ++n;
        TEST_ASSERT_TRUE_MESSAGE(ent[e.id]["t"].is<const char*>(), e.id);
        if (e.type == SType::Enum) {
            const char* dom = ent[e.id]["dom"] | "";
            TEST_ASSERT_TRUE_MESSAGE(enums[dom].is<JsonArray>(), e.id);
            TEST_ASSERT_EQUAL((int)e.en->count(), (int)enums[dom].size());
        }
        if (e.type == SType::Int) {
            TEST_ASSERT_EQUAL(Registry::minOf(e), (int)ent[e.id]["min"]);
            TEST_ASSERT_EQUAL(Registry::maxOf(e), (int)ent[e.id]["max"]);
        }
    }
    TEST_ASSERT_EQUAL((int)n, (int)ent.size());
    TEST_ASSERT_TRUE(ent["huProtocol"]["risk"] | false);
    TEST_ASSERT_TRUE(ent["bleMode"]["rb"] | false);
    TEST_ASSERT_FALSE(ent["huBright"]["risk"] | false);
}

// A hand-edited file cannot reach what is not synced.
void test_keep_drops_the_rest()
{
    JsonDocument in, out;
    in["huBright"] = true;
    in["radioCode"] = "1234";
    in["wifiAuto"] = false;
    in["apPass"] = "secret12";
    in["nosuch"] = 1;
    uint8_t dropped = 0;
    SS::keep(in.as<JsonObjectConst>(), out.to<JsonObject>(), dropped);
    TEST_ASSERT_EQUAL(4, dropped);
    TEST_ASSERT_EQUAL(1, (int)out.size());
    TEST_ASSERT_TRUE(out["huBright"].as<bool>());
}

// The whole file, as the board writes it, stays small: it is one GitHub
// contents request, base64 in a PSRAM buffer, and a person reads it.
void test_file_size_and_shape()
{
    Fixture f;
    JsonDocument d;
    d["v"] = SS::FORMAT_V;
    d["fw"] = "1.12.15";
    SS::write(f.m, d["settings"].to<JsonObject>());
    SS::meta(d["meta"].to<JsonObject>());
    const size_t n = measureJsonPretty(d);
    TEST_ASSERT_LESS_THAN_UINT32(24 * 1024, (uint32_t)n);
    // Every key of settings has its meta, so the page can draw it.
    for (JsonPair kv : d["settings"].as<JsonObject>())
        TEST_ASSERT_FALSE_MESSAGE(d["meta"]["entries"][kv.key().c_str()].isNull(), kv.key().c_str());
}

void test_trial()
{
    using T = SS::Trial;
    SS::Alive none, all{true, true, true}, noCan{false, true, true}, noHu{true, true, false};
    // A safe change needs no trial.
    TEST_ASSERT_TRUE(SS::trial(0, none, 0, 1) == T::Confirm);
    // Too early to say.
    TEST_ASSERT_TRUE(SS::trial(SS::BUS_CAN, all, 10, 1) == T::Wait);
    // Everything it could break is alive.
    TEST_ASSERT_TRUE(SS::trial(SS::BUS_CAN | SS::BUS_HU, all, SS::TRIAL_S, 1) == T::Confirm);
    // Its bus is silent while another is alive: a bad value.
    TEST_ASSERT_TRUE(SS::trial(SS::BUS_CAN, noCan, SS::TRIAL_S, 1) == T::Revert);
    TEST_ASSERT_TRUE(SS::trial(SS::BUS_HU, noHu, SS::TRIAL_S, 1) == T::Revert);
    // One of two risky changes is dead: back.
    TEST_ASSERT_TRUE(SS::trial(SS::BUS_CAN | SS::BUS_HU, noHu, SS::TRIAL_S, 1) == T::Revert);
    // Nothing alive: the car is off. Wait, then give up.
    TEST_ASSERT_TRUE(SS::trial(SS::BUS_CAN, none, SS::TRIAL_S, 1) == T::Wait);
    TEST_ASSERT_TRUE(SS::trial(SS::BUS_CAN, none, SS::TRIAL_S, SS::MAX_BOOTS - 1) == T::Wait);
    TEST_ASSERT_TRUE(SS::trial(SS::BUS_CAN, none, SS::TRIAL_S, SS::MAX_BOOTS) == T::Revert);
}

int main()
{
    UNITY_BEGIN();
    RUN_TEST(test_never_and_risky);
    RUN_TEST(test_rules_name_real_entries);
    RUN_TEST(test_write_is_the_settings_file_less_never);
    RUN_TEST(test_round_trip);
    RUN_TEST(test_meta);
    RUN_TEST(test_keep_drops_the_rest);
    RUN_TEST(test_file_size_and_shape);
    RUN_TEST(test_trial);
    return UNITY_END();
}
