#pragma once
#include <Arduino.h>
#include <ArduinoJson.h>
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "../bus/IVehicleSource.h"
#include "../vehicle/VehicleState.h"
#include "../vehicle/CanSniffer.h"
#include "../vehicle/DecodeTable.h"
#include "../vehicle/Rules.h"
#include "../vehicle/Formulas.h"
#include "../utils/Staged.h"

// The car task (docs/design/event-tasks.md, Step 5). Priority 4 on core 0 for
// now: the core is decided by measurement (TaskPlan.h, CAR_CORE).
//
// It owns the vehicle sources and everything behind them (the MCP2518FD's SPI),
// the decode into Vehicle::State, the sniffer table and the
// capture hook. Per frame: CanDecode, the loop task's tap (raw ring, counters,
// the web's raw stream), the sniffer when it is on, the recorder.
//
// WAKES on a task notify from the MCP2518FD's INT (T-2CAN), or every 2 ms when
// a polled source is in the list (the TWAI on env:direct), else every
// 20 ms. Each wake drains up to 64 frames per source; a source that filled
// them gets the CPU back after a yield, not after the next wake.
//
// THE ONLY WRITER OF Vehicle::State. Decoded values are written here; the web's
// pins come here as commands (pin()/unpin()) and are applied between two
// frames. Readers (the hu task's emitter, httpd) read single aligned words, so
// a reader can see one signal's value a frame older than its neighbour's but
// never a torn number. What is still not here: the Rav4 emitter stays on the
// hu task (HuTask.h), reading State the same way; moving it and the 0x90 reply
// path is a later step.
//
// THE DECODE MAP is its too: the NVS blob `decode` (else decode_defaults.inc)
// is loaded at begin(); the web stages edits (decodeTable()) and the task
// applies them between two frames, no reboot. A constant binding is a pin it
// keeps. Its two buffers are in PSRAM where there is some.
//
// Created in every build, with no source too: the commands, the staging and
// the test expiry have one home, so State has one writer.
namespace App
{
    namespace Car
    {
        constexpr uint8_t MAX_SOURCES = 3;
        constexpr size_t  DRAIN_MAX   = 64;

        struct Setup {
            IVehicleSource*      src[MAX_SOURCES] = {};
            uint8_t              n = 0;
            Vehicle::State*      state = nullptr;
            // Null = no table in this image.
            Vehicle::CanSniffer* sniffer = nullptr;
            // Every frame, on the car task, after the decode: the loop task's frame
            // ring, its counter and the web's raw stream. Must not block.
            void (*tap)(const Frame& f) = nullptr;
            // The decode map as the car file holds it (CarStore::loadDecode),
            // copied; null = the factory table. `decodeFrom` says which, for the log.
            const Vehicle::DecodeTable* decode = nullptr;
            const char*                 decodeFrom = "factory";
            // The formulas as the car file holds them (CarStore::loadFormulas),
            // copied; null = the factory's.
            const Vehicle::FormulaSet*  formulas = nullptr;
            // After a set of formulas is applied (the user signals renamed): on
            // the car task, must not block (main: the car screen's names).
            // false: it could not now (a lock was busy); asked again on the
            // next chores pass.
            bool (*signalsRenamed)() = nullptr;
            // The rules as the car file holds them (CarStore::loadRules),
            // copied; null = the factory's.
            const Vehicle::RuleSet*     rules = nullptr;
            // A rule's popup, once the glass is free (the ui task's
            // notification). Null = no panel in this image: evaluated, not shown.
            void (*alert)(const char* title, const char* text) = nullptr;
            // A rule's other actions, performed by posting to the task that
            // owns each (App::RuleActions::perform). Null = popups only.
            void (*perform)(const Vehicle::RuleAction& a) = nullptr;
            // Whether a popup may go up now: false while a menu or a person's
            // screen holds the glass. Null = always.
            bool (*glassFree)() = nullptr;
        };

        // setup(), before start(): the command queue and the decode table.
        void begin(const Setup& s);
        // setup(): creates the task. The sources' begin() runs on the task,
        // which is what puts their hardware on it.
        void start();
        TaskHandle_t task();

        // net_svc, every beat: the odometer and the service edge the car task
        // published go to NVS here, never on the car task.
        void store();

        // Settings › Gears: km/h per 1000 rpm x10, 1st..6th; applied at the
        // next frame. Any task.
        void setGears(const uint16_t ratio[6]);
        // The gear learner's peaks so far this boot (ratio, seconds steady),
        // lowest first; how many. Any task.
        uint8_t gearPeaks(uint16_t* ratio, uint32_t* secs, uint8_t max);

        // ---- any task: State's pins, applied by the car task ------------------
        // Zero wait; a full queue drops the edit and counts it.
        void pin(uint8_t sig, int32_t value);
        void unpin(uint8_t sig);
        // The app's signal values over MO (SIG_SET, mo-protocol-2.0.md §13):
        // origin "app", shown like a bus value, "--" 30 s after the last set.
        // A fresh bus value and a pin win. Zero wait; false = the queue was full.
        bool appSet(uint8_t sig, int32_t value);
        bool appClear(uint8_t sig);
        // /api/map/test: pin `value` for `forMs`, then give the signal back to
        // its binding (CAN, or its constant). RAM only.
        void test(uint8_t sig, int32_t value, uint32_t forMs);
        // Any task: what is left of a test on `sig`, 0 = none.
        uint32_t testLeftMs(uint8_t sig, uint32_t nowMs);

        // ---- the decode map ------------------------------------------------------
        // httpd edits it (stage/edit); the car task applies it.
        // Persisting it is the caller's (CarStore::saveDecode).
        Staged<Vehicle::DecodeTable, true>& decodeTable();

        // ---- the formulas (Vehicle::Formulas) -----------------------------------------
        // httpd stages a set (checked first: Formulas::check) and persists it
        // (CarStore::saveFormulas); the car task applies it between two passes
        // and runs it after each pass's frames, the timed rows every FORMULA_TICK_MS.
        constexpr uint32_t FORMULA_TICK_MS = 100;
        Staged<Vehicle::FormulaSet>& formulaSet();
        // Which signals a formula feeds now: any task (a copy).
        Expr::SigSet formulaTargets();

        // ---- the rules (Vehicle::Rules) -----------------------------------------------
        // httpd stages a set (checked first: Rules::check) and persists it
        // (CarStore::saveRules); the car task applies it between two passes
        // and runs it after each pass's formulas (the same changed set and
        // tick). One popup is pending at a time, newest wins: it waits for the
        // glass and is dropped if its rule no longer holds by then.
        Staged<Vehicle::RuleSet>& ruleSet();
        // A gesture rule GestureEngine detected on the keys task: the car task
        // checks its "only if" and pause and performs its actions. Any task.
        void fireRule(uint16_t row, uint16_t gen);
        // The page's «Спробувати»: the row's actions now, no trigger, no pause.
        void testRule(uint16_t row);
        // A row's state from the engine (plain fields of a row that stays
        // put). Any task.
        bool ruleLive(uint16_t row, Vehicle::Rules::Live& out);
        struct RuleStats { uint32_t fired = 0, shown = 0, overwritten = 0, dropped = 0; };
        RuleStats ruleStats();

        // The last ALERT_LOG popups shown, numbered from 1 since boot: what the
        // phone and tablet apps read (GET /api/alerts?since=N) to speak them.
        // Any task; a copy under a short lock.
        static constexpr uint8_t ALERT_LOG = 16;
        struct AlertEntry {
            uint32_t seq = 0, ms = 0;               // number, and millis() when shown
            char     rule[Vehicle::RULE_NAME + 1] = "";   // the rule's name (the apps' key)
            uint16_t row = 0;                       // the rule (0-based); 0xFFFF = a test
            int32_t  value = 0;                     // the formula's first input
            char     text[48] = "";                 // what the panel showed
        };
        // Entries newer than `since` into out (oldest first, at most cap); how
        // many. `last` = the newest number (0 before any alert).
        uint8_t alertsSince(uint32_t since, AlertEntry* out, uint8_t cap, uint32_t& last);
        // The mark to ask alertsSince from so the alerts shown in the last
        // `maxAgeMs` come again: an app (re)connecting hears what rose while
        // it was away; it drops the ones it has said by their number.
        uint32_t alertsReplayFrom(uint32_t maxAgeMs);
        // One alert as every way to the apps sends it (GET /api/alerts, the
        // link's EVENT): seq, agoMs, sig (the rule's name), rule (-1 = a
        // test), value, text.
        void alertJson(JsonObject o, const AlertEntry& e, uint32_t now);
        // How long an alert is worth saying late (the apps' window too).
        static constexpr uint32_t ALERT_REPLAY_MS = 30000;
        // A test entry, as if a rule had fired (POST /api/alerts/test): the
        // apps' voice is checked at the bench. Not shown on the panel.
        void injectAlert(const char* rule, int32_t value, const char* text);

        struct Stats {
            uint32_t frames = 0;        // since boot, all sources
            uint32_t fps = 0;           // the last second
            uint32_t drainMax = 0;      // most frames in one wake, this window
            uint32_t decodeHits = 0;    // frames that matched a decode row
            uint32_t decodeUnknown = 0; // frames that matched none
            uint32_t decodeShort = 0;   // rows skipped: frame too short
            uint32_t cmdDrops = 0;      // pins the queue had no room for
            uint32_t busyMaxUs = 0;     // longest wake, this window
            uint32_t srcDropped = 0;    // the sources' own losses, summed
            uint8_t  sources = 0;
        };
        // Published about 4 times a second; any task reads a copy.
        Stats stats();
    }
}
