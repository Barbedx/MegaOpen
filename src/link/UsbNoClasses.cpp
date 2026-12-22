// TinyUSB's mass-storage and DFU classes, stubbed out. The prebuilt
// libarduino_tinyusb has both compiled in: usbd.c's driver table names them,
// so the linker takes msc_device.c and dfu_device.c with their 4 kB buffers
// each, 8 kB of internal RAM. This device has neither interface (the vendor
// link and CDC; the keyboard on t2can_usbhid): USB flashing goes through the
// ROM loader by the CDC line state, updates go through the recovery image.
// With the symbols usbd.c asks for defined here, the library's two objects are
// not linked; a new symbol asked of them is a duplicate-definition link error,
// not a silent change. A class with no interface claims none: open() answers 0.
#include <Arduino.h>

#if defined(ARDUINO_USB_MODE) && !ARDUINO_USB_MODE && !ARDUINO_USB_MSC_ON_BOOT && !ARDUINO_USB_DFU_ON_BOOT
#include "tusb.h"
#include "device/usbd_pvt.h"
#include "class/msc/msc_device.h"
#include "class/dfu/dfu_device.h"

extern "C" {
    void     mscd_init(void) {}
    void     mscd_reset(uint8_t) {}
    uint16_t mscd_open(uint8_t, tusb_desc_interface_t const*, uint16_t) { return 0; }
    bool     mscd_control_xfer_cb(uint8_t, uint8_t, tusb_control_request_t const*) { return false; }
    bool     mscd_xfer_cb(uint8_t, uint8_t, xfer_result_t, uint32_t) { return false; }

    void     dfu_moded_init(void) {}
    void     dfu_moded_reset(uint8_t) {}
    uint16_t dfu_moded_open(uint8_t, tusb_desc_interface_t const*, uint16_t) { return 0; }
    bool     dfu_moded_control_xfer_cb(uint8_t, uint8_t, tusb_control_request_t const*) { return false; }
}
#endif
