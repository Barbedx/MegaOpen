// «Хмара»'s answers and requests (src/net/CloudModel.h), against the contract's
// examples in test/fixtures/cloud: the board's GET /api/cloud and GET
// /api/cloud/devices built from plain values must equal the examples the web
// page and the app are written against; the POST bodies become one call per
// switch on the owners, and a bad body none.
#include <unity.h>
#include <ArduinoJson.h>
#include <stdio.h>
#include <string.h>
#include <string>
#include <vector>
#include "net/CloudModel.h"

using namespace Cloud;

void setUp() {}
void tearDown() {}

static std::string slurp(const char* name)
{
    std::string path = std::string("test/fixtures/cloud/") + name;
    FILE* f = fopen(path.c_str(), "rb");
    if (!f) return "";
    std::string s;
    char buf[4096];
    size_t n;
    while ((n = fread(buf, 1, sizeof(buf), f)) > 0) s.append(buf, n);
    fclose(f);
    return s;
}

static void load(const char* name, JsonDocument& doc)
{
    const std::string s = slurp(name);
    TEST_ASSERT_TRUE_MESSAGE(!s.empty(), name);
    TEST_ASSERT_TRUE_MESSAGE(!deserializeJson(doc, s), name);
}

static bool hasKey(JsonObjectConst o, const char* k)
{
    for (JsonPairConst p : o)
        if (!strcmp(p.key().c_str(), k)) return true;
    return false;
}

// Deep equality, key order aside; `at` names the first difference.
static bool same(JsonVariantConst a, JsonVariantConst b, std::string& at)
{
    if (a.is<JsonObjectConst>() || b.is<JsonObjectConst>()) {
        if (!a.is<JsonObjectConst>() || !b.is<JsonObjectConst>()) return false;
        JsonObjectConst oa = a, ob = b;
        if (oa.size() != ob.size()) { at += " (key count)"; return false; }
        for (JsonPairConst p : oa) {
            if (!hasKey(ob, p.key().c_str())) { at += "." + std::string(p.key().c_str()) + " (missing)"; return false; }
            std::string here = at + "." + p.key().c_str();
            if (!same(p.value(), ob[p.key()], here)) { at = here; return false; }
        }
        return true;
    }
    if (a.is<JsonArrayConst>() || b.is<JsonArrayConst>()) {
        if (!a.is<JsonArrayConst>() || !b.is<JsonArrayConst>()) return false;
        JsonArrayConst xa = a, xb = b;
        if (xa.size() != xb.size()) { at += " (length)"; return false; }
        for (size_t i = 0; i < xa.size(); ++i) {
            std::string here = at + "[" + std::to_string(i) + "]";
            if (!same(xa[i], xb[i], here)) { at = here; return false; }
        }
        return true;
    }
    if (a.isNull() || b.isNull()) return a.isNull() && b.isNull();
    if (a.is<bool>() || b.is<bool>()) return a.is<bool>() && b.is<bool>() && a.as<bool>() == b.as<bool>();
    if (a.is<const char*>() || b.is<const char*>())
        return a.is<const char*>() && b.is<const char*>() && !strcmp(a.as<const char*>(), b.as<const char*>());
    return a.as<double>() == b.as<double>();
}

static void equalsFixture(JsonDocument& built, const char* name)
{
    JsonDocument want;
    load(name, want);
    std::string at = name;
    if (!same(built.as<JsonVariantConst>(), want.as<JsonVariantConst>(), at)) {
        std::string got;
        serializeJson(built, got);
        printf("%s\nbuilt: %s\n", at.c_str(), got.c_str());
        TEST_FAIL_MESSAGE(at.c_str());
    }
}

static const char* SHA_SET = "3b18e512dba79e4c8300dd08aeb37f8e728b8dad";
static const char* SHA_CAR = "e9a2c5a1f3b04d7e8c6b2a1f0e9d8c7b6a5f4e3d";
static const char* SHA_APP = "0c1d2e3f405162738495a6b7c8d9e0f1a2b3c4d5";

static void fileIn(Snapshot& s, uint8_t f, bool on, CfgSync::Verdict v, uint32_t agoS, const char* sha,
                   const char* err = "", bool busy = false)
{
    FileIn& x = s.file[f];
    x.on = on;
    x.verdict = v;
    x.okAgoMs = agoS * 1000 + 7;     // the board's milliseconds: the answer says whole seconds
    snprintf(x.sha, sizeof(x.sha), "%s", sha);
    snprintf(x.err, sizeof(x.err), "%s", err);
    x.busy = busy;
}
static void connIn(Snapshot& s, Via via, const char* repo, const char* name, bool token)
{
    s.via = via;
    s.hasToken = token;
    snprintf(s.repo, sizeof(s.repo), "%s", repo);
    snprintf(s.device, sizeof(s.device), "mo-4580");
    snprintf(s.name, sizeof(s.name), "%s", name);
}
enum { CAR = 0, SET = 1, APP = 2 };   // CfgSync::File

static void check(const Snapshot& s, const char* fixture)
{
    JsonDocument d;
    build(s, d.to<JsonObject>());
    equalsFixture(d, fixture);
    // The token is not an input, so it cannot come out; nor a key named so.
    std::string out;
    serializeJson(d, out);
    TEST_ASSERT_TRUE(out.find("\"token\"") == std::string::npos);
}

void test_build_ok()
{
    Snapshot s;
    connIn(s, Via::App, "owner/megaopen-logs", "Mégane CC", true);
    s.lastStatus = 200;
    fileIn(s, SET, true, CfgSync::Verdict::Same, 120, SHA_SET);
    fileIn(s, CAR, true, CfgSync::Verdict::Push, 60, SHA_CAR);
    fileIn(s, APP, true, CfgSync::Verdict::Same, 300, SHA_APP);
    s.logOn = true; s.logOkAgoMs = 40500; s.queuedB = 5120; s.files = 12;
    check(s, "ok.json");
}

void test_build_no_token()
{
    Snapshot s;
    connIn(s, Via::Wifi, "Barbedx/megaopen-logs", "", false);   // no name: the folder's id
    fileIn(s, SET, true, CfgSync::Verdict::Unknown, 0, "");
    fileIn(s, CAR, true, CfgSync::Verdict::Unknown, 0, "");
    s.file[SET].okAgoMs = s.file[CAR].okAgoMs = 0;
    s.queuedB = 2048;
    check(s, "no_token.json");
}

void test_build_refused()
{
    Snapshot s;
    connIn(s, Via::Wifi, "owner/megaopen-logs", "Mégane CC", true);
    s.stopped = true;
    snprintf(s.err, sizeof(s.err), "push_token");
    s.lastStatus = 401;
    fileIn(s, SET, true, CfgSync::Verdict::Unknown, 0, SHA_SET, "sync_http");
    fileIn(s, CAR, true, CfgSync::Verdict::Unknown, 0, SHA_CAR, "sync_http");
    s.file[SET].okAgoMs = s.file[CAR].okAgoMs = 0;
    s.logOn = true; s.queuedB = 81920;
    s.canOn = true;
    check(s, "refused.json");
}

void test_build_conflict()
{
    Snapshot s;
    connIn(s, Via::Wifi, "owner/megaopen-logs", "Mégane CC", true);
    s.lastStatus = 200;
    s.jobBusy = true;
    fileIn(s, SET, true, CfgSync::Verdict::Pull, 15, SHA_SET);
    s.file[SET].trial = true;
    fileIn(s, CAR, true, CfgSync::Verdict::Conflict, 15, SHA_CAR);
    s.file[CAR].autoPull = true;
    fileIn(s, APP, true, CfgSync::Verdict::Same, 900, SHA_APP, "", true);
    s.logOn = true; s.logPushing = true; s.logOkAgoMs = 70000; s.queuedB = 40960; s.files = 31;
    s.canOn = true; s.canTodayB = 209715200; s.canBudget = true;
    check(s, "conflict.json");
}

void test_build_offline()
{
    Snapshot s;
    connIn(s, Via::None, "owner/megaopen-logs", "Mégane CC", true);
    snprintf(s.err, sizeof(s.err), "push_net");
    fileIn(s, SET, true, CfgSync::Verdict::Same, 5400, SHA_SET);
    fileIn(s, CAR, true, CfgSync::Verdict::Same, 5400, SHA_CAR);
    fileIn(s, APP, true, CfgSync::Verdict::Unknown, 0, SHA_APP);
    s.file[APP].okAgoMs = 0;
    s.logOn = true; s.logOkAgoMs = 5400000; s.queuedB = 1048576; s.lostB = 65536; s.files = 3;
    check(s, "offline.json");
}

// A file refused by GitHub (the log off) still says «refused» with its code.
void test_build_refused_by_a_file()
{
    Snapshot s;
    connIn(s, Via::Wifi, "owner/r", "", true);
    fileIn(s, CAR, true, CfgSync::Verdict::Unknown, 0, "", "push_repo");
    s.file[CAR].okAgoMs = 0;
    s.file[CAR].status = 404;
    JsonDocument d;
    build(s, d.to<JsonObject>());
    TEST_ASSERT_EQUAL_STRING("refused", d["conn"]["state"]);
    TEST_ASSERT_EQUAL_STRING("push_repo", d["conn"]["err"]);
    TEST_ASSERT_EQUAL(404, d["conn"]["lastStatus"].as<int>());
    // Everything off: off, whatever else.
    s.file[CAR].on = false;
    JsonDocument e;
    build(s, e.to<JsonObject>());
    TEST_ASSERT_EQUAL_STRING("off", e["conn"]["state"]);
}

// ---- POST /api/cloud --------------------------------------------------------
struct FakeSetter final : Setter {
    std::vector<std::string> calls;
    const char* fail = nullptr;          // what conn() answers
    static std::string b(const bool* v) { return v ? (*v ? "1" : "0") : "-"; }
    const char* conn(const char* t, const char* r) override
    {
        calls.push_back(std::string("conn ") + (t ? t : "-") + " " + (r ? r : "-"));
        return fail;
    }
    const char* name(const char* n) override { calls.push_back(std::string("name ") + n); return nullptr; }
    const char* file(Cat c, const bool* on, const bool* au) override
    {
        calls.push_back(std::string("file ") + catId(c) + " " + b(on) + " " + b(au));
        return nullptr;
    }
    const char* logs(const bool* on) override { calls.push_back("logs " + b(on)); return nullptr; }
    const char* can(const bool* on, const uint32_t* mb) override
    {
        calls.push_back("can " + b(on) + " " + (mb ? std::to_string(*mb) : "-"));
        return nullptr;
    }
};

static std::string joined(const std::vector<std::string>& v)
{
    std::string s;
    for (const auto& x : v) s += (s.empty() ? "" : "; ") + x;
    return s;
}

static const char* setFrom(const char* json, FakeSetter& f)
{
    JsonDocument d;
    TEST_ASSERT_FALSE(deserializeJson(d, json));
    return applySet(d.as<JsonObjectConst>(), f);
}

void test_set_examples_each_switch_alone()
{
    JsonDocument d;
    load("requests.json", d);
    const char* want[] = {
        "conn github_pat_EXAMPLE owner/megaopen-logs",
        "conn  -",                         // an empty token: LogPush keeps the stored one
        "name Mégane CC",
        "file car 1 1",
        "file app 1 -; logs 0",
        "can 1 300",
    };
    size_t i = 0;
    for (JsonObjectConst b : d["set"].as<JsonArrayConst>()) {
        FakeSetter f;
        TEST_ASSERT_NULL(applySet(b, f));
        TEST_ASSERT_TRUE(i < sizeof(want) / sizeof(want[0]));
        TEST_ASSERT_EQUAL_STRING(want[i], joined(f.calls).c_str());
        ++i;
    }
    TEST_ASSERT_EQUAL(sizeof(want) / sizeof(want[0]), i);

    // Each file's switch is its own: settings off leaves the car and the app alone.
    FakeSetter f;
    TEST_ASSERT_NULL(setFrom("{\"cats\":{\"settings\":{\"on\":false}}}", f));
    TEST_ASSERT_EQUAL_STRING("file settings 0 -", joined(f.calls).c_str());
    FakeSetter g;
    TEST_ASSERT_NULL(setFrom("{\"cats\":{\"can\":{\"limitMB\":50}}}", g));
    TEST_ASSERT_EQUAL_STRING("can - 50", joined(g.calls).c_str());
}

void test_set_refuses_whole()
{
    struct { const char* body; const char* code; } bad[] = {
        {"{\"cats\":{\"settings\":{\"autoPull\":true}}}", E_CAT},     // autoPull is the car file's
        {"{\"cats\":{\"media\":{\"on\":true}}}", E_CAT},              // no media category
        {"{\"cats\":{\"logs\":{\"limitMB\":5}}}", E_CAT},
        {"{\"cats\":{\"car\":{\"on\":\"yes\"}}}", E_BODY},
        {"{\"on\":true}", E_BODY},                                    // the old /api/logpush body
        {"{\"repo\":7}", E_BODY},
        {"{\"repo\":\"a/b\",\"cats\":{\"can\":{\"limitMB\":0}}}", "push_can_mb"},
        {"{\"cats\":{\"can\":{\"limitMB\":5001}}}", "push_can_mb"},
        {"{\"cats\":{\"logs\":{\"on\":true}},\"name\":\"Друга машина, синя, 2006!\"}", E_NAME},
        {"{\"name\":\"tab\\there\"}", E_NAME},
    };
    for (const auto& b : bad) {
        FakeSetter f;
        TEST_ASSERT_EQUAL_STRING_MESSAGE(b.code, setFrom(b.body, f), b.body);
        TEST_ASSERT_EQUAL_MESSAGE(0, f.calls.size(), b.body);   // nothing saved
    }
    FakeSetter none;
    TEST_ASSERT_EQUAL_STRING(E_BODY, applySet(JsonObjectConst(), none));

    // The connection goes first: refused, nothing else is saved.
    FakeSetter f;
    f.fail = "push_token_bad";
    TEST_ASSERT_EQUAL_STRING("push_token_bad",
                             setFrom("{\"token\":\"x\",\"name\":\"A\",\"cats\":{\"car\":{\"on\":true}}}", f));
    TEST_ASSERT_EQUAL_STRING("conn x -", joined(f.calls).c_str());
}

// ---- POST /api/cloud/act ----------------------------------------------------
struct FakeActor final : Actor {
    bool sw[CAT_COUNT] = {true, false, true, true, true};   // settings, car, app, logs, can
    std::vector<std::string> calls;
    bool on(Cat c) override { return sw[(uint8_t)c]; }
    const char* file(Cat c, const char* what) override
    {
        calls.push_back(std::string(catId(c)) + " " + what);
        return nullptr;
    }
    void logsNow() override { calls.push_back("logs now"); }
};

void test_act()
{
    JsonDocument d;
    load("requests.json", d);
    const char* want[] = {"settings check; app check; logs now", "settings check", "car pull", "app push", "logs now"};
    size_t i = 0;
    for (JsonObjectConst a : d["act"].as<JsonArrayConst>()) {
        FakeActor f;
        TEST_ASSERT_NULL(applyAct(a["cat"] | (const char*)nullptr, a["what"] | (const char*)nullptr, f));
        TEST_ASSERT_EQUAL_STRING(want[i], joined(f.calls).c_str());
        ++i;
    }
    TEST_ASSERT_EQUAL(5, i);

    struct { const char* cat; const char* what; const char* code; } bad[] = {
        {nullptr, "check", E_WHAT}, {nullptr, nullptr, E_WHAT}, {"media", "check", E_CAT},
        {"car", "sync", E_WHAT}, {"logs", "check", E_WHAT}, {"can", "push", E_WHAT},
    };
    for (const auto& b : bad) {
        FakeActor f;
        TEST_ASSERT_EQUAL_STRING(b.code, applyAct(b.cat, b.what, f));
        TEST_ASSERT_EQUAL(0, f.calls.size());
    }
}

// ---- GET /api/cloud/devices: a stand-in repository with two board folders ----
static const char* ROOT_TWO =
    "[{\"name\":\"README.md\",\"type\":\"file\",\"sha\":\"x\",\"size\":12},"
    "{\"name\":\"mo-4580\",\"type\":\"dir\",\"sha\":\"y\"},"
    "{\"name\":\"mo-9A21\",\"type\":\"dir\",\"sha\":\"z\"},"
    "{\"name\":\"mo-9a21\",\"type\":\"dir\"},"        // not a board's folder: lower case
    "{\"name\":\"notes\",\"type\":\"dir\"},"
    "{\"name\":\"mo-1234\",\"type\":\"file\"}]";      // a file, not a folder

static DeviceRow row(const char* id, const char* card)
{
    DeviceRow r;
    snprintf(r.id, sizeof(r.id), "%s", id);
    deviceCard(card, card ? strlen(card) : 0, r);
    return r;
}

void test_devices_two_folders()
{
    char ids[DEVICES_MAX][DEVICE_MAX + 1];
    const int n = rootDirs(ROOT_TWO, strlen(ROOT_TWO), "mo-4580", ids, DEVICES_MAX);
    TEST_ASSERT_EQUAL(2, n);
    TEST_ASSERT_EQUAL_STRING("mo-4580", ids[0]);
    TEST_ASSERT_EQUAL_STRING("mo-9A21", ids[1]);
    TEST_ASSERT_EQUAL(-1, rootDirs("{\"message\":\"Not Found\"}", 23, "mo-4580", ids, DEVICES_MAX));

    DeviceRow rows[2] = {
        row("mo-9A21", "{\"name\":\"Clio друга\",\"env\":\"t2can\",\"fw\":\"1.21.0\",\"boots\":37,\"seen\":\"2026-12-10T18:02:00Z\"}"),
        row("mo-4580", "{\"name\":\"Mégane CC\",\"env\":\"t2can\",\"fw\":\"1.21.0\",\"boots\":412,\"seen\":\"2026-12-13T09:41:00Z\"}"),
    };
    JsonDocument d;
    buildDevices(DevState::Ok, "", 5000, rows, 2, "mo-4580", d.to<JsonObject>());
    TEST_ASSERT_EQUAL_STRING("ok", d["state"]);
    TEST_ASSERT_EQUAL(2, d["list"].size());
    TEST_ASSERT_EQUAL_STRING("mo-4580", d["list"][0]["id"]);      // this board first
    TEST_ASSERT_TRUE(d["list"][0]["self"].as<bool>());
    TEST_ASSERT_EQUAL_STRING("Clio друга", d["list"][1]["name"]);
    TEST_ASSERT_FALSE(d["list"][1]["self"].as<bool>());
}

// The example answer: a third folder with no card shows its id for a name.
void test_devices_fixture()
{
    DeviceRow rows[3] = {
        row("mo-1B2C", nullptr),
        row("mo-9A21", "{\"name\":\"Clio друга\",\"env\":\"t2can\",\"fw\":\"1.21.0\",\"boots\":37,\"seen\":\"2026-12-10T18:02:00Z\"}"),
        row("mo-4580", "{\"name\":\"Mégane CC\",\"env\":\"t2can\",\"fw\":\"1.21.0\",\"boots\":412,\"seen\":\"2026-12-13T09:41:00Z\"}"),
    };
    JsonDocument d;
    buildDevices(DevState::Ok, "", 5400, rows, 3, "mo-4580", d.to<JsonObject>());
    equalsFixture(d, "devices.json");

    // The card the board writes reads back whole; a bad name falls back to the id.
    const std::string card = slurp("device.json");
    DeviceRow r = row("mo-4580", card.c_str());
    TEST_ASSERT_EQUAL_STRING("Mégane CC", r.name);
    TEST_ASSERT_EQUAL(412, r.boots);
    DeviceRow b = row("mo-9A21", "{\"name\":\"a\\u0001b\",\"boots\":-3}");
    TEST_ASSERT_EQUAL_STRING("mo-9A21", b.name);
    TEST_ASSERT_EQUAL(0, b.boots);
    DeviceRow g = row("mo-9A21", "not json");
    TEST_ASSERT_EQUAL_STRING("mo-9A21", g.name);

    JsonDocument idle;
    buildDevices(DevState::Idle, "", 0, nullptr, 0, "mo-4580", idle.to<JsonObject>());
    TEST_ASSERT_TRUE(idle["agoS"].isNull());
    TEST_ASSERT_EQUAL(0, idle["list"].size());
}

// A full root: the board's own folder keeps a place.
void test_devices_self_kept()
{
    std::string root = "[";
    for (int i = 0; i < 12; ++i) {
        char e[64];
        snprintf(e, sizeof(e), "%s{\"name\":\"mo-%04X\",\"type\":\"dir\"}", i ? "," : "", 0x1000 + i);
        root += e;
    }
    root += ",{\"name\":\"mo-FFFF\",\"type\":\"dir\"}]";
    char ids[DEVICES_MAX][DEVICE_MAX + 1];
    TEST_ASSERT_EQUAL(DEVICES_MAX, rootDirs(root.c_str(), root.size(), "mo-FFFF", ids, DEVICES_MAX));
    TEST_ASSERT_EQUAL_STRING("mo-FFFF", ids[DEVICES_MAX - 1]);
}

// The answer outlives the values it is built from (Cloud::json builds from a
// Snapshot on its stack; the route serialises after it returns), so every
// string must be copied into the document. ArduinoJson 7.4 keeps a
// `const char[N]` by pointer, as if a literal: the bench (1.21.0, 3ea5fd7)
// answered "sha" with stack garbage. A sha is "" or 40 lowercase hex.
static void scribble(void* p, size_t n) { memset(p, 0xA5, n); }

void test_build_copies_every_string()
{
    JsonDocument d;
    {
        Snapshot* s = new Snapshot();
        connIn(*s, Via::Wifi, "owner/megaopen-logs", "", true);
        snprintf(s->err, sizeof(s->err), "push_net");
        fileIn(*s, SET, true, CfgSync::Verdict::Same, 120, SHA_SET, "sync_net");
        fileIn(*s, APP, false, CfgSync::Verdict::Unknown, 0, SHA_APP);
        build(*s, d.to<JsonObject>());
        scribble(s, sizeof(*s));
        delete s;
    }
    std::string out;
    serializeJson(d, out);
    TEST_ASSERT_TRUE_MESSAGE(out.find('\xA5') == std::string::npos, out.c_str());
    TEST_ASSERT_EQUAL_STRING("owner/megaopen-logs", d["conn"]["repo"]);
    TEST_ASSERT_EQUAL_STRING("mo-4580", d["conn"]["device"]);
    for (JsonObjectConst c : d["cats"].as<JsonArrayConst>()) {
        if (!c["sha"].is<const char*>()) continue;
        const char* sha = c["sha"];
        TEST_ASSERT_TRUE_MESSAGE(!sha[0] || CfgSync::shaOk(sha), c["id"].as<const char*>());
    }
    TEST_ASSERT_EQUAL_STRING(SHA_SET, d["cats"][(uint8_t)Cat::Settings]["sha"]);
    TEST_ASSERT_EQUAL_STRING(SHA_APP, d["cats"][(uint8_t)Cat::App]["sha"]);
    TEST_ASSERT_EQUAL_STRING("", d["cats"][(uint8_t)Cat::Car]["sha"]);
    TEST_ASSERT_EQUAL_STRING("sync_net", d["cats"][(uint8_t)Cat::Settings]["err"]);

    // The devices' rows the same way.
    JsonDocument v;
    {
        DeviceRow* rows = new DeviceRow[1];
        rows[0] = row("mo-4580", "{\"name\":\"Mégane CC\",\"env\":\"t2can\",\"fw\":\"1.21.0\",\"boots\":412,\"seen\":\"2026-12-13T09:41:00Z\"}");
        buildDevices(DevState::Ok, "", 5000, rows, 1, "mo-4580", v.to<JsonObject>());
        scribble(rows, sizeof(DeviceRow));
        delete[] rows;
    }
    out.clear();
    serializeJson(v, out);
    TEST_ASSERT_TRUE_MESSAGE(out.find('\xA5') == std::string::npos, out.c_str());
    TEST_ASSERT_EQUAL_STRING("mo-4580", v["list"][0]["id"]);
    TEST_ASSERT_EQUAL_STRING("Mégane CC", v["list"][0]["name"]);
    TEST_ASSERT_EQUAL_STRING("t2can", v["list"][0]["env"]);
    TEST_ASSERT_EQUAL_STRING("1.21.0", v["list"][0]["fw"]);
    TEST_ASSERT_EQUAL_STRING("2026-12-13T09:41:00Z", v["list"][0]["seen"]);
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_build_ok);
    RUN_TEST(test_build_no_token);
    RUN_TEST(test_build_refused);
    RUN_TEST(test_build_conflict);
    RUN_TEST(test_build_offline);
    RUN_TEST(test_build_refused_by_a_file);
    RUN_TEST(test_set_examples_each_switch_alone);
    RUN_TEST(test_set_refuses_whole);
    RUN_TEST(test_act);
    RUN_TEST(test_devices_two_folders);
    RUN_TEST(test_devices_fixture);
    RUN_TEST(test_devices_self_kept);
    RUN_TEST(test_build_copies_every_string);
    return UNITY_END();
}
