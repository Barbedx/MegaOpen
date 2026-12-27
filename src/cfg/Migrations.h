#pragma once
#include <stddef.h>
#include <stdint.h>
#include <string.h>

// Every change of the settings' STORED FORMAT, in one place. Config knows only
// today's NVS keys; what older firmware left behind is rewritten into them
// here, before Config reads a single key. tools/check_rules.py holds Config.cpp
// to it: a key Config reads, it also writes (no "read the old key if the new
// one is missing" in Config).
//
// WHEN a step is needed: a stored key is renamed, changes its type or its
// meaning. NOT for a new setting (Config::begin reads it with its default) and
// NOT for a changed default (change it in Config::begin and Settings.h; a
// stored value is the owner's and stays). When the owner can simply set it
// again in Settings, prefer no carry-over at all.
//
// NO LEFTOVERS: a step removes every key it replaces, in the same step, and
// every key no firmware reads any more. Nothing is kept "for later": a key
// left for a later step is a key nobody remembers. The price: a rollback (the
// OTA trial failing, or flashing an older release) finds those settings at
// their defaults, and the owner sets them again.
//
// HOW to add one:
//   1. Config (load and save) and the registry use the NEW key only.
//   2. Here: toV<N>(Store&) rewrites the old key into the new one, only when
//      the new one is absent, then drop()s the old one. It must be safe to
//      run twice (a failed version write repeats it).
//   3. CURRENT = N, and `if (v < N) toV<N>(s);` in run(), after the others.
//   4. A case in test/test_migrations; a line in CHANGELOG.md.
// A step never touches the recovery image's AP settings (apName, apPass) or the
// board's name (mdns, the request gate's): a bad value there strands the board
// with no way in over the air.
//
// Each step runs once: "cfgVer" is the last step this board has run. The day
// no board older than a step is left, the step goes.
//
// Pure (no Arduino): Config hands it NVS through Store; host-tested.
namespace Cfg
{
    namespace Migrations
    {
        // The schema this firmware writes.
        inline constexpr uint8_t CURRENT = 16;

        // The few NVS calls a step makes (Config adapts Preferences).
        struct Store {
            virtual bool    has(const char* key) = 0;
            virtual bool    getBool(const char* key, bool def) = 0;
            virtual uint8_t getU8(const char* key, uint8_t def) = 0;
            virtual uint16_t getU16(const char* key, uint16_t def) = 0;
            // The stored text into out (cap incl. the NUL); "" when absent.
            virtual void    getStr(const char* key, char* out, size_t cap) = 0;
            virtual bool    putU8(const char* key, uint8_t v) = 0;
            virtual bool    putBool(const char* key, bool v) = 0;
            virtual bool    putStr(const char* key, const char* v) = 0;
            virtual void    remove(const char* key) = 0;
            virtual ~Store() = default;
        };

        // The other NVS namespaces, for a step that retires a module's whole
        // store (v14). Config adapts Preferences.
        struct Spaces {
            virtual void erase(const char* ns) = 0;                      // every key of `ns`
            virtual void remove(const char* ns, const char* key) = 0;
            virtual ~Spaces() = default;
        };
        // What a step took out of NVS for a place outside it, handed on by
        // the boot (main.cpp) and used there the same boot.
        struct Carry {
            // v7: Settings › Reminders' speeds, km/h (0 = off), for the
            // reminder rows (the car file that took them is gone since 2.0); -1 = not stored.
            int16_t lightsKmh = -1, brakeKmh = -1;
        };

        // From the stored "cfgVer" to CURRENT. Returns the version stored
        // after: CURRENT, or the old one when the version write failed (the
        // steps then run again next boot). `s` is Config's namespace
        // ("megaopen", where "cfgVer" lives); `ns` the others, for a step
        // that retires a module's store. `was` gets the version this boot
        // started from; `carry` what a step handed on.
        uint8_t run(Store& s, Spaces& ns, uint8_t& was, Carry& carry);

        // v8's rule, also for a settings file written before it (SettingsJson
        // reads its "mediaScreen" / "carScreen"): the two switches as one
        // Cfg::ScreenMode. The car switch won on the glass whatever the other
        // said, so car on = Car; else now-playing on = Music; both off = Clock.
        inline uint8_t screenModeOf(bool mediaScreen, bool carScreen)
        {
            return carScreen ? 1 : mediaScreen ? 0 : 3;     // Car, Music, Clock
        }

        // v9's rule, also for a settings file written before it: the splash's
        // length (0 was off) and now-playing's layout (a narrow one, "info" or
        // "text", showed the splash over the car screen too) as one
        // Cfg::SplashMode: Off, Always, else Music.
        inline uint8_t splashModeOf(uint16_t splashMs, const char* layout)
        {
            if (!splashMs) return 0;                                         // Off
            const bool narrow = layout && (!strcmp(layout, "info") || !strcmp(layout, "text"));
            return narrow ? 2 : 1;                                           // Always, Music
        }
    }
}
