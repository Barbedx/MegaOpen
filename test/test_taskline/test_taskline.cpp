#include <unity.h>
#include "app/TaskLine.h"

using namespace App::TaskLine;

void setUp() {}
void tearDown() {}

// The car's boot 2155 windows: every task quiet, so no line.
static void test_a_quiet_window_says_nothing()
{
    TEST_ASSERT_FALSE(notable(4528, 2308, 1, true));     // loop
    TEST_ASSERT_FALSE(notable(2248, 48560, 60, false));  // logbus, its longest pass
    TEST_ASSERT_FALSE(notable(1432, 15292, 0, false));   // applink: 1.4 kB left, as it always is
    TEST_ASSERT_FALSE(notable(2668, 9978, 136, true));   // net_svc
}

static void test_a_task_near_a_limit_says_the_line()
{
    TEST_ASSERT_TRUE(notable(1200, 15292, 0, false));    // a stack near W [stk] low
    TEST_ASSERT_TRUE(notable(4000, 100000, 0, false));   // a 100 ms pass
    TEST_ASSERT_TRUE(notable(4000, 1000, 2000, true));   // a critical task 2 s late
    TEST_ASSERT_FALSE(notable(4000, 1000, 5000, false)); // a task that sleeps is not late
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_a_quiet_window_says_nothing);
    RUN_TEST(test_a_task_near_a_limit_says_the_line);
    return UNITY_END();
}
