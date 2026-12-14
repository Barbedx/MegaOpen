#include <unity.h>
#include <string.h>
#include "diag/Sources.h"
#include "vehicle/Signals.h"

// The sources of CAN A (src/diag/Sources.h, CAN architecture step 8).

using namespace Diag::Sources;

void setUp() {}
void tearDown() {}

void test_a_row_a_source_with_unique_ids()
{
    TEST_ASSERT_EQUAL((int)Id::Count, (int)count());
    for (size_t i = 0; i < count(); ++i) {
        TEST_ASSERT_EQUAL((int)i, (int)row(i).id);
        for (size_t j = i + 1; j < count(); ++j) TEST_ASSERT_TRUE(strcmp(row(i).key, row(j).key) != 0);
    }
}

void test_ecus_and_switches()
{
    TEST_ASSERT_EQUAL_HEX32(0, row((size_t)Id::Broadcast).ecu);
    TEST_ASSERT_FALSE(row((size_t)Id::Broadcast).switchable);          // passive, always on
    TEST_ASSERT_EQUAL_HEX32(0x744, row((size_t)Id::Climate).ecu);
    TEST_ASSERT_TRUE(row((size_t)Id::Climate).interval);
    TEST_ASSERT_EQUAL_HEX32(0x745, row((size_t)Id::Indicators).ecu);
    TEST_ASSERT_EQUAL_HEX32(0x7E0, row((size_t)Id::EngineStop).ecu);
    TEST_ASSERT_EQUAL_HEX32(0x7E0, row((size_t)Id::EngineWatch).ecu);
    TEST_ASSERT_TRUE(row((size_t)Id::DdtWatch).switchable);
    // every row with an interval has a range (owner 2026-12-14: each block its own pace)
    TEST_ASSERT_TRUE(row((size_t)Id::Indicators).interval);
    TEST_ASSERT_TRUE(row((size_t)Id::EngineWatch).interval);
    TEST_ASSERT_FALSE(row((size_t)Id::EngineStop).interval);
    for (size_t i = 0; i < count(); ++i)
        if (row(i).interval) TEST_ASSERT_TRUE(row(i).ivMin >= 1 && row(i).ivMin < row(i).ivMax);
}

void test_signals_are_real_and_cabin_beside_setpoint()
{
    bool cabin = false, set = false;
    for (size_t i = 0; i < count(); ++i)
        for (uint8_t k = 0; k < row(i).nSigs; ++k) {
            const uint8_t s = row(i).sigs[k];
            TEST_ASSERT_TRUE(s < Vehicle::SIG_USER_0);
            TEST_ASSERT_TRUE(strlen(Vehicle::meta(s).name) > 0);
            if (i == (size_t)Id::Climate) { cabin |= s == Vehicle::SIG_CABIN_TEMP; set |= s == Vehicle::SIG_CLIM_SET; }
        }
    TEST_ASSERT_TRUE(cabin && set);                                    // both listed, each its own age
}

void test_find_by_key()
{
    Id id;
    TEST_ASSERT_TRUE(find("indicators", id));
    TEST_ASSERT_EQUAL((int)Id::Indicators, (int)id);
    TEST_ASSERT_FALSE(find("nope", id));
    TEST_ASSERT_FALSE(find(nullptr, id));
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_a_row_a_source_with_unique_ids);
    RUN_TEST(test_ecus_and_switches);
    RUN_TEST(test_signals_are_real_and_cabin_beside_setpoint);
    RUN_TEST(test_find_by_key);
    return UNITY_END();
}
