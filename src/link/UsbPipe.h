#pragma once
#include <stdint.h>
#include "../Features.h"

// The USB link's transport (docs/design/usb-link.md): a TinyUSB vendor
// interface on the S3's own USB, read and written by the applink task.
namespace UsbPipe
{
    constexpr uint32_t BUS_IDLE_MS = 2000; // no SOF this long: no host drives the bus

    // What the host did to the bus, whatever TinyUSB reports. A dead cable or
    // port leaves sof/addressed off; a host that refused the configuration
    // leaves `addressed` on.
    struct BusStats {
        bool     mounted = false;     // a host configured the device
        bool     sof = false;         // an SOF in the last BUS_IDLE_MS
        bool     addressed = false;   // the host read our descriptors
        bool     suspended = false;
        uint32_t sofAgoMs = 0;        // UINT32_MAX: never
        uint32_t busUps = 0;          // the bus went from idle to SOFs
        uint32_t mounts = 0, unmounts = 0, suspends = 0, resumes = 0;
        uint32_t fifoFixes = 0;       // configurations whose IN FIFO registers were set right (UsbPipe.cpp)
        uint32_t clears = 0;          // ClearFeature(ENDPOINT_HALT) on the link: the host cleared a halted pipe
    };
}

#if FEATURE_USB_LINK
#include "LinkSession.h"
namespace UsbPipe
{
    // The pipe (applink's), after `wake` is known: TinyUSB's rx callback calls it.
    Link::Pipe& begin(void (*wake)());
    // applink, every pass: the bus watch and its log lines.
    void watch(uint32_t now);
    // OUT packets TinyUSB has taken for the link (its rx callback), since boot.
    uint32_t rxPackets();
    void bus(BusStats& out);
    // The link's endpoint number (OUT; IN is 0x80 | it), and a host's
    // ClearFeature(ENDPOINT_HALT) on it counted (UsbPipe.cpp, the usbd task).
    uint8_t epOut();
    void countClear();
    // Off the bus for a moment and back (tud_disconnect, DETACH_MS,
    // tud_connect): the host sees an unplug and a new device.
    void reattach();
}
#endif
