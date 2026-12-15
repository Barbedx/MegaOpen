#include "Migrations.h"
#include <stdio.h>
#include <initializer_list>
#include <string.h>
#include "../utils/Log.h"

namespace Cfg
{
    namespace Migrations
    {
        namespace
        {
            // Keys this firmware no longer reads (NO LEFTOVERS in the header).
            void drop(Store& s, std::initializer_list<const char*> keys)
            {
                for (const char* k : keys) if (s.has(k)) s.remove(k);
            }

            // v3 -> v4 (1.9): the panel role. 1.8's Bool "funcReg" (on = the
            // board registers = emulator) becomes "panelRole"
            // (display/PanelRole.h): carried over, because a wrong role after
            // the update fights the stock radio or shows nothing.
            // Dropped with it, everything older firmware left in NVS: the car
            // screen's index keys carSig0..2/carSigV (by name since 1.7), the
            // gear keys gr1..gr5 (unread since 1.6.2), and 1.6.x's tables
            // decode/huFmap/alerts/macros (in /cfg/car.json since 1.7).
            void toV4(Store& s)
            {
                if (s.has("funcReg") && !s.has("panelRole"))
                    s.putStr("panelRole", s.getBool("funcReg", true) ? "emulator" : "extension");
                drop(s, {"funcReg",
                         "carSig0", "carSig1", "carSig2", "carSigV",
                         "gr1", "gr2", "gr3", "gr4", "gr5",
                         "decode", "huFmap", "alerts", "macros"});
            }

            // v4 -> v5 (1.12.5): 1st gear. "g1" = 80 was a guess that no car
            // matched (the owner's drives in 1st at 90..94), and Config saves
            // every key, so the guess sat in NVS as if it were chosen. Its
            // MEANING changes ("not measured" -> the default), so the stored
            // guess goes and Config reads today's default; any other value is
            // the owner's and stays. The owner's ask, 2026-11-25.
            void toV5(Store& s)
            {
                if (s.has("g1") && s.getU16("g1", 0) == 80) s.remove("g1");
            }

            // v5 -> v6 (after 1.12.15): the board's own tyre check is gone; the
            // Companion app's ItpmsAuto does it from the wheel speeds the
            // board passes on (owner, 2026-12-11). Its settings go with it.
            void toV6(Store& s)
            {
                drop(s, {"tyThr", "tyBarF", "tyBarR"});
            }

            // v6 -> v7 (audit step 6b): the driving reminders are formula rows
            // in the car file (Vehicle::FormulaSet::noLights / handbrake), not
            // C++ with two speeds in Settings › Reminders. The speeds go to
            // the car file's rows (carry: CarFile::upgrade, the same boot) and
            // the keys go.
            void toV7(Store& s, Carry& c)
            {
                if (s.has("rmLights")) c.lightsKmh = s.getU8("rmLights", 10);
                if (s.has("rmBrake"))  c.brakeKmh  = s.getU8("rmBrake", 5);
                drop(s, {"rmLights", "rmBrake"});
            }

            // v7 -> v8 (1.12.17): the panel menu's one «Screen» choice. The
            // switches "mediaScr" (now-playing, default on) and "carScr" (the
            // car rows in its place, default off) become "scrMode"
            // (Cfg::ScreenMode). Carried over, so the glass looks the same
            // after the update: the car switch on = Car (it won on the glass
            // whatever the other said), else now-playing on = Music, both off
            // = Clock.
            void toV8(Store& s)
            {
                if (!s.has("scrMode"))
                    s.putU8("scrMode", screenModeOf(s.getBool("mediaScr", true), s.getBool("carScr", false)));
                drop(s, {"mediaScr", "carScr"});
            }

            // v8 -> v9 (#330): the track splash gets its own «where»
            // ("splMode", Cfg::SplashMode). Before, "splashMs" 0 meant off and
            // any other value showed it whenever now-playing's layout was a
            // narrow one ("medLay" info or text: then also over the car
            // screen), never with a full-width layout. Carried over so the
            // glass does what it did: 0 = Off (and the 0 goes, Config's
            // default length takes its place); a narrow layout = Always; else
            // Music (which, with a full-width layout, shows no splash, as
            // before).
            void toV9(Store& s)
            {
                if (s.has("splMode")) return;
                char lay[16];
                s.getStr("medLay", lay, sizeof(lay));
                const uint16_t ms = s.getU16("splashMs", 4000);
                // The mode first: a run cut after it starts again at the has() above.
                s.putU8("splMode", splashModeOf(ms, lay));
                if (!ms) s.remove("splashMs");          // Config's default length instead
            }

            // v9 -> v10 (1.20.0-rc3): the box screens. rc2's two switches for the
            // rows beside the picture go: "picText" (the `21 05` box, now the box
            // screens under "boxScr", on by default) and "picRow3" (its third
            // row), and "longSt" changed its meaning (one long street line ->
            // the two-row street screen). No carry-over: all three were off by
            // default and new in rc2.
            void toV10(Store& s)
            {
                drop(s, {"picText", "picRow3", "longSt"});
            }

            // v10 -> v11 (1.20.2): the screens are one list (Cfg::ScreenMode, the
            // owner: "one model, no feature on the side"). 1.20.1's switches become
            // screens: "boxScr" on (or never stored on a board that ran 1.20.x: its
            // default was on) = the box screen, unless the panel was on Clock; "longSt" on = the street
            // screen. Both keys go.
            void toV11(Store& s, bool ranBoxes)
            {
                const uint8_t clock = 3, street = 5, box = 6;   // Cfg::ScreenMode
                const uint8_t mode = s.getU8("scrMode", 0);
                if (s.has("longSt") && s.getBool("longSt", false)) s.putU8("scrMode", street);
                else if (ranBoxes && mode != clock && (!s.has("boxScr") || s.getBool("boxScr", true))) s.putU8("scrMode", box);
                drop(s, {"boxScr", "longSt"});
            }

            // v11 -> v12 rewrote the config sync's switches in NVS "cfgsync";
            // that namespace went whole in v14, and the step with it.

            // v12 -> v13: mDNS is gone (6 kB of internal RAM); its switch goes.
            void toV13(Store& s)
            {
                drop(s, {"mdnsOn"});
            }

            // v13 -> v14 (2.0 F2, docs/design/megaopen-2.0.md §14 decisions 3, 4, 7):
            // no WiFi station, Bluetooth, littlefs, GitHub client, CAN capture
            // or autobaud in the main image. Their settings go: the station's
            // network, "No WiFi on USB", the log to flash and to GitHub, the
            // Bluetooth mode, CAN A's rate and the rate it found (fixed 500k).
            // Whole namespaces: the config sync ("cfgsync"), the log push and
            // its token ("logpush"), the GitHub update channel ("fw"), the
            // second network ("net2"), the capture recorder ("cap"); of "sys"
            // the flash log's and the recorder's keys ("boots" stays).
            void toV14(Store& s, Spaces& ns)
            {
                drop(s, {"ssid", "pass", "wifiAuto", "logFlash", "logPush", "bleMode", "can2Bps", "can2Det"});
                for (const char* n : {"cfgsync", "logpush", "fw", "net2", "cap"}) ns.erase(n);
                for (const char* k : {"logfsInit", "logfsSize", "next"}) ns.remove("sys", k);
            }

            // v14 -> v15 (2.0 F4, decision 9 / table of decision 4): the ECU
            // polls are the app's. Of NVS "diag" the climate read (on, iv,
            // ses), the UCH (uch, uiv), the engine watch (engw, ewiv), the
            // DDT watch (ddtw) and the other blocks' switches and paces
            // (b_<key>, bi_<key>) go; "eng" (the stop-frame) and "obd" (the
            // adapter) stay.
            void toV15(Spaces& ns)
            {
                for (const char* k : {"on", "iv", "ses", "uch", "uiv", "engw", "ewiv", "ddtw"}) ns.remove("diag", k);
                for (const char* b : {"abs", "dae", "cluster", "uch", "roof", "upc", "escl", "airbag", "fpa", "gearbox", "lpg"}) {
                    char k[16];
                    snprintf(k, sizeof(k), "b_%s", b);
                    ns.remove("diag", k);
                    snprintf(k, sizeof(k), "bi_%s", b);
                    ns.remove("diag", k);
                }
            }

            // v15 -> v16 (2.0, no Bluetooth: the iPhone's leftovers). The
            // notification popup's switch (ancsPop) and the AMS and HID key
            // routes (rtAms, rtHid) go; a track source of "ams" (the iPhone,
            // the old default) becomes "hu", the head unit.
            void toV16(Store& s)
            {
                char src[16];
                s.getStr("medSrc", src, sizeof(src));
                if (!strcmp(src, "ams")) s.putStr("medSrc", "hu");
                drop(s, {"ancsPop", "rtAms", "rtHid"});
            }
        }

        uint8_t run(Store& s, Spaces& ns, uint8_t& was, Carry& carry)
        {
            const uint8_t v = s.getU8("cfgVer", 0);
            was = v;
            // Every boot, so "did the migration run" is always answerable.
            LOGI("cfg", "schema v%u (current v%u)%s\n", (unsigned)v, (unsigned)CURRENT,
                 v >= CURRENT ? " — nothing to do" : " — migrating");
            if (v >= CURRENT) return v;

            // Steps in order, each from the version before it. v1..v3 changed
            // defaults only (those are Config::begin's now) and are gone: a
            // fresh board (no "cfgVer") runs the steps from here as well.
            if (v < 4) toV4(s);
            if (v < 5) toV5(s);
            if (v < 6) toV6(s);
            if (v < 7) toV7(s, carry);
            if (v < 8) toV8(s);
            if (v < 9) toV9(s);
            if (v < 10) toV10(s);
            if (v < 11) toV11(s, v >= 10);   // a board that never ran 1.20.x keeps its screen
            if (v < 13) toV13(s);
            if (v < 14) toV14(s, ns);
            if (v < 15) toV15(ns);
            if (v < 16) toV16(s);

            // An NVS write can fail (full namespace).
            if (s.putU8("cfgVer", CURRENT)) return CURRENT;
            LOGW("cfg", "SCHEMA WRITE FAILED — migration will re-run");
            return v;
        }
    }
}
