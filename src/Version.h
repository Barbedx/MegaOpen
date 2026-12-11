#pragma once
#include <stdint.h>

// The single firmware version string (not the NVS config schema number).
// Semver against the head unit: the major moves when the Raise/canbox protocol
// changes in a way a head unit would have to follow.
#define MEGAOPEN_VERSION "1.12.16"

// Wire field: Rav4Emitter's MSG_VERSION is exactly 16 bytes, space-padded.
// Written out literally so it cannot overrun the field.
#define MEGAOPEN_VERSION_WIRE "MegaOpen 1.12.16"
static_assert(sizeof(MEGAOPEN_VERSION_WIRE) == 17,
              "MSG_VERSION is a fixed 16-byte field plus its NUL");

// WHICH FLASH this is: "<git short hash>[-dirty]@<build time>", from
// tools/version.py as -D MEGAOPEN_BUILD. The version above is the same in every
// image, so it cannot tell two flashes apart in a log; this can.
//
// A function and not the macro itself: the define is handed to src/Version.cpp
// alone, because a define that changes every build would otherwise recompile
// every file and library every build. "unknown" when the script did not run.
// THE RELEASE TAG this image was built for ("v1.12.16-rc1"), from the release
// workflow's RELEASE_TAG through tools/version.py; "" for any other build. An rc
// carries its final's version, so only this tells rc1 from rc2 when the image
// was not installed from GitHub (GhOta, GhRelease::runningTag).
namespace MegaOpen
{
    const char* releaseTag();
    const char* buildId();
    // PlatformIO's env this image was built as ("t2can"): the GitHub update
    // fetches megaopen-<env>-<ver>.bin. Stamped the same way as buildId().
    const char* envName();
    // WHICH BOOT this is: the NVS boot counter, the N of the log's "[boot]
    // ... boots=N" and of the pushed log's folder boot-NNNNN. Set once by
    // main's logBootReason(); shown with the address on the panel, in the
    // page's footer and in /api/status, so a report can name the boot.
    uint32_t bootNo();
    void     setBootNo(uint32_t n);
}
