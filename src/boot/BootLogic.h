#pragma once
#include <stdint.h>

// The 2.0 boot decisions, apart from the chip (docs/design/megaopen-2.0.md
// §14, decisions 1-3). Pure: the host tests drive them with numbers
// (test/test_boot). The edges: src/boot/CrashGuard.* (main image) and
// src/recovery/ (the recovery image) read the reset reason, keep the records
// and call esp_ota_*.
//
// Two images: `main` in ota_0 and `recovery` in factory. Main counts crash
// resets in RTC no-init RAM (no flash write); at CRASH_LIMIT it writes the
// recovery mark (NVS "boot"/"why" = Crashes), points otadata at factory and
// restarts. "Recovery mode" (the panel menu, MO REBOOT 1) does the same with
// Manual. The recovery image reads the mark at start (onRecoveryStart).
namespace Boot
{
    // How the previous run ended, sorted from esp_reset_reason().
    enum class Reset : uint8_t {
        PowerOn,    // power-up, the RST pin, unknown: RTC RAM is not to be trusted
        BrownOut,   // the supply dipped (engine cranking): never a crash
        Crash,      // panic, task WDT, interrupt WDT (other WDTs too)
        Soft,       // esp_restart(): a deliberate restart (recovery's start-main, an update, a setting)
        Other,      // deep sleep, USB/JTAG resets, the rest
    };

    // ---- quick power cycles: recovery with no app and no knob (decision 3) ---
    // Owner, 2026-12-15 (form #379): QUICK_LIMIT power-ons of the main image
    // in a row, each ending before QUICK_MS up, start the recovery image (its
    // WiFi AP) as "Recovery mode" does (Why::Manual: the next power-on is main
    // again). Only a power-on counts: a brown-out (cranking), a crash (the
    // crash counter's) or a soft restart neither counts nor clears. The count
    // lives in NVS ("boot"/"quick"): RTC RAM is gone after a power cut.
    static constexpr uint8_t  QUICK_LIMIT = 3;
    static constexpr uint32_t QUICK_MS    = 10000;

    struct QuickVerdict {
        uint8_t store = 0;       // the count to keep
        bool    write = false;   // store differs from what NVS holds
        bool    recovery = false;
    };

    inline QuickVerdict onPowerUp(uint8_t stored, Reset r)
    {
        QuickVerdict v;
        v.store = stored;
        if (r != Reset::PowerOn) return v;
        const uint8_t n = (uint8_t)((stored < QUICK_LIMIT ? stored : QUICK_LIMIT - 1) + 1);
        v.write = true;
        v.recovery = n >= QUICK_LIMIT;
        v.store = v.recovery ? 0 : n;   // cleared before it leaves: the next power-on starts at 0
        return v;
    }

    // Up QUICK_MS: this run was not a quick one; a count left is cleared.
    inline bool quickClear(uint8_t stored, uint32_t upMs) { return stored && upMs >= QUICK_MS; }

    // ---- the main image's crash counter (decision 2) -----------------------
    static constexpr uint32_t CRASH_MAGIC = 0x4D4F4352;   // "MOCR"
    static constexpr uint32_t STABLE_MS   = 60000;
    static constexpr uint8_t  CRASH_LIMIT = 3;

    struct CrashMem {
        uint32_t magic;
        uint32_t image;   // the image the count belongs to (its ELF sha's first word)
        uint8_t  armed;   // 1 from a boot's start until it has run STABLE_MS
        uint8_t  count;   // crash resets in a row, each before STABLE_MS
        uint8_t  pad[2];
        uint32_t check;
    };

    inline uint32_t checkOf(const CrashMem& m)
    {
        return (m.magic ^ (m.image * 2654435761u) ^ ((uint32_t)m.armed << 8) ^ (uint32_t)m.count) ^ 0x5A5AA5A5u;
    }
    inline void seal(CrashMem& m) { m.check = checkOf(m); }
    inline bool valid(const CrashMem& m) { return m.magic == CRASH_MAGIC && m.check == checkOf(m); }

    enum class Act : uint8_t { Run, Recovery };

    struct CrashVerdict {
        Act     act = Act::Run;
        uint8_t count = 0;   // the count this boot starts with (0..CRASH_LIMIT)
    };

    // The first thing the main image does. Counts a crash reset that came
    // before STABLE_MS of the previous run (`armed`); a crash after it does
    // not count. Power-on and brown-out neither count nor clear (cranking
    // must never send the board to recovery); a soft restart clears (it is
    // ours: start-main, a new image). Another image than the record's starts
    // at 0. Leaves the record armed for this run.
    inline CrashVerdict onMainBoot(CrashMem& m, Reset r, uint32_t image)
    {
        if (!valid(m)) {
            m = CrashMem{};
            m.magic = CRASH_MAGIC;
            m.image = image;
        }
        if (m.image != image) {   // the previous run's crash was another image's
            m.image = image;
            m.count = 0;
            r = Reset::Other;
        }
        switch (r) {
            case Reset::Crash:
                if (m.armed) { if (m.count < CRASH_LIMIT) ++m.count; }
                else m.count = 0;   // after a minute up: not a boot loop
                break;
            case Reset::Soft:
                m.count = 0;
                break;
            default:
                break;
        }
        m.armed = 1;
        CrashVerdict v;
        v.count = m.count;
        v.act = m.count >= CRASH_LIMIT ? Act::Recovery : Act::Run;
        seal(m);
        return v;
    }

    // STABLE_MS up: a crash from now on is not a boot loop.
    inline void onStable(CrashMem& m)
    {
        if (!valid(m)) return;
        m.armed = 0;
        m.count = 0;
        seal(m);
    }

    // Leaving for recovery (either way): the restart is ours, not a crash.
    inline void onLeave(CrashMem& m)
    {
        if (!valid(m)) return;
        m.armed = 0;
        seal(m);
    }

    // ---- why recovery runs (decision 3) ------------------------------------
    // Kept in NVS ("boot"/"why", one byte), written by the main image just
    // before it restarts into recovery; the recovery image reads it and
    // clears it when it hands back to main. None: recovery runs with no mark
    // (the bootloader fell back to factory: ota_0 holds no valid image, or
    // otadata was blank after a USB flash); it stays, like Crashes.
    enum class Why : uint8_t { None = 0, Manual = 1, Crashes = 2 };

    inline Why whyOf(uint8_t stored)
    {
        return stored == (uint8_t)Why::Manual ? Why::Manual
             : stored == (uint8_t)Why::Crashes ? Why::Crashes : Why::None;
    }

    // ---- the main image's start: both counters, one decision ----------------
    // CrashGuard::begin() runs exactly this (the edge only reads and writes):
    // the crash counter first (RTC); a crash loop leaves for recovery
    // (Crashes) and the quick count is left as it is; else the quick power-on
    // count (NVS), whose third leaves as "Recovery mode" (Manual).
    struct BootPlan {
        CrashVerdict crash;
        QuickVerdict quick;
        bool readQuick = false;   // the quick count was evaluated (NVS read)
        bool leave = false;
        Why  why = Why::None;     // the mark when leaving
    };

    inline BootPlan planBoot(CrashMem& m, Reset r, uint32_t image, uint8_t quickStored)
    {
        BootPlan p;
        p.crash = onMainBoot(m, r, image);
        if (p.crash.act == Act::Recovery) {
            p.leave = true;
            p.why = Why::Crashes;
            return p;
        }
        p.readQuick = true;
        p.quick = onPowerUp(quickStored, r);
        if (p.quick.recovery) {
            p.leave = true;
            p.why = Why::Manual;
        }
        return p;
    }

    // HELLO_ACK's `why` (docs/design/mo-protocol-2.0.md §3) has two words;
    // None stays like Crashes and is said as it.
    inline const char* whyName(Why w) { return w == Why::Manual ? "manual" : "crashes"; }

    struct RecoveryStart {
        bool toMain = false;   // clear the mark, point otadata at ota_0, restart
        Why  why = Why::None;
    };

    // The recovery image's first decision. Entered by hand: the next power-on
    // (or brown-out, or the RST pin) goes back to main, if main is there. A
    // soft restart in recovery (MO REBOOT 0) stays, and keeps the why. After
    // crashes, or with no mark: stays until a new image or "start main".
    inline RecoveryStart onRecoveryStart(Why stored, Reset r, bool mainValid)
    {
        RecoveryStart s;
        s.why = stored;
        s.toMain = stored == Why::Manual && mainValid &&
                   (r == Reset::PowerOn || r == Reset::BrownOut);
        return s;
    }

    // HELLO_ACK's `reset` word (mo-protocol-2.0.md §3), from the IDF's
    // esp_reset_reason_t numbers (ESP_RST_*), kept here so both images say
    // the same.
    inline const char* resetName(int espReason)
    {
        switch (espReason) {
            case 1:  return "poweron";    // ESP_RST_POWERON
            case 2:  return "ext";        // ESP_RST_EXT
            case 3:  return "sw";         // ESP_RST_SW
            case 4:  return "panic";      // ESP_RST_PANIC
            case 5:  return "int_wdt";    // ESP_RST_INT_WDT
            case 6:  return "task_wdt";   // ESP_RST_TASK_WDT
            case 7:  return "wdt";        // ESP_RST_WDT
            case 8:  return "deepsleep";  // ESP_RST_DEEPSLEEP
            case 9:  return "brownout";   // ESP_RST_BROWNOUT
            default: return "other";      // ESP_RST_UNKNOWN, ESP_RST_SDIO, USB, JTAG...
        }
    }

    inline Reset sortReset(int espReason)
    {
        switch (espReason) {
            case 4: case 5: case 6: case 7: return Reset::Crash;
            case 3:                         return Reset::Soft;
            case 9:                         return Reset::BrownOut;
            case 0: case 1: case 2:         return Reset::PowerOn;
            default:                        return Reset::Other;
        }
    }
}
