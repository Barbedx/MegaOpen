#pragma once
#include <stdint.h>

// The OTA trial's decision, apart from the flash (src/app/OtaTrial.h does the
// esp_ota_* calls). Portable: the host tests drive it with numbers.
//
// An OTA image boots PENDING_VERIFY. It is confirmed as soon as it has
// STARTED: setup() is done and every critical task has come round (the owner,
// 2026-12-12: a minute of "healthy" threw good images away; a crash later on
// is a bug to fix, not a reason to go back). Not started START_MS after boot
// (a hang in setup, a task that never runs): reverted. A crash or a reset
// before the confirmation reverts too, by the bootloader's rule. An image
// that is not on trial (USB-flashed, or already confirmed) gets no verdict.
class OtaVerdict {
public:
    static constexpr uint32_t START_MS = 15000;

    enum class Act : uint8_t { None, Confirm, Revert };

    // pendingVerify: the running image's OTA state is PENDING_VERIFY.
    void begin(bool pendingVerify) { _trial = pendingVerify; _done = false; }

    // Every pass, nowMs since boot; started: setup is done and every critical
    // task is running. At most one Confirm or Revert per boot.
    Act tick(uint32_t nowMs, bool started);

    bool onTrial() const { return _trial && !_done; }

private:
    bool _trial = false;
    bool _done = false;
};
