#pragma once

// Compile-time feature switches (flash is the scarce resource).
// Override from platformio.ini build_flags, e.g. -D FEATURE_KNOBS=1.
//
// The TWAI controller serves the panel when FEATURE_DISPLAY_CAN is on, else the
// car, listen-only (src/bus/TwaiVehicleSource.h).

#ifndef FEATURE_DISPLAY_CAN
#define FEATURE_DISPLAY_CAN 1     // OEM display over multimedia CAN: keys in, text out
#endif

#ifndef FEATURE_MATRIX
#define FEATURE_MATRIX 1          // 3x3 keypad on the display connector (6 GPIO)
#endif

#ifndef FEATURE_CANBOX_UART
#define FEATURE_CANBOX_UART 1     // Raise canbox to the Android head unit
#endif

#ifndef FEATURE_VEHICLE_CAN
#define FEATURE_VEHICLE_CAN 1     // vehicle bus sniffer + decode -> canbox telemetry
#endif

#ifndef FEATURE_RESISTIVE_KEYS
#define FEATURE_RESISTIVE_KEYS 0  // KEY1/KEY2 analog output (needs the I2C pot)
#endif

// Front-panel knobs (encoders, pot) and their addressable LEDs. Off by default
// (src/board/BoardProfile.h).
#ifndef FEATURE_KNOBS
#define FEATURE_KNOBS 0
#endif

// A second CAN controller on SPI (MCP2518FD), listen-only on the car's bus: the
// T-2CAN's CAN A.
#ifndef FEATURE_CAN2
#define FEATURE_CAN2 0
#endif
// MegaOpen 2.0's recovery split (docs/design/megaopen-2.0.md §14, decisions
// 1-3): the partition table has a recovery image in `factory` (env:recovery,
// src/recovery/) and one main slot. The main image counts fast crash resets
// and starts recovery at the third (src/boot/CrashGuard.h); "Recovery mode"
// restarts into it by hand. The main image never writes a flash image: no
// ElegantOTA, no GitHub update in it.
#ifndef FEATURE_RECOVERY
#define FEATURE_RECOVERY 0
#endif

// CAN A's transmit (src/app/CarDiag.h): the app's diagnostic requests through
// the firewall (src/diag/ObdGate.h) and the engine stop-frame (src/diag/EngStop.h).
#ifndef FEATURE_DIAG
#define FEATURE_DIAG 0
#endif
#if FEATURE_DIAG && !FEATURE_CAN2
#error "FEATURE_DIAG needs FEATURE_CAN2 (the car bus it reads on)"
#endif

// Media keys to the head unit as a wired USB keyboard (S3 native USB only; needs
// ARDUINO_USB_MODE=0, i.e. TinyUSB). src/sinks/UsbKeySink.*.
#ifndef FEATURE_USB_HID
#define FEATURE_USB_HID 0
#endif
// MODE=1 is the fixed USB-Serial-JTAG block: it cannot be a keyboard, and
// USB.begin() there takes the PHY from the console. Both lines change together
// (platformio.ini, env:t2can_usbhid).
#if FEATURE_USB_HID && (!defined(ARDUINO_USB_MODE) || ARDUINO_USB_MODE != 0)
#error "FEATURE_USB_HID needs ARDUINO_USB_MODE=0 (TinyUSB); see env:t2can_usbhid"
#endif

// The USB link to the head unit's app (src/link/UsbLink.h): a TinyUSB vendor
// interface, so ARDUINO_USB_MODE=0 like the keyboard.
#ifndef FEATURE_USB_LINK
#define FEATURE_USB_LINK 0
#endif
#if FEATURE_USB_LINK && (!defined(ARDUINO_USB_MODE) || ARDUINO_USB_MODE != 0)
#error "FEATURE_USB_LINK needs ARDUINO_USB_MODE=0 (TinyUSB)"
#endif

// The app link is the USB one (no Bluetooth since 2.0, docs/design/megaopen-2.0.md §14).
#define FEATURE_APP_LINK FEATURE_USB_LINK

// The PSRAM rings (CAN 4 MB, log 512 kB), the live CAN stream and the last
// words in RTC RAM, pulled by the app over the link (src/app/Rings.h,
// megaopen-2.0.md §13). Needs PSRAM and the link.
#ifndef FEATURE_RINGS
#if FEATURE_APP_LINK && defined(BOARD_HAS_PSRAM)
#define FEATURE_RINGS 1
#else
#define FEATURE_RINGS 0
#endif
#endif

// The blackbox (src/app/Blackbox.h, megaopen-2.0.md §14 decision 6a): the
// CAN ring copied into the `blackbox` flash partition on an event, pulled by
// the app. Needs the rings (and the partition, checked at start).
#ifndef FEATURE_BLACKBOX
#define FEATURE_BLACKBOX FEATURE_RINGS
#endif

// The task watchdog on our hot tasks (src/app/Rt.cpp, Supervisor.h): keys,
// hu, knobs, car, ui and the loop subscribe to the core's TWDT (5 s, panic,
// reboot). Off: only a late task is logged (`[sup]`). The car builds turn it
// on ([t2can_common] in platformio.ini, 2.0 decision 2).
#ifndef FEATURE_TASK_WDT
#define FEATURE_TASK_WDT 0
#endif

#if !FEATURE_DISPLAY_CAN && !FEATURE_VEHICLE_CAN
// Not an error — a headless canbox with only the GPIO matrix is a valid build.
#endif

