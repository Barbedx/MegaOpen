#include <unity.h>
#include <string.h>
#include <ArduinoJson.h>
#include "cfg/CarFile.h"
#include "vehicle/DecodeTable.h"
#include "vehicle/Formulas.h"
#include "vehicle/Rules.h"
#include "vehicle/Signals.h"
#include "proto/canbox/Protocol.h"

void setUp() {}
void tearDown() {}

// The car file (docs/design/rules.md, slice 1): every table by signal NAME, so
// a firmware that adds or reorders signals reads the same file, and a name it
// does not know is skipped, never taken for another signal (1.6.3's empty
// alert rows came back as fuel_pct because they were indexes).
using namespace Vehicle;
using namespace Canbox;

namespace
{
    bool sameRow(const DecodeRow& a, const DecodeRow& b)
    {
        return a.canId == b.canId && a.startByte == b.startByte && a.numBytes == b.numBytes &&
               a.shift == b.shift && a.mask == b.mask && a.mul == b.mul && a.div == b.div &&
               a.add == b.add && a.sig == b.sig && a.flags == b.flags && a.holdMs == b.holdMs;
    }
}

// The factory table with the owner's changes (a constant, a row of their own,
// a signal off) goes out as those changes only and comes back the same.
void test_the_decode_table_round_trips_by_name()
{
    DecodeTable t;
    t.factory();
    TEST_ASSERT_TRUE(t.bindConst(SIG_BATT_V, 1250));
    TEST_ASSERT_TRUE(t.row.size() > 20);
    t.row[t.rowOf(SIG_SPEED)].add += 1;
    const uint8_t gone = t.row[0].sig != SIG_SPEED ? t.row[0].sig : t.row[1].sig;
    t.unbind(gone);
    JsonDocument d;
    CarFile::putDecode(d.to<JsonObject>(), t);
    std::string text;
    serializeJson(d, text);
    // By name: the file says "speed", not 0; and only the changes.
    TEST_ASSERT_NOT_NULL(strstr(text.c_str(), "\"sig\":\"speed\""));
    TEST_ASSERT_EQUAL(1, (int)d["decode"]["rows"].size());
    TEST_ASSERT_EQUAL(1, (int)d["decode"]["consts"].size());
    TEST_ASSERT_EQUAL_STRING(meta(gone).name, d["decode"]["off"][0] | "");
    JsonDocument back;
    TEST_ASSERT_FALSE(deserializeJson(back, text));
    DecodeTable u;
    uint16_t skipped = 9;
    TEST_ASSERT_NULL(CarFile::getDecode(back.as<JsonObjectConst>(), u, skipped));
    TEST_ASSERT_EQUAL_UINT16(0, skipped);
    TEST_ASSERT_EQUAL_INT(-1, u.rowOf(gone));
    t.sortRows();
    TEST_ASSERT_EQUAL_UINT8(t.row.size(), u.row.size());
    TEST_ASSERT_EQUAL_UINT8(t.k.size(), u.k.size());
    for (uint8_t i = 0; i < t.row.size(); ++i) TEST_ASSERT_TRUE_MESSAGE(sameRow(t.row[i], u.row[i]), meta(t.row[i].sig).name);
    TEST_ASSERT_EQUAL_INT32(1250, u.k[u.constOf(SIG_BATT_V)].value);
}

// A name this firmware does not know (a newer image's signal, a typo) is
// skipped and counted; the rest reads.
void test_an_unknown_name_is_skipped_not_guessed()
{
    const char* f = R"({"decode":{"rows":[
        {"sig":"warp_drive","can":{"id":"0x123","byte":0,"len":1,"shift":0,"mask":"FF","mul":1,"div":1,"add":0}},
        {"sig":"speed","can":{"id":"0x354","byte":0,"len":2,"shift":0,"mask":"FFFF","mul":1,"div":1,"add":0}}],
        "consts":[{"sig":"nope","value":1}]}})";
    JsonDocument d;
    TEST_ASSERT_FALSE(deserializeJson(d, f));
    DecodeTable t;
    uint16_t skipped = 0;
    TEST_ASSERT_NULL(CarFile::getDecode(d.as<JsonObjectConst>(), t, skipped));
    TEST_ASSERT_EQUAL_UINT16(2, skipped);
    DecodeTable fac;
    fac.factory();
    TEST_ASSERT_EQUAL_UINT16(fac.row.size(), t.row.size());          // speed's row replaced, the rest the factory's
    TEST_ASSERT_EQUAL_HEX32(0x354, t.row[t.rowOf(SIG_SPEED)].canId);
    TEST_ASSERT_EQUAL_UINT8(0, t.k.size());
}

// A bad row refuses the whole table (nothing half-read), and says where.
void test_a_bad_row_refuses_the_table()
{
    const char* f = R"({"decode":{"rows":[
        {"sig":"speed","can":{"id":"0x354","byte":9,"len":2,"shift":0,"mask":"FFFF","mul":1,"div":1,"add":0}}]}})";
    JsonDocument d;
    TEST_ASSERT_FALSE(deserializeJson(d, f));
    DecodeTable t;
    uint16_t skipped = 0;
    TEST_ASSERT_EQUAL_STRING("can.byte: param", CarFile::getDecode(d.as<JsonObjectConst>(), t, skipped));
    TEST_ASSERT_EQUAL_UINT8(0, t.row.size());
    // No decode at all: the caller's factory table.
    JsonDocument e;
    e.to<JsonObject>();
    TEST_ASSERT_EQUAL_STRING("decode: missing", CarFile::getDecode(e.as<JsonObjectConst>(), t, skipped));
}

// Rows come back sorted by id, whatever order the file has (CanDecode needs it).
void test_rows_come_back_sorted_by_id()
{
    const char* f = R"({"decode":{"rows":[
        {"sig":"rpm","can":{"id":"0x500","byte":0,"len":2,"shift":0,"mask":"FFFF","mul":1,"div":1,"add":0}},
        {"sig":"speed","can":{"id":"0x354","byte":0,"len":2,"shift":0,"mask":"FFFF","mul":1,"div":1,"add":0}}]}})";
    JsonDocument d;
    TEST_ASSERT_FALSE(deserializeJson(d, f));
    DecodeTable t;
    uint16_t skipped = 0;
    TEST_ASSERT_NULL(CarFile::getDecode(d.as<JsonObjectConst>(), t, skipped));
    for (uint16_t i = 1; i < t.row.size(); ++i) TEST_ASSERT_TRUE(t.row[i - 1].canId <= t.row[i].canId);
    TEST_ASSERT_EQUAL_HEX32(0x500, t.row[t.rowOf(SIG_RPM)].canId);
}

// A file that does not name a signal takes the factory's binding: a row a
// newer firmware adds is live without "back to factory"; an empty section is
// the factory table.
void test_a_signal_the_file_does_not_name_is_the_factorys()
{
    JsonDocument d;
    TEST_ASSERT_FALSE(deserializeJson(d, R"({"decode":{"rows":[],"consts":[],"off":[]}})"));
    DecodeTable t, f;
    f.factory();
    uint16_t skipped = 0;
    TEST_ASSERT_NULL(CarFile::getDecode(d.as<JsonObjectConst>(), t, skipped));
    TEST_ASSERT_EQUAL_UINT16(f.row.size(), t.row.size());
    JsonDocument out;
    CarFile::putDecode(out.to<JsonObject>(), t);
    TEST_ASSERT_EQUAL(0, (int)out["decode"]["rows"].size());
    TEST_ASSERT_EQUAL(0, (int)out["decode"]["off"].size());
}

// The field map: per protocol, by field and source name; another protocol's
// entry is left as it is.
void test_the_field_map_round_trips_per_protocol()
{
    const Protocol& p = activeProtocol();
    FieldMap m;
    FieldRule a;
    a.field = SIG_RANGE; a.kind = FK_SIGNAL; a.src = SIG_RANGE_CALC; a.div = 2; a.add = 5;
    FieldRule b;
    b.field = SIG_ENG_TEMP; b.kind = FK_CONST; b.add = 70;
    FieldRule c;
    c.field = SIG_PRND; c.kind = FK_SIGNAL; c.src = SIG_PRND;   // "own"
    TEST_ASSERT_TRUE(m.set(a) && m.set(b) && m.set(c));
    JsonDocument d;
    JsonObject car = d.to<JsonObject>();
    car["hu"]["other"]["fields"].to<JsonArray>().add("kept");
    CarFile::putFields(car, p, m);
    std::string text;
    serializeJson(d, text);
    TEST_ASSERT_NOT_NULL(strstr(text.c_str(), "\"src\":\"range_calc\""));
    TEST_ASSERT_NOT_NULL(strstr(text.c_str(), "\"other\":{\"fields\":[\"kept\"]}"));
    JsonDocument back;
    TEST_ASSERT_FALSE(deserializeJson(back, text));
    FieldMap n;
    uint16_t skipped = 0;
    TEST_ASSERT_NULL(CarFile::getFields(back.as<JsonObjectConst>(), p, n, skipped));
    TEST_ASSERT_EQUAL_UINT8(3, n.count());
    const FieldRule* r = n.find(SIG_RANGE);
    TEST_ASSERT_NOT_NULL(r);
    TEST_ASSERT_EQUAL_UINT8(SIG_RANGE_CALC, r->src);
    TEST_ASSERT_EQUAL_INT16(2, r->div);
    TEST_ASSERT_EQUAL_INT32(5, r->add);
    TEST_ASSERT_EQUAL_UINT8(FK_CONST, n.find(SIG_ENG_TEMP)->kind);
    TEST_ASSERT_EQUAL_UINT8(SIG_PRND, n.find(SIG_PRND)->src);
    // An unknown field or source: skipped.
    const char* f = R"({"hu":{"raise112":{"fields":[{"field":"warp","from":"off"},
        {"field":"range","from":"sig","src":"warp"},{"field":"eng_temp","from":"off"}]}}})";
    JsonDocument e;
    TEST_ASSERT_FALSE(deserializeJson(e, f));
    TEST_ASSERT_NULL(CarFile::getFields(e.as<JsonObjectConst>(), p, n, skipped));
    TEST_ASSERT_EQUAL_UINT16(2, skipped);
    TEST_ASSERT_EQUAL_UINT8(1, n.count());
    // None for this protocol: an empty map.
    JsonDocument none;
    none.to<JsonObject>();
    TEST_ASSERT_NULL(CarFile::getFields(none.as<JsonObjectConst>(), p, n, skipped));
    TEST_ASSERT_EQUAL_UINT8(0, n.count());
}

// One rule, the API's shape: auto clears, a bad source or divisor is refused.
void test_a_rule_reads_like_the_api_sends_it()
{
    FieldRule r;
    bool clear = false;
    JsonDocument d;
    TEST_ASSERT_FALSE(deserializeJson(d, R"({"from":"auto"})"));
    TEST_ASSERT_NULL(CarFile::ruleFrom(d.as<JsonObjectConst>(), SIG_RANGE, r, clear));
    TEST_ASSERT_TRUE(clear);
    TEST_ASSERT_FALSE(deserializeJson(d, R"({"from":"sig","src":"nope"})"));
    TEST_ASSERT_EQUAL_STRING("src: param", CarFile::ruleFrom(d.as<JsonObjectConst>(), SIG_RANGE, r, clear));
    TEST_ASSERT_FALSE(deserializeJson(d, R"({"from":"sig","src":"range_calc","div":0})"));
    TEST_ASSERT_EQUAL_STRING("div: param", CarFile::ruleFrom(d.as<JsonObjectConst>(), SIG_RANGE, r, clear));
    TEST_ASSERT_FALSE(deserializeJson(d, R"({"from":"maybe"})"));
    TEST_ASSERT_EQUAL_STRING("from: param", CarFile::ruleFrom(d.as<JsonObjectConst>(), SIG_RANGE, r, clear));
    char b[160];
    FieldRule k;
    k.field = SIG_ENG_TEMP; k.kind = FK_CONST; k.add = 70;
    CarFile::ruleJson(b, sizeof(b), k);
    TEST_ASSERT_EQUAL_STRING("{\"from\":\"k\",\"src\":\"\",\"mul\":1,\"div\":1,\"add\":70}", b);
}

// ArduinoJson takes a `const char (&)[N]` for a string literal and keeps the
// pointer. A const struct's char[] member put into the car document that way
// dangles once the struct is gone (1.6.9's formulas, 1.7.0's first rules): the
// next save wrote garbage into /cfg/car.json. Every string in the document is
// the document's own, and the text survives the struct.
namespace
{
    void assertOwned(JsonVariantConst v, const char* where)
    {
        if (v.is<JsonObjectConst>()) {
            for (JsonPairConst kv : v.as<JsonObjectConst>()) assertOwned(kv.value(), kv.key().c_str());
            return;
        }
        if (v.is<JsonArrayConst>()) {
            for (JsonVariantConst x : v.as<JsonArrayConst>()) assertOwned(x, where);
            return;
        }
        if (v.is<const char*>()) TEST_ASSERT_FALSE_MESSAGE(v.as<JsonString>().isStatic(), where);
    }
}

void test_the_document_owns_its_strings()
{
    JsonDocument d;
    JsonObject car = d.to<JsonObject>();
    {
        DecodeTable t;
        t.factory();
        FormulaSet f;
        f.factory();
        FormulaRow own;
        strcpy(own.name, "mine");
        strcpy(own.src, "speed * 2");
        strcpy(own.unit, "u");
        TEST_ASSERT_TRUE(f.rows.push(own));
        RuleSet r;
        r.factory();
        RuleRow g;
        strcpy(g.name, "two_keys");
        strcpy(g.when, "speed > 5");
        g.gesture.trigger = Keys::Trigger::Combo;
        g.gesture.keys[0] = Keys::Action::VolUp;
        g.gesture.keys[1] = Keys::Action::VolDown;
        g.gesture.members = 2;
        g.act[0].effect = Keys::Effect::Text;
        strcpy(g.act[0].arg, "a|b|c");
        g.act[1].effect = Keys::Effect::Raw;
        g.act[1].code = 0x28;
        g.act[1].data[0] = 0x01;
        g.act[1].dataLen = 1;
        g.nAct = 2;
        TEST_ASSERT_TRUE(r.rows.push(g));
        CarFile::putDecode(car, t);
        CarFile::putFormulas(car, f);
        CarFile::putRules(car, r);
        // Scribble over the structs before they go: a linked pointer would show it.
        memset(f.rows[f.rows.size() - 1].name, 'x', USER_NAME);
        memset(r.rows[r.rows.size() - 1].name, 'x', RULE_NAME);
        memset(r.rows[r.rows.size() - 1].when, 'x', 16);
        memset(r.rows[r.rows.size() - 1].act[0].arg, 'x', 8);
    }
    assertOwned(d.as<JsonVariantConst>(), "car");
    FormulaSet gf;
    TEST_ASSERT_NULL(CarFile::getFormulas(d.as<JsonObjectConst>(), gf));
    TEST_ASSERT_EQUAL_STRING("mine", gf.rows[gf.rows.size() - 1].name);
    TEST_ASSERT_EQUAL_STRING("speed * 2", gf.rows[gf.rows.size() - 1].src);
    RuleSet gr;
    TEST_ASSERT_NULL(CarFile::getRules(d.as<JsonObjectConst>(), gr));
    const RuleRow& back = gr.rows[gr.rows.size() - 1];
    TEST_ASSERT_EQUAL_STRING("two_keys", back.name);
    TEST_ASSERT_EQUAL_STRING("speed > 5", back.when);
    TEST_ASSERT_EQUAL_STRING("a|b|c", back.act[0].arg);
}

// Version 2 (audit step 6b): an older file's formulas gain the driving
// reminders' rows from the speeds the settings carried; a row the owner already
// has is left alone; a file with no formulas stays without, unless a speed was
// the owner's; a version-2 file is not touched.
void test_an_older_file_gains_the_reminder_rows()
{
    JsonDocument d;
    deserializeJson(d, R"({"v":1,"formulas":[{"name":"fuel_pct","f":"fuel_level * 100 / 60"},
                           {"name":"drive_handbrake","f":"handbrake","on":true}]})");
    JsonObject car = d.as<JsonObject>();
    TEST_ASSERT_TRUE(CarFile::upgrade(car, 20, -1));
    TEST_ASSERT_EQUAL_INT(CarFile::VERSION, car["v"].as<int>());
    FormulaSet set;
    TEST_ASSERT_NULL(CarFile::getFormulas(car, set));
    TEST_ASSERT_EQUAL_UINT16(3, set.rows.size());
    TEST_ASSERT_EQUAL_STRING("handbrake", set.rows[1].src);               // the owner's row stays
    TEST_ASSERT_EQUAL_STRING("drive_no_lights", set.rows[2].name);
    TEST_ASSERT_EQUAL_STRING(FormulaSet::noLights(20).src, set.rows[2].src);
    FormulaProblem p;
    TEST_ASSERT_TRUE(Formulas::check(set, p));
    TEST_ASSERT_FALSE(CarFile::upgrade(car, 30, 30));                     // up to date: done

    JsonDocument e;
    deserializeJson(e, R"({"v":1})");
    TEST_ASSERT_TRUE(CarFile::upgrade(e.as<JsonObject>(), -1, -1));
    TEST_ASSERT_TRUE(e["formulas"].isNull());                            // still the factory set
    JsonDocument f;
    deserializeJson(f, R"({"v":1})");
    TEST_ASSERT_TRUE(CarFile::upgrade(f.as<JsonObject>(), 10, 0));        // the handbrake one was off
    FormulaSet g;
    TEST_ASSERT_NULL(CarFile::getFormulas(f.as<JsonObject>(), g));
    FormulaSet factory;
    factory.factory();
    TEST_ASSERT_EQUAL_UINT16(factory.rows.size(), g.rows.size());
    bool off = false;
    for (uint16_t i = 0; i < g.rows.size(); ++i)
        if (!strcmp(g.rows[i].name, "drive_handbrake")) off = !g.rows[i].on;
    TEST_ASSERT_TRUE(off);
}

// Version 3 (1.12.17): the low-fuel rule as the factory wrote it waits for a
// steady lamp now; one the owner changed stays as it is.
void test_the_factory_fuel_rule_waits_for_a_steady_lamp()
{
    JsonDocument d;
    deserializeJson(d, R"J({"v":2,"rules":[
        {"name":"fuel_low","on":true,"when":"rises(fuel_low)","pause":300,"do":[{"effect":"popup","arg":""}]},
        {"name":"mine","on":true,"when":"rises(fuel_low)","pause":300,"do":[{"effect":"popup","arg":""}]}]})J");
    JsonObject car = d.as<JsonObject>();
    TEST_ASSERT_TRUE(CarFile::upgrade(car, -1, -1));
    TEST_ASSERT_EQUAL_INT(CarFile::VERSION, car["v"].as<int>());
    RuleSet set;
    TEST_ASSERT_NULL(CarFile::getRules(car, set));
    TEST_ASSERT_EQUAL_STRING(RuleSet::FUEL_LOW_WHEN, set.rows[0].when);
    TEST_ASSERT_EQUAL_UINT16(RuleSet::FUEL_LOW_PAUSE_S, set.rows[0].pauseS);
    TEST_ASSERT_EQUAL_STRING("rises(fuel_low)", set.rows[1].when);          // not the factory's row
    RuleProblem p;
    TEST_ASSERT_TRUE(Rules::check(set, p));
    // The owner's own edit of the factory row (another pause, another formula) is kept.
    JsonDocument e;
    deserializeJson(e, R"J({"v":2,"rules":[{"name":"fuel_low","on":true,"when":"rises(fuel_low)","pause":600,"do":[{"effect":"popup","arg":""}]},
                                           {"name":"x","on":true,"when":"fuel_low","pause":5,"do":[{"effect":"popup","arg":""}]}]})J");
    TEST_ASSERT_TRUE(CarFile::upgrade(e.as<JsonObject>(), -1, -1));
    TEST_ASSERT_EQUAL_INT(600, e["rules"][0]["pause"].as<int>());            // the new formula, the owner's pause
    TEST_ASSERT_EQUAL_STRING("fuel_low", e["rules"][1]["when"].as<const char*>());
}

// Version 4 (2.0): a saved rule set gains the factory's door rule; a set that
// has a row named door_open (the owner's) keeps it as it is; no set stays none.
void test_a_saved_rule_set_gains_the_door_rule()
{
    JsonDocument d;
    deserializeJson(d, R"J({"v":3,"rules":[
        {"name":"mine","on":true,"when":"speed > 100","pause":5,"do":[{"effect":"popup","arg":""}]}]})J");
    JsonObject car = d.as<JsonObject>();
    TEST_ASSERT_TRUE(CarFile::upgrade(car, -1, -1));
    TEST_ASSERT_EQUAL_INT(CarFile::VERSION, car["v"].as<int>());
    RuleSet set;
    TEST_ASSERT_NULL(CarFile::getRules(car, set));
    TEST_ASSERT_EQUAL_UINT16(2, set.rows.size());
    TEST_ASSERT_EQUAL_STRING("mine", set.rows[0].name);
    TEST_ASSERT_EQUAL_STRING(RuleSet::DOOR_OPEN, set.rows[1].name);
    TEST_ASSERT_EQUAL_STRING(RuleSet::DOOR_OPEN_WHEN, set.rows[1].when);
    TEST_ASSERT_EQUAL_UINT16(RuleSet::DOOR_OPEN_PAUSE_S, set.rows[1].pauseS);
    TEST_ASSERT_EQUAL_STRING(RuleSet::DOOR_OPEN_TEXT, set.rows[1].act[0].arg);
    RuleProblem p;
    TEST_ASSERT_TRUE(Rules::check(set, p));
    TEST_ASSERT_FALSE(CarFile::upgrade(car, -1, -1));                        // once
    // The owner's own door_open row stays the only one, as written.
    JsonDocument e;
    deserializeJson(e, R"J({"v":3,"rules":[{"name":"door_open","on":false,"when":"door_fl","pause":60,"do":[{"effect":"popup","arg":"x"}]}]})J");
    TEST_ASSERT_TRUE(CarFile::upgrade(e.as<JsonObject>(), -1, -1));
    TEST_ASSERT_EQUAL_UINT32(1, e["rules"].size());
    TEST_ASSERT_EQUAL_STRING("door_fl", e["rules"][0]["when"].as<const char*>());
    // No rules section: the factory set (which has the door rule), none added.
    JsonDocument f;
    deserializeJson(f, R"J({"v":3})J");
    TEST_ASSERT_TRUE(CarFile::upgrade(f.as<JsonObject>(), -1, -1));
    TEST_ASSERT_FALSE(f["rules"].is<JsonArray>());
}

// Version 5 (#447): a saved drive_handbrake row with the formula the factory
// wrote up to 2.0.2 (a gear going in) takes the new one at its speed, on or
// off as it was; the owner's own edit of it stays as written.
void test_the_factory_handbrake_row_warns_on_the_gas()
{
    const char* old7 =
        "if(has(handbrake), handbrake, 0) && (latch(speed >= 7, !has(speed) || speed < 3.5)"
        " || held((!has(speed) || speed < 7) && rpm > 400"
        " && (reverse == 1 || reverse_upc == 1 || (neutral == 0 && clutch == 1)), 0.4))";
    JsonDocument d;
    JsonObject car = d.to<JsonObject>();
    car["v"] = 4;
    JsonArray a = car["formulas"].to<JsonArray>();
    JsonObject o = a.add<JsonObject>();
    o["name"] = "drive_handbrake"; o["f"] = old7; o["on"] = false;
    JsonObject m = a.add<JsonObject>();
    m["name"] = "drive_handbrake_mine"; m["f"] = old7;              // another name: not the factory's row
    TEST_ASSERT_TRUE(CarFile::upgrade(car, -1, -1));
    TEST_ASSERT_EQUAL_INT(CarFile::VERSION, car["v"].as<int>());
    TEST_ASSERT_EQUAL_STRING(FormulaSet::handbrake(7).src, a[0]["f"].as<const char*>());
    TEST_ASSERT_FALSE(a[0]["on"].as<bool>());                        // off stays off
    TEST_ASSERT_EQUAL_STRING(old7, a[1]["f"].as<const char*>());
    FormulaSet set;
    TEST_ASSERT_NULL(CarFile::getFormulas(car, set));
    TEST_ASSERT_FALSE(CarFile::upgrade(car, -1, -1));                 // once
    // The owner's edit of the factory text is theirs.
    JsonDocument e;
    JsonObject c2 = e.to<JsonObject>();
    c2["v"] = 4;
    JsonObject r = c2["formulas"].to<JsonArray>().add<JsonObject>();
    r["name"] = "drive_handbrake";
    r["f"] = "if(has(handbrake), handbrake, 0) && (latch(speed >= 7, !has(speed) || speed < 3.5) || clutch == 1)";
    TEST_ASSERT_TRUE(CarFile::upgrade(c2, -1, -1));
    TEST_ASSERT_NOT_NULL(strstr(c2["formulas"][0]["f"].as<const char*>(), "|| clutch == 1)"));
}

// The DDT watch's rows (CAN architecture step 9): both ways, and what is refused.
void test_the_watch_section_round_trips_and_refuses()
{
    JsonDocument d;
    deserializeJson(d, R"({"watch":[{"tx":"7E0","req":"21A0","ms":1000,"byte":3,"bit":0,"len":16,"signed":false,"mul":1,"div":100,"add":0,"name":"ddt_batt","unit":"V","dec":2},{"tx":"744","req":"21C1","name":"ddt_cabin","byte":9,"add":-40}]})");
    Diag::Ddt::RowSet set;
    TEST_ASSERT_NULL(CarFile::getWatch(d.as<JsonObjectConst>(), set));
    TEST_ASSERT_EQUAL_UINT8(2, set.n);
    TEST_ASSERT_EQUAL_HEX32(0x7E0, set.rows[0].tx);
    TEST_ASSERT_EQUAL_UINT8(2, set.rows[0].n);
    TEST_ASSERT_EQUAL_HEX8(0xA0, set.rows[0].req[1]);
    TEST_ASSERT_EQUAL_UINT8(16, set.rows[0].ex.len);
    TEST_ASSERT_EQUAL_INT32(100, set.rows[0].ex.div);
    TEST_ASSERT_EQUAL_STRING("ddt_batt", set.rows[0].name);
    TEST_ASSERT_EQUAL_INT32(-40, set.rows[1].ex.add);
    TEST_ASSERT_EQUAL_UINT8(8, set.rows[1].ex.len);           // the defaults
    JsonDocument o;
    CarFile::putWatch(o.to<JsonObject>(), set);
    Diag::Ddt::RowSet back;
    TEST_ASSERT_NULL(CarFile::getWatch(o.as<JsonObjectConst>(), back));
    TEST_ASSERT_EQUAL_UINT8(2, back.n);
    TEST_ASSERT_EQUAL_STRING("21A0", o["watch"][0]["req"].as<const char*>());
    TEST_ASSERT_EQUAL_STRING("ddt_cabin", back.rows[1].name);

    const char* bad[] = {
        R"({"watch":[{"tx":"7E0","req":"21A0","name":"speed"}]})",                      // a built-in's name
        R"({"watch":[{"tx":"7E0","req":"21A0","name":"Bad Name"}]})",
        R"({"watch":[{"tx":"7E0","req":"21A0FF00FF00FF00","name":"x"}]})",            // longer than a frame
        R"({"watch":[{"tx":"7E0","req":"21A","name":"x"}]})",
        R"({"watch":[{"tx":"7E0","req":"21A0","name":"x","div":0}]})",
        R"({"watch":[{"tx":"7E0","req":"21A0","name":"x","len":33}]})",
        R"({"watch":[{"tx":"7E0","req":"21A0","name":"x"},{"tx":"744","req":"21C1","name":"x"}]})",   // twice
        R"({"watch":[{"tx":"7E0","req":"14FF00","name":"x"}]})",                     // a clear: reads only
        R"({"watch":[{"tx":"7E3","req":"21A0","name":"x"}]})",                       // not in the table
    };
    for (const char* b : bad) {
        JsonDocument e;
        deserializeJson(e, b);
        Diag::Ddt::RowSet r;
        TEST_ASSERT_NOT_NULL(CarFile::getWatch(e.as<JsonObjectConst>(), r));
        TEST_ASSERT_EQUAL_UINT8(0, r.n);
    }
    JsonDocument none;
    deserializeJson(none, "{}");
    TEST_ASSERT_EQUAL_STRING("watch: missing", CarFile::getWatch(none.as<JsonObjectConst>(), set));
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_the_document_owns_its_strings);
    RUN_TEST(test_the_decode_table_round_trips_by_name);
    RUN_TEST(test_an_unknown_name_is_skipped_not_guessed);
    RUN_TEST(test_a_bad_row_refuses_the_table);
    RUN_TEST(test_rows_come_back_sorted_by_id);
    RUN_TEST(test_a_signal_the_file_does_not_name_is_the_factorys);
    RUN_TEST(test_the_field_map_round_trips_per_protocol);
    RUN_TEST(test_a_rule_reads_like_the_api_sends_it);
    RUN_TEST(test_an_older_file_gains_the_reminder_rows);
    RUN_TEST(test_the_factory_fuel_rule_waits_for_a_steady_lamp);
    RUN_TEST(test_a_saved_rule_set_gains_the_door_rule);
    RUN_TEST(test_the_factory_handbrake_row_warns_on_the_gas);
    RUN_TEST(test_the_watch_section_round_trips_and_refuses);
    return UNITY_END();
}
