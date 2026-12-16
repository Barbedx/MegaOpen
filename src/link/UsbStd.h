#pragma once
#include <stdint.h>

// Which control requests the link's wrap of tud_vendor_control_xfer_cb takes
// for itself (src/link/UsbPipe.cpp). Pure: the request's raw fields
// (USB 2.0 §9.3), test/test_link.
namespace UsbStd
{
    // bmRequestType: standard (type 0), to an endpoint (recipient 2).
    inline bool endpointStd(uint8_t bmRequestType)
    {
        return ((bmRequestType >> 5) & 3) == 0 && (bmRequestType & 0x1F) == 2;
    }

    // ClearFeature(ENDPOINT_HALT) to endpoint `ep` (either direction) of the
    // link, whose number is epNum (never 0: EP0 is not ours).
    inline bool clearHalt(uint8_t bmRequestType, uint8_t bRequest, uint16_t wValue, uint16_t wIndex, uint8_t epNum)
    {
        return endpointStd(bmRequestType) && bRequest == 1 /* CLEAR_FEATURE */ && wValue == 0 /* ENDPOINT_HALT */ &&
               epNum != 0 && (wIndex & 0x7F) == epNum && (wIndex & 0xFF00) == 0;
    }
}
