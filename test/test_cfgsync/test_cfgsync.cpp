#include <unity.h>
#include <string.h>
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

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_blob_sha_is_gits);
    RUN_TEST(test_sha_shape);
    RUN_TEST(test_decide);
    RUN_TEST(test_verdict_ids);
    return UNITY_END();
}
