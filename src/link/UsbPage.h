#pragma once
// The page a PC's Chrome offers when the board is plugged in (the WebUSB
// landing page, #449): the car's LATEST.md in the owner's private logs
// repository when Companion has a GitHub token there, else the build's
// USB_WEBUSB_URL (the project's page). Companion sets it as the setting
// `usbPage` (src/cfg/SettingsRegistry.cpp); only an address goes, never the
// token. The core copies its URL once, when USB starts in app_main, so the
// descriptor is served by the link's wrap of the core's vendor request
// (UsbPipe.cpp __wrap_tud_vendor_control_xfer_cb, -Wl,--wrap in
// env:t2can); a new address is read by the host at the next enumeration
// (the link's start detaches once, a replug, a restart).
#include <cstddef>
#include <cstdint>

namespace UsbPage
{
    // The longest address: the descriptor holds 127 bytes after its 3.
    constexpr size_t MAX = 120;

    // "" (the build's page) or https://github.com/... in printable ASCII with
    // no space or quote, at most MAX. Pure.
    bool valid(const char* url);

    // The page from now on ("" or not valid: the build's). Any task.
    void set(const char* url);

    // The WebUSB URL descriptor of the page set (bLength, type 3, scheme 255
    // "as written", the address) into out; 0 when none is set (the core's
    // own answers). Any task.
    size_t descriptor(uint8_t* out, size_t cap);
}
