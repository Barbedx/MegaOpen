#include <unity.h>
#include <stdio.h>
#include <string.h>
#include <map>
#include <memory>
#include <set>
#include <string>
#include <vector>
#include "net/Catalog.h"

// GET /api/settings/meta (Catalog::writeSettings): Companion's Settings › Board
// draws every setting from it, so a malformed list is an empty or broken page.
// These tests parse what the board streams and check what the app relies on:
// ids unique, every parent a group listed earlier, every type known, Ints with
// a range, Enums with rows. The words are the app's (res/raw/board_words.json).

void setUp() {}
void tearDown() {}

// ---- a minimal JSON reader: enough to hold the catalog, strict on syntax -----

struct V {
    enum T { Null, Bool, Num, Str, Arr, Obj } t = Null;
    bool b = false;
    double n = 0;
    std::string s;
    std::vector<std::shared_ptr<V>> a;
    std::vector<std::pair<std::string, std::shared_ptr<V>>> o;

    const V* get(const char* k) const {
        for (const auto& kv : o) if (kv.first == k) return kv.second.get();
        return nullptr;
    }
};

struct Reader {
    const char* p;
    bool ok = true;

    void ws() { while (*p == ' ' || *p == '\n' || *p == '\r' || *p == '\t') ++p; }
    bool eat(char c) { ws(); if (*p == c) { ++p; return true; } return false; }
    void fail() { ok = false; }

    std::string str() {
        std::string out;
        if (!eat('"')) { fail(); return out; }
        while (*p && *p != '"') {
            if ((unsigned char)*p < 0x20) { fail(); return out; }
            if (*p == '\\') {
                ++p;
                if (*p != '"' && *p != '\\' && *p != '/' && *p != 'n' && *p != 't') { fail(); return out; }
            }
            out += *p++;
        }
        if (*p != '"') fail(); else ++p;
        return out;
    }

    std::shared_ptr<V> val() {
        auto v = std::make_shared<V>();
        ws();
        if (*p == '{') {
            ++p; v->t = V::Obj;
            if (eat('}')) return v;
            do { ws(); std::string k = str(); if (!eat(':')) fail(); v->o.push_back({k, val()}); }
            while (ok && eat(','));
            if (!eat('}')) fail();
        } else if (*p == '[') {
            ++p; v->t = V::Arr;
            if (eat(']')) return v;
            do v->a.push_back(val()); while (ok && eat(','));
            if (!eat(']')) fail();
        } else if (*p == '"') {
            v->t = V::Str; v->s = str();
        } else if (!strncmp(p, "true", 4))  { v->t = V::Bool; v->b = true; p += 4; }
        else if (!strncmp(p, "false", 5))   { v->t = V::Bool; p += 5; }
        else if (!strncmp(p, "null", 4))    { p += 4; }
        else if (*p == '-' || (*p >= '0' && *p <= '9')) {
            char* end; v->t = V::Num; v->n = strtod(p, &end);
            if (end == p) fail();
            p = end;
        } else fail();
        return v;
    }
};

// ---- build it once ----------------------------------------------------------

struct StrOut : Catalog::Out {
    std::string s;
    void put(const char* d, size_t n) override { s.append(d, n); }
};

static std::string g_json;
static std::shared_ptr<V> g_cat;

static const V& cat() { return *g_cat; }
static const V& list(const char* k) {
    const V* v = cat().get(k);
    TEST_ASSERT_NOT_NULL_MESSAGE(v, k);
    TEST_ASSERT_EQUAL_MESSAGE(V::Arr, v->t, k);
    return *v;
}

// ---- tests ------------------------------------------------------------------

// One object, `settings` alone.
static void test_parses()
{
    TEST_ASSERT_TRUE(g_cat != nullptr);
    TEST_ASSERT_EQUAL(V::Obj, cat().t);
    TEST_ASSERT_EQUAL(1, (int)cat().o.size());
    list("settings");
}

// The app has the words (both languages): the firmware sends ids, and a name
// only where it is not a word (AF-RDS, 125k, VOL+). Cyrillic in UTF-8 leads
// with 0xD0..0xD3.
static void test_no_ukrainian_in_the_list()
{
    size_t at = std::string::npos;
    for (size_t i = 0; i < g_json.size(); ++i) {
        const unsigned char c = (unsigned char)g_json[i];
        if (c >= 0xD0 && c <= 0xD3) { at = i; break; }
    }
    const std::string near = at == std::string::npos ? "" : g_json.substr(at > 60 ? at - 60 : 0, 120);
    TEST_ASSERT_TRUE_MESSAGE(at == std::string::npos, near.c_str());
}

// `settings`: the registry as the app draws it. Ids unique, every parent a
// group listed earlier, every type known, Ints with a range, Enums with rows.
static void test_settings_list()
{
    const V& s = list("settings");
    TEST_ASSERT_TRUE(s.a.size() > 10);
    std::set<std::string> ids, groups;
    for (const auto& e : s.a) {
        const std::string id = e->get("id")->s;
        TEST_ASSERT_TRUE_MESSAGE(ids.insert(id).second, id.c_str());
        // No label: the app has the words (k.set.<id>); the tag is the panel's.
        TEST_ASSERT_NULL_MESSAGE(e->get("label"), id.c_str());
        TEST_ASSERT_FALSE_MESSAGE(e->get("tag")->s.empty(), id.c_str());
        const std::string type = e->get("type")->s;
        if (const V* p = e->get("parent")) TEST_ASSERT_TRUE_MESSAGE(groups.count(p->s), id.c_str());
        if (type == "group") { groups.insert(id); continue; }
        if (type == "int") {
            TEST_ASSERT_NOT_NULL_MESSAGE(e->get("min"), id.c_str());
            TEST_ASSERT_TRUE_MESSAGE(e->get("min")->n <= e->get("max")->n, id.c_str());
        } else if (type == "enum") {
            TEST_ASSERT_TRUE_MESSAGE(e->get("enum") && !e->get("enum")->a.empty(), id.c_str());
        } else if (type == "str") {
            TEST_ASSERT_TRUE_MESSAGE(e->get("max") && e->get("max")->n > 0, id.c_str());
        } else if (type == "table") {
            TEST_ASSERT_TRUE_MESSAGE(e->get("rows") && e->get("rows")->n > 0, id.c_str());
            TEST_ASSERT_TRUE_MESSAGE(e->get("cols") && !e->get("cols")->a.empty(), id.c_str());
            for (const auto& c : e->get("cols")->a) {
                const std::string ct = c->get("type")->s;
                TEST_ASSERT_FALSE_MESSAGE(c->get("id")->s.empty(), id.c_str());
                if (ct == "enum") TEST_ASSERT_TRUE_MESSAGE(c->get("enum") && !c->get("enum")->a.empty(), id.c_str());
                else if (ct == "int") TEST_ASSERT_NOT_NULL_MESSAGE(c->get("min"), id.c_str());
                else TEST_ASSERT_EQUAL_STRING_MESSAGE("bool", ct.c_str(), id.c_str());
            }
        } else {
            TEST_ASSERT_EQUAL_STRING_MESSAGE("bool", type.c_str(), id.c_str());
        }
    }
    // The keys the app posts to /api/settings are registry ids.
    for (const char* k : {"uartEnabled", "pulseMs", "keyPopupMs", "mediaSource",
                          "raise.titleCmd", "huTitleFirst", "huProtocol"})
        TEST_ASSERT_TRUE_MESSAGE(ids.count(k), k);
}

// The panel role's rows name a list (role) the app has words for, and the
// displayType rows are the panels this image builds.
static void test_role_and_panels()
{
    bool role = false, panel = false;
    for (const auto& e : list("settings").a) {
        const std::string id = e->get("id")->s;
        if (id == "panelRole") {
            role = true;
            TEST_ASSERT_EQUAL_STRING("role", e->get("dom")->s.c_str());
            TEST_ASSERT_EQUAL(2, (int)e->get("enum")->a.size());
        }
        if (id == "displayType") {
            panel = true;
            TEST_ASSERT_EQUAL((int)Catalog::panelCount(), (int)e->get("enum")->a.size());
        }
    }
    TEST_ASSERT_TRUE(role);
    TEST_ASSERT_TRUE(panel);
}

// Every enum row has words in the app, in both languages (Companion's
// res/raw/board_words.json and res/raw-uk/): the row's own key, `k.<dom>.<v>`
// or `k.set.<id>.<v>`, unless the board names it. A new signal or a new
// choice fails here until the app has its words.
static std::string fileText(const char* path)
{
    std::string t;
    FILE* f = fopen(path, "rb");
    if (!f) return t;
    char b[4096];
    size_t n;
    while ((n = fread(b, 1, sizeof(b), f)) > 0) t.append(b, n);
    fclose(f);
    return t;
}

static void test_every_row_has_the_apps_words()
{
    // pio test runs from the project root.
    const std::string en = fileText("android/app/src/main/res/raw/board_words.json");
    const std::string uk = fileText("android/app/src/main/res/raw-uk/board_words.json");
    TEST_ASSERT_FALSE_MESSAGE(en.empty(), "no android/app/src/main/res/raw/board_words.json");
    TEST_ASSERT_FALSE_MESSAGE(uk.empty(), "no android/app/src/main/res/raw-uk/board_words.json");
    for (const auto& e : list("settings").a) {
        const std::string id = e->get("id")->s;
        if (e->get("type")->s != "group" && e->get("type")->s != "table") {
            const std::string k = "\"k.set." + id + "\"";
            TEST_ASSERT_TRUE_MESSAGE(en.find(k) != std::string::npos, k.c_str());
            TEST_ASSERT_TRUE_MESSAGE(uk.find(k) != std::string::npos, k.c_str());
        }
        const V* rows = e->get("enum");
        if (!rows) continue;
        const V* dom = e->get("dom");
        for (const auto& r : rows->a) {
            if (r->get("name")) continue;
            const std::string k = "\"" + (dom ? "k." + dom->s : "k.set." + id) + "." + r->get("v")->s + "\"";
            TEST_ASSERT_TRUE_MESSAGE(en.find(k) != std::string::npos, k.c_str());
            TEST_ASSERT_TRUE_MESSAGE(uk.find(k) != std::string::npos, k.c_str());
        }
    }
}

int main(int, char**)
{
    StrOut out;
    Catalog::writeSettings(out);
    g_json = out.s;
    Reader r{g_json.c_str()};
    g_cat = r.val();
    r.ws();
    if (!r.ok || *r.p) g_cat = nullptr;

    UNITY_BEGIN();
    RUN_TEST(test_parses);
    if (g_cat) {
        RUN_TEST(test_no_ukrainian_in_the_list);
        RUN_TEST(test_settings_list);
        RUN_TEST(test_role_and_panels);
        RUN_TEST(test_every_row_has_the_apps_words);
    }
    return UNITY_END();
}
