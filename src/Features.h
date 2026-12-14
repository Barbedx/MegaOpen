#pragma once

// Compile-time feature switches (flash is the scarce resource).
// Override from platformio.ini build_flags, e.g. -D FEATURE_BLE=1.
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

#ifndef FEATURE_BLE
#define FEATURE_BLE 1             // BLE: AMS now-playing + CTS clock + HID keys
#endif

// iPhone notifications over ANCS. Off: the service is never started and
// `AncsUp` is not waited on.
#ifndef FEATURE_ANCS
#define FEATURE_ANCS 1
#endif

// ANCS is a BLE service: no BLE, no ANCS.
#if FEATURE_ANCS && !FEATURE_BLE
#undef FEATURE_ANCS
#define FEATURE_ANCS 0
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
// The log on flash (src/utils/LogFile.*): /log/0.log this boot, 1 the one before.
// Needs a littlefs partition with room — the T-2CAN's 16 MB table, not the
// DevKit's 128 kB.
#ifndef FEATURE_LOGFS
#define FEATURE_LOGFS 0
#endif

// CAN capture to littlefs (src/capture/CanRecorder.*): the car's bus recorded
// in the car, read on the PC with tools/can_dump.py. Shares FEATURE_LOGFS's
// mount and wants PSRAM for its 1 MB ring (32 kB without), so: the T-2CAN.
#ifndef FEATURE_CAPTURE
#define FEATURE_CAPTURE 0
#endif
#if FEATURE_CAPTURE && !FEATURE_LOGFS
#error "FEATURE_CAPTURE needs FEATURE_LOGFS (the littlefs mount it writes to)"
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

// Firmware updates from GitHub Releases over STA (src/net/GhOta.*): TLS to
// api.github.com and the asset CDN, mbedTLS in PSRAM for the job. The
// T-2CAN's; the DevKit has no PSRAM to put the handshake in.
#ifndef FEATURE_GH_OTA
#define FEATURE_GH_OTA 0
#endif
#if FEATURE_GH_OTA && FEATURE_RECOVERY
#error "FEATURE_GH_OTA writes a flash image; with FEATURE_RECOVERY only the recovery image does"
#endif

// The log pushed to a private GitHub repository over STA (src/net/LogPush.*):
// a 1 MB spool in PSRAM, one file a minute. PSRAM boards only.
// CLOUD_PAUSED (owner, 2026-12-13, for 1.22.0): the board opens no connection to
// GitHub at all: no log, coredump, device card, config file, upload, device list or
// GitHub OTA check. NetJob refuses every job; /api/cloud says "paused". The stored
// switches and token stay, so a build without it resumes by itself.
#ifndef CLOUD_PAUSED
#define CLOUD_PAUSED 0
#endif

#ifndef FEATURE_LOG_PUSH
#define FEATURE_LOG_PUSH 0
#endif
#if FEATURE_LOG_PUSH && !defined(BOARD_HAS_PSRAM)
#error "FEATURE_LOG_PUSH needs PSRAM for its spool"
#endif

// The climate ECU's `21 C1` on CAN A (src/app/CarDiag.h, src/diag/ClimDiag.h):
// the one transmit on the car bus, off until the owner switches it on.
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

// The settings page served at "/" (web/, tools/gen_pages.py). Off: the page
// lives in MegaOpen Companion and on the WebUSB page, which bring their own
// copy of web/; "/" is then src/net/RescuePage.h (a firmware update, the WiFi).
#ifndef FEATURE_WEB_PAGE
#define FEATURE_WEB_PAGE 1
#endif

// Improv Wi-Fi on the USB serial (src/net/ImprovSerial.h): the web installer
// hands a freshly flashed board the WiFi password. ~3 kB of flash.
#ifndef FEATURE_IMPROV
#define FEATURE_IMPROV 1
#endif

// The USB link to the head unit's app (src/link/UsbLink.h): a TinyUSB vendor
// interface, so ARDUINO_USB_MODE=0 like the keyboard.
#ifndef FEATURE_USB_LINK
#define FEATURE_USB_LINK 0
#endif
#if FEATURE_USB_LINK && (!defined(ARDUINO_USB_MODE) || ARDUINO_USB_MODE != 0)
#error "FEATURE_USB_LINK needs ARDUINO_USB_MODE=0 (TinyUSB)"
#endif

// The same link over Bluetooth LE (src/link/BlePipe.h): a GATT service on
// BleHub's server, in every bleMode but off. AppLink serves both.
#ifndef FEATURE_BLE_LINK
#define FEATURE_BLE_LINK FEATURE_BLE
#endif
#if FEATURE_BLE_LINK && !FEATURE_BLE
#error "FEATURE_BLE_LINK needs FEATURE_BLE"
#endif
#define FEATURE_APP_LINK (FEATURE_USB_LINK || FEATURE_BLE_LINK)

// The task watchdog on our hot tasks (src/app/Rt.cpp, Supervisor.h): keys,
// hu, knobs, car, ui and the loop subscribe to the core's TWDT (5 s, panic,
// reboot). Off: 1.12 only logs a late task (`[sup]`). env:t2can_wdt builds it
// on, so the path compiles in CI.
#ifndef FEATURE_TASK_WDT
#define FEATURE_TASK_WDT 0
#endif

#if !FEATURE_DISPLAY_CAN && !FEATURE_VEHICLE_CAN
// Not an error — a headless canbox with only the GPIO matrix is a valid build.
#endif

