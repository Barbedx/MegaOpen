#pragma once
#include <stdint.h>

// The board while an image comes in (owner, 2026-12-12: "during an update
// everything else stops, the glass says it is updating, with the progress,
// then success or failure"). From the first byte of an upload (the page, the
// app over USB/BLE/WiFi: ElegantOTA) or of a GitHub download (GhOta) to its
// end: the car task stops reading the car bus and the climate read, the ui
// task stops its screens, animations and media and draws only the progress.
// After a success the board reboots; after a failure the error stays up for
// FAIL_SHOW_MS and everything resumes.
//
// Any task writes, any task reads: atomics only. No Arduino (host-tested,
// test_ota).
namespace App
{
    namespace OtaMode
    {
        enum class State : uint8_t { Idle = 0, Running, Ok, Failed };
        static constexpr uint32_t FAIL_SHOW_MS = 10000;
        // No progress this long while running: the upload broke off (a failure).
        static constexpr uint32_t STALL_MS = 30000;

        // `total` 0 = not known yet (ElegantOTA learns it with the first chunk).
        void progress(uint32_t done, uint32_t total, uint32_t nowMs);
        void end(bool ok, const char* why, uint32_t nowMs);
        // A failure shown long enough goes back to Idle; call it from a task that runs.
        void tick(uint32_t nowMs);

        State state();
        // Running, or ended well and rebooting, or a failure still shown:
        // everything else holds off.
        bool active();
        uint8_t percent();          // 0..100; 0 while the total is not known
        const char* why();          // the failure's short code; "" otherwise
        uint32_t seq();             // moves on every visible change
        const char* stateName(State s);
        void reset();               // tests
    }
}
