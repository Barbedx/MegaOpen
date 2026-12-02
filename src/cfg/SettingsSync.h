#pragma once
#include <stddef.h>
#include <stdint.h>
#include <ArduinoJson.h>
#include "SettingsRegistry.h"

// The board's settings as a file on GitHub (<device>/config/settings.json),
// kept in step like the car file (net/CfgSync.h). Which registry entries go
// there, the file's shape, and the verdict on a trial of the risky ones.
// Pure (ArduinoJson, no Arduino): host-tested in test/test_settingssync.
//
// WHAT GOES: every registry entry the settings file carries (SettingsJson::
// write forFile: not read-only, not RAM-only, no tables) except NEVER below.
// Not in the registry, so never here: the WiFi names and passwords, the AP
// password, the GitHub token, the knobs blob, the car file (its own copy).
//
// THE FILE: {"v":1,"fw":"..","settings":{id:value..},"meta":{..}}. `settings`
// is what the board reads back; `meta` is for the page that edits the file
// (type, range, unit, group, the options of an enum) and is ignored on the
// way in. Keys the board does not sync are dropped on the way in, so a
// hand-edited file cannot reach them.
namespace Cfg
{
    namespace SettingsSync
    {
        constexpr int FORMAT_V = 1;

        // Buses a wrong value of a risky entry would silence. A risky entry is
        // synced, but a change to it goes on a trial (armTrial / trial()).
        enum : uint8_t { BUS_NONE = 0, BUS_CAN = 1, BUS_PANEL = 2, BUS_HU = 4 };

        // 0: a safe entry. Else the buses it can break:
        //   can2Bitrate           the car's CAN speed: a wrong one reads nothing
        //   panelRole, displayType  the panel bus: nothing registers
        //   huProtocol, uartBaud    the head unit's UART: nothing is understood
        uint8_t risk(const char* id);

        // Not synced, ever (the reason is the table's, in SettingsSync.cpp):
        //   radioCode  the stock radio's code is a secret, and a repository is
        //              not a place for it
        //   wifiAuto   a wrong value can leave the board with no network, and
        //              with it no way to take the next file: unrecoverable
        //              from the car
        bool never(const char* id);

        // An entry the file carries.
        bool synced(const SEntry& e);

        // The values of every synced entry on `m`, as the settings file writes
        // them (SettingsJson::write), into `out`.
        void write(const Model& m, JsonObject out);

        // The page's part: every synced entry's type, range, unit, group and
        // enum options.
        void meta(JsonObject out);

        // The synced keys of `in` into `out`; how many keys were dropped
        // (never synced, or no such entry).
        void keep(JsonObjectConst in, JsonObject out, uint8_t& dropped);

        // ---- the trial of a risky change ------------------------------------------
        // After a pulled file changed a risky entry, the board reboots on the
        // new value and judges it once it has been up TRIAL_S: every bus the
        // change could break must show life. A bus with no life while another
        // has it is a bad value: the old values go back. With no bus alive at
        // all the car is probably off: wait, up to MAX_BOOTS boots, then go back.
        constexpr uint32_t TRIAL_S   = 120;
        constexpr uint8_t  MAX_BOOTS = 5;

        struct Alive { bool car = false, panel = false, hu = false; };
        enum class Trial : uint8_t { Wait, Confirm, Revert };

        // buses: the union of risk() over what changed. uptimeS: this boot's.
        // boots: boots spent on this trial, this one included.
        Trial trial(uint8_t buses, const Alive& a, uint32_t uptimeS, uint8_t boots);
    }
}
