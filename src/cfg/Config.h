#pragma once
#include "../proto/canbox/FieldMap.h"
#include <Arduino.h>
#include <Preferences.h>
#include <atomic>
#include <freertos/FreeRTOS.h>
#include <freertos/semphr.h>
#include "../Features.h"
#include "Migrations.h"
#include "../keys/KeyMap.h"
#if FEATURE_DISPLAY_CAN
// AffaMap.h pulls in AffaDisplay.h; a build without the panel must not.
#include "../keys/AffaMap.h"
#endif
#include "../proto/canbox/Protocol.h"
#include "Secrets.h"
#if FEATURE_RESISTIVE_KEYS
#include "../sinks/ResistiveMap.h"
#endif
#if FEATURE_KNOBS
#include "../knobs/KnobConfig.h"
#endif
#include "../input/KeyDebouncer.h"
#include "../board/BoardProfile.h"
#include "../keys/KeyAction.h"
#include "../keys/GestureEngine.h"
#include "Settings.h"

// Everything the user can change, in NVS. Small values only; the CAN decode
// table goes to the filesystem as JSON (ARCHITECTURE.md §7).
namespace Cfg
{
    class Config {
    public:
        void begin();                      // load or seed defaults
        void save();                       // settings only
        // The car screen's signals from their saved NAMES (begin() does the
        // built-ins; call again once the user signals are defined).
        void resolveCarSigs();
        void saveKeyMap(const Keys::KeyMap& m);
        void loadKeyMap(Keys::KeyMap& m);  // falls back to defaults when absent
#if FEATURE_DISPLAY_CAN
        void saveAffaMap(const Keys::AffaMap& m);
        void loadAffaMap(Keys::AffaMap& m);
        // The pane's Custom picture (MediaPane::BYTES). load: false, and `b`
        // untouched, when none was saved or its size differs.
        bool savePaneBits(const uint8_t* b, size_t n);   // false: not written
        bool loadPaneBits(uint8_t* b, size_t n);
#endif
        // The head-unit protocol's settings (HuConfig::tuning), resolved in a
        // car, so they must survive reboots: the protocol's own key and blob.
        // load leaves `t` as it is when nothing valid is stored.
        void saveTuning(const Canbox::Protocol& p, const void* t);
        void loadTuning(const Canbox::Protocol& p, void* t);
        // "Send car data to the head unit": off until the owner first turns
        // it on, then remembered (2026-10-20, after doors, lights, indicators
        // and steering were checked in the car).
        void saveHuSend(bool on) { _p.putBool("huSend", on); }
        bool loadHuSend()        { return _p.getBool("huSend", false); }
        // NVS entries left (32 B each), for the boot line. -1: unknown.
        int    nvsFreeEntries();
#if FEATURE_RESISTIVE_KEYS
        // Ladder and per-action rungs in one blob: a rung is only meaningful
        // with the ladder that gives it its ohms.
        void saveResMap(const Sinks::ResistiveMap& m);
        void loadResMap(Sinks::ResistiveMap& m);
#endif
#if FEATURE_KNOBS
        // Knobs and their backlight, one blob.
        void saveKnobs(const Knobs::Config& k);
        void loadKnobs(Knobs::Config& k);
#endif
        void factoryReset();

        // net_svc: the detected CAN A rate, only that key. Not save(): one NVS
        // write, and nothing else in Settings is touched from that task.
        void saveCan2Detected(uint32_t bps);

        // THE SETTINGS HAVE ONE LOCK, for the writers. Settings holds no heap
        // (its texts are Cfg::Text), so a reader on another task sees at worst
        // a torn value, never a freed buffer. Writers are the web (httpd: every
        // request runs under the lock, WebUi::dispatch) and the panel menu
        // (net_svc, applyPending: under tryLock, retried next pass). save() takes
        // it too. A reader that needs a consistent set takes the lock or a copy
        // (trySnapshot()); a single word may be read bare (hkBeat's reminders).
        // Recursive: a request handler calls save().
        // save() BLOCKS for the lock: never call it while holding another lock
        // a web handler may wait on (KnobService, a staging mutex, LogBus).
        Settings& s() { return _s; }
        void lock()    { xSemaphoreTakeRecursive(_mx, portMAX_DELAY); }
        bool tryLock() { return xSemaphoreTakeRecursive(_mx, 0) == pdTRUE; }
        void unlock()  { xSemaphoreGiveRecursive(_mx); }
        struct Guard {
            explicit Guard(Config& c) : _c(c) { _c.lock(); }
            ~Guard() { _c.unlock(); }
            Guard(const Guard&) = delete;
            Guard& operator=(const Guard&) = delete;
            Config& _c;
        };
        // A copy, if the lock is free now. False: `out` untouched (the lock is
        // held; try again later).
        bool trySnapshot(Settings& out);
        // Bumped by every save() and touch(): a copy older than this is stale.
        uint32_t generation() const { return _gen.load(std::memory_order_acquire); }
        // A change that is not saved (a volatile setting) still makes copies stale.
        void touch() { _gen.fetch_add(1, std::memory_order_release); }

        // Stored schema version, and what it was when this boot started
        // (cfg/Migrations.h).
        uint8_t version() const { return _ver; }
        uint8_t migratedFrom() const { return _verWas; }
        // What this boot's migrations took out of NVS for elsewhere.
        const Migrations::Carry& carried() const { return _carry; }

    private:
        Text<32> _carSigName[3];    // the car screen rows, as saved
        bool _carSigPending[3] = {}; // named, not yet a signal
        uint8_t     _ver = 0;      // what is stored now, after the migrations
        uint8_t     _verWas = 0;   // what was stored when this boot started
        Migrations::Carry _carry;
        Preferences _p;
        Settings    _s;
        StaticSemaphore_t     _mxBuf;
        SemaphoreHandle_t     _mx = xSemaphoreCreateRecursiveMutexStatic(&_mxBuf);
        std::atomic<uint32_t> _gen{0};
    };
}
