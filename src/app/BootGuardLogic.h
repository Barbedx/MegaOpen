#pragma once
#include <stdint.h>

// The boot-loop guard's decision, apart from the chip (src/app/BootGuard.h
// keeps the record in RTC memory and does the esp_ota_* calls). Portable: the
// host tests drive it with numbers (test_bootguard).
//
// docs/design/megaopen-2.0.md §3, variant A, step 0. The record lives in RTC
// no-init RAM: it survives a crash, a watchdog and a software restart, and is
// garbage after a power-up (the magic and the check say so; then it starts
// clean). One boot is "fast" when it ended in a crash (a panic or a watchdog)
// before it had run STABLE_MS. At FAST_ROLLBACK fast crashes in a row on one
// slot the board goes back to the other slot, when that holds an image the
// bootloader will run; when it does not, or at the one after, safe mode.
// Safe mode on request is one boot only: the right knob's button held at
// power-up (read by BootGuard::begin, keyHeld() below), or `reboot safe` from
// a running image (requestSafe, kept in RTC memory over the restart). Either
// is taken as it is read, so any reset after it is a normal boot.
namespace BootGuard
{
    static constexpr uint32_t MAGIC         = 0x4D4F4247;   // "MOBG"
    static constexpr uint32_t STABLE_MS     = 60000;
    static constexpr uint8_t  FAST_ROLLBACK = 3;
    static constexpr uint8_t  FAST_SAFE     = 4;

    // How the previous boot ended (esp_reset_reason(), sorted by BootGuard.cpp).
    enum class Reset : uint8_t {
        PowerOn,    // power-up or the RST pin: the RTC record is not to be trusted
        Crash,      // a panic or a watchdog
        Other,      // our own restart (an update, a setting, a rollback), a brown-out, deep sleep
    };

    // Why this boot is in safe mode.
    enum class Safe : uint8_t { No = 0, Key, Asked, Loop };

    enum class Start : uint8_t {
        Normal,
        Rollback,   // mark this slot invalid and boot the other one
        Safe,
    };

    struct Mem {
        uint32_t magic;
        uint32_t slot;        // the running slot's flash address, last boot
        uint8_t  armed;       // 1 from the start of a boot until it has run STABLE_MS
        uint8_t  fast;        // fast crashes in a row on `slot`
        uint8_t  safeReq;     // `reboot safe`: the next boot is in safe mode
        uint8_t  rolledBack;  // the guard left `fromSlot` for the other one, said once
        uint32_t fromSlot;
        uint32_t check;
    };

    inline uint32_t checkOf(const Mem& m)
    {
        return m.magic ^ m.slot ^ ((uint32_t)m.armed << 24) ^ ((uint32_t)m.fast << 16) ^
               ((uint32_t)m.safeReq << 8) ^ (uint32_t)m.rolledBack ^ (m.fromSlot * 2654435761u) ^ 0xA5A5A5A5u;
    }
    inline void seal(Mem& m) { m.check = checkOf(m); }
    inline bool valid(const Mem& m) { return m.magic == MAGIC && m.check == checkOf(m); }

    struct Verdict {
        Start start = Start::Normal;
        Safe  safe = Safe::No;
        uint8_t fast = 0;            // the count this boot starts with
        bool  rolledBack = false;    // the previous boot was the guard leaving fromSlot
        uint32_t fromSlot = 0;
    };

    // The first thing a boot does. `key`: the right knob's button is held
    // (keyHeld()). `rollbackPossible`: the other slot holds an image the
    // bootloader will run (asked only when it matters, so a callback). Leaves
    // the record armed for this boot.
    template <typename RollbackPossible>
    Verdict onBoot(Mem& m, Reset r, uint32_t slot, bool key, RollbackPossible rollbackPossible)
    {
        if (r == Reset::PowerOn || !valid(m)) {
            m = Mem{};
            m.magic = MAGIC;
            m.slot = slot;
        }
        Verdict v;
        if (m.rolledBack) {
            v.rolledBack = true;
            v.fromSlot = m.fromSlot;
            m.rolledBack = 0;
        }
        if (m.slot != slot) {   // another image now (an update, a rollback): its own count
            m.slot = slot;
            m.fast = 0;
        } else if (r == Reset::Crash && m.armed) {
            if (m.fast < 255) ++m.fast;
        } else {
            m.fast = 0;
        }
        m.armed = 1;
        v.fast = m.fast;
        if (key || m.safeReq) {
            v.start = Start::Safe;
            v.safe = key ? Safe::Key : Safe::Asked;
            m.safeReq = 0;
        } else if (m.fast >= FAST_SAFE) {
            v.start = Start::Safe;
            v.safe = Safe::Loop;
        } else if (m.fast >= FAST_ROLLBACK) {
            if (rollbackPossible()) {
                v.start = Start::Rollback;
                m.rolledBack = 1;
                m.fromSlot = slot;
            } else {
                v.start = Start::Safe;
                v.safe = Safe::Loop;
            }
        }
        // Safe mode starts a fresh count: a crash in it is one, not the fifth.
        if (v.start == Start::Safe) m.fast = 0;
        seal(m);
        return v;
    }

    // The boot has run STABLE_MS with its tasks alive: a crash from now on
    // is not a boot loop.
    inline void onStable(Mem& m)
    {
        if (!valid(m)) return;
        m.armed = 0;
        m.fast = 0;
        seal(m);
    }

    // `reboot safe`: the next boot in safe mode.
    inline void requestSafe(Mem& m)
    {
        if (!valid(m)) { m = Mem{}; m.magic = MAGIC; }
        m.safeReq = 1;
        m.armed = 0;   // our own restart, not a crash
        seal(m);
    }

    // The right knob's button at power-up: KEY_SAMPLES reads of its input,
    // KEY_GAP_MS apart (~60 ms in all, inside the first 100 ms). Held = low in
    // every one, so a bounce or a floating line is not a request. `n` <
    // KEY_SAMPLES (the input did not read) is not held.
    static constexpr uint8_t  KEY_SAMPLES = 4;
    static constexpr uint32_t KEY_GAP_MS  = 20;
    inline bool keyHeld(const bool* low, uint8_t n)
    {
        if (n < KEY_SAMPLES) return false;
        for (uint8_t i = 0; i < n; ++i)
            if (!low[i]) return false;
        return true;
    }

    inline const char* safeName(Safe s)
    {
        switch (s) {
            case Safe::Key:   return "knob";
            case Safe::Asked: return "asked";
            case Safe::Loop:  return "boot_loop";
            default:          return "";
        }
    }
}
