#include "../Features.h"
#include "CarTask.h"
#include "CarTaskOwn.h"
#include "UiTask.h"
#include "../utils/PsHeap.h"
#include <Preferences.h>
#include "Rt.h"
#include "CarDiag.h"
#include "../vehicle/CanDecode.h"
#include "../vehicle/Derived.h"
#include "../utils/LogBus.h"
#include "../utils/Snapshot.h"
#include "freertos/queue.h"
#include <esp_heap_caps.h>
#include "Rings.h"
#include "../rings/SecretMask.h"
#include "../rings/BodyMarks.h"
#include "Blackbox.h"
#include "HuLink.h"
#include "../link/AppLink.h"
#include <new>
#include <atomic>
#include <string.h>

namespace App
{
    namespace Car
    {
        // The task's state its other files share (CarTaskOwn.h).
        namespace Own
        {
            Setup              s_s;
            Vehicle::Derived   s_derived;
            // Settings › Gears: written by any task, applied by this one.
            portMUX_TYPE       s_gearMux = portMUX_INITIALIZER_UNLOCKED;
            uint16_t           s_gearSet[6] = {91, 147, 207, 275, 359, 431};
            Expr::SigSet       s_changed;
        }

        namespace
        {
            using namespace Own;
            constexpr uint8_t  CMD_DEPTH  = 32;       // a SIG_SET of 32 entries lands whole
            constexpr uint32_t PUBLISH_MS = 250;
            constexpr uint32_t LOG_MS     = 10000;   // the [car] line
            constexpr uint8_t  BUSY_PASSES = 16;     // full drains in a row before a tick of sleep
            ::Rings::SecretMask s_secret;            // the car task's RX: the UCH's key secrets blanked for the records
            uint32_t           s_paced = 0;          // times that sleep was taken ([car] paced=)
            constexpr uint32_t BUS_SILENT_MS = 5000; // no frame from any source: the values are stale

            enum class Op : uint8_t { Pin, Unpin, Test, Fire, Try, AppSet, AppClear };
            struct Cmd {
                Op       op = Op::Pin;
                uint8_t  sig = 0;
                int32_t  value = 0;
                uint32_t ms = 0;        // Test: how long
                uint16_t row = 0;       // Fire, Try: the rule
                uint16_t gen = 0;       // Fire: the rule set the row index is of
            };

            // The tests running now: a few at once is plenty for one person
            // pressing a list of test buttons. The soonest to end is reused
            // when all are taken.
            constexpr uint8_t MAX_TESTS = 8;
            constexpr uint8_t NO_SIG    = 0xFF;
            struct Tests {
                uint8_t  sig[MAX_TESTS];
                uint32_t untilMs[MAX_TESTS];
                Tests() { for (uint8_t i = 0; i < MAX_TESTS; ++i) { sig[i] = NO_SIG; untilMs[i] = 0; } }
            };

            Vehicle::CanDecode s_decode;
            volatile bool      s_gearDirty = false;

            // Every 10 s while the car moves or runs: what the gear and the
            // reminders are computed from, so a drive can be read afterwards.
            void driveLine()
            {
                using namespace Vehicle;
                const State* st = s_s.state;
                if (!st || !st->has(SIG_SPEED)) return;
                const int32_t v = st->get(SIG_SPEED), rpm = st->has(SIG_RPM) ? st->get(SIG_RPM) : 0;
                if (v == 0 && rpm == 0) return;
                auto g = [&](uint8_t s) -> long { return st->has(s) ? (long)st->get(s) : -9; };
                LOGS("drive", "%ld.%02ld km/h %ld rpm ratio %ld gear %ld clutch %ld N %ld R %ld "
                               "lights pos/dip/main %ld/%ld/%ld handbrake %ld; no_lights %ld handbrake_moving %ld; "
                               "odometer %ld (age %ld s), cluster %ld; fuel %ld L (apv %ld) low %ld",
                               (long)(v / 100), (long)(v % 100), (long)rpm, g(SIG_GEAR_RATIO), g(SIG_GEAR),
                               g(SIG_CLUTCH), g(SIG_NEUTRAL), g(SIG_REVERSE), g(SIG_LIGHT_POS),
                               g(SIG_LIGHT_DIPPED), g(SIG_LIGHT_MAIN), g(SIG_HANDBRAKE),
                               g(SIG_DRIVE_NO_LIGHTS), g(SIG_DRIVE_HANDBRAKE), g(SIG_ODOMETER),
                               st->has(SIG_ODOMETER) ? (long)(st->ageMs(SIG_ODOMETER, millis()) / 1000) : -1L,
                               g(SIG_ODO_CLUSTER), g(SIG_FUEL_LEVEL), g(SIG_FUEL_LEVEL_APV), g(SIG_FUEL_LOW));
            }
            // The formulas: httpd stages a set, this task applies and runs it.
            Staged<Vehicle::FormulaSet> s_formulaSet;
            Vehicle::Formulas           s_formulas;
            Snapshot<Expr::SigSet>      s_targetsPub;
            uint32_t                    s_formulaTick = 0;
            StaticQueue_t      s_cmdBuf;
            uint8_t            s_cmdStore[CMD_DEPTH * sizeof(Cmd)];
            QueueHandle_t      s_cmd = nullptr;
            TaskHandle_t       s_task = nullptr;
            int                s_id = -1;
            std::atomic<uint32_t> s_cmdDrops{0};
            Snapshot<Stats>    s_stats;
            // Two tables placed in begin() (their rows are PsArrays, in PSRAM).
            Staged<Vehicle::DecodeTable, true> s_table;
            // The owner's: the tests running, and the constants it pinned.
            Tests              s_tests;
            Snapshot<Tests>    s_testsPub;
            uint8_t            s_constSig[Vehicle::DecodeTable::MAX_CONSTS];
            uint8_t            s_nConst = 0;

            // The task's own: one wake's frames, and this window's evidence.
            // Static, not on the stack: 64 frames are 1.3 kB.
            Frame    s_buf[DRAIN_MAX];
            uint32_t s_frames = 0, s_fpsCount = 0, s_fps = 0;
            uint32_t s_drainMax = 0, s_busyMaxUs = 0;
            uint32_t s_rate[MAX_SOURCES] = {};

            // Vehicle::verified(): measured rows, and no pin (a constant or a
            // test); a derived signal, when every input is. Run after anything
            // that changes either.
            // The board's own numbers as signals (Vehicle::fromBoard), once a
            // second: a field of the head unit, a formula or a rule takes
            // them by name like a car value.
            void boardSignals(uint32_t now)
            {
                Vehicle::State* st = s_s.state;
                if (!st) return;
                const Vehicle::Origin BOARD = Vehicle::Origin::of(Vehicle::Origin::Board);
                st->set(Vehicle::SIG_BOARD_HEAP, (int32_t)(heap_caps_get_free_size(MALLOC_CAP_INTERNAL) / 1024), now, BOARD);
                st->set(Vehicle::SIG_BOARD_HEAP_MIN, (int32_t)(heap_caps_get_minimum_free_size(MALLOC_CAP_INTERNAL) / 1024), now, BOARD);
                st->set(Vehicle::SIG_BOARD_PSRAM, (int32_t)(heap_caps_get_free_size(MALLOC_CAP_SPIRAM) / 1024), now, BOARD);
                st->set(Vehicle::SIG_BOARD_UPTIME, (int32_t)(now / 60000), now, BOARD);
                const int32_t q = App::HuLink::quietMs(now);
                if (q >= 0) st->set(Vehicle::SIG_HU_QUIET, q / 1000, now, BOARD);
            }

            void refreshVerified()
            {
                // Worked out here, then written once per signal: the hu task
                // reads these bits from the other core, and a formula target
                // briefly false (set by the first pass, fixed by the second)
                // flipped the 0x28 climate bytes (audit 2026-12-12).
                static bool ok[Vehicle::SIG_COUNT];   // the car task's alone
                const Vehicle::DecodeTable& t = s_table.live();
                auto pinned = [](uint8_t s) { return s_s.state && s_s.state->pinned(s); };
                auto isDiag = [](uint8_t s) { return s_s.state && s_s.state->origin(s).kind == Vehicle::Origin::Diag; };
                for (uint8_t s = 0; s < Vehicle::SIG_COUNT; ++s) {
                    const uint8_t* in = nullptr;
                    const uint8_t n = Vehicle::Derived::inputs(s, in);
                    bool v = !pinned(s);
                    if (n) for (uint8_t i = 0; i < n; ++i) v = v && t.measured(in[i]) && !pinned(in[i]);
                    else   v = v && (t.measured(s) || isDiag(s) ||             // read from an ECU (its recorded origin): as good as measured
                                     Vehicle::fromBoard(s));                    // the board's own numbers
                    ok[s] = v;
                }
                // A formula's target, not fed by a row: as good as its inputs
                // (twice, so a formula over a formula settles).
                for (int round = 0; round < 2; ++round)
                    for (uint8_t s = 0; s < Vehicle::SIG_COUNT; ++s) {
                        Expr::SigSet in;
                        if (t.rowOf(s) >= 0 || t.constOf(s) >= 0 || !s_formulas.inputsOf(s, in)) continue;
                        bool v = !pinned(s);
                        for (uint8_t i = 0; v && i < Vehicle::SIG_COUNT; ++i)
                            if (in.has(i)) v = ok[i];
                        ok[s] = v;
                    }
                for (uint8_t s = 0; s < Vehicle::SIG_COUNT; ++s)
                    if (Vehicle::verified(s) != ok[s]) Vehicle::setVerified(s, ok[s]);
            }

            // Who feeds what: a CAN row or a constant first, then a formula,
            // then Derived's math; each stands down for the one before it.
            void rebind()
            {
                const Vehicle::DecodeTable& t = s_table.live();
                Expr::SigSet table;
                for (uint16_t i = 0; i < t.row.size(); ++i) table.set(t.row[i].sig);
                for (uint16_t i = 0; i < t.k.size(); ++i)   table.set(t.k[i].sig);
                s_formulas.setBound(table);
                s_derived.clearBound();
                const Expr::SigSet& f = s_formulas.targets();
                for (uint8_t s = 0; s < Vehicle::SIG_COUNT; ++s)
                    if (table.has(s) || f.has(s)) s_derived.setBound(s, true);
            }

            // signalsRenamed could not run (a lock was busy): the next chores pass.
            bool s_renamePending = false;

            void applyFormulas()
            {
                Vehicle::FormulaProblem p;
                if (!s_formulas.apply(s_formulaSet.live(), p))
                    LOGW("car", "formula row %u: %s at %u, that row is off", (unsigned)(p.row + 1),
                         p.e.code ? p.e.code : "?", (unsigned)p.e.pos);
                s_targetsPub.publish(s_formulas.targets());
                rebind();
                refreshVerified();
                // Every row starts afresh: what it reads counts as changed.
                for (uint8_t s = 0; s < Vehicle::SIG_COUNT; ++s) s_changed.set(s);
                if (s_s.signalsRenamed) s_renamePending = !s_s.signalsRenamed();
                LOGI("car", "formulas: %u row(s) running", (unsigned)s_formulas.rows());
            }

            // The body's and the power's moments into the CAN ring, and the
            // sleep's blackbox copy (Rings::BodyMarks, #470).
            ::Rings::BodyMarks s_marks;

            void bodyMarks(uint32_t now, uint32_t sinceFrameMs)
            {
                const Vehicle::State* st = s_s.state;
                if (!st) return;
                auto v = [st](uint8_t s) -> int8_t { return st->has(s) ? (int8_t)st->get(s) : (int8_t)-1; };
                ::Rings::BodyMarks::Body b;
                b.acc = v(Vehicle::SIG_KEY_ACC);
                b.on = v(Vehicle::SIG_KEY_ON);
                b.lock = v(Vehicle::SIG_LOCKED);
                const uint8_t doors[::Rings::BodyMarks::DOORS] = {Vehicle::SIG_DOOR_FL, Vehicle::SIG_DOOR_FR,
                                                                   Vehicle::SIG_DOOR_RL, Vehicle::SIG_DOOR_RR, Vehicle::SIG_BOOT};
                for (uint8_t i = 0; i < ::Rings::BodyMarks::DOORS; ++i) b.door[i] = v(doors[i]);
                char out[::Rings::BodyMarks::MAX][::Rings::BodyMarks::TEXT];
                const uint8_t n = s_marks.step(b, sinceFrameMs, out);
                for (uint8_t i = 0; i < n; ++i) Rings::marker(out[i]);
                if (s_marks.takeSleep()) {
                    uint32_t seq = 0;
                    const Blackbox::Save r = Blackbox::save(::Rings::Bb::Event::Sleep, seq);
                    LOGI("car", "asleep (acc and ignition off, the bus quiet): the CAN ring to the blackbox: %s seq %u",
                         r == Blackbox::Save::Ok ? "saving" : r == Blackbox::Save::NoSlot ? "no empty slot" :
                         r == Blackbox::Save::Busy ? "busy" : "off", (unsigned)seq);
                }
                (void)now;
            }

            // After a pass's frames: what changed, through the formulas.
            void runFormulas(uint32_t now)
            {
                if (!s_s.state) return;
                Expr::SigSet ch;
                s_s.state->takeChanged(ch);
                for (int i = 0; i < 8; ++i) s_changed.w[i] |= ch.w[i];
                const bool tick = (uint32_t)(now - s_formulaTick) >= FORMULA_TICK_MS;
                if (tick) s_formulaTick = now;
                s_formulas.step(*s_s.state, s_changed, now, tick);
                s_rules.step(*s_s.state, s_changed, now, tick, onFire, nullptr);
                // The glass shows one of them: a pass of the ui task now, within its floors.
#if FEATURE_DISPLAY_CAN
                if (App::Ui::watches(s_changed.w)) App::Ui::wake();
#endif
                s_changed.clear();
            }

            bool testing(uint8_t sig)
            {
                for (uint8_t i = 0; i < MAX_TESTS; ++i) if (s_tests.sig[i] == sig) return true;
                return false;
            }

            void endTest(uint8_t sig)
            {
                for (uint8_t i = 0; i < MAX_TESTS; ++i) if (s_tests.sig[i] == sig) s_tests.sig[i] = NO_SIG;
            }

            // The signal goes back to its binding: its constant, else CAN.
            void giveBack(uint8_t sig)
            {
                const Vehicle::DecodeTable& t = s_table.live();
                const int k = t.constOf(sig);
                if (k >= 0) s_s.state->pin(sig, t.k[k].value);
                else        s_s.state->unpin(sig);
            }

            void pinConsts()
            {
                const Vehicle::DecodeTable& t = s_table.live();
                for (uint16_t i = 0; i < t.k.size(); ++i)
                    if (!testing(t.k[i].sig)) s_s.state->pin(t.k[i].sig, t.k[i].value);
            }

            void applyCmd(const Cmd& c, uint32_t now)
            {
                Vehicle::State& st = *s_s.state;
                switch (c.op) {
                    case Op::Pin:
                        endTest(c.sig);
                        st.pin(c.sig, c.value);
                        break;
                    case Op::Unpin:
                        endTest(c.sig);
                        giveBack(c.sig);
                        break;
                    case Op::Test: {
                        uint8_t slot = 0;
                        for (uint8_t i = 0; i < MAX_TESTS; ++i) {
                            if (s_tests.sig[i] == c.sig) { slot = i; break; }
                            if (s_tests.sig[slot] == NO_SIG) continue;
                            if (s_tests.sig[i] == NO_SIG ||
                                (int32_t)(s_tests.untilMs[i] - s_tests.untilMs[slot]) < 0) slot = i;
                        }
                        // All taken: the one that ends soonest ends now.
                        if (s_tests.sig[slot] != NO_SIG && s_tests.sig[slot] != c.sig) {
                            const uint8_t old = s_tests.sig[slot];
                            s_tests.sig[slot] = NO_SIG;
                            giveBack(old);
                        }
                        s_tests.sig[slot] = c.sig;
                        s_tests.untilMs[slot] = now + c.ms;
                        st.pin(c.sig, c.value);
                        break;
                    }
                    case Op::Fire:
                        // A gesture the keys task saw: its "only if" and pause decide.
                        if (c.gen != s_ruleSet.live().gen) {
                            LOGI("rule", "gesture for row %u of an older rule set: dropped", (unsigned)(c.row + 1));
                            return;
                        }
                        if (s_rules.gestureFire(c.row, now)) performRow(c.row, false);
                        return;
                    case Op::Try:
                        performRow(c.row, true);
                        return;
                    // The app's values (SIG_SET): the bus's and a pin win.
                    case Op::AppSet:
                        st.setApp(c.sig, c.value, now);
                        return;
                    case Op::AppClear:
                        st.clearApp(c.sig);
                        return;
                }
                s_testsPub.publish(s_tests);
                refreshVerified();
            }

            void expireTests(uint32_t now)
            {
                bool changed = false;
                for (uint8_t i = 0; i < MAX_TESTS; ++i) {
                    if (s_tests.sig[i] == NO_SIG || (int32_t)(s_tests.untilMs[i] - now) > 0) continue;
                    const uint8_t sig = s_tests.sig[i];
                    s_tests.sig[i] = NO_SIG;
                    giveBack(sig);
                    changed = true;
                }
                if (changed) s_testsPub.publish(s_tests);
                if (changed) refreshVerified();
            }

            // A new table is live: CanDecode reads it in place, the constants
            // that went are unpinned and the new ones pinned.
            void applyTable()
            {
                const Vehicle::DecodeTable& t = s_table.live();
                if (!s_decode.load(t.row.data(), t.row.size())) {
                    // load() refused: nothing decodes (it holds no rows then).
                    LOGI("car", "decode map REFUSED by CanDecode: no signals decoded");
                }
                // A row or a constant wins over a formula and Derived's math.
                rebind();
                if (!s_s.state) { refreshVerified(); return; }
                for (uint8_t i = 0; i < s_nConst; ++i)
                    if (t.constOf(s_constSig[i]) < 0 && !testing(s_constSig[i]))
                        s_s.state->unpin(s_constSig[i]);
                s_nConst = (uint8_t)t.k.size();
                for (uint16_t i = 0; i < t.k.size(); ++i) s_constSig[i] = t.k[i].sig;
                pinConsts();
                refreshVerified();
            }

            // The owner's chores between frames: commands, a staged table,
            // tests running out, the alert rules.
            void chores(uint32_t now)
            {
                if (!s_s.state) return;
                Cmd c;
                while (s_cmd && xQueueReceive(s_cmd, &c, 0) == pdTRUE) applyCmd(c, now);
                if (s_table.applyIfDirty()) applyTable();
                if (s_renamePending && s_s.signalsRenamed && s_s.signalsRenamed()) s_renamePending = false;
                if (s_formulaSet.applyIfDirty()) applyFormulas();
                if (s_ruleSet.applyIfDirty()) applyRules();
                expireTests(now);
                s_s.state->expireApp(now, AppLink::alive());   // the app on the link: its last values stay
                popups(now);
            }

            bool post(const Cmd& c)
            {
                if (!s_s.state) return false;
                // No task: the loop drains the queue (service()), so State
                // keeps one writer.
                if (!s_cmd || xQueueSend(s_cmd, &c, 0) != pdTRUE) {
                    s_cmdDrops.fetch_add(1, std::memory_order_relaxed);
                    return false;
                }
                if (s_task) xTaskNotifyGive(s_task);
                return true;
            }

            Vehicle::DecodeTable* newTable(bool psram)
            {
                void* m = psram ? PsHeap::malloc(sizeof(Vehicle::DecodeTable))
                                : heap_caps_malloc(sizeof(Vehicle::DecodeTable), MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT);
                configASSERT(m);   // setup: there is no running without it
                return new (m) Vehicle::DecodeTable();
            }

            // The car file's table, else the factory's. Setup only.
            void loadTable(const Vehicle::DecodeTable* from, const char* fromName)
            {
                const bool ps = psramFound();
                s_table.place(newTable(ps), newTable(ps));
                s_table.edit([&](Vehicle::DecodeTable& t) {
                    if (from) t = *from;
                    else      t.factory();
                });
                s_table.applyIfDirty();
                applyTable();
                const Vehicle::DecodeTable& t = s_table.live();
                LOGI("car", "decode map: %s, %u rows, %u constants, in %s", from ? fromName : "factory",
                               (unsigned)t.row.size(), (unsigned)t.k.size(), ps ? "PSRAM" : "DRAM");
            }

            void frame(const Frame& f, uint32_t now)
            {
                if (s_s.state && s_decode.apply(f, *s_s.state, now)) {
                    if (s_gearDirty) {
                        Vehicle::Derived::Gears gs;
                        portENTER_CRITICAL(&s_gearMux);
                        for (int i = 0; i < 6; ++i) gs.ratio[i] = s_gearSet[i];
                        s_gearDirty = false;
                        portEXIT_CRITICAL(&s_gearMux);
                        s_derived.setGears(gs);
                    }
                    s_derived.update(*s_s.state, now);
                    learn(*s_s.state, now);
                    odoKeep(now);
                    svcKeep();
                }
#if FEATURE_DIAG
                CarDiag::frame(f, now);      // the climate's reply, and the bus is alive
#endif
                // Every record below sees the UCH's key secrets blanked (one point,
                // after CarDiag: a tester's ISO-TP needs the whole reply). A copy
                // only for the UCH's two ids.
                Frame masked;
                const Frame* rf = &f;
                if (::Rings::SecretMask::watched(f.id, f.extended)) {
                    masked = f;
                    s_secret.apply(f.id, f.extended, masked.data, masked.len > 8 ? 8 : masked.len);
                    rf = &masked;
                }
                if (s_s.tap) s_s.tap(*rf);
                Rings::frame(Rings::BUS_CAR, rf->id, rf->extended, rf->data, rf->len, false);
                if (s_s.sniffer) {
                    // 11-bit and 29-bit ids apart: bit 31 marks
                    // an extended one in the table.
                    const uint32_t id = rf->extended ? (rf->id | 0x80000000u) : rf->id;
                    s_s.sniffer->ingest(id, rf->data, rf->len, now);
                }
            }

            void publish(uint32_t)
            {
                Stats s;
                s.frames        = s_frames;
                s.fps           = s_fps;
                s.drainMax      = s_drainMax;
                s.decodeHits    = s_decode.hits();
                s.decodeUnknown = s_decode.unknown();
                s.decodeShort   = s_decode.short_();
                s.cmdDrops      = s_cmdDrops.load(std::memory_order_relaxed);
                s.busyMaxUs     = s_busyMaxUs;
                for (uint8_t i = 0; i < s_s.n; ++i) s.srcDropped += s_s.src[i]->stats().dropped;
                s.sources       = s_s.n;
                s_stats.publish(s);
            }

            void logWindow()
            {
                // fps = frames in the last second; drainMax = most frames one
                // wake took from one source (64 = it had to come back); decode
                // = frames matched/unmatched by the table; busyMax = the
                // longest wake. Then each source: frames/dropped.
                char src[96];
                int n = 0;
                src[0] = '\0';
                for (uint8_t i = 0; i < s_s.n && n < (int)sizeof(src) - 1; ++i) {
                    const IVehicleSource::Stats st = s_s.src[i]->stats();
                    n += snprintf(src + n, sizeof(src) - n, "%s%s=%lu/%lu", i ? " " : "",
                                  s_s.src[i]->name(), (unsigned long)st.frames,
                                  (unsigned long)st.dropped);
                }
                LOGS("car", "fps=%lu frames=%lu drainMax=%lu decode=%lu/%lu short=%lu "
                               "busyMax=%luus cmdDrops=%lu paced=%lu src %s",
                               (unsigned long)s_fps, (unsigned long)s_frames,
                               (unsigned long)s_drainMax, (unsigned long)s_decode.hits(),
                               (unsigned long)s_decode.unknown(), (unsigned long)s_decode.short_(),
                               (unsigned long)s_busyMaxUs,
                               (unsigned long)s_cmdDrops.load(std::memory_order_relaxed),
                               (unsigned long)s_paced, src);
                s_drainMax = 0;
                s_busyMaxUs = 0;
                driveLine();
                learnLog(millis());
            }

            void run(void*)
            {
                // The sources' hardware becomes this task's here.
                bool polled = false;
                for (uint8_t i = 0; i < s_s.n; ++i) {
                    s_s.src[i]->begin();
                    if (!s_s.src[i]->notifies()) polled = true;
                }
                const TickType_t idle = pdMS_TO_TICKS(polled ? 2 : 20);
                // The ipc tasks' 1 kB stacks once the controller's interrupt
                // is attached (src/board/GpioIrq.cpp: no IPC there since 2.0).
                {
                    const TaskHandle_t i0 = xTaskGetHandle("ipc0"), i1 = xTaskGetHandle("ipc1");
                    LOGI("task", "ipc stacks after the car's begin: ipc0 free=%u ipc1 free=%u",
                         i0 ? (unsigned)uxTaskGetStackHighWaterMark(i0) : 0u,
                         i1 ? (unsigned)uxTaskGetStackHighWaterMark(i1) : 0u);
                }
                odoRestore(millis());
                uint32_t publishAt = millis(), logAt = publishAt, fpsAt = publishAt;
                bool more = false;
                uint8_t busyRun = 0;
                // The bus heard, then silent for BUS_SILENT_MS: its values are
                // no longer the car's (key off, a connector, a rate search).
                uint32_t heardAt = 0;
                bool heard = false;

                for (;;) {
                    // A source that filled its 64 comes straight back, after
                    // anything else at this priority has had a turn.
                    // A bus that fills every pass (a babbling node) must not
                    // starve what runs below this task (httpd, net_svc, the
                    // log): after BUSY_PASSES in a row, one tick of sleep.
                    if (!more) { busyRun = 0; ulTaskNotifyTake(pdTRUE, idle); }
                    else if (++busyRun >= BUSY_PASSES) { busyRun = 0; ++s_paced; vTaskDelay(1); }
                    else taskYIELD();

                    const uint32_t t0 = micros();
                    const uint32_t now = millis();

                    chores(now);
                    // A web reset/baseline lands here when no frame arrives.
                    if (s_s.sniffer) s_s.sniffer->applyRequests();

                    more = false;
                    for (uint8_t i = 0; i < s_s.n; ++i) {
                        IVehicleSource* src = s_s.src[i];
                        src->service(now);
                        const size_t got = src->drain(s_buf, DRAIN_MAX, now);
                        for (size_t k = 0; k < got; ++k) frame(s_buf[k], now);
                        s_frames += (uint32_t)got;
                        s_fpsCount += (uint32_t)got;
                        if (got > s_drainMax) s_drainMax = (uint32_t)got;
                        if (got >= DRAIN_MAX) more = true;
                        if (got) { heard = true; heardAt = now; }

                        // A rate found (or set): the recorder's file header says it.
                        const uint32_t bps = src->bitrate();
                        if (bps && bps != s_rate[i]) {
                            s_rate[i] = bps;
                        }
                    }

                    if (heard && (uint32_t)(now - heardAt) >= BUS_SILENT_MS && s_s.state) {
                        heard = false;
                        s_s.state->busSilent(now);
                        odoReseed(now);
                        LOGI("car", "bus silent for %u s: speed and rpm 0, the other car values dropped, the odometers from NVS",
                             (unsigned)(BUS_SILENT_MS / 1000));
                    }
                    runFormulas(now);            // after the frames: their values are in
                    bodyMarks(now, (uint32_t)(now - heardAt));
                    Rings::tick(now);            // the CAN ring's STATS records
#if FEATURE_DIAG
                    CarDiag::loop(now);          // after the frames: their replies are in
#endif
                    if ((uint32_t)(now - fpsAt) >= 1000) {
                        boardSignals(now);
                        fpsAt = now;
                        s_fps = s_fpsCount;
                        s_fpsCount = 0;
                    }
                    const uint32_t busy = micros() - t0;
                    if (busy > s_busyMaxUs) s_busyMaxUs = busy;
                    if ((uint32_t)(now - publishAt) >= PUBLISH_MS) {
                        publishAt = now;
                        publish(now);
                    }
                    if ((uint32_t)(now - logAt) >= LOG_MS) {
                        logAt = now;
                        logWindow();
                    }
                    Tasks::beat(s_id, busy);
                }
            }
        }

        void begin(const Setup& s)
        {
            s_s = s;
            if (s_s.n > MAX_SOURCES) s_s.n = MAX_SOURCES;
            s_cmd = xQueueCreateStatic(CMD_DEPTH, sizeof(Cmd), s_cmdStore, &s_cmdBuf);
            loadTable(s.decode, s.decodeFrom);
            {
                Vehicle::FormulaSet fs;
                if (s.formulas) fs = *s.formulas;
                else            fs.factory();
                s_formulaSet.init(fs);
                applyFormulas();
            }
            {
                Vehicle::RuleSet rs;
                if (s.rules) rs = *s.rules;
                else         rs.factory();
                s_ruleSet.init(rs);
                applyRules();
            }
            if (s_s.sniffer) {
                // Off where the capture recorder is the tool (T-2CAN): a busy car
                // bus then costs no table search per frame. /api/can/sniff.
                s_s.sniffer->setEnabled(!FEATURE_CAN2);
            }
        }

        void start()
        {
            // With no source too: the commands, the staged maps and the test
            // expiry are this task's in every build (State has one writer).
            // Critical: a hung car task is a frozen State, sent on to the head
            // unit as if it were current.
            TaskSpec spec;
            spec.name     = "car";
            spec.fn       = run;
            spec.stack    = Plan::CAR_STACK;
            spec.prio     = Plan::CAR_PRIO;
            spec.core     = Plan::CAR_CORE;
            spec.critical = true;
            spec.idOut    = &s_id;
            s_task = spawn(spec);
            LOGI("car", "task: %u source(s), %u decode rows", (unsigned)s_s.n,
                           (unsigned)s_decode.rows());
        }

        TaskHandle_t task()    { return s_task; }

        void setGears(const uint16_t ratio[6])
        {
            portENTER_CRITICAL(&s_gearMux);
            const bool same = !memcmp(s_gearSet, ratio, sizeof(s_gearSet));
            if (!same) {
                memcpy(s_gearSet, ratio, sizeof(s_gearSet));
                s_gearDirty = true;
            }
            portEXIT_CRITICAL(&s_gearMux);
        }

        void pin(uint8_t sig, int32_t value)
        {
            Cmd c;
            c.op = Op::Pin;
            c.sig = sig;
            c.value = value;
            post(c);
        }

        bool appSet(uint8_t sig, int32_t value)
        {
            Cmd c;
            c.op = Op::AppSet;
            c.sig = sig;
            c.value = value;
            return post(c);
        }

        bool appClear(uint8_t sig)
        {
            Cmd c;
            c.op = Op::AppClear;
            c.sig = sig;
            return post(c);
        }

        void unpin(uint8_t sig)
        {
            Cmd c;
            c.op = Op::Unpin;
            c.sig = sig;
            post(c);
        }

        void test(uint8_t sig, int32_t value, uint32_t forMs)
        {
            Cmd c;
            c.op = Op::Test;
            c.sig = sig;
            c.value = value;
            c.ms = forMs;
            post(c);
        }

        uint32_t testLeftMs(uint8_t sig, uint32_t nowMs)
        {
            const Tests t = s_testsPub.read();
            for (uint8_t i = 0; i < MAX_TESTS; ++i) {
                if (t.sig[i] != sig) continue;
                const int32_t left = (int32_t)(t.untilMs[i] - nowMs);
                return left > 0 ? (uint32_t)left : 0;
            }
            return 0;
        }

        Staged<Vehicle::DecodeTable, true>& decodeTable() { return s_table; }

        Stats stats() { return s_stats.read(); }
        Staged<Vehicle::FormulaSet>& formulaSet() { return s_formulaSet; }
        Expr::SigSet formulaTargets() { return s_targetsPub.read(); }
        void fireRule(uint16_t row, uint16_t gen) { Cmd c; c.op = Op::Fire; c.row = row; c.gen = gen; post(c); }
        void testRule(uint16_t row) { Cmd c; c.op = Op::Try;  c.row = row; post(c); }

    }
}
