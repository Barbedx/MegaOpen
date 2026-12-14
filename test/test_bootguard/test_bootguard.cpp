#include <unity.h>
#include <string.h>
#include "app/BootGuardLogic.h"

// The boot-loop guard's decision (src/app/BootGuardLogic.h): the RTC record
// across boots, driven with the reset reasons a board sees.

namespace G = BootGuard;
using R = G::Reset;
using S = G::Start;

static constexpr uint32_t SLOT_A = 0x10000, SLOT_B = 0x310000;

void setUp() {}
void tearDown() {}

static bool yes() { return true; }
static bool no() { return false; }

// RTC no-init RAM after a power-up: anything.
static G::Mem garbage()
{
    G::Mem m;
    memset(&m, 0xA7, sizeof(m));
    return m;
}

static G::Verdict boot(G::Mem& m, R r, uint32_t slot = SLOT_A, bool other = true, bool key = false)
{
    return other ? G::onBoot(m, r, slot, key, yes) : G::onBoot(m, r, slot, key, no);
}

void test_a_power_up_starts_clean_from_garbage()
{
    G::Mem m = garbage();
    const G::Verdict v = boot(m, R::PowerOn);
    TEST_ASSERT_TRUE(v.start == S::Normal);
    TEST_ASSERT_EQUAL_UINT8(0, v.fast);
    TEST_ASSERT_FALSE(v.rolledBack);
    TEST_ASSERT_TRUE(G::valid(m));
    TEST_ASSERT_EQUAL_UINT8(1, m.armed);
}

void test_garbage_after_a_crash_is_not_trusted()
{
    G::Mem m = garbage();   // e.g. the first boot of an image that moved the RTC layout
    const G::Verdict v = boot(m, R::Crash);
    TEST_ASSERT_TRUE(v.start == S::Normal);
    TEST_ASSERT_EQUAL_UINT8(0, v.fast);
}

// 1.23.5 in the car: a task watchdog 5-9 s after every boot.
void test_three_fast_crashes_go_back_to_the_other_slot()
{
    G::Mem m = garbage();
    TEST_ASSERT_TRUE(boot(m, R::PowerOn).start == S::Normal);
    G::Verdict v = boot(m, R::Crash);
    TEST_ASSERT_TRUE(v.start == S::Normal);
    TEST_ASSERT_EQUAL_UINT8(1, v.fast);
    v = boot(m, R::Crash);
    TEST_ASSERT_TRUE(v.start == S::Normal);
    TEST_ASSERT_EQUAL_UINT8(2, v.fast);
    v = boot(m, R::Crash);
    TEST_ASSERT_TRUE(v.start == S::Rollback);
    TEST_ASSERT_EQUAL_UINT8(3, v.fast);
    // The other image boots after our restart: it says so, once, with its own count.
    v = boot(m, R::Other, SLOT_B);
    TEST_ASSERT_TRUE(v.start == S::Normal);
    TEST_ASSERT_TRUE(v.rolledBack);
    TEST_ASSERT_EQUAL_UINT32(SLOT_A, v.fromSlot);
    TEST_ASSERT_EQUAL_UINT8(0, v.fast);
    v = boot(m, R::Other, SLOT_B);
    TEST_ASSERT_FALSE(v.rolledBack);
}

void test_a_stable_minute_clears_the_count()
{
    G::Mem m = garbage();
    boot(m, R::PowerOn);
    boot(m, R::Crash);
    boot(m, R::Crash);            // two fast crashes
    G::onStable(m);               // this boot reached a minute
    G::Verdict v = boot(m, R::Crash);   // a crash after the minute: not fast
    TEST_ASSERT_EQUAL_UINT8(0, v.fast);
    TEST_ASSERT_TRUE(v.start == S::Normal);
    v = boot(m, R::Crash);
    TEST_ASSERT_EQUAL_UINT8(1, v.fast);
}

void test_our_own_restarts_and_brownouts_are_not_crashes()
{
    G::Mem m = garbage();
    boot(m, R::PowerOn);
    boot(m, R::Crash);
    boot(m, R::Crash);
    // An update's reboot, a setting's restart, a brown-out while cranking:
    // the run of crashes is broken.
    G::Verdict v = boot(m, R::Other);
    TEST_ASSERT_EQUAL_UINT8(0, v.fast);
    v = boot(m, R::Crash);
    TEST_ASSERT_EQUAL_UINT8(1, v.fast);
    TEST_ASSERT_TRUE(v.start == S::Normal);
}

void test_a_new_image_starts_its_own_count()
{
    G::Mem m = garbage();
    boot(m, R::PowerOn, SLOT_A);
    boot(m, R::Crash, SLOT_A);
    boot(m, R::Crash, SLOT_A);
    // An OTA wrote slot B and rebooted into it; it crashes at once.
    G::Verdict v = boot(m, R::Crash, SLOT_B);
    TEST_ASSERT_EQUAL_UINT8(0, v.fast);
    TEST_ASSERT_TRUE(v.start == S::Normal);
}

void test_no_other_slot_means_safe_mode()
{
    G::Mem m = garbage();
    boot(m, R::PowerOn, SLOT_A, false);
    boot(m, R::Crash, SLOT_A, false);
    boot(m, R::Crash, SLOT_A, false);
    G::Verdict v = boot(m, R::Crash, SLOT_A, false);
    TEST_ASSERT_TRUE(v.start == S::Safe);
    TEST_ASSERT_TRUE(v.safe == G::Safe::Loop);
    // Safe mode lasts a boot; a restart is a normal boot with a fresh count.
    v = boot(m, R::Other, SLOT_A, false);
    TEST_ASSERT_TRUE(v.start == S::Normal);
    TEST_ASSERT_EQUAL_UINT8(0, v.fast);
}

// Both images loop: B was rolled back to, and crashes three times too; A is
// marked invalid by then, so there is nowhere to go.
void test_both_images_looping_ends_in_safe_mode()
{
    G::Mem m = garbage();
    boot(m, R::PowerOn, SLOT_A);
    boot(m, R::Crash, SLOT_A);
    boot(m, R::Crash, SLOT_A);
    TEST_ASSERT_TRUE(boot(m, R::Crash, SLOT_A).start == S::Rollback);
    boot(m, R::Other, SLOT_B, false);
    boot(m, R::Crash, SLOT_B, false);
    boot(m, R::Crash, SLOT_B, false);
    const G::Verdict v = boot(m, R::Crash, SLOT_B, false);
    TEST_ASSERT_TRUE(v.start == S::Safe);
}

// A rollback that did not happen (BootGuard.cpp falls through to safe mode):
// the fourth fast crash is safe mode even if the other slot looks fine.
void test_the_fourth_fast_crash_is_safe_mode()
{
    G::Mem m = garbage();
    boot(m, R::PowerOn);
    boot(m, R::Crash);
    boot(m, R::Crash);
    TEST_ASSERT_TRUE(boot(m, R::Crash).start == S::Rollback);
    m.rolledBack = 0;   // the rollback call returned
    G::seal(m);
    const G::Verdict v = boot(m, R::Crash);
    TEST_ASSERT_TRUE(v.start == S::Safe);
    TEST_ASSERT_TRUE(v.safe == G::Safe::Loop);
}

void test_reboot_safe_asks_for_one_safe_boot()
{
    G::Mem m = garbage();
    boot(m, R::PowerOn);
    G::requestSafe(m);
    G::Verdict v = boot(m, R::Other);
    TEST_ASSERT_TRUE(v.start == S::Safe);
    TEST_ASSERT_TRUE(v.safe == G::Safe::Asked);
    TEST_ASSERT_EQUAL_UINT8(0, v.fast);
    // Taken as it was read: a crash or any restart in safe mode is a normal boot next.
    v = boot(m, R::Crash);
    TEST_ASSERT_TRUE(v.start == S::Normal);
}

void test_the_request_survives_only_what_rtc_memory_survives()
{
    G::Mem m = garbage();
    boot(m, R::PowerOn);
    G::requestSafe(m);
    const G::Verdict v = boot(m, R::PowerOn);   // the key turned off and on meanwhile
    TEST_ASSERT_TRUE(v.start == S::Normal);
}

void test_the_knob_at_power_up_is_safe_mode_for_one_boot()
{
    G::Mem m = garbage();
    G::Verdict v = boot(m, R::PowerOn, SLOT_A, true, true);
    TEST_ASSERT_TRUE(v.start == S::Safe);
    TEST_ASSERT_TRUE(v.safe == G::Safe::Key);
    v = boot(m, R::Other);   // restarted with the knob let go
    TEST_ASSERT_TRUE(v.start == S::Normal);
}

void test_the_knob_wins_over_a_boot_loop()
{
    G::Mem m = garbage();
    boot(m, R::PowerOn);
    boot(m, R::Crash);
    boot(m, R::Crash);   // the next fast crash would roll back
    const G::Verdict v = boot(m, R::Crash, SLOT_A, true, true);
    TEST_ASSERT_TRUE(v.start == S::Safe);
    TEST_ASSERT_TRUE(v.safe == G::Safe::Key);
    TEST_ASSERT_EQUAL_UINT8(1, boot(m, R::Crash).fast);   // safe mode started a fresh count
}

void test_the_knob_is_held_only_when_every_sample_is_low()
{
    const bool all[G::KEY_SAMPLES] = {true, true, true, true};
    const bool bounce[G::KEY_SAMPLES] = {true, false, true, true};
    TEST_ASSERT_TRUE(G::keyHeld(all, G::KEY_SAMPLES));
    TEST_ASSERT_FALSE(G::keyHeld(bounce, G::KEY_SAMPLES));
    TEST_ASSERT_FALSE(G::keyHeld(all, G::KEY_SAMPLES - 1));   // the input did not read every time
    TEST_ASSERT_FALSE(G::keyHeld(all, 0));
    TEST_ASSERT_TRUE(G::KEY_SAMPLES * G::KEY_GAP_MS <= 100);  // inside the first 100 ms
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_a_power_up_starts_clean_from_garbage);
    RUN_TEST(test_garbage_after_a_crash_is_not_trusted);
    RUN_TEST(test_three_fast_crashes_go_back_to_the_other_slot);
    RUN_TEST(test_a_stable_minute_clears_the_count);
    RUN_TEST(test_our_own_restarts_and_brownouts_are_not_crashes);
    RUN_TEST(test_a_new_image_starts_its_own_count);
    RUN_TEST(test_no_other_slot_means_safe_mode);
    RUN_TEST(test_both_images_looping_ends_in_safe_mode);
    RUN_TEST(test_the_fourth_fast_crash_is_safe_mode);
    RUN_TEST(test_reboot_safe_asks_for_one_safe_boot);
    RUN_TEST(test_the_request_survives_only_what_rtc_memory_survives);
    RUN_TEST(test_the_knob_at_power_up_is_safe_mode_for_one_boot);
    RUN_TEST(test_the_knob_wins_over_a_boot_loop);
    RUN_TEST(test_the_knob_is_held_only_when_every_sample_is_low);
    return UNITY_END();
}
