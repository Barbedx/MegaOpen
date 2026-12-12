#pragma once
// Cfg::Settings on its own, without Preferences or Arduino, so the settings
// registry and its native tests see the very struct Config stores.
#include <stdint.h>
#include "Secrets.h"
#include "../input/KeyDebouncer.h"
#include "../keys/KeyAction.h"
#include "../vehicle/Signals.h"
#include "Text.h"

namespace Cfg
{
    // Every text field is a Cfg::Text<N> (no heap): a copy of Settings is a
    // plain copy, and nothing a reader holds can be freed under it.

    // The car screen's rows: the three chosen signals, or the trip computer
    // (consumption now/average, range, trip distance; MenuUi::tripRows).
    // Stored as the number, so new presets are appended.
    enum class CarPreset : uint8_t { Custom = 0, Trip, _Count };

    // What the panel shows when nothing else holds the glass: one choice
    // (the owner, 2026-12-11: two switches left "which one wins" unclear).
    // Music: now-playing. Car: the car rows in its place. CarIcon: the car
    // rows beside the pane, the pane the first row's picture (CarIcon.h).
    // Clock: nothing of ours, the panel's own clock. Auto (#330): Music while
    // something plays, Car once it has stopped (autoShowsCar).
    // Stored as the number, so new modes are appended.
    enum class ScreenMode : uint8_t { Music = 0, Car, CarIcon, Clock, Auto, _Count };
    inline bool showsMedia(uint8_t m) { return m != (uint8_t)ScreenMode::Clock; }
    // Car always; Auto's car screen is decided as it goes (autoShowsCar).
    inline bool showsCar(uint8_t m)
    {
        return m == (uint8_t)ScreenMode::Car || m == (uint8_t)ScreenMode::CarIcon;
    }

    // ScreenMode::Auto: the car screen once nothing has played for
    // AUTO_STOPPED_MS (a skip or a short pause does not flip the glass), and
    // never within AUTO_TRACK_MS of a new track (it is shown for that long).
    inline constexpr uint32_t AUTO_STOPPED_MS = 3000;
    inline constexpr uint32_t AUTO_TRACK_MS   = 5000;
    inline bool autoShowsCar(uint32_t sincePlayingMs, uint32_t sinceTrackMs)
    {
        return sincePlayingMs >= AUTO_STOPPED_MS && sinceTrackMs >= AUTO_TRACK_MS;
    }

    // The track splash (a full-width title/artist/album after a new track),
    // Display › Popups: never; over now-playing only (when its rows are the
    // narrow ones beside the pane: a full-width layout shows the title
    // already); or over the car screens too (always, whatever the layout).
    // Stored as the number.
    enum class SplashMode : uint8_t { Off = 0, Music, Always, _Count };
    // Whether a splash is owed now. `media`: our screens are on (not Clock);
    // `car`: a car screen is on the glass; `narrow`: now-playing's rows sit
    // beside the pane (MediaScreen::sharesWithPane).
    inline bool splashShows(uint8_t mode, bool media, bool car, bool narrow)
    {
        if (mode == (uint8_t)SplashMode::Off || !media) return false;
        return car ? mode == (uint8_t)SplashMode::Always : narrow;
    }

    // Beside a picture on the glass (the pane under now-playing's narrow rows,
    // or Car+icon's), the OEM navigation screen has two more places for text
    // (AffaDisplay 2.0, from the Carminat 5000 firmware): a line beside the
    // picture (`B3 52`, 15 characters the panel wraps over two rows) and a
    // 5-character field on the picture itself (its header, updated alone by
    // `29 0B`). Neither seen on glass yet. Stored as the number.
    //   PaneLine:  Off; Track ("Artist - Title", in pages); Car (the car
    //              screen's first row).
    //   PaneValue: Off; Clock ("12:34", not while a clock is drawn already);
    //              Position (the track's elapsed time).
    enum class PaneLine : uint8_t { Off = 0, Track, Car, _Count };
    enum class PaneValue : uint8_t { Off = 0, Clock, Position, _Count };

    struct Settings {
        // network
        Text<33> ssid = MO_WIFI_SSID;      // defaults: src/secrets.example.h
        Text<65> pass = MO_WIFI_PASS;
        Text<33> mdnsName = "megaopen";     // -> http://megaopen.local
        // Off = no .local name; see WifiManager::startMdns().
        bool     mdnsOn   = true;
        // WiFi off while MegaOpen Companion is on the USB link (src/net/WifiManager.h):
        // the app carries the page, the alerts and the internet then.
        bool     wifiAuto = false;
        // The gears, km/h per 1000 rpm x10, 1st..6th (src/vehicle/Derived.h);
        // 0 = no such gear. Copy what [gear] learns, or the live gear_ratio.
        // The log (docs/design/logging.md): the global threshold, per-tag
        // thresholds ("hu=TRC knobs=DBG"), and the lowest level each sink takes.
        // LogLevel values: 0 ERR .. 4 TRC.
        uint8_t  logLevel  = 2;
        Text<161> logTags  = "";           // LogTags::SPEC_MAX + 1
        uint8_t  logWeb    = 4;
        uint8_t  logFlash  = 3;
        uint8_t  logPush   = 4;
        uint8_t  logSerial = 2;
        uint8_t  logStatus = 1;           // the status lines at INF: 0 = 10 s, 1 = 60 s, 2 = 300 s
        uint16_t gearRatio[6] = {91, 147, 207, 275, 359, 431};
        Text<32> apName = "MegaOpen";
        Text<65> apPass = MO_AP_PASS;      // >= 8 chars or the AP comes up open

        // input timing
        Input::KeyDebouncer::Params timing;
        bool     encInverted = false;

        // OEM display
        Text<16> displayType = "carminat";   // carminat | updatelist
        // How the board sits on the panel bus (display/PanelRole.h):
        // emulator (no stock radio: the board is the radio) | extension (the
        // stock radio stays, the board draws over it). Read once at boot.
        Text<12> panelRole   = "emulator";
        // The page's developer mode, told to the board: RAM only, never saved,
        // off after every boot. Shows the page's developer tools.
        bool     devMode     = false;

        // BLE role: off | ams (phone: now-playing + clock) | keyboard (HID to the
        // head unit) | both (transport to the phone, volume to the head unit).
        // Read once at boot; "off" keeps ~40 kB of host state out of RAM.
        Text<12> bleMode = "ams";
        // The head-unit protocol (Canbox::Protocols), by id. Read once at boot.
        Text<16> huProtocol = "raise112";
        // The stock radio's code (the extension role only: app/StockRadio,
        // src/display/RadioCode.h): four digits typed on the panel bus when
        // the radio asks; "" = off. The registry offers it in that role alone.
        Text<5>  radioCode = "";
        // No wifiSleep setting: WiFi power save is derived from bleMode
        // (WifiManager::sleepRequired()). BT on with power save off makes the
        // IDF WiFi driver abort at radio start and boot-loop.

        // Push the phone's clock to the panel. The panel's own clock is not
        // drawn inside the menu/media screen, so we compose one there.
        bool     autoTime = true;

        // What the panel shows (ScreenMode). Persisted.
        uint8_t  screenMode = (uint8_t)ScreenMode::Music;

        // The car screen's rows (ScreenMode::Car): one signal per row of a
        // fullscreen. carSig holds Vehicle::Sig ids, SIG_COUNT = an empty
        // row; NVS keeps their names (Config::resolveCarSigs).
        uint8_t  carSig[3] = {Vehicle::SIG_ENG_TEMP, Vehicle::SIG_BATT_V, Vehicle::SIG_FUEL_LEVEL};
        // What the rows are: a CarPreset (0 = carSig, 1 = the trip rows).
        uint8_t  carPreset = 0;

        // Three-row primitive for now-playing: "fullscreen" (0x21 mode 0x05) or
        // "menu" (mode 0x01). Persisted because leaving fullscreen needs an
        // explicit hide; a forgotten fullscreen swallows every later setText
        // while returning Ok (AffaDisplay WIRE-SPEC 8.6 [CAP]).
        Text<16> mediaLayout = "fullscreen";

        // Text style, stored by name (see MediaScreen::Style).
        Text<16> mediaStyle = "classic";

        // The 48x48 graphic layer (see MediaPane); covered under "menu"/"fullscreen".
        // Off by default for bus budget: 304 wire bytes (~44 ACKed CAN frames)
        // vs 14 for a text screen (see the BUS_OFF circuit breaker in main.cpp).
        // Stored by name; "auto" = carousel, paneCycleS apart.
        Text<16> mediaPane = "off";

        // Seconds per carousel stop. WebUi floors it at 5.
        uint16_t paneCycleS = 30;

        // Animation steps per delivered image; the pane is bus-bound at ~2
        // images/s (measured 21-24 per 10 s).
        uint8_t  paneSpeed = 1;

        // The picture's text (PaneLine, PaneValue above): on by default
        // wherever a picture is shown.
        uint8_t  paneLine  = (uint8_t)PaneLine::Track;
        uint8_t  paneValue = (uint8_t)PaneValue::Clock;
        // The panel menu rewrites a changed row in place (`29 01` with text,
        // AffaDisplay setMenuRow) instead of sending the screen again. Off:
        // the screen, as before (the rewrite is not yet seen on glass).
        bool     menuRowEdit = true;
        // The box screens (display/BoxPages.h): the OEM firmware's `21 05` box in
        // its picture variant, three rows of 17 (the first a title with a line
        // under it) and the 48x48 picture beside them (FUN_090f76d8, glass rc2
        // P1/P2), for now-playing and the car pages, paged by turning the right
        // knob while holding it. Off: the screens of 1.20 (layouts, Car, Car+icon).
        bool     boxScreens = true;
        // How a box screen moves (UiTask): on = B, the box again only when its
        // text changes and the moving picture alone (`21 0B`), ~8/s; off = A,
        // box and picture together at most every 150 ms (if the panel drops the
        // box under a picture alone: probe P3).
        bool     boxPicOnly = true;
        // «Картинка + текст» as two rows in the street beside the picture: one
        // `B3 52` (AffaDisplay 2.1 showNavStreet, up to 63), which the panel wraps
        // by characters, 15 a row, keeping its clock and temperature (glass, rc2
        // S6/S7). Row 1 the title (a car value), row 2 the artist (the next one).
        // Off: the info rows of 8, as in 1.20. Not with the box screens on.
        bool     paneLongStreet = false;

        // After a title change, a full-width title/artist/album fullscreen
        // (SplashMode: where), for trackSplashMs, 1..20 s.
        uint8_t  splashMode = (uint8_t)SplashMode::Music;
        uint16_t trackSplashMs = 4000;

        // Now-playing source: "ams" (iPhone), "hu" (the head unit's text) or "auto"
        // (head unit while live, else phone). "ams" by default: the head unit's
        // text frame is undocumented and learned at runtime.
        Text<16> mediaSource = "ams";

        // Which commands carry the text is the protocol's (raise.titleCmd).
        // "Title - Artist" order when one command carries both.
        bool     huTitleFirst = false;

        // ---- the key popup ---------------------------------------------------
        // Flash the pressed key and what the head unit was told.
        bool     keyPopup   = true;
        uint16_t keyPopupMs = 2000;
        // The knob lights go dark after this many seconds without a frame from
        // the head unit (it sends its clock once a minute while awake), and
        // come back with the next frame. 0 = never. Only once the unit has
        // been heard this boot: a board without one keeps its lights.
        uint16_t ledHuSleepS = 90;
        static constexpr uint16_t LED_HU_SLEEP_MIN_S = 70;   // above the clock's minute

        // ---- the head unit's screen brightness (src/app/HuBright.h) ---------
        // On: the dash dimmer (0x645 b1) as a level 0..100, sent to MegaOpen
        // Companion as a link event; the app sets the head unit's brightness
        // with it (DUDU7: com.syu.ms). Level = dimmer % x gain, then held
        // inside min..max; the instruments unlit (0xFF) = max.
        bool     huBright     = false;
        uint16_t huBrightGain = 100;   // %
        uint8_t  huBrightMin  = 0;
        uint8_t  huBrightMax  = 100;

        // iPhone notifications as a panel popup. Off by default: a popup covers
        // now-playing. Notifications are captured in the web portal either way.
        bool     ancsPopup = false;

        // ---- key routing ---------------------------------------------------
        // Class mask per destination (Keys::CLASS_*). A key may go to several;
        // transport routed to both head unit and phone skips two tracks.
        // Defaults: head unit takes everything, phone takes transport and calls,
        // HID takes volume. UART overlapping AMS on transport is deliberate.
        uint8_t  routeUart = Keys::CLASS_ALL;
        uint8_t  routeAms  = Keys::CLASS_TRANSPORT;
        uint8_t  routeHid  = Keys::CLASS_VOLUME;
        // KEY1/KEY2: none by default, for safety. It puts a real voltage on a
        // wire into the head unit; an untaught rung is a phantom button press.
        uint8_t  routeRes  = Keys::CLASS_NONE;
        // The wired keyboard (FEATURE_USB_HID): the phone has AMS for transport,
        // the head unit's USB takes both.
        uint8_t  routeUsb  = Keys::CLASS_TRANSPORT | Keys::CLASS_VOLUME;

        // head-unit link
        bool     uartEnabled = true;
        uint32_t uartBaud    = 38400;
        uint16_t pulseMs     = 60;         // encoder press -> release spacing

        // KEY1/KEY2 link. Off by default, as routeRes.
        bool     resEnabled  = false;

        // CAN A, the car's bus on the T-2CAN (Mcp2518Source; Bus::Autobaud).
        // can2Bitrate: a rate set by hand, which always wins; 0 = find it.
        // can2Detected: the rate the search last locked on, tried first at the
        // next boot. Written by net_svc when the car task reports a new one,
        // never by the web. Both are 0 or one of 125k/250k/500k/1M.
        uint32_t can2Bitrate  = 0;
        uint32_t can2Detected = 0;
    };
}
