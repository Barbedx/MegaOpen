#include <unity.h>
#include <ArduinoJson.h>
#include <string.h>
#include <string>
#include "net/CfgSyncLogic.h"

using namespace CfgSync;

void setUp() {}
void tearDown() {}

// Git's own numbers: `git hash-object` of an empty file, of "hello\n", and of
// a text longer than one SHA-1 block.
void test_blob_sha_is_gits()
{
    char s[SHA_LEN + 1];
    blobSha((const uint8_t*)"", 0, s);
    TEST_ASSERT_EQUAL_STRING("e69de29bb2d1d6434b8b29ae775ad8c2e48c5391", s);
    blobSha((const uint8_t*)"hello\n", 6, s);
    TEST_ASSERT_EQUAL_STRING("ce013625030ba8dba906f756967f9e9ca394464a", s);
    char big[200];
    memset(big, 'a', sizeof(big));
    blobSha((const uint8_t*)big, sizeof(big), s);
    TEST_ASSERT_TRUE(shaOk(s));
    char again[SHA_LEN + 1];
    big[199] = 'b';
    blobSha((const uint8_t*)big, sizeof(big), again);
    TEST_ASSERT_TRUE(strcmp(s, again) != 0);
}

void test_sha_shape()
{
    TEST_ASSERT_TRUE(shaOk("e69de29bb2d1d6434b8b29ae775ad8c2e48c5391"));
    TEST_ASSERT_FALSE(shaOk("E69DE29BB2D1D6434B8B29AE775AD8C2E48C5391"));
    TEST_ASSERT_FALSE(shaOk("e69de29"));
    TEST_ASSERT_FALSE(shaOk(""));
    TEST_ASSERT_FALSE(shaOk(nullptr));
}

// Who moved since the two sides last agreed.
void test_decide()
{
    const char* A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    const char* B = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    const char* C = "cccccccccccccccccccccccccccccccccccccccc";
    TEST_ASSERT_EQUAL((int)Verdict::Push, (int)decide("", A, ""));        // no copy yet: the first upload
    TEST_ASSERT_EQUAL((int)Verdict::Push, (int)decide(B, A, ""));         // the copy was deleted
    TEST_ASSERT_EQUAL((int)Verdict::Same, (int)decide("", A, A));
    TEST_ASSERT_EQUAL((int)Verdict::Same, (int)decide(B, A, A));          // both made the same change
    TEST_ASSERT_EQUAL((int)Verdict::Pull, (int)decide(A, A, B));          // only GitHub moved
    TEST_ASSERT_EQUAL((int)Verdict::Push, (int)decide(A, B, A));          // only the board moved
    TEST_ASSERT_EQUAL((int)Verdict::Conflict, (int)decide(A, B, C));      // both moved
    // Never agreed and they differ: nothing says which is newer.
    TEST_ASSERT_EQUAL((int)Verdict::Conflict, (int)decide("", A, B));
}

void test_verdict_ids()
{
    TEST_ASSERT_EQUAL_STRING("same", verdictId(Verdict::Same));
    TEST_ASSERT_EQUAL_STRING("push", verdictId(Verdict::Push));
    TEST_ASSERT_EQUAL_STRING("pull", verdictId(Verdict::Pull));
    TEST_ASSERT_EQUAL_STRING("conflict", verdictId(Verdict::Conflict));
    TEST_ASSERT_EQUAL_STRING("unknown", verdictId(Verdict::Unknown));
}

// The app's file: one JSON object, at most the limit; anything else refused
// with the code the page and the app show.
void test_app_file_check()
{
    JsonDocument d;
    const char* ok = "{\"v\":1,\"voice\":{\"on\":true},\"phrases\":[\"a\",\"b\"]}";
    TEST_ASSERT_NULL(appCheck(ok, strlen(ok), 16384, d));
    TEST_ASSERT_TRUE(d.isNull());                                        // the scratch is left empty
    TEST_ASSERT_EQUAL_STRING("cl_app_json", appCheck("{\"v\":", 5, 16384, d));      // cut short
    TEST_ASSERT_EQUAL_STRING("cl_app_json", appCheck("hello", 5, 16384, d));
    TEST_ASSERT_EQUAL_STRING("cl_app_json", appCheck("[1,2]", 5, 16384, d));        // not an object
    TEST_ASSERT_EQUAL_STRING("cl_app_json", appCheck("42", 2, 16384, d));
    TEST_ASSERT_EQUAL_STRING("cl_app_json", appCheck("", 0, 16384, d));
    TEST_ASSERT_EQUAL_STRING("cl_app_json", appCheck(nullptr, 0, 16384, d));
    // The limit counts bytes: exactly at it is fine, one over is refused before any parse.
    std::string big = "{\"x\":\"";
    big.append(16384 - big.size() - 2, 'a');
    big += "\"}";
    TEST_ASSERT_EQUAL(16384, (int)big.size());
    TEST_ASSERT_NULL(appCheck(big.c_str(), big.size(), 16384, d));
    big.insert(6, "a");
    TEST_ASSERT_EQUAL_STRING("cl_app_big", appCheck(big.c_str(), big.size(), 16384, d));
}

// One switch per file, with the defaults a board that never stored one gets.
void test_switch_keys()
{
    TEST_ASSERT_EQUAL_STRING("onCar", ON_KEYS[0]);       // File::Car
    TEST_ASSERT_EQUAL_STRING("onSet", ON_KEYS[1]);       // File::Settings
    TEST_ASSERT_EQUAL_STRING("onApp", ON_KEYS[2]);       // File::App
    TEST_ASSERT_TRUE(ON_DEFAULT[0]);
    TEST_ASSERT_TRUE(ON_DEFAULT[1]);
    TEST_ASSERT_FALSE(ON_DEFAULT[2]);
    for (const char* k : ON_KEYS) TEST_ASSERT_TRUE(strlen(k) <= 15);   // NVS key length
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_blob_sha_is_gits);
    RUN_TEST(test_sha_shape);
    RUN_TEST(test_decide);
    RUN_TEST(test_verdict_ids);
    RUN_TEST(test_app_file_check);
    RUN_TEST(test_switch_keys);
    return UNITY_END();
}
