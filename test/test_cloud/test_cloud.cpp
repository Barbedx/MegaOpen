// The «Хмара» contract (src/net/Cloud.h): the examples in test/fixtures/cloud
// against the ids and rules the board answers with. The app's tests read the
// same files (docs/design/cloud-sync.md §2.2), so a change to the shape is a
// change here, there and in the examples, together.
#include <unity.h>
#include <ArduinoJson.h>
#include <stdio.h>
#include <string.h>
#include <string>
#include "net/Cloud.h"

using namespace Cloud;

void setUp() {}
void tearDown() {}

// pio test runs the program from the project root.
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
    const DeserializationError e = deserializeJson(doc, s);
    TEST_ASSERT_TRUE_MESSAGE(!e, name);
}

static bool oneOf(const char* v, const char* (*id)(uint8_t), uint8_t count)
{
    for (uint8_t i = 0; i < count && v; ++i)
        if (!strcmp(v, id(i))) return true;
    return false;
}
static const char* connAt(uint8_t i)   { return connId((Conn)i); }
static const char* viaAt(uint8_t i)    { return viaId((Via)i); }
static const char* fileAt(uint8_t i)   { return fileStateId((FileState)i); }
static const char* upAt(uint8_t i)     { return upStateId((UpState)i); }

// No "token" key at any depth: the token never goes back.
static bool hasToken(JsonVariantConst v)
{
    if (v.is<JsonObjectConst>()) {
        for (JsonPairConst p : v.as<JsonObjectConst>())
            if (!strcmp(p.key().c_str(), "token") || hasToken(p.value())) return true;
    } else if (v.is<JsonArrayConst>()) {
        for (JsonVariantConst e : v.as<JsonArrayConst>())
            if (hasToken(e)) return true;
    }
    return false;
}

static void needString(JsonObjectConst o, const char* key, const char* where)
{
    char msg[96];
    snprintf(msg, sizeof(msg), "%s: %s must be a string", where, key);
    TEST_ASSERT_TRUE_MESSAGE(o[key].is<const char*>(), msg);
}
static void needBool(JsonObjectConst o, const char* key, const char* where)
{
    char msg[96];
    snprintf(msg, sizeof(msg), "%s: %s must be a bool", where, key);
    TEST_ASSERT_TRUE_MESSAGE(o[key].is<bool>(), msg);
}
static void needUint(JsonObjectConst o, const char* key, const char* where)
{
    char msg[96];
    snprintf(msg, sizeof(msg), "%s: %s must be a whole number >= 0", where, key);
    TEST_ASSERT_TRUE_MESSAGE(o[key].is<uint32_t>(), msg);
}
static size_t keyCount(JsonObjectConst o)
{
    size_t n = 0;
    for (JsonPairConst p : o) { (void)p; ++n; }
    return n;
}

static uint8_t actsMask(JsonArrayConst a, const char* where)
{
    uint8_t m = 0, last = 0;
    for (JsonVariantConst v : a) {
        const uint8_t b = actFromId(v.as<const char*>());
        TEST_ASSERT_TRUE_MESSAGE(b != 0, where);
        TEST_ASSERT_TRUE_MESSAGE(b > last, where);        // in the order check, pull, push; once each
        last = b;
        m |= b;
    }
    return m;
}

// GET /api/cloud: the whole shape, every field typed, the rules of Cloud.h.
static void checkCloud(const char* name)
{
    JsonDocument doc;
    load(name, doc);
    JsonObjectConst root = doc.as<JsonObjectConst>();
    TEST_ASSERT_EQUAL_MESSAGE(2, keyCount(root), name);
    TEST_ASSERT_FALSE_MESSAGE(hasToken(root), name);

    JsonObjectConst c = root["conn"];
    TEST_ASSERT_FALSE_MESSAGE(c.isNull(), name);
    TEST_ASSERT_EQUAL_MESSAGE(9, keyCount(c), name);
    for (const char* k : {"state", "via", "repo", "device", "name", "err"}) needString(c, k, name);
    for (const char* k : {"hasToken", "busy"}) needBool(c, k, name);
    needUint(c, "lastStatus", name);
    TEST_ASSERT_TRUE_MESSAGE(oneOf(c["state"], connAt, CONN_COUNT), name);
    TEST_ASSERT_TRUE_MESSAGE(oneOf(c["via"], viaAt, VIA_COUNT), name);
    const char* device = c["device"];
    TEST_ASSERT_TRUE_MESSAGE(isDeviceDir(device), name);
    TEST_ASSERT_NULL_MESSAGE(nameCheck(c["name"]), name);
    TEST_ASSERT_TRUE_MESSAGE(strchr(c["repo"].as<const char*>(), '/') != nullptr, name);
    const bool token = c["hasToken"];

    JsonArrayConst cats = root["cats"];
    TEST_ASSERT_EQUAL_MESSAGE(CAT_COUNT, cats.size(), name);
    bool anyOn = false;
    for (uint8_t i = 0; i < CAT_COUNT; ++i) {
        const Cat cat = (Cat)i;
        JsonObjectConst o = cats[i];
        char where[48];
        snprintf(where, sizeof(where), "%s cats[%u]", name, (unsigned)i);
        TEST_ASSERT_EQUAL_STRING_MESSAGE(catId(cat), o["id"].as<const char*>(), where);
        needBool(o, "on", where);
        needString(o, "state", where);
        needString(o, "err", where);
        TEST_ASSERT_EQUAL_STRING_MESSAGE(dirId(cat), o["dir"].as<const char*>(), where);
        TEST_ASSERT_TRUE_MESSAGE(o["okAgoS"].isNull() || o["okAgoS"].is<uint32_t>(), where);
        TEST_ASSERT_TRUE_MESSAGE(o["acts"].is<JsonArrayConst>(), where);
        const bool on = o["on"];
        anyOn |= on;
        const char* state = o["state"];
        const uint8_t acts = actsMask(o["acts"], where);
        size_t keys = 7;    // id on dir state okAgoS err acts
        if (isFile(cat)) {
            TEST_ASSERT_TRUE_MESSAGE(oneOf(state, fileAt, FILE_STATE_COUNT), where);
            needString(o, "path", where);
            needString(o, "sha", where);
            needBool(o, "trial", where);
            const std::string path = std::string(device) + "/config/" + fileName(cat);
            TEST_ASSERT_EQUAL_STRING_MESSAGE(path.c_str(), o["path"].as<const char*>(), where);
            const char* sha = o["sha"];
            TEST_ASSERT_TRUE_MESSAGE(!sha[0] || CfgSync::shaOk(sha), where);
            if (o["trial"].as<bool>()) TEST_ASSERT_TRUE_MESSAGE(cat == Cat::Settings, where);
            keys += 3;
            if (cat == Cat::Car) { needBool(o, "autoPull", where); ++keys; }
            // The state and the buttons, as the board derives them.
            FileState fs = FileState::Off;
            for (uint8_t s = 0; s < FILE_STATE_COUNT; ++s)
                if (!strcmp(state, fileStateId((FileState)s))) fs = (FileState)s;
            TEST_ASSERT_EQUAL_MESSAGE(!on, fs == FileState::Off, where);
            TEST_ASSERT_EQUAL_MESSAGE(fileActs(fs, token), acts, where);
        } else {
            TEST_ASSERT_TRUE_MESSAGE(oneOf(state, upAt, UP_STATE_COUNT), where);
            TEST_ASSERT_EQUAL_MESSAGE(!on, !strcmp(state, "off"), where);
            TEST_ASSERT_EQUAL_MESSAGE(upActs(cat, on, token), acts, where);
            if (cat == Cat::Logs) {
                for (const char* k : {"queuedB", "lostB", "files"}) needUint(o, k, where);
            } else {
                for (const char* k : {"limitMB", "todayB"}) needUint(o, k, where);
                needBool(o, "budget", where);
                const uint32_t mb = o["limitMB"];
                TEST_ASSERT_TRUE_MESSAGE(mb >= 1 && mb <= 5000, where);   // LogPush::CAN_MB_MAX
            }
            keys += 3;
        }
        TEST_ASSERT_EQUAL_MESSAGE(keys, keyCount(o), where);    // nothing unnamed
    }
    // The connection's state follows from the rest, the way the board says it.
    const char* st = c["state"];
    const bool refused = !strcmp(st, "refused");
    const bool online = strcmp(st, "offline") != 0 && strcmp(c["via"].as<const char*>(), "none") != 0;
    TEST_ASSERT_EQUAL_STRING_MESSAGE(st, connId(connState(anyOn, token, refused, online)), name);
    if (refused) TEST_ASSERT_TRUE_MESSAGE(c["err"].as<const char*>()[0] != 0, name);
}

void test_ok()       { checkCloud("ok.json"); }
void test_no_token() { checkCloud("no_token.json"); }
void test_refused()  { checkCloud("refused.json"); }
void test_conflict() { checkCloud("conflict.json"); }
void test_offline()  { checkCloud("offline.json"); }

// Each example is the state its name says.
void test_examples_say_their_state()
{
    for (const char* n : {"ok", "no_token", "refused", "offline"}) {
        JsonDocument d;
        load((std::string(n) + ".json").c_str(), d);
        TEST_ASSERT_EQUAL_STRING(n, d["conn"]["state"].as<const char*>());
    }
    JsonDocument d;
    load("conflict.json", d);
    bool conflict = false;
    for (JsonObjectConst o : d["cats"].as<JsonArrayConst>()) conflict |= !strcmp(o["state"], "conflict");
    TEST_ASSERT_TRUE(conflict);
}

// GET /api/cloud/devices.
void test_devices()
{
    JsonDocument d;
    load("devices.json", d);
    JsonObjectConst r = d.as<JsonObjectConst>();
    TEST_ASSERT_EQUAL(4, keyCount(r));
    TEST_ASSERT_TRUE(r["state"] == "idle" || r["state"] == "loading" || r["state"] == "ok" || r["state"] == "err");
    needString(r, "err", "devices");
    TEST_ASSERT_TRUE(r["agoS"].isNull() || r["agoS"].is<uint32_t>());
    JsonArrayConst list = r["list"];
    TEST_ASSERT_TRUE(list.size() >= 1 && list.size() <= DEVICES_MAX);
    JsonDocument ok;
    load("ok.json", ok);
    int self = 0;
    for (JsonObjectConst o : list) {
        TEST_ASSERT_EQUAL(7, keyCount(o));
        for (const char* k : {"id", "name", "env", "fw", "seen"}) needString(o, k, "devices");
        needUint(o, "boots", "devices");
        needBool(o, "self", "devices");
        TEST_ASSERT_TRUE(isDeviceDir(o["id"]));
        TEST_ASSERT_NULL(nameCheck(o["name"]));
        TEST_ASSERT_TRUE(o["name"].as<const char*>()[0] != 0);    // no card: the id
        if (o["self"].as<bool>()) {
            ++self;
            TEST_ASSERT_EQUAL_STRING(ok["conn"]["device"].as<const char*>(), o["id"].as<const char*>());
        }
    }
    TEST_ASSERT_EQUAL(1, self);
    TEST_ASSERT_FALSE(hasToken(r));
}

// <device>/device.json: what devices() reads from each folder.
void test_device_card()
{
    JsonDocument d;
    load("device.json", d);
    JsonObjectConst o = d.as<JsonObjectConst>();
    TEST_ASSERT_EQUAL(5, keyCount(o));
    for (const char* k : {"name", "env", "fw", "seen"}) needString(o, k, "device");
    needUint(o, "boots", "device");
    TEST_ASSERT_NULL(nameCheck(o["name"]));
}

// The POST bodies the screens send.
void test_requests()
{
    JsonDocument d;
    load("requests.json", d);
    for (JsonObjectConst b : d["set"].as<JsonArrayConst>()) {
        TEST_ASSERT_TRUE(keyCount(b) >= 1);
        for (JsonPairConst p : b) {
            const char* k = p.key().c_str();
            TEST_ASSERT_TRUE(!strcmp(k, "repo") || !strcmp(k, "token") || !strcmp(k, "name") || !strcmp(k, "cats"));
            if (strcmp(k, "cats")) { TEST_ASSERT_TRUE(p.value().is<const char*>()); continue; }
            for (JsonPairConst cp : p.value().as<JsonObjectConst>()) {
                Cat cat;
                TEST_ASSERT_TRUE(catFromId(cp.key().c_str(), cat));
                for (JsonPairConst sw : cp.value().as<JsonObjectConst>()) {
                    const char* s = sw.key().c_str();
                    if (!strcmp(s, "on")) TEST_ASSERT_TRUE(sw.value().is<bool>());
                    else if (!strcmp(s, "autoPull")) TEST_ASSERT_TRUE(cat == Cat::Car && sw.value().is<bool>());
                    else if (!strcmp(s, "limitMB")) TEST_ASSERT_TRUE(cat == Cat::Can && sw.value().is<uint32_t>());
                    else TEST_FAIL_MESSAGE(s);
                }
            }
            if (b["name"].is<const char*>()) TEST_ASSERT_NULL(nameCheck(b["name"]));
        }
    }
    for (JsonObjectConst a : d["act"].as<JsonArrayConst>()) {
        const char* what = a["what"];
        if (a["cat"].isNull()) { TEST_ASSERT_EQUAL_STRING("sync", what); continue; }
        Cat cat;
        TEST_ASSERT_TRUE(catFromId(a["cat"], cat));
        const uint8_t b = actFromId(what);
        TEST_ASSERT_TRUE(b != 0);
        // The act exists for the category at all (a file: any; the log: push).
        TEST_ASSERT_TRUE(isFile(cat) || (cat == Cat::Logs && b == ACT_PUSH));
    }
}

// The pure helpers on their own.
void test_rules()
{
    TEST_ASSERT_EQUAL((int)Conn::Off, (int)connState(false, false, true, false));
    TEST_ASSERT_EQUAL((int)Conn::NoToken, (int)connState(true, false, true, false));
    TEST_ASSERT_EQUAL((int)Conn::Refused, (int)connState(true, true, true, false));
    TEST_ASSERT_EQUAL((int)Conn::Offline, (int)connState(true, true, false, false));
    TEST_ASSERT_EQUAL((int)Conn::Ok, (int)connState(true, true, false, true));

    TEST_ASSERT_EQUAL((int)FileState::Off, (int)fileState(false, true, CfgSync::Verdict::Conflict));
    TEST_ASSERT_EQUAL((int)FileState::Sending, (int)fileState(true, true, CfgSync::Verdict::Same));
    TEST_ASSERT_EQUAL((int)FileState::Ahead, (int)fileState(true, false, CfgSync::Verdict::Push));
    TEST_ASSERT_EQUAL((int)FileState::Behind, (int)fileState(true, false, CfgSync::Verdict::Pull));
    TEST_ASSERT_EQUAL((int)FileState::Unknown, (int)fileState(true, false, CfgSync::Verdict::Unknown));

    TEST_ASSERT_EQUAL(0, fileActs(FileState::Conflict, false));
    TEST_ASSERT_EQUAL(ACT_CHECK, fileActs(FileState::Same, true));
    TEST_ASSERT_EQUAL(ACT_CHECK | ACT_PULL | ACT_PUSH, fileActs(FileState::Behind, true));
    TEST_ASSERT_EQUAL(ACT_PUSH, upActs(Cat::Logs, true, true));
    TEST_ASSERT_EQUAL(0, upActs(Cat::Can, true, true));

    Cat c;
    TEST_ASSERT_TRUE(catFromId("app", c));
    TEST_ASSERT_EQUAL((int)Cat::App, (int)c);
    TEST_ASSERT_FALSE(catFromId("media", c));        // owner's decision: no media category
    TEST_ASSERT_EQUAL(2, fileOf(Cat::App));           // CfgSync::File::App
    TEST_ASSERT_EQUAL(0, fileOf(Cat::Car));
    TEST_ASSERT_EQUAL(1, fileOf(Cat::Settings));

    TEST_ASSERT_NULL(nameCheck(""));
    TEST_ASSERT_NULL(nameCheck("Mégane CC"));
    TEST_ASSERT_NULL(nameCheck("Друга машина, синя, 2006"));       // 24 characters, 40 bytes
    TEST_ASSERT_EQUAL_STRING("cl_name", nameCheck("Друга машина, синя, 2006!"));
    TEST_ASSERT_EQUAL_STRING("cl_name", nameCheck("tab\there"));
    TEST_ASSERT_TRUE(isDeviceDir("mo-4580"));
    TEST_ASSERT_TRUE(isDeviceDir("mo-9A21"));
    TEST_ASSERT_FALSE(isDeviceDir("mo-9a21"));
    TEST_ASSERT_FALSE(isDeviceDir("mo-45801"));
    TEST_ASSERT_FALSE(isDeviceDir("config"));
}

// PUT /api/cloud/upload: the path the app may write, nothing else.
static void test_upload_path()
{
    TEST_ASSERT_NULL(upPathCheck("gfx/2026-12-13_101500/gfx-report.json"));
    TEST_ASSERT_NULL(upPathCheck("gfx/2026-12-13_101500/low_city.jpg"));
    TEST_ASSERT_NULL(upPathCheck("gfx/a/b.jpg"));
    TEST_ASSERT_EQUAL_STRING(E_UP_PATH, upPathCheck(nullptr));
    TEST_ASSERT_EQUAL_STRING(E_UP_PATH, upPathCheck(""));
    TEST_ASSERT_EQUAL_STRING(E_UP_PATH, upPathCheck("gfx/report.json"));              // no stamp folder
    TEST_ASSERT_EQUAL_STRING(E_UP_PATH, upPathCheck("gfx/a/b/c.json"));               // too deep
    TEST_ASSERT_EQUAL_STRING(E_UP_PATH, upPathCheck("gfx/../config/settings.json"));
    TEST_ASSERT_EQUAL_STRING(E_UP_PATH, upPathCheck("gfx/a/../b.json"));
    TEST_ASSERT_EQUAL_STRING(E_UP_PATH, upPathCheck("gfx/./b.json"));
    TEST_ASSERT_EQUAL_STRING(E_UP_PATH, upPathCheck("gfx/a/.json"));                  // hidden name
    TEST_ASSERT_EQUAL_STRING(E_UP_PATH, upPathCheck("gfx//b.json"));
    TEST_ASSERT_EQUAL_STRING(E_UP_PATH, upPathCheck("/gfx/a/b.json"));
    TEST_ASSERT_EQUAL_STRING(E_UP_PATH, upPathCheck("gfxx/a/b.json"));
    TEST_ASSERT_EQUAL_STRING(E_UP_PATH, upPathCheck("config/a/settings.json"));
    TEST_ASSERT_EQUAL_STRING(E_UP_PATH, upPathCheck("gfx/a/b.png"));
    TEST_ASSERT_EQUAL_STRING(E_UP_PATH, upPathCheck("gfx/a/b.jpeg"));
    TEST_ASSERT_EQUAL_STRING(E_UP_PATH, upPathCheck("gfx/a/b.json/"));
    TEST_ASSERT_EQUAL_STRING(E_UP_PATH, upPathCheck("gfx/a b/c.json"));
    TEST_ASSERT_EQUAL_STRING(E_UP_PATH, upPathCheck("gfx/a/b%2F.json"));
    TEST_ASSERT_EQUAL_STRING(E_UP_PATH, upPathCheck("gfx\\a\\b.json"));
    // the car journal: json only, one month folder
    TEST_ASSERT_NULL(upPathCheck("journal/2026-12/20261214-204215_refuel_r1.json"));
    TEST_ASSERT_EQUAL_STRING(E_UP_PATH, upPathCheck("journal/2026-12/a.jpg"));
    TEST_ASSERT_EQUAL_STRING(E_UP_PATH, upPathCheck("journal/a.json"));
    TEST_ASSERT_EQUAL_STRING(E_UP_PATH, upPathCheck("journal/a/b/c.json"));
    TEST_ASSERT_EQUAL_STRING(E_UP_PATH, upPathCheck("journal/../config/settings.json"));
    TEST_ASSERT_EQUAL_STRING(E_UP_PATH, upPathCheck("journalx/a/b.json"));
    TEST_ASSERT_EQUAL_STRING(E_UP_PATH, upPathCheck("journal"));
    // UP_PATH_MAX characters fit, one more does not
    std::string p = "gfx/a/" + std::string(UP_PATH_MAX - 6 - 4, 'x') + ".jpg";
    TEST_ASSERT_EQUAL(UP_PATH_MAX, p.size());
    TEST_ASSERT_NULL(upPathCheck(p.c_str()));
    p.insert(6, "x");
    TEST_ASSERT_EQUAL_STRING(E_UP_PATH, upPathCheck(p.c_str()));
}

// The body: base64 of at most UP_FILE_MAX bytes, which is the server's 64 kB body cap.
static void test_upload_body()
{
    TEST_ASSERT_EQUAL(65536, UP_BODY_MAX);
    TEST_ASSERT_EQUAL(49152, UP_FILE_MAX);
    TEST_ASSERT_EQUAL(1, b64Size("QQ==", 4));
    TEST_ASSERT_EQUAL(2, b64Size("QUI=", 4));
    TEST_ASSERT_EQUAL(3, b64Size("QUJD", 4));
    TEST_ASSERT_EQUAL(6, b64Size("/9j/+QAA", 8));
    TEST_ASSERT_EQUAL(-1, b64Size("", 0));
    TEST_ASSERT_EQUAL(-1, b64Size("QUJ", 3));            // not a multiple of 4
    TEST_ASSERT_EQUAL(-1, b64Size("Q===", 4));           // three pads
    TEST_ASSERT_EQUAL(-1, b64Size("Q=Q=", 4));           // a character after the pad
    TEST_ASSERT_EQUAL(-1, b64Size("QU\nJ", 4));          // no line breaks
    TEST_ASSERT_EQUAL(-1, b64Size("QU-_", 4));           // not the URL alphabet

    size_t raw = 99;
    const std::string jpg(UP_BODY_MAX, 'A');             // 48 kB exactly
    TEST_ASSERT_NULL(upCheck("gfx/s/a.jpg", jpg.c_str(), jpg.size(), raw));
    TEST_ASSERT_EQUAL(UP_FILE_MAX, raw);
    const std::string big(UP_BODY_MAX + 4, 'A');
    TEST_ASSERT_EQUAL_STRING(E_UP_BIG, upCheck("gfx/s/a.jpg", big.c_str(), big.size(), raw));
    TEST_ASSERT_EQUAL(0, raw);
    TEST_ASSERT_EQUAL_STRING(E_UP_BODY, upCheck("gfx/s/a.json", "", 0, raw));
    TEST_ASSERT_EQUAL_STRING(E_UP_BODY, upCheck("gfx/s/a.json", "{\"v\":1}", 7, raw));   // raw JSON, not base64
    TEST_ASSERT_EQUAL_STRING(E_UP_PATH, upCheck("gfx/s/a.png", "QUJD", 4, raw));     // the path first
    TEST_ASSERT_NULL(upCheck("gfx/s/a.json", "eyJ2IjoxfQ==", 12, raw));
    TEST_ASSERT_EQUAL(7, raw);
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_ok);
    RUN_TEST(test_no_token);
    RUN_TEST(test_refused);
    RUN_TEST(test_conflict);
    RUN_TEST(test_offline);
    RUN_TEST(test_examples_say_their_state);
    RUN_TEST(test_devices);
    RUN_TEST(test_device_card);
    RUN_TEST(test_requests);
    RUN_TEST(test_rules);
    RUN_TEST(test_upload_path);
    RUN_TEST(test_upload_body);
    return UNITY_END();
}
