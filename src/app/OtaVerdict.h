#pragma once
#include <stdint.h>

// The OTA trial's decision, apart from the flash (src/app/OtaTrial.h does the
// esp_ota_* calls). Portable: the host tests drive it with numbers.
//
// An OTA image boots PENDING_VERIFY. It is confirmed once it has run
// CONFIRM_MS with every critical task coming round (the owner, 2026-12-14,
// the boot-loop guard, docs/design/megaopen-2.0.md §3: 1.23.5 confirmed in
// seconds, then a watchdog reset it every 5-9 s and nothing went back). Only
// "started" counts, never a health figure (2026-12-12: a minute of "healthy"
// threw good images away). Not started START_MS after boot (a hang in setup,
// a task that never runs): reverted. A crash or a reset before the
// confirmation reverts too, by the bootloader's rule. Started, but a task
// late at CONFIRM_MS: confirmed at the first pass where all run again. An
// image that is not on trial (USB-flashed, or already confirmed) gets no
// verdict.
class OtaVerdict {
public:
    static constexpr uint32_t START_MS = 15000;
    static constexpr uint32_t CONFIRM_MS = 60000;

    enum class Act : uint8_t { None, Confirm, Revert };

    // pendingVerify: the running image's OTA state is PENDING_VERIFY.
    void begin(bool pendingVerify) { _trial = pendingVerify; _done = false; _started = false; }

    // Every pass, nowMs since boot; started: setup is done and every critical
    // task is running. At most one Confirm or Revert per boot.
    Act tick(uint32_t nowMs, bool started);

    bool onTrial() const { return _trial && !_done; }

private:
    bool _trial = false;
    bool _done = false;
    bool _started = false;   // every critical task has come round at least once
};
