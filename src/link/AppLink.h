#pragma once
#include <stddef.h>
#include <stdint.h>
#include "../Features.h"
#include "LinkSession.h"
#include "UsbPipe.h"

// The board's link to MegaOpen Companion (docs/design/usb-link.md): the frames
// over USB (UsbPipe), one session, served by one task, "applink". This is
// what the rest of the firmware asks: is an app there. Since 2.0 USB is the
// only way in (no Bluetooth, no WiFi in the main image) and the board has no
// internet of its own (the NET proxy is gone).
namespace AppLink
{
    enum class Via : uint8_t { None, Usb };
    const char* viaName(Via v);   // "none", "usb"

    struct Stats {
        Via                via = Via::None;     // what the app uses now
        Link::SessionStats usb;
        UsbPipe::BusStats  bus;
    };

#if FEATURE_APP_LINK
    // After the web server listens. `name` is the board's name, for HELLO.
    void begin(const char* name);

    bool alive();          // an app on the link
    Via  via();
    void stats(Stats& out);
#else
    inline void begin(const char*) {}
    inline bool alive() { return false; }
    inline Via  via() { return Via::None; }
    inline void stats(Stats& out) { out = Stats{}; }
#endif
}
